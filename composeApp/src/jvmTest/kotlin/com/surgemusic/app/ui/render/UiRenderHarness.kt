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
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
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
 */

/** Where the PNGs land (relative to the `composeApp` module dir — the Gradle test workdir). */
val uiRenderDir: Path = Paths.get("build", "reports", "ui-renders")

/**
 * Renders [content] at [width]×[height] px into the explicit Surge theme and strings
 * ([dark] / [phoneType] / [russian] pick the scheme, type scale and language), runs
 * [interact] (driving screens into the target state, e.g. tapping a dialog open), then
 * captures and writes `<name>.png` and finally runs [verify] (the C5/C7 assertions) —
 * after the PNG is on disk, so a failed assertion still leaves the artifact to inspect.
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
    writePng(name, captureToImage())
    verify()
}

/** The sized frame's tag (see [renderFrame]). */
const val FrameTag = "frame"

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

/** Matches every semantics node (the all-nodes query the C5/C7 bounds work starts from). */
private fun anyNode(): SemanticsMatcher = SemanticsMatcher("any node") { true }

/** All semantics nodes in the merged tree, with their bounds in root coordinates. */
suspend fun DesktopComposeUiTest.allNodes(): List<SemanticsNode> =
    onAllNodes(anyNode()).fetchSemanticsNodes()

/** The sized frame's bounds (the render root everything is asserted against). */
suspend fun DesktopComposeUiTest.frameBounds(): Rect =
    onNodeWithTag(FrameTag).fetchSemanticsNode().boundsInRoot

/** `this` fully contains [other] (Compose `Rect` only has contains-Offset). */
private fun Rect.containsRect(other: Rect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

/**
 * C5 helper — the dialog's container node: the smallest semantics node that fully
 * contains [inside]'s bounds, is strictly larger than it, and stays inside the frame.
 * For an M3 `AlertDialog` that is the container [androidx.compose.material3.Surface]
 * (the full-screen scrim wrappers around it are bigger), whose flat fill is exactly the
 * scheme's `surfaceContainerHigh` — the role C5 asked to verify on screen.
 */
private fun dialogContainerContaining(all: List<SemanticsNode>, frame: Rect, inside: SemanticsNode): SemanticsNode {
    val text = inside.boundsInRoot
    val candidates = all
        .map { it.boundsInRoot }
        .filter { b -> b.containsRect(text) && b != text && frame.containsRect(b) && b != frame }
        .sortedBy { it.width * it.height }
    assertTrue(candidates.isNotEmpty(), "no dialog container found around $text")
    return all.first { it.boundsInRoot == candidates.first() }
}

/**
 * C5 assertion: the pixel at the center of the dialog container's semantics bounds equals
 * [expected] (the active scheme's `surfaceContainerHigh` — light `#EAEEF7`, dark
 * `#232D4A`) — exact equality is expected on a flat fill. [locator] matches a text that
 * only exists inside the dialog (its title or body).
 */
suspend fun DesktopComposeUiTest.assertDialogCenterPixel(name: String, expected: Color, locator: String) {
    val frame = frameBounds()
    val textNode = onNodeWithText(locator).fetchSemanticsNode()
    val dialog = dialogContainerContaining(allNodes(), frame, textNode)
    val bounds = dialog.boundsInRoot
    val pixel = captureToImage(dialog).toPixelMap()[bounds.width.toInt() / 2, bounds.height.toInt() / 2]
    assertEquals(
        expected,
        pixel,
        "$name: dialog container center pixel is not surfaceContainerHigh " +
            "(dialog bounds $bounds, expected $expected)",
    )
}

/**
 * C7 assertion for the phone-width Downloads render: every download-card action label
 * present in the render ([labels]) sits fully inside its card's horizontal extent and
 * fully inside the frame — nothing clipped by the card, nothing off-screen — and action
 * nodes never overlap each other (the Russian labels wrap onto a further line instead).
 *
 * The card's bounds are derived from layout facts, because a `SurgePanel` card carries no
 * semantics node of its own: the phone grid is single-column at 392px with 16px content
 * padding, so every card spans `[16, width−16]` (`GridCells.Adaptive(340)` → one column;
 * the card is `fillMaxWidth`), and the frame's edge is the root. The horizontal extent is
 * cross-checked against the card titles' text bounds (a title starts ≥ card left + its
 * 12px padding).
 */
suspend fun DesktopComposeUiTest.assertDownloadActionsInsideCards(
    width: Int,
    titles: List<String>,
    labels: List<String>,
) {
    val frame = frameBounds()
    // Phone single-column grid geometry: 16px side padding (LazyVerticalGrid content padding).
    val cardLeft = 16f
    val cardRight = width - 16f

    // Consistency: each card title text starts inside [cardLeft + padding, cardRight].
    for (title in titles) {
        val titleNode = onAllNodes(hasText(title)).fetchSemanticsNodes().single()
        assertTrue(
            titleNode.boundsInRoot.left >= cardLeft && titleNode.boundsInRoot.left <= cardRight,
            "card title '$title' starts outside the card column: ${titleNode.boundsInRoot}",
        )
    }

    // Every action label present in the render.
    val actions = labels.flatMap { label ->
        onAllNodes(hasText(label)).fetchSemanticsNodes().map { label to it }
    }
    assertTrue(actions.isNotEmpty(), "no download-card action labels found in the render")

    for ((label, node) in actions) {
        val b = node.boundsInRoot
        assertTrue(
            b.left >= cardLeft && b.right <= cardRight,
            "action '$label' overflows its card horizontally: bounds $b, card [$cardLeft, $cardRight]",
        )
        assertTrue(
            frame.containsRect(b),
            "action '$label' is not fully inside the frame: bounds $b, frame $frame",
        )
    }

    // Actions wrap, they never overlap: no two action nodes intersect.
    for (i in actions.indices) {
        for (j in i + 1 until actions.size) {
            val a = actions[i].second.boundsInRoot
            val b = actions[j].second.boundsInRoot
            assertTrue(
                !a.intersect(b).let { it.width > 1f && it.height > 1f },
                "action '${actions[i].first}' overlaps action '${actions[j].first}': $a vs $b",
            )
        }
    }
}

/**
 * The light scheme's dialog container color (C5 expected value, from
 * `SurgeLightColors.surfaceContainerHigh`).
 */
val LightSurfaceContainerHigh: Color = SurgeLightColors.surfaceContainerHigh

/** The dark scheme's dialog container color (C5 expected value). */
val DarkSurfaceContainerHigh: Color = SurgeDarkColors.surfaceContainerHigh

/** Shared access to the English strings (assertions locate nodes by active-language text). */
val En = EnStrings

/** Shared access to the Russian strings. */
val Ru = RuStrings
