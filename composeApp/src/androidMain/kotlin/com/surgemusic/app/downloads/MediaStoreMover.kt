package com.surgemusic.app.downloads

import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.surgemusic.app.settings.SettingKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android mover behind the folder-change dialog's move checkbox (Settings ▸ Storage):
 * relocates what [MediaStoreFinalizer] wrote under the old root into the new one,
 * kind-scoped (audio for the music folder, video for the video folder — cover art keeps
 * its own Pictures collection and never moves with the music folder, matching the
 * finalizer). Both endpoints are raw setting values ("" = built-in default), each
 * resolving to one of the finalizer's two destination types:
 *
 * - a MediaStore root (default `Music|Movies/SurgeMedia/`, or a custom folder mapping
 *   onto a standard root) — files are externalstorage documents keyed by RELATIVE_PATH;
 * - a pure SAF tree (any other custom folder) — files are tree documents the finalizer
 *   wrote under `<tree>/<album>/…`.
 *
 * All four source×target combinations are covered: same-type moves use
 * [DocumentsContract.moveDocument] (an atomic provider move that keeps MediaStore
 * entries in sync; a null return = name collision → skipped, per the skip-and-keep rule),
 * cross-type moves stream-copy each file into the target and delete the source only
 * after the copy succeeded. Nothing is ever overwritten. Runs off the main thread; the
 * [MoveOutcome] counts files moved vs. left in place.
 */
class MediaStoreMover(private val context: Context) {

    /** Where files of one kind live/land — the same model as [MediaStoreFinalizer]'s Dest. */
    private sealed interface Dest {
        /** MediaStore rows under this fixed RELATIVE_PATH prefix ("Music/SurgeMedia/"). */
        data class Store(val prefix: String) : Dest

        /** Raw SAF tree the finalizer wrote `<album>/…` directly under. */
        data class Tree(val treeUri: Uri) : Dest
    }

    /** Resolves one raw folder setting to its destination type (blank = built-in default). */
    private fun destFor(kind: String, folder: String): Dest {
        if (folder.isBlank()) return Dest.Store(defaultPrefixFor(kind))
        val docId = MediaFiles.treeDocumentIdOf(folder) ?: return Dest.Store(defaultPrefixFor(kind))
        val prefix = MediaFiles.mediaStorePrefixFor(kind, docId)
        return if (prefix != null) Dest.Store(prefix) else Dest.Tree(Uri.parse(folder))
    }

    private fun defaultPrefixFor(kind: String): String = when (kind) {
        MediaFiles.KIND_VIDEO -> "Movies/${SettingKeys.BRAND_DIR}/"
        else -> "Music/${SettingKeys.BRAND_DIR}/"
    }

    /** The optional move behind the confirm dialog; kind-scoped by [isVideo]. */
    suspend fun move(isVideo: Boolean, from: String, to: String): Result<MoveOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (from == to) return@runCatching MoveOutcome(0, 0)
                val kind = if (isVideo) MediaFiles.KIND_VIDEO else MediaFiles.KIND_AUDIO
                val fromDest = destFor(kind, from)
                val toDest = destFor(kind, to)
                val same = when {
                    fromDest is Dest.Store && toDest is Dest.Store -> fromDest.prefix == toDest.prefix
                    fromDest is Dest.Tree && toDest is Dest.Tree -> fromDest.treeUri == toDest.treeUri
                    else -> false
                }
                if (same) return@runCatching MoveOutcome(0, 0)
                when {
                    fromDest is Dest.Store && toDest is Dest.Store ->
                        moveStoreToStore(kind, fromDest.prefix, toDest.prefix)
                    fromDest is Dest.Tree && toDest is Dest.Tree ->
                        moveTreeToTree(fromDest.treeUri, toDest.treeUri)
                    fromDest is Dest.Store && toDest is Dest.Tree ->
                        copyStoreToTree(kind, fromDest.prefix, toDest.treeUri)
                    else -> copyTreeToStore(kind, (fromDest as Dest.Tree).treeUri, (toDest as Dest.Store).prefix)
                }
            }
        }

    // ------------------------------------------------------------------ Store → Store

    /**
     * Provider move of every row under [fromPrefix] into the mirrored directory chain
     * under [toPrefix]. The target dir chain is created on demand
     * ([ensureStoreDir]); a null moveDocument (unsupported or collision) counts as
     * skipped — the source row stays untouched.
     */
    private fun moveStoreToStore(kind: String, fromPrefix: String, toPrefix: String): MoveOutcome {
        val resolver = context.contentResolver
        var moved = 0
        var skipped = 0
        for (row in queryStoreRows(collectionFor(kind), fromPrefix)) {
            val sub = row.relPath.removePrefix(fromPrefix) // "Album/CD1/" (ends with '/')
            val targetParentUri = ensureStoreDir(toPrefix + sub)
            if (targetParentUri == null) {
                skipped++
                continue
            }
            val sourceUri = DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_AUTHORITY,
                "primary:" + row.relPath + row.displayName,
            )
            val sourceParentUri = DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_AUTHORITY,
                "primary:" + row.relPath.trimEnd('/'),
            )
            val movedUri = runCatching {
                DocumentsContract.moveDocument(resolver, sourceUri, sourceParentUri, targetParentUri)
            }.getOrNull()
            if (movedUri != null) moved++ else skipped++
        }
        return MoveOutcome(moved, skipped)
    }

    /**
     * Walks/creates the directory chain for [relPath] ("Music/MyMusic/Album/") under the
     * primary volume, starting from the always-existing standard root; returns the final
     * directory's document Uri, or null when a link in the chain could not be created.
     */
    private fun ensureStoreDir(relPath: String): Uri? {
        val segments = relPath.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null
        var docId = "primary:" + segments.first()
        var uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, docId)
        for (seg in segments.drop(1)) {
            val childId = "$docId/$seg"
            val childUri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, childId)
            val exists = runCatching {
                context.contentResolver.query(childUri, null, null, null, null)?.use { c -> c.count > 0 }
            }.getOrNull() == true
            uri = when {
                exists -> childUri
                else -> DocumentsContract.createDocument(
                    context.contentResolver,
                    uri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    seg,
                ) ?: return null
            }
            docId = childId
        }
        return uri
    }

    // ------------------------------------------------------------------ Tree → Tree

    /** SAF move of every file under [fromUri]'s tree into [toUri]'s tree, dirs mirrored. */
    private fun moveTreeToTree(fromUri: Uri, toUri: Uri): MoveOutcome {
        val sourceRoot = DocumentFile.fromTreeUri(context, fromUri) ?: return MoveOutcome(0, 0)
        val targetRoot = DocumentFile.fromTreeUri(context, toUri) ?: return MoveOutcome(0, 0)
        val (moved, skipped) = moveTreeDir(sourceRoot, targetRoot)
        return MoveOutcome(moved, skipped)
    }

    /**
     * Depth-first mirror of [fromDir] into [toDir]: subdirs recurse into a mirrored
     * target dir, files move via [DocumentsContract.moveDocument] (source parent =
     * the file's own parent document) with a stream-copy fallback when the provider
     * refuses the move; an existing target name is a skip. Emptied source dirs are
     * pruned best-effort.
     */
    private fun moveTreeDir(fromDir: DocumentFile, toDir: DocumentFile): Pair<Int, Int> {
        var moved = 0
        var skipped = 0
        fromDir.listFiles().forEach { child ->
            val name = child.name ?: return@forEach
            if (child.isDirectory) {
                val targetSub = findOrCreateDir(toDir, name)
                if (targetSub == null) {
                    skipped += countFilesUnder(child)
                    return@forEach
                }
                val (m, s) = moveTreeDir(child, targetSub)
                moved += m
                skipped += s
                runCatching { child.delete() } // best-effort prune of the (now empty) dir
            } else {
                val exists = runCatching { toDir.findFile(name) != null }.getOrDefault(false)
                if (exists) {
                    skipped++
                } else {
                    val ok = runCatching {
                        val parentDocId = DocumentsContract.getDocumentId(child.uri)
                            .substringBeforeLast('/')
                        val sourceParent = DocumentsContract.buildDocumentUri(child.uri.authority, parentDocId)
                        DocumentsContract.moveDocument(resolver(), child.uri, sourceParent, toDir.uri) != null
                    }.getOrDefault(false)
                    if (ok) {
                        moved++
                    } else if (copyTreeFile(child, toDir, name)) {
                        moved++
                    } else {
                        skipped++
                    }
                }
            }
        }
        return moved to skipped
    }

    // ------------------------------------------------------------------ Store → Tree

    /**
     * Cross-authority move: streams each MediaStore row under [fromPrefix] into the SAF
     * tree ([ensureTreePath] builds the album/sub chain), then deletes the source row —
     * delete-after-copy, nothing overwritten (an existing target name is a skip).
     */
    private fun copyStoreToTree(kind: String, fromPrefix: String, treeUri: Uri): MoveOutcome {
        val resolver = context.contentResolver
        val root = DocumentFile.fromTreeUri(context, treeUri)
        if (root == null) {
            val total = queryStoreRows(collectionFor(kind), fromPrefix).size
            return MoveOutcome(0, total)
        }
        var moved = 0
        var skipped = 0
        for (row in queryStoreRows(collectionFor(kind), fromPrefix)) {
            val sub = row.relPath.removePrefix(fromPrefix).trimEnd('/')
            val dir = ensureTreePath(root, sub)
            if (dir == null || runCatching { dir.findFile(row.displayName) != null }.getOrDefault(false)) {
                skipped++
                continue
            }
            val sourceUri = DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_AUTHORITY,
                "primary:" + row.relPath + row.displayName,
            )
            val copied = runCatching {
                val target = dir.createFile(row.mime.ifBlank { "application/octet-stream" }, row.displayName)
                    ?: return@runCatching false
                resolver.openInputStream(sourceUri)?.use { input ->
                    resolver.openOutputStream(target.uri)?.use { output -> input.copyTo(output) }
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            if (copied) {
                runCatching { resolver.delete(sourceUri, null, null) } // best-effort source removal
                moved++
            } else {
                skipped++
            }
        }
        return MoveOutcome(moved, skipped)
    }

    // ------------------------------------------------------------------ Tree → Store

    /**
     * Cross-authority move: walks the SAF tree under [fromUri] and re-inserts every file
     * as a pending MediaStore row at the mirrored RELATIVE_PATH under [toPrefix] (the
     * [MediaStoreFinalizer] pending-publish dance), then deletes the source document.
     */
    private fun copyTreeToStore(kind: String, fromUri: Uri, toPrefix: String): MoveOutcome {
        val resolver = context.contentResolver
        val sourceRoot = DocumentFile.fromTreeUri(context, fromUri) ?: return MoveOutcome(0, 0)
        var moved = 0
        var skipped = 0
        walkTree(sourceRoot, "") { file, rel ->
            val targetRel = toPrefix + rel // full RELATIVE_PATH incl. file name
            val dirUri = ensureStoreDir(targetRel.substringBeforeLast('/') + "/")
            if (dirUri == null) {
                skipped++
            } else {
                val mime = file.type ?: "application/octet-stream"
                val ok = runCatching {
                    val collection = collectionFor(kind)
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, targetRel.substringBeforeLast('/') + "/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(collection, values) ?: return@runCatching false
                    try {
                        resolver.openInputStream(file.uri)?.use { input ->
                            resolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
                        } ?: return@runCatching false
                        resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null)
                    } catch (e: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw e
                    }
                    true
                }.getOrDefault(false)
                if (ok) {
                    runCatching { file.delete() } // best-effort source removal
                    moved++
                } else {
                    skipped++
                }
            }
        }
        return MoveOutcome(moved, skipped)
    }

    // ------------------------------------------------------------------ shared helpers

    /** (relPath, size) → files walker: depth-first over [dir], [rel] = path under it. */
    private fun walkTree(dir: DocumentFile, rel: String, onFile: (DocumentFile, String) -> Unit) {
        dir.listFiles().forEach { child ->
            val name = child.name ?: return@forEach
            if (child.isDirectory) {
                walkTree(child, "$rel$name/", onFile)
            } else {
                onFile(child, rel + name)
            }
        }
    }

    /** Existing subdirectory [name] of [dir], or a freshly created one; null on failure. */
    private fun findOrCreateDir(dir: DocumentFile, name: String): DocumentFile? =
        runCatching { dir.findFile(name)?.takeIf { it.isDirectory } }
            .getOrNull() ?: dir.createDirectory(name)

    /** Ensures the directory chain [sub] ("Album/CD1") under [root]; null on failure. */
    private fun ensureTreePath(root: DocumentFile, sub: String): DocumentFile? {
        var dir = root
        sub.split('/').filter { it.isNotBlank() }.forEach { seg ->
            dir = findOrCreateDir(dir, seg) ?: return null
        }
        return dir
    }

    /** Stream-copies [file] into [targetDir] as [name]; returns true on full success. */
    private fun copyTreeFile(file: DocumentFile, targetDir: DocumentFile, name: String): Boolean =
        runCatching {
            val mime = file.type ?: "application/octet-stream"
            val target = targetDir.createFile(mime, name) ?: return@runCatching false
            resolver().openInputStream(file.uri)?.use { input ->
                resolver().openOutputStream(target.uri)?.use { output -> input.copyTo(output) }
            } ?: return@runCatching false
            file.delete()
            true
        }.getOrDefault(false)

    /** Depth-first file count under [dir] — the skipped mass when a subdir can't be mirrored. */
    private fun countFilesUnder(dir: DocumentFile): Int {
        var count = 0
        walkTree(dir, "") { _, _ -> count++ }
        return count
    }

    private fun resolver() = context.contentResolver

    /** MediaStore collection for one kind on the primary external volume. */
    private fun collectionFor(kind: String): Uri = when (kind) {
        MediaFiles.KIND_VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    /** One MediaStore file row under a fixed prefix. */
    private data class StoreRow(val id: Long, val relPath: String, val displayName: String, val mime: String)

    /**
     * (RELATIVE_PATH, DISPLAY_NAME, MIME_TYPE) of every row under [prefix] — fixed-prefix
     * selection only (never a title-built pattern), the same safety rule as
     * [MediaStoreLibrary]/[MediaStoreCleaner].
     */
    private fun queryStoreRows(collection: Uri, prefix: String): List<StoreRow> {
        val cursor = context.contentResolver.query(
            collection,
            arrayOf(
                BaseColumns._ID,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$prefix%"),
            null,
        ) ?: return emptyList()
        val rows = ArrayList<StoreRow>()
        cursor.use { c ->
            val pathCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            while (c.moveToNext()) {
                val path = c.getString(pathCol)
                if (path != null && path.startsWith(prefix)) {
                    rows += StoreRow(
                        id = c.getLong(0),
                        relPath = path,
                        displayName = c.getString(nameCol).orEmpty(),
                        mime = c.getString(mimeCol).orEmpty(),
                    )
                }
            }
        }
        return rows
    }
}
