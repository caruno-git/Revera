/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui.look

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.min

/**
 * Memory-cached classpath SVG -> Compose [ImageVector] parser for Revera Desktop icons.
 * Parses each `.svg` resource at most once per process lifetime so rendering stays GPU-vector
 * crisp at any UI scale with minimal heap overhead.
 */
internal object DesktopSvgIconLoader {
    private val cache = ConcurrentHashMap<String, ImageVector>()
    private val tintableWhite = SolidColor(Color.White)

    fun load(
        resourcePath: String,
        name: String,
        defaultWidth: Dp = 24.dp,
        defaultHeight: Dp = 24.dp,
    ): ImageVector {
        val cacheKey = "$resourcePath:${defaultWidth.value}x${defaultHeight.value}"
        return cache.computeIfAbsent(cacheKey) {
            parseResource(resourcePath, name, defaultWidth, defaultHeight)
        }
    }

    fun cachedCount(): Int = cache.size

    internal fun clearCacheForTest() {
        cache.clear()
    }

    private fun parseResource(
        resourcePath: String,
        name: String,
        defaultWidth: Dp,
        defaultHeight: Dp,
    ): ImageVector {
        val stream = openResourceStream(resourcePath)
            ?: throw IllegalStateException("Missing SVG icon resource: $resourcePath")
        return stream.use { input ->
            parseSvgStream(input, name, defaultWidth, defaultHeight)
        }
    }

    private fun openResourceStream(resourcePath: String): InputStream? {
        val normalized = resourcePath.removePrefix("/")
        return Thread.currentThread().contextClassLoader?.getResourceAsStream(normalized)
            ?: DesktopSvgIconLoader::class.java.classLoader?.getResourceAsStream(normalized)
    }

    internal fun parseSvgStream(
        input: InputStream,
        name: String,
        defaultWidth: Dp = 24.dp,
        defaultHeight: Dp = 24.dp,
    ): ImageVector {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder().parse(input)
        val root = doc.documentElement
        val viewBox = parseViewBox(root)
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = defaultWidth,
            defaultHeight = defaultHeight,
            viewportWidth = viewBox.width,
            viewportHeight = viewBox.height,
            autoMirror = false,
        )
        val rootStyle = SvgStyle(
            fill = parsePaintOrNull(root.getAttribute("fill")),
            fillAlpha = parseUnitFloat(root.getAttribute("fill-opacity"), 1f),
            stroke = parsePaintOrNull(root.getAttribute("stroke")),
            strokeWidth = parsePositiveFloat(root.getAttribute("stroke-width"), 0f),
            strokeAlpha = parseUnitFloat(root.getAttribute("stroke-opacity"), 1f),
            strokeCap = parseStrokeCap(root.getAttribute("stroke-linecap"), StrokeCap.Round),
            strokeJoin = parseStrokeJoin(root.getAttribute("stroke-linejoin"), StrokeJoin.Round),
            opacity = parseUnitFloat(root.getAttribute("opacity"), 1f),
        )
        val needsShift = viewBox.minX != 0f || viewBox.minY != 0f
        if (needsShift) {
            builder.addGroup(translationX = -viewBox.minX, translationY = -viewBox.minY)
        }
        walkChildren(root, builder, rootStyle)
        if (needsShift) {
            builder.clearGroup()
        }
        return builder.build()
    }

    private fun walkChildren(parent: Element, builder: ImageVector.Builder, inherited: SvgStyle) {
        val nodes = parent.childNodes
        for (index in 0 until nodes.length) {
            val child = nodes.item(index)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val elem = child as? Element ?: continue
            val tag = elem.tagName.lowercase(Locale.ROOT)
            val style = inherited.merge(elem)
            when (tag) {
                "g" -> {
                    val tx = parseTranslate(elem.getAttribute("transform"))
                    if (tx != null) {
                        builder.addGroup(translationX = tx.first, translationY = tx.second)
                    }
                    walkChildren(elem, builder, style)
                    if (tx != null) {
                        builder.clearGroup()
                    }
                }
                "path" -> {
                    val d = elem.getAttribute("d").trim()
                    if (d.isNotEmpty()) {
                        val pathNodes = PathParser().parsePathString(d).toNodes()
                        emitPath(builder, pathNodes, elem, style)
                    }
                }
                "circle" -> emitPath(builder, circleToNodes(elem), elem, style)
                "rect" -> emitPath(builder, rectToNodes(elem), elem, style)
                "line" -> emitPath(builder, lineToNodes(elem), elem, style)
                "polyline" -> emitPath(builder, polyToNodes(elem, close = false), elem, style)
                "polygon" -> emitPath(builder, polyToNodes(elem, close = true), elem, style)
            }
        }
    }

    private fun emitPath(
        builder: ImageVector.Builder,
        nodes: List<PathNode>,
        elem: Element,
        style: SvgStyle,
    ) {
        if (nodes.isEmpty()) return
        val fillRule = if (elem.getAttribute("fill-rule").equals("evenodd", ignoreCase = true)) {
            PathFillType.EvenOdd
        } else {
            PathFillType.NonZero
        }
        val fillBrush = style.effectiveFillBrush()
        val strokeBrush = style.effectiveStrokeBrush()
        if (fillBrush == null && strokeBrush == null) return
        builder.addPath(
            pathData = nodes,
            pathFillType = fillRule,
            fill = fillBrush,
            fillAlpha = (style.fillAlpha * style.opacity).coerceIn(0f, 1f),
            stroke = strokeBrush,
            strokeAlpha = (style.strokeAlpha * style.opacity).coerceIn(0f, 1f),
            strokeLineWidth = if (strokeBrush != null) style.strokeWidth.coerceAtLeast(1f) else 0f,
            strokeLineCap = style.strokeCap,
            strokeLineJoin = style.strokeJoin,
        )
    }

    private fun circleToNodes(elem: Element): List<PathNode> {
        val cx = parseFloatAttr(elem, "cx", 0f)
        val cy = parseFloatAttr(elem, "cy", 0f)
        val r = parseFloatAttr(elem, "r", 0f)
        if (r <= 0f) return emptyList()
        return listOf(
            PathNode.MoveTo(cx - r, cy),
            PathNode.ArcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx + r, cy),
            PathNode.ArcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx - r, cy),
            PathNode.Close,
        )
    }

    private fun rectToNodes(elem: Element): List<PathNode> {
        val x = parseFloatAttr(elem, "x", 0f)
        val y = parseFloatAttr(elem, "y", 0f)
        val w = parseFloatAttr(elem, "width", 0f)
        val h = parseFloatAttr(elem, "height", 0f)
        if (w <= 0f || h <= 0f) return emptyList()
        val rawRx = parseFloatAttr(elem, "rx", 0f)
        val rawRy = parseFloatAttr(elem, "ry", rawRx)
        val rx = min(rawRx, w * 0.5f).coerceAtLeast(0f)
        val ry = min(rawRy, h * 0.5f).coerceAtLeast(0f)
        if (rx <= 0f || ry <= 0f) {
            return listOf(
                PathNode.MoveTo(x, y),
                PathNode.HorizontalTo(x + w),
                PathNode.VerticalTo(y + h),
                PathNode.HorizontalTo(x),
                PathNode.Close,
            )
        }
        return listOf(
            PathNode.MoveTo(x + rx, y),
            PathNode.HorizontalTo(x + w - rx),
            PathNode.ArcTo(rx, ry, 0f, isMoreThanHalf = false, isPositiveArc = true, x + w, y + ry),
            PathNode.VerticalTo(y + h - ry),
            PathNode.ArcTo(rx, ry, 0f, isMoreThanHalf = false, isPositiveArc = true, x + w - rx, y + h),
            PathNode.HorizontalTo(x + rx),
            PathNode.ArcTo(rx, ry, 0f, isMoreThanHalf = false, isPositiveArc = true, x, y + h - ry),
            PathNode.VerticalTo(y + ry),
            PathNode.ArcTo(rx, ry, 0f, isMoreThanHalf = false, isPositiveArc = true, x + rx, y),
            PathNode.Close,
        )
    }

    private fun lineToNodes(elem: Element): List<PathNode> {
        val x1 = parseFloatAttr(elem, "x1", 0f)
        val y1 = parseFloatAttr(elem, "y1", 0f)
        val x2 = parseFloatAttr(elem, "x2", 0f)
        val y2 = parseFloatAttr(elem, "y2", 0f)
        return listOf(PathNode.MoveTo(x1, y1), PathNode.LineTo(x2, y2))
    }

    private fun polyToNodes(elem: Element, close: Boolean): List<PathNode> {
        val tokens = elem.getAttribute("points")
            .trim()
            .split(Regex("[\\s,]+"))
            .mapNotNull { it.toFloatOrNull() }
        if (tokens.size < 4) return emptyList()
        val out = ArrayList<PathNode>(tokens.size / 2 + 1)
        out += PathNode.MoveTo(tokens[0], tokens[1])
        var idx = 2
        while (idx + 1 < tokens.size) {
            out += PathNode.LineTo(tokens[idx], tokens[idx + 1])
            idx += 2
        }
        if (close) out += PathNode.Close
        return out
    }

    private data class ViewBox(val minX: Float, val minY: Float, val width: Float, val height: Float)

    private fun parseViewBox(root: Element): ViewBox {
        val raw = root.getAttribute("viewBox").trim()
        if (raw.isNotEmpty()) {
            val parts = raw.split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
            if (parts.size == 4 && parts[2] > 0f && parts[3] > 0f) {
                return ViewBox(parts[0], parts[1], parts[2], parts[3])
            }
        }
        val w = parsePositiveFloat(root.getAttribute("width").removeSuffix("px"), 24f)
        val h = parsePositiveFloat(root.getAttribute("height").removeSuffix("px"), 24f)
        return ViewBox(0f, 0f, w, h)
    }

    private fun parseTranslate(transform: String): Pair<Float, Float>? {
        val match = TRANSLATE_REGEX.find(transform) ?: return null
        val tx = match.groupValues[1].toFloatOrNull() ?: return null
        val ty = match.groupValues.getOrNull(2)?.toFloatOrNull() ?: 0f
        return tx to ty
    }

    private data class SvgStyle(
        val fill: SvgPaint?,
        val fillAlpha: Float,
        val stroke: SvgPaint?,
        val strokeWidth: Float,
        val strokeAlpha: Float,
        val strokeCap: StrokeCap,
        val strokeJoin: StrokeJoin,
        val opacity: Float,
    ) {
        fun merge(elem: Element): SvgStyle = SvgStyle(
            fill = parsePaintOrNull(elem.getAttribute("fill")) ?: fill,
            fillAlpha = parseOptionalFloat(elem.getAttribute("fill-opacity")) ?: fillAlpha,
            stroke = parsePaintOrNull(elem.getAttribute("stroke")) ?: stroke,
            strokeWidth = parseOptionalFloat(elem.getAttribute("stroke-width")) ?: strokeWidth,
            strokeAlpha = parseOptionalFloat(elem.getAttribute("stroke-opacity")) ?: strokeAlpha,
            strokeCap = parseStrokeCap(elem.getAttribute("stroke-linecap"), strokeCap),
            strokeJoin = parseStrokeJoin(elem.getAttribute("stroke-linejoin"), strokeJoin),
            opacity = opacity * (parseOptionalFloat(elem.getAttribute("opacity")) ?: 1f),
        )

        fun effectiveFillBrush(): SolidColor? = when (val f = fill) {
            null -> if (stroke == null || stroke is SvgPaint.None) tintableWhite else null
            SvgPaint.None -> null
            SvgPaint.Tintable -> tintableWhite
            is SvgPaint.Explicit -> SolidColor(f.color)
        }

        fun effectiveStrokeBrush(): SolidColor? = when (val s = stroke) {
            null, SvgPaint.None -> null
            SvgPaint.Tintable -> tintableWhite
            is SvgPaint.Explicit -> SolidColor(s.color)
        }
    }

    private sealed interface SvgPaint {
        data object None : SvgPaint
        data object Tintable : SvgPaint
        data class Explicit(val color: Color) : SvgPaint
    }

    private fun parsePaintOrNull(raw: String): SvgPaint? {
        val trimmed = raw.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return null
        return when (trimmed) {
            "none", "transparent" -> SvgPaint.None
            "currentcolor", "white", "#fff", "#ffffff" -> SvgPaint.Tintable
            else -> parseHexColor(trimmed)?.let { SvgPaint.Explicit(it) } ?: SvgPaint.Tintable
        }
    }

    private fun parseHexColor(raw: String): Color? {
        if (!raw.startsWith("#")) return null
        val hex = raw.substring(1)
        val argb = when (hex.length) {
            3 -> {
                val r = hex[0].digitToIntOrNull(16) ?: return null
                val g = hex[1].digitToIntOrNull(16) ?: return null
                val b = hex[2].digitToIntOrNull(16) ?: return null
                (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
            }
            6 -> (0xFF000000L or (hex.toLongOrNull(16) ?: return null)).toInt()
            8 -> (hex.toLongOrNull(16) ?: return null).toInt()
            else -> return null
        }
        return Color(argb)
    }

    private fun parseStrokeCap(raw: String, fallback: StrokeCap): StrokeCap = when (raw.trim().lowercase(Locale.ROOT)) {
        "butt" -> StrokeCap.Butt
        "round" -> StrokeCap.Round
        "square" -> StrokeCap.Square
        else -> fallback
    }

    private fun parseStrokeJoin(raw: String, fallback: StrokeJoin): StrokeJoin = when (raw.trim().lowercase(Locale.ROOT)) {
        "miter" -> StrokeJoin.Miter
        "round" -> StrokeJoin.Round
        "bevel" -> StrokeJoin.Bevel
        else -> fallback
    }

    private fun parseFloatAttr(elem: Element, attr: String, fallback: Float): Float =
        elem.getAttribute(attr).trim().toFloatOrNull() ?: fallback

    private fun parseOptionalFloat(raw: String): Float? = raw.trim().takeIf { it.isNotEmpty() }?.toFloatOrNull()

    private fun parsePositiveFloat(raw: String, fallback: Float): Float =
        raw.trim().toFloatOrNull()?.takeIf { it > 0f } ?: fallback

    private fun parseUnitFloat(raw: String, fallback: Float): Float =
        raw.trim().toFloatOrNull()?.coerceIn(0f, 1f) ?: fallback

    private val TRANSLATE_REGEX = Regex("""translate\(\s*([-+]?\d*\.?\d+)(?:[\s,]+([-+]?\d*\.?\d+))?\s*\)""")
}
