package me.rerere.rikkahub.data.rp

import org.jsoup.nodes.Document
import org.jsoup.safety.Safelist

/** Inert SVG geometry only; no reference resolution, embedded DOM or animation. */
internal object RpStaticSvg {
    private const val NS = "http://www.w3.org/2000/svg"
    private val tags = setOf("svg", "g", "rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "text", "tspan", "desc")
    private val attributes = setOf(
        "viewbox", "width", "height", "x", "y", "x1", "y1", "x2", "y2", "cx", "cy",
        "r", "rx", "ry", "d", "points", "transform", "fill", "stroke", "stroke-width",
        "stroke-linecap", "stroke-linejoin", "opacity", "fill-opacity", "stroke-opacity",
        "font-size", "font-family", "font-weight", "text-anchor", "dominant-baseline",
    )
    private val numeric = Regex("[-+]?(?:\\d*\\.\\d+|\\d+\\.?\\d*)(?:[eE][-+]?\\d+)?")
    private val numbers = Regex("[-+0-9.eE,\\s]+")
    private val path = Regex("[MmZzLlHhVvCcSsQqTtAa0-9.eE,+\\-\\s]+")
    private val transform = Regex("(?:\\s*(?:translate|scale|rotate|matrix|skewX|skewY)\\([-+0-9.eE,\\s]+\\)\\s*){1,8}")
    private val color = Regex("(?i)(?:[a-z]{1,24}|#[a-f0-9]{3,8}|rgba?\\([0-9.,%\\s]+\\))")

    fun register(list: Safelist): Safelist =
        list.addTags(*tags.toTypedArray()).apply {
            for (tag in tags) addAttributes(tag, *attributes.toTypedArray())
            addAttributes("svg", "xmlns")
        }

    private fun finite(value:String) = numeric.findAll(value).take(2049).toList().let { tokens ->
        tokens.size <= 2048 && tokens.all { it.value.toDoubleOrNull()?.let { n -> n.isFinite() && n in -100000.0..100000.0 } == true }
    }

    private fun allowed(key: String, value: String): Boolean {
        if (value.isEmpty() || value.length > 4096) return false
        return when (key) {
            "d" -> path.matches(value) && finite(value)
            "points" -> numbers.matches(value) && finite(value)
            "viewbox" -> numbers.matches(value) && numeric.findAll(value).toList().let {
                it.size == 4 && finite(value) && it.drop(2).all { n -> n.value.toDoubleOrNull()?.let { d -> d > 0 && d <= 10000 } == true }
            }
            "transform" -> transform.matches(value) && finite(value)
            "fill", "stroke" -> color.matches(value)
            "stroke-linecap" -> value in setOf("butt", "round", "square")
            "stroke-linejoin" -> value in setOf("miter", "round", "bevel")
            "text-anchor" -> value in setOf("start", "middle", "end")
            "dominant-baseline" -> value in setOf("auto", "middle", "central", "hanging", "alphabetic")
            "font-family" -> Regex("[\\p{L}\\p{N} ,.'\"-]{1,128}").matches(value)
            "font-weight" -> value in setOf("normal", "bold", "lighter", "bolder") || value.toIntOrNull()?.let { it in 100..900 } == true
            "opacity", "fill-opacity", "stroke-opacity" -> value.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..1.0 } == true
            else -> Regex("[-+]?(?:\\d*\\.\\d+|\\d+\\.?\\d*)(?:px|%)?").matches(value) && finite(value)
        }
    }

    fun prepare(doc: Document) {
        for (svg in doc.select("svg").toList()) {
            require(svg.getAllElements().size <= 1024)
            for (el in svg.getAllElements().toList()) {
                if (el.normalName() !in tags) {
                    el.remove()
                    continue
                }
                for (attr in el.attributes().asList().toList()) {
                    val name = attr.key.lowercase()
                    if (name in setOf("class", "id", "style", "title")) continue
                    if (name !in attributes || !allowed(name, attr.value)) el.removeAttr(attr.key)
                }
            }
            svg.attr("xmlns", NS)
        }
    }
}
