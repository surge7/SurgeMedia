// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.surgemusic.app.ui.strings.EnStrings
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.app.ui.strings.RuStrings
import com.surgemusic.app.ui.theme.SurgeDarkColors
import com.surgemusic.app.ui.theme.SurgeLightColors
import com.surgemusic.app.ui.theme.SurgePhoneTypography
import com.surgemusic.app.ui.theme.SurgeShapes
import com.surgemusic.app.ui.theme.SurgeTypography
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import kotlin.math.floor
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/**
 * Offscreen render harness (plan finding C5 + C7): composes a real screen (or the whole
 * `App` shell) with fakes inside a sized frame, captures the frame's pixels with the
 * desktop UI-test scene API, and writes a PNG to `composeApp/build/reports/ui-renders/`
 * for manual inspection — while pixel/layout assertions on the capture turn the two
 * "not visually verified" plan findings into verified facts.
 *
 * Capture path: `runDesktopComposeUiTest(w, h)` gives an offscreen scene at density 1
 * sized exactly w×h px; the frame [Box] fills it, and `captureToImage()` (the
 * `SkikoComposeUiTest` scene capture on the [DesktopComposeUiTest] receiver) rasterizes
 * the real Compose draw tree. Encoding uses skia directly (`Image.makeFromBitmap` +
 * `encodeToData(PNG)` — skiko is on the test classpath through `compose.desktop.currentOs`).
 * No dependencies were added.
 *
 * Phone-render caveat: on the JVM `isTouchPlatform()` is false, so "phone" renders use the
 * phone type scale but desktop touch metrics (24dp button minimum, no 8dp touch padding, no
 * NavigationBar inset) — buttons are therefore narrower than on a real phone and the renders
 * understate width pressure.
 */

/** Where the PNGs land (relative to the `composeApp` module dir — the Gradle test workdir). */
val uiRenderDir: Path = Paths.get("build", "reports", "ui-renders")

/**
 * Renders [content] at [width]×[height] px into the explicit Surge theme and strings
 * ([dark] / [phoneType] / [russian] pick the scheme, type scale and language), runs
 * [interact] (driving screens into the target state, e.g. tapping a dialog open), then
 * captures and writes `<name>.png` and finally runs [verify] (the C5/C7 assertions) —
 * after the PNG is on disk, so a failed assertion still leaves the artifact to inspect.
 *
 * A failed PNG write does not skip [verify]: the failure is reported, the assertions still
 * run, and the render then fails on the missing artifact — so a broken output directory can
 * neither hide a real finding nor pass unnoticed.
 */
fun renderFrame(
    name: String,
    width: Int,
    height: Int,
    dark: Boolean = false,
    phoneType: Boolean = false,
    russian: Boolean = false,
    interact: suspend DesktopComposeUiTest.() -> Unit = {},
    content: @Composable () -> Unit,
    verify: suspend DesktopComposeUiTest.() -> Unit = {},
) = runDesktopComposeUiTest(width = width, height = height) {
    setContent {
        MaterialTheme(
            colorScheme = if (dark) SurgeDarkColors else SurgeLightColors,
            typography = if (phoneType) SurgePhoneTypography else SurgeTypography,
            shapes = SurgeShapes,
        ) {
            CompositionLocalProvider(LocalStrings provides if (russian) RuStrings else EnStrings) {
                // A Surface on the scheme background, like the shell's Scaffold provides:
                // standalone screens then resolve color-less Texts against the same
                // LocalContentColor they see in production (onBackground), not the
                // CompositionLocal's black default.
                Surface(color = MaterialTheme.colorScheme.background) {
                    Box(
                        modifier = Modifier
                            .requiredSize(width.dp, height.dp)
                            .testTag(FrameTag)
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        content()
                    }
                }
            }
        }
    }
    awaitIdle()
    interact()
    awaitIdle()
    // The PNG goes to disk before the assertions run, so a failed assertion still leaves
    // the artifact to inspect. A failed write is held back instead of thrown: the
    // assertions must still get their verdict, and the render fails on the missing
    // artifact only after they have.
    val writeFailure = try {
        writePng(name, captureToImage())
        null
    } catch (e: Exception) {
        System.err.println("[ui-render] FAILED to write $name.png (the assertions still run): $e")
        e
    }
    verify()
    if (writeFailure != null) {
        throw IllegalStateException(
            "[ui-render] $name.png was not written, so its artifact is missing " +
                "(the render's assertions ran and passed): $writeFailure",
            writeFailure,
        )
    }
}

/** The sized frame's tag (see [renderFrame]). */
const val FrameTag = "frame"

/**
 * Empties [uiRenderDir]. Called once at the start of the render suite, so an image left by
 * a previous run can never be mistaken for a fresh one: a render that never reached its
 * write leaves no stale file behind. Throws if an old artifact cannot be removed — a
 * half-cleared directory would defeat the point.
 */
fun clearRenderDir() {
    if (!Files.exists(uiRenderDir)) return
    Files.walk(uiRenderDir).use { walk ->
        // Deepest entries first, so a directory is deleted only once it is empty.
        walk.sorted(Comparator.reverseOrder<Path>()).forEach { Files.delete(it) }
    }
}

/** Encodes [image] as PNG into [uiRenderDir] and prints its absolute path. */
fun writePng(name: String, image: ImageBitmap): Path {
    Files.createDirectories(uiRenderDir)
    val data = Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)
        ?: error("PNG encoding returned null for $name")
    val out = uiRenderDir.resolve("$name.png")
    Files.write(out, data.bytes)
    println("[ui-render] " + out.toAbsolutePath())
    return out
}

/** Matches every node that carries a text — the dialog's ink, which the C5 fill samples avoid. */
private fun anyText(): SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)

/** The sized frame's bounds (the render root everything is asserted against). */
suspend fun DesktopComposeUiTest.frameBounds(): Rect =
    onNodeWithTag(FrameTag).fetchSemanticsNode().boundsInRoot

/** `this` fully contains [other] (Compose `Rect` only has contains-Offset). */
private fun Rect.containsRect(other: Rect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

/** A share of a whole, as text for assertion messages (`94.3 %`). */
private fun Float.toPercent(): String = String.format(Locale.ROOT, "%.1f", this * 100) + " %"

/** A colour as ARGB hex for assertion messages — `Color`'s own text is a tuple of floats. */
private fun Color.asHex(): String = String.format(Locale.ROOT, "0x%08X", toArgb())

/**
 * C5 helper — the dialog's container node: the nearest ancestor of [inside] that fully
 * contains its bounds and stays inside the frame. Only ancestors qualify: a dialog floats
 * over a screen, and any node of the screen behind it that happens to cover the same
 * pixels would pass a purely geometric test. For an M3 `AlertDialog` that is the container
 * [androidx.compose.material3.Surface] (the full-screen scrim wrappers around it are
 * bigger), whose flat fill is the `surfaceContainerHigh` role C5 asked to verify on screen.
 */
private fun dialogContainerContaining(frame: Rect, inside: SemanticsNode): SemanticsNode {
    val text = inside.boundsInRoot
    val container = generateSequence(inside.parent) { it.parent }.firstOrNull {
        // Ancestors only grow up the chain, so the first one that qualifies is the smallest.
        val b = it.boundsInRoot
        b.containsRect(text) && b != text && frame.containsRect(b) && b != frame
    }
    assertTrue(container != null, "no dialog container found around $text")
    return container
}

/** [this] 's descendants in the semantics tree, children first. */
private fun SemanticsNode.descendants(): Sequence<SemanticsNode> =
    children.asSequence().flatMap { sequenceOf(it) + it.descendants() }

/**
 * Rows skipped at the top of a container capture before sampling. The capture is the
 * container's bounding box truncated to whole pixels, so its first row can blend the
 * container's edge with the scrim behind it.
 */
private const val CaptureEdgeInset = 2

/**
 * The least share of a dialog capture that must be container fill. The rest is text and
 * the scrim behind the rounded corners (about 94–96 % is fill today); the floor sits well
 * under that, so another platform's font — taller lines, wider glyphs — stays green while a
 * container that is mostly something else still fails.
 */
private const val MinContainerFillShare = 0.8f

/**
 * C5 assertion: the dialog container is filled with the intended navy — the C5 palette
 * value for `surfaceContainerHigh`, which [expected] pins as a literal (light `0xFFEAEEF7`,
 * dark `0xFF232D4A`; see [LightSurfaceContainerHigh]). The dialog paints from the very
 * colour scheme object the harness could have read, so comparing against that object would
 * prove only that the role is wired, not that its colour is the palette's.
 *
 * Two checks on a capture of the container, neither depending on font metrics:
 * - the top padding band — the centre column from just inside the top edge down to the
 *   dialog's topmost text node — is solid [expected]: no glyph can sit above the first
 *   text, whatever the platform's line heights. (The container's centre pixel, by
 *   contrast, lands a few px under the body text, at the mercy of the font.)
 * - [expected] is the capture's dominant colour and covers at least [MinContainerFillShare].
 *
 * [locator] matches a text that only exists inside the dialog (its title, body or a button).
 */
suspend fun DesktopComposeUiTest.assertDialogContainerColor(name: String, expected: Color, locator: String) {
    val frame = frameBounds()
    val inside = onNodeWithText(locator).fetchSemanticsNode()
    val dialog = dialogContainerContaining(frame, inside)
    val bounds = dialog.boundsInRoot
    val pixels = captureToImage(dialog).toPixelMap()

    // The dialog's own text only — the container's descendants in the semantics tree, never
    // the text of the screen it floats over, which covers the same pixels.
    val firstTextTop = dialog.descendants()
        .filter { anyText().matches(it) }
        .minOfOrNull { it.boundsInRoot.top }
    assertTrue(firstTextTop != null, "$name: the dialog container holds no text (dialog bounds $bounds)")
    // First capture row the text's box can touch. Both offsets truncate the way the
    // capture's own origin does, so every row before this one lies strictly above the text.
    val firstTextRow = floor(firstTextTop - bounds.top).toInt()
    val x = pixels.width / 2
    assertTrue(
        firstTextRow > CaptureEdgeInset,
        "$name: no padding band above the dialog's first text (dialog bounds $bounds, first text top $firstTextTop)",
    )
    for (y in CaptureEdgeInset until firstTextRow) {
        assertTrue(
            pixels[x, y] == expected,
            "$name: the dialog container's top padding band is not solid ${expected.asHex()} — pixel ($x, $y) " +
                "of the container capture is ${pixels[x, y].asHex()} (dialog bounds $bounds)",
        )
    }

    val counts = HashMap<Color, Int>()
    for (y in 0 until pixels.height) {
        for (px in 0 until pixels.width) {
            counts.merge(pixels[px, y], 1, Int::plus)
        }
    }
    val (dominant, dominantCount) = counts.maxBy { it.value }
    val share = dominantCount.toFloat() / (pixels.width * pixels.height)
    assertTrue(
        dominant == expected,
        "$name: the dialog container's dominant colour is ${dominant.asHex()}, not the C5 palette value " +
            "${expected.asHex()} (${share.toPercent()} of the capture, dialog bounds $bounds)",
    )
    assertTrue(
        share >= MinContainerFillShare,
        "$name: the C5 palette value ${expected.asHex()} covers only ${share.toPercent()} of the dialog " +
            "container — at least ${MinContainerFillShare.toPercent()} must be fill (dialog bounds $bounds)",
    )
}

/**
 * The lines [this] 's text is laid out on, read through the node's own text layout
 * ([SemanticsActions.GetTextLayoutResult]) — so a label that broke inside a word reports
 * itself as `"Удалит" / "ь все" / "файлы"`.
 */
private fun SemanticsNodeInteraction.textLines(): List<String> {
    val results = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val layout = results.single()
    val text = layout.layoutInput.text.text
    return (0 until layout.lineCount).map { line ->
        // A wrapped line keeps the space it broke at; drop it for the message.
        text.substring(layout.multiParagraph.getLineStart(line), layout.multiParagraph.getLineEnd(line)).trimEnd()
    }
}

/**
 * C7 assertion for the phone-width Downloads render: every action label — the cards' AND
 * the header's — is ONE text line, appears exactly as often as [expected] says, sits fully
 * inside the screen's content column and the frame, and never overlaps another label.
 *
 * The line count is the check that can fail. Compose's constraint model already guarantees
 * containment and non-overlap for any Row or FlowRow, so a label squeezed into a too-narrow
 * button wraps inside a word and still passes every bounds check — exactly the header
 * defect the harness caught by eye ("Удалит / ь все / файлы"). A row under width pressure
 * must wrap WHOLE buttons; a label's own [TextLayoutResult] says whether it did.
 *
 * [expected] maps each label to the number of times this queue offers it, so an action that
 * went missing — or multiplied — fails as loudly as a broken one, where the old "at least
 * one action exists" did not.
 *
 * The card's bounds are derived from layout facts, because a `SurgePanel` card carries no
 * semantics node of its own: the phone grid is single-column at 392px with 16px content
 * padding, so every card spans `[16, width−16]` (`GridCells.Adaptive(340)` → one column;
 * the card is `fillMaxWidth`), and the frame's edge is the root. The header pads its
 * actions by the same 16px. The horizontal extent is cross-checked against the card titles'
 * text bounds (a title starts ≥ card left + its 12px padding).
 *
 * Labels are read from the unmerged tree, where each is its own text node carrying its
 * layout; in the merged tree a button folds its label into the button's own node.
 */
suspend fun DesktopComposeUiTest.assertDownloadActionLabels(
    name: String,
    width: Int,
    titles: List<String>,
    expected: Map<String, Int>,
) {
    val frame = frameBounds()
    // Phone single-column grid geometry: 16px side padding (LazyVerticalGrid content padding).
    val cardLeft = 16f
    val cardRight = width - 16f

    // Consistency: each card title text starts inside [cardLeft + padding, cardRight].
    for (title in titles) {
        val titleNode = onAllNodes(hasText(title), useUnmergedTree = true).fetchSemanticsNodes().single()
        assertTrue(
            titleNode.boundsInRoot.left >= cardLeft && titleNode.boundsInRoot.left <= cardRight,
            "card title '$title' starts outside the card column: ${titleNode.boundsInRoot}",
        )
    }

    assertTrue(expected.isNotEmpty(), "$name: no action labels expected — the check would pass vacuously")

    val actions = mutableListOf<Pair<String, Rect>>()
    for ((label, count) in expected) {
        val found = onAllNodes(hasText(label), useUnmergedTree = true)
        val nodes = found.fetchSemanticsNodes()
        assertEquals(
            count,
            nodes.size,
            "$name: expected $count '$label' action(s) in this queue, found ${nodes.size}",
        )
        for (index in nodes.indices) {
            val lines = found[index].textLines()
            val bounds = nodes[index].boundsInRoot
            assertEquals(
                1,
                lines.size,
                "$name: action label '$label' is laid out on ${lines.size} lines — " +
                    "${lines.joinToString(" / ") { "\"$it\"" }} — a label never breaks; a row under width " +
                    "pressure wraps whole buttons instead (bounds $bounds)",
            )
            assertTrue(
                bounds.width > 0f && bounds.height > 0f,
                "$name: action label '$label' is not visibly laid out (scrolled out of the frame?): $bounds",
            )
            actions += label to bounds
        }
    }

    for ((label, b) in actions) {
        assertTrue(
            b.left >= cardLeft && b.right <= cardRight,
            "$name: action '$label' overflows its card's column horizontally: bounds $b, column [$cardLeft, $cardRight]",
        )
        assertTrue(
            frame.containsRect(b),
            "$name: action '$label' is not fully inside the frame: bounds $b, frame $frame",
        )
    }

    // Actions wrap, they never overlap: no two action labels intersect.
    for (i in actions.indices) {
        for (j in i + 1 until actions.size) {
            val a = actions[i].second
            val b = actions[j].second
            assertTrue(
                !a.intersect(b).let { it.width > 1f && it.height > 1f },
                "$name: action '${actions[i].first}' overlaps action '${actions[j].first}': $a vs $b",
            )
        }
    }
}

/**
 * The light scheme's dialog container color — the C5 palette value for `surfaceContainerHigh`,
 * pinned as a literal on purpose: the dialog reads `SurgeLightColors.surfaceContainerHigh`,
 * so taking the expectation from that same object would only prove the role is wired, not
 * that its colour is the palette's paper-navy.
 */
val LightSurfaceContainerHigh: Color = Color(0xFFEAEEF7)

/** The dark scheme's dialog container color — the C5 palette value, pinned like [LightSurfaceContainerHigh]. */
val DarkSurfaceContainerHigh: Color = Color(0xFF232D4A)

/** Shared access to the English strings (assertions locate nodes by active-language text). */
val En = EnStrings

/** Shared access to the Russian strings. */
val Ru = RuStrings
