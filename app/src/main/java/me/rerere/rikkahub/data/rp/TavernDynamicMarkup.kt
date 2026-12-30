package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** Pure local HTML fragment parser, not a browser or execution bridge. Captured/model text
 * may create inert DOM nodes; it may never introduce unreviewed inline handlers or scripts. */
internal class TavernDynamicMarkup {
    private var calls = 0
    private var total = 0
    private val forbidden = setOf("script", "iframe", "object", "embed", "link", "base", "meta", "form", "input", "textarea", "select", "option", "canvas", "template", "style", "noscript")
    private val allowedAttrs = setOf("id", "class", "style", "title", "role", "disabled", "hidden", "open", "value", "max", "min", "colspan", "rowspan", "checked")
    fun parse(raw: String): String {
        require(raw.length <= 32768 && ++calls <= 48 && total + raw.length <= 512 * 1024) { "Dynamic HTML budget exceeded" }
        total += raw.length
        val body = Jsoup.parseBodyFragment(raw).body()
        require(body.getAllElements().size <= 1024) { "Too many dynamic DOM nodes" }
        fun element(node: Element, depth: Int): JsonObject? {
            require(depth <= 32) { "Dynamic HTML depth exceeded" }
            if (node.normalName() in forbidden) return null
            return buildJsonObject {
                put("tag", node.normalName())
                put("attrs", buildJsonObject {
                    node.attributes().forEach { attr ->
                        if (attr.key in allowedAttrs || attr.key.startsWith("aria-") || attr.key.startsWith("data-")) {
                            require(attr.key.length <= 100 && attr.value.length <= 8192)
                            put(attr.key, attr.value)
                        }
                    }
                })
                put("children", buildJsonArray {
                    node.childNodes().forEach { child ->
                        when (child) {
                            is TextNode -> add(JsonPrimitive(child.wholeText))
                            is Element -> element(child, depth + 1)?.let { add(it) }
                            else -> Unit
                        }
                    }
                })
            }
        }
        return buildJsonArray {
            body.childNodes().forEach { child ->
                when (child) {
                    is TextNode -> add(JsonPrimitive(child.wholeText))
                    is Element -> element(child, 0)?.let { add(it) }
                    else -> Unit
                }
            }
        }.toString()
    }
}
