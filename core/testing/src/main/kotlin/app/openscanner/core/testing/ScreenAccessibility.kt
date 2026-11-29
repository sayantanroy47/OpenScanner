// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityHierarchyCheckResult
import com.google.android.apps.common.testing.accessibility.framework.Parameters
import com.google.android.apps.common.testing.accessibility.framework.uielement.AccessibilityHierarchyAndroid
import com.google.android.apps.common.testing.accessibility.framework.uielement.ViewHierarchyElement
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.BitmapImage
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityManager
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.Locale

/**
 * Google's Accessibility Test Framework, run over the frame a screenshot test has just captured (DEFERRALS 1.26-05).
 *
 * Every screenshot goes through [OsScreenshotRule.capture], so every screen with a baseline is checked in every variant it is
 * drawn in: both themes, both directions and the 200 % font. The checks are ATF's latest set: touch targets, labels for what can
 * be tapped, duplicate labels, text and image contrast (from the captured frame, so the colours are the ones drawn), and the
 * rest. A Compose screen's nodes reach ATF through the view's accessibility node provider, as they reach TalkBack (see
 * [windowOf]).
 *
 * An error fails the test (see [Finding.fails]), unless it is listed in the baseline as known ([BASELINE]). With the
 * environment variable `OPENSCANNER_A11Y=report` nothing fails: every result of type error or warning is written to `build/reports/accessibility/`
 * of the module instead, one file per test JVM, so a pass over the whole app can be read as a list.
 */
internal object ScreenAccessibility {
    private val checks by lazy {
        AccessibilityCheckPreset.getAccessibilityHierarchyChecksForPreset(AccessibilityCheckPreset.LATEST)
            .filterNot { it.javaClass.simpleName == "TextContrastCheck" }
    }

    private val reportOnly: Boolean = System.getenv("OPENSCANNER_A11Y") == "report"

    /** One result, already put into words. */
    data class Finding(val check: String, val type: AccessibilityCheckResultType, val element: String, val message: String) {
        /** Whether it fails the test: every error. A warning (an estimate, or advice) is reported, not failed. */
        val fails: Boolean
            get() = type == AccessibilityCheckResultType.ERROR

        override fun toString(): String = "$type $check on $element: $message"
    }

    /**
     * Checks every Compose window [rule] shows (the activity's, and a dialog's or a popup's over it), each against its own
     * picture. [name] names the screen in a failure or a report line; a second window adds `_window<n>` to it.
     *
     * [variant] is the theme variant's id when [name] is a screen drawn in several (a screenshot's): it leads the name in a
     * report line, and is left out of the key a known fault is listed under in the baseline, so one line covers every variant.
     *
     * [measureContrast] is false for a frame whose colours are not the ones a phone shows: the glass tiers that blur
     * (`FULL`, `REDUCED`) cannot blur on API 26, where the screenshots are drawn, and no phone shows them below API 31
     * (`GlassPolicy.ceiling`), so their panels come out in colours of their own.
     */
    fun check(name: String, rule: ComposeTestRule, measureContrast: Boolean = true, variant: String? = null) {
        forEachWindow(rule) { index, count, owner, frame, left, top ->
            val screen = if (count > 1) "${name}_window$index" else name
            check(screen, variant, owner, frame, left, top, measureContrast)
        }
    }

    /** Every ATF result for every window [rule] shows, of every type: what [check] judges by, and what a test reads to see why. */
    internal fun results(rule: ComposeTestRule): List<AccessibilityHierarchyCheckResult> {
        val all = mutableListOf<AccessibilityHierarchyCheckResult>()
        forEachWindow(rule) { _, _, owner, frame, left, top ->
            all += atfResults(windowOf(owner).hierarchy, owner, frame, left, top)
        }
        return all
    }

    /**
     * Runs [block] on the UI thread for each Compose window, with accessibility on for as long as it runs.
     *
     * Compose builds its accessibility tree only while a service such as TalkBack is running, so each root is forced to answer as
     * it does then; and a root so forced sends accessibility events, which Robolectric's manager refuses ("Accessibility off")
     * unless it is on too. Both are put back afterwards, so the test goes on as it was.
     */
    private fun forEachWindow(
        rule: ComposeTestRule,
        block: (index: Int, count: Int, owner: ViewRootForTest, frame: Bitmap, left: Int, top: Int) -> Unit,
    ) {
        val activity = (rule as AndroidComposeTestRule<*, *>).activity
        val manager = Shadow.extract<ShadowAccessibilityManager>(activity.getSystemService(AccessibilityManager::class.java))
        var owners: List<ViewRootForTest> = emptyList()
        rule.runOnUiThread {
            owners = composeRoots()
            manager.setEnabled(true)
            owners.forEach { it.forceAccessibilityForTesting(true) }
        }
        try {
            rule.waitForIdle()
            owners.forEachIndexed { index, owner ->
                // The whole window, drawn from its root view: capturing a dialog's root on Robolectric crops the activity's
                // window at the dialog's bounds, so the pixels would not be the dialog's.
                rule.runOnIdle { block(index, owners.size, owner, pictureOf(owner.view), 0, 0) }
            }
        } finally {
            rule.runOnUiThread {
                owners.forEach { it.forceAccessibilityForTesting(false) }
                manager.setEnabled(false)
            }
        }
    }

    /** The window [view] is in, drawn as it is on screen. */
    private fun pictureOf(view: View): Bitmap {
        val root = view.rootView
        val picture = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        root.draw(Canvas(picture))
        return picture
    }

    /** The Compose roots of every window on screen, read from the window manager, which holds each window's root view. */
    private fun composeRoots(): List<ViewRootForTest> {
        val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val windows = ReflectionHelpers.getField<List<View>>(global, "mViews")
        val roots = mutableListOf<ViewRootForTest>()
        fun collect(view: View) {
            if (view is ViewRootForTest) roots += view
            if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        windows.forEach(::collect)
        return roots
    }

    /** A piece of text on screen: where it shows (on screen, clipped to what is visible), in which colour and size. */
    private class TextSample(val text: String, val bounds: Rect, val color: Color, val large: Boolean)

    /**
     * One window as checked: ATF's hierarchy, the nodes the window cuts off at its edge (on screen, as ATF reports them), and
     * the text whose contrast is measured here.
     */
    private class Window(val hierarchy: AccessibilityHierarchyAndroid, val clipped: Set<Rect>, val texts: List<TextSample>)

    /** Checks one window's Compose content, [owner], against [frame], the content as captured at [frameLeft], [frameTop]. */
    private fun check(
        screen: String,
        variant: String?,
        owner: ViewRootForTest,
        frame: Bitmap,
        frameLeft: Int,
        frameTop: Int,
        measureContrast: Boolean,
    ) {
        val name = if (variant == null) screen else "${variant}_$screen"
        val window = windowOf(owner).let { if (measureContrast) it else Window(it.hierarchy, it.clipped, emptyList()) }
        System.getenv("OPENSCANNER_A11Y_DEBUG")?.takeIf { it in name }?.let {
            File("build/a11y-debug-$name.png").outputStream().use { out -> frame.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        val findings = findings(window, owner, frame, frameLeft, frameTop)
        if (reportOnly) {
            // The element count shows that the screen's nodes were read at all: a screen ATF cannot see has none to fault.
            println("A11Y $name elements=${window.hierarchy.activeWindow.allViews.size} findings=${findings.size}")
            if (findings.isNotEmpty()) report(name, screen, findings)
            return
        }
        val errors = findings.filter { it.fails && keyOf(screen, it) !in baseline }
        if (errors.isNotEmpty()) {
            throw AssertionError(
                "Accessibility check failed for $name (${errors.size}):\n" + errors.joinToString("\n") { "  $it" } +
                    "\nFix it, or, for a fault that is known and accepted, add its line to $BASELINE:\n" +
                    errors.joinToString("\n") { "  ${keyOf(screen, it)}" },
            )
        }
    }

    /**
     * The hierarchy ATF checks: the window's Compose content as accessibility nodes, as TalkBack would read them.
     *
     * ATF reads a Compose screen through `AccessibilityNodeInfo.setQueryFromAppProcessEnabled`, which exists from API 34, and the
     * screenshots are drawn on API 26; from a view on API 26 it sees only the views, and a Compose screen is one view. So the
     * tree is built here: each node comes from the Compose view's own accessibility provider (the node TalkBack is given), and
     * the nodes are joined in the shape of Compose's semantics tree, which is the shape the provider gives them. Robolectric's
     * node keeps the children it is handed, and drops the ids the provider adds them by, which is why they are joined here.
     */
    private fun windowOf(compose: ViewRootForTest): Window {
        val view = compose.view
        val provider = view.accessibilityNodeProvider
            ?: return Window(AccessibilityHierarchyAndroid.newBuilder(view).build(), emptySet(), emptyList())
        val semanticsRoot = compose.semanticsOwner.unmergedRootSemanticsNode
        val clipped = mutableSetOf<Rect>()
        val texts = mutableListOf<TextSample>()
        val fontScale = view.resources.configuration.fontScale
        fun nodeOf(node: SemanticsNode): AccessibilityNodeInfo? {
            val virtualId = if (node.id == semanticsRoot.id) AccessibilityNodeProvider.HOST_VIEW_ID else node.id
            return provider.createAccessibilityNodeInfo(virtualId)?.also { info ->
                val shown = Rect().also(info::getBoundsInScreen)
                // Cut off by the window's edge (a row half under the bottom of the screen): its size and its label are not what
                // a person sees after scrolling it into view, which TalkBack does, so the size and label checks skip it.
                if (shown.width() + 1 < node.size.width || shown.height() + 1 < node.size.height) clipped += shown
                textOf(node, shown, fontScale)?.let(texts::add)
                val shadow = Shadow.extract<ShadowAccessibilityNodeInfo>(info)
                // The provider's own children are placeholders without their ids; the real ones are added below.
                ReflectionHelpers.setField(shadow, "children", null)
                // The shadow tells nodes apart by their view when they have one, else by this id, and every node here has the
                // one Compose view: without the view, the semantics id keeps them apart, as the virtual id does on a phone.
                ReflectionHelpers.setField(shadow, "view", null)
                ReflectionHelpers.setField(shadow, "mOriginNodeId", virtualId.toLong() + ORIGIN_OFFSET)
            }
        }
        fun join(node: SemanticsNode, parent: AccessibilityNodeInfo) {
            for (child in node.children) {
                val info = nodeOf(child)
                if (info != null) Shadow.extract<ShadowAccessibilityNodeInfo>(parent).addChild(info)
                join(child, info ?: parent)
            }
        }
        val top = nodeOf(semanticsRoot)
            ?: return Window(AccessibilityHierarchyAndroid.newBuilder(view).build(), emptySet(), emptyList())
        join(semanticsRoot, top)
        return Window(AccessibilityHierarchyAndroid.newBuilder(top, view.context).build(), clipped, texts)
    }

    /**
     * The text [node] draws, in the colour its layout was given, or null when it draws none, is disabled (WCAG asks no contrast
     * of a control that cannot be used), or has no single colour (a brush, or a colour left to the theme at draw time).
     */
    private fun textOf(node: SemanticsNode, shown: Rect, fontScale: Float): TextSample? {
        if (shown.isEmpty || SemanticsProperties.Disabled in node.config) return null
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val style = layouts.firstOrNull()?.layoutInput?.style ?: return null
        if (!style.color.isSpecified || style.brush != null) return null
        val text = layouts.first().layoutInput.text.text
        if (text.isBlank()) return null
        // WCAG's large text: 18 pt, or 14 pt bold; in sp that is 24, or 18.66 bold, at the size the person has set.
        val size = if (style.fontSize.isSp) style.fontSize.value * fontScale else 0f
        val bold = (style.fontWeight?.weight ?: NORMAL_WEIGHT) >= BOLD_WEIGHT
        val large = size >= LARGE_SP || (bold && size >= LARGE_BOLD_SP)
        return TextSample(text, shown, style.color, large)
    }

    private fun atfResults(
        hierarchy: AccessibilityHierarchyAndroid,
        owner: ViewRootForTest,
        frame: Bitmap,
        frameLeft: Int,
        frameTop: Int,
    ): List<AccessibilityHierarchyCheckResult> {
        // Image contrast is estimated from the frame's pixels: a Compose image has no colours for ATF to read.
        val parameters = Parameters().apply { setEnableEnhancedContrastEvaluation(true) }
        screenOf(owner.view, frame, frameLeft, frameTop)?.let { parameters.putScreenCapture(BitmapImage(it)) }
        return checks.flatMap { it.runCheckOnHierarchy(hierarchy, null, parameters) }
    }

    private fun findings(window: Window, owner: ViewRootForTest, frame: Bitmap, frameLeft: Int, frameTop: Int): List<Finding> {
        val atf = atfResults(window.hierarchy, owner, frame, frameLeft, frameTop)
            .filter { it.type == AccessibilityCheckResultType.ERROR || it.type == AccessibilityCheckResultType.WARNING }
            .filterNot { result ->
                val bounds = result.element?.boundsInScreen
                result.sourceCheckClass.simpleName in EDGE_CHECKS && bounds != null &&
                    Rect(bounds.left, bounds.top, bounds.right, bounds.bottom).let { it in window.clipped || atEdge(it, owner) }
            }
            .map(::describe)
        val origin = IntArray(2).also { owner.view.rootView.getLocationOnScreen(it) }
        val contrast = window.texts.mapNotNull { contrastOf(it, frame, frameLeft - origin[0], frameTop - origin[1]) }
        return (atf + contrast).distinct()
    }

    /** Whether [bounds] (on screen) touch an edge of [owner]'s window: a node there is cut off, or may be, by the screen. */
    private fun atEdge(bounds: Rect, owner: ViewRootForTest): Boolean {
        val root = owner.view.rootView
        val origin = IntArray(2).also { root.getLocationOnScreen(it) }
        return bounds.left <= origin[0] || bounds.top <= origin[1] ||
            bounds.right >= origin[0] + root.width || bounds.bottom >= origin[1] + root.height
    }

    /**
     * The contrast of [text] against what is behind it, or null when it is enough: the text's own colour (laid over the
     * background where it is see-through) against the colour most of its area shows, which is the background, since glyphs
     * cover a small part of it. ATF's own estimate takes both colours from the pixels, and on a frame drawn at 1x the strokes of
     * small text are mostly blended edges, so it reads text as a shade of its background.
     */
    private fun contrastOf(text: TextSample, frame: Bitmap, dx: Int, dy: Int): Finding? {
        val area = Rect(text.bounds).apply { offset(dx, dy) }
        if (!area.intersect(0, 0, frame.width, frame.height)) return null
        val background = backgroundOf(frame, area, text.color) ?: return null
        val foreground = text.color.compositeOver(background)
        val lighter = maxOf(foreground.luminance(), background.luminance())
        val darker = minOf(foreground.luminance(), background.luminance())
        val ratio = (lighter + LUMINANCE_FLARE) / (darker + LUMINANCE_FLARE)
        val needed = if (text.large) LARGE_RATIO else NORMAL_RATIO
        if (ratio >= needed) return null
        val where = text.bounds.run { "[$left,$top-$right,$bottom]" }
        return Finding(
            check = MEASURED_CONTRAST,
            type = AccessibilityCheckResultType.ERROR,
            element = "TextView \"${text.text.take(TEXT_CHARS)}\" $where",
            message = "Contrast %.2f of %s on %s; %s text needs %.1f.".format(
                Locale.ROOT,
                ratio,
                hex(foreground),
                hex(background),
                if (text.large) "large" else "normal",
                needed,
            ),
        )
    }

    /**
     * The colour behind the text in [area], or null when the text does not show there: pixels are put in coarse bins (the paper's grain gives it hundreds of shades a step
     * apart, which would each lose to the one exact colour of the ink), bins near the text's own [ink] are left out, and the
     * fullest of the rest is averaged.
     */
    private fun backgroundOf(frame: Bitmap, area: Rect, ink: Color): Color? {
        // Glyph cores of opaque text are the ink exactly; they are left out of the bins, so bold text cannot outvote its paper.
        val opaqueInk = if (ink.alpha == 1f) ink.toArgb() else null
        val bins = HashMap<Int, LongArray>()
        for (y in area.top until area.bottom) {
            for (x in area.left until area.right) {
                val pixel = frame.getPixel(x, y)
                if (opaqueInk != null && distance(pixel, opaqueInk) < NEAR_INK) continue
                val bin = (pixel shr BIN_SHIFT_R and BIN_MASK shl BIN_BITS_2) or
                    (pixel shr BIN_SHIFT_G and BIN_MASK shl BIN_BITS) or (pixel shr BIN_SHIFT_B and BIN_MASK)
                val sums = bins.getOrPut(bin) { LongArray(SUMS) }
                sums[0]++
                sums[1] += (pixel shr 16 and 0xFF).toLong()
                sums[2] += (pixel shr 8 and 0xFF).toLong()
                sums[3] += (pixel and 0xFF).toLong()
            }
        }
        val fullest = bins.values.maxByOrNull { it[0] } ?: return null
        val n = fullest[0].toFloat()
        val background = Color(red = fullest[1] / n / CHANNEL, green = fullest[2] / n / CHANNEL, blue = fullest[3] / n / CHANNEL)
        // No pixel in the text's colour as it would show on that background: something is drawn over it (a floating button),
        // or it is scrolled out of its panel, so what shows there is not this text.
        val shown = ink.compositeOver(background).toArgb()
        var inked = false
        loop@ for (y in area.top until area.bottom) {
            for (x in area.left until area.right) {
                if (distance(frame.getPixel(x, y), shown) < NEAR_INK) {
                    inked = true
                    break@loop
                }
            }
        }
        return background.takeIf { inked }
    }

    /** The largest difference of one channel between two colours, 0 to 255. */
    private fun distance(a: Int, b: Int): Int = maxOf(
        kotlin.math.abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)),
        kotlin.math.abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)),
        kotlin.math.abs((a and 0xFF) - (b and 0xFF)),
    )

    private fun hex(color: Color): String = "#%06X".format(Locale.ROOT, color.toArgb() and RGB)

    /**
     * The display as a picture, with [frame] (content [view]'s window shows at [left], [top]) at its place on screen. ATF reads
     * pixels by screen bounds and estimates no contrast from a picture smaller than the display, which a dialog's window is.
     */
    private fun screenOf(view: View, frame: Bitmap, left: Int, top: Int): Bitmap? {
        val display = view.resources.displayMetrics
        if (display.widthPixels <= 0 || display.heightPixels <= 0) return null
        val window = IntArray(2).also { view.rootView.getLocationOnScreen(it) }
        val screen = Bitmap.createBitmap(display.widthPixels, display.heightPixels, Bitmap.Config.ARGB_8888)
        val drawn = frame.copy(Bitmap.Config.ARGB_8888, false)
        Canvas(screen).drawBitmap(drawn, (window[0] + left).toFloat(), (window[1] + top).toFloat(), null)
        return screen
    }

    private fun describe(result: AccessibilityHierarchyCheckResult): Finding {
        // Typed out: ATF annotates the getter with checker-qual's @Nullable, which is not on this module's compile classpath.
        val element: ViewHierarchyElement? = result.element
        val label = element?.let {
            listOfNotNull(
                it.className?.toString()?.substringAfterLast('.'),
                it.text?.toString()?.takeIf(String::isNotBlank)?.let { text -> "\"${text.take(TEXT_CHARS)}\"" },
                it.contentDescription?.toString()?.takeIf(String::isNotBlank)?.let { cd -> "cd=\"${cd.take(TEXT_CHARS)}\"" },
                it.boundsInScreen?.let { b -> "[${b.left},${b.top}-${b.right},${b.bottom}]" },
            ).joinToString(" ")
        } ?: "the screen"
        return Finding(
            check = result.sourceCheckClass.simpleName,
            type = result.type,
            element = label,
            message = result.getMessage(Locale.ENGLISH).toString(),
        )
    }

    /**
     * The faults that are known and listed, so they do not fail a test: `accessibility-baseline.txt` in this module's resources,
     * one [keyOf] per line, with `#` comments. Each is a fault to fix; the list only keeps the check failing on new ones.
     */
    private val baseline: Set<String> by lazy {
        val text = ScreenAccessibility::class.java.classLoader?.getResourceAsStream(BASELINE)?.bufferedReader()?.use { it.readText() }
        text.orEmpty().lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
    }

    /** A fault's line in the baseline: the screen (without its theme variant), the check, and the element without its place. */
    internal fun keyOf(screen: String, finding: Finding): String =
        "$screen | ${finding.check} | ${finding.element.replace(Regex(" \\[[-0-9,]+]$"), "")}"

    @Synchronized
    private fun report(name: String, screen: String, findings: List<Finding>) {
        val folder = File("build/reports/accessibility").apply { mkdirs() }
        val file = File(folder, "findings-${ProcessHandle.current().pid()}.tsv")
        file.appendText(
            findings.joinToString("") {
                val known = if (keyOf(screen, it) in baseline) "known" else "new"
                "$name\t${it.type}\t${it.check}\t${it.element}\t${it.message.replace('\n', ' ')}\t$known\t${keyOf(screen, it)}\n"
            },
        )
    }

    private const val TEXT_CHARS = 40

    /** The baseline's resource name ([baseline]). */
    const val BASELINE = "accessibility-baseline.txt"

    /** The name a measured text contrast is reported under. */
    const val MEASURED_CONTRAST = "TextContrast"

    /** The checks that a node cut off by the window's edge would fail for being cut off, not for what it is. */
    private val EDGE_CHECKS = setOf("TouchTargetSizeCheck", "SpeakableTextPresentCheck")

    private const val NORMAL_RATIO = 4.5f
    private const val LARGE_RATIO = 3.0f
    private const val LARGE_SP = 24f
    private const val LARGE_BOLD_SP = 18.66f
    private const val NORMAL_WEIGHT = 400
    private const val BOLD_WEIGHT = 700
    private const val LUMINANCE_FLARE = 0.05f
    private const val NEAR_INK = 8
    private const val BIN_BITS = 3
    private const val BIN_BITS_2 = 6
    private const val BIN_MASK = 0x7
    private const val BIN_SHIFT_R = 21
    private const val BIN_SHIFT_G = 13
    private const val BIN_SHIFT_B = 5
    private const val SUMS = 4
    private const val CHANNEL = 255f
    private const val RGB = 0xFFFFFF

    /** Keeps the host's virtual id (-1) a positive origin id, like the rest. */
    private const val ORIGIN_OFFSET = 2L
}
