package me.rerere.rikkahub.data.rp

import kotlin.random.Random
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** One evaluation per assembly. No global or persisted script state, no nested evaluation of results. */
internal class RpMacros(history: List<UIMessage>, private val warnings: MutableSet<String>,
    private val bindings: Map<String, String> = emptyMap(),
    private val mvu: JsonObject? = null) {
    private val variables = mutableMapOf<String, String>()
    private val turns = history.filter {
        !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) &&
            (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT)
    }
    private val random = Random(turns.lastOrNull()?.id?.toString()?.hashCode() ?: 0)
    private var remaining = 2 * 1024 * 1024

    private fun last(role: MessageRole?): String {
        val msg = turns.lastOrNull { role == null || it.role == role } ?: return ""
        return msg.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    }

    fun resolveMvu(raw: String): String? {
        val args = raw.split("::", limit = 2)
        if (args.size != 2 || args[0].lowercase() !in setOf("get_message_variable", "getvar")) return null
        val data = mvu ?: return null
        val result = RpMvu.variable(data, args[1].trim()) ?: return null
        if (result.length > remaining) {
            warnings += "变量展开达到 2 Mi 字符上限，已停止展开"
            return ""
        }
        remaining -= result.length
        return result
    }

    fun resolve(raw: String): String? {
        val args = raw.split("::", limit = 3)
        val key = args.getOrNull(1)?.trim().orEmpty()
        val result = when (args.first().substringBefore(':').lowercase()) {
            "lastmessage" -> last(null)
            "lastusermessage" -> last(MessageRole.USER)
            "lastcharmessage" -> last(MessageRole.ASSISTANT)
            "setvar", "addvar" -> {
                if (args.size != 3 || key.length !in 1..128 || (variables.size >= 512 && key !in variables)) return null
                val old = variables[key].orEmpty()
                val new = args[2]
                val sum = if (args[0].equals("setvar", true)) new else {
                    val a = old.toDoubleOrNull()
                    val b = new.toDoubleOrNull()
                    if (a != null && b != null && (a + b).isFinite()) (a + b).toString().removeSuffix(".0")
                    else old + new
                }
                if (sum.length > 65536) return null
                variables[key] = sum
                ""
            }
            "xbgetvar" -> {
                if (args.size != 2 || key.length !in 1..128) return null
                bindings[key]?.takeIf { it.length <= 8192 } ?: run {
                    warnings += "未绑定扩展变量，保留原文：" + key.take(80)
                    return null
                }
            }
            "getvar" -> {
                if (args.size != 2 || key.isEmpty()) return null
                variables[key] ?: bindings[key]?.takeIf { it.length <= 8192 } ?: run {
                    warnings += "本轮未定义变量，取空值：" + key.take(80)
                    ""
                }
            }
            "random" -> {
                if (args.size < 2 || raw.length > 65536) return null
                raw.substringAfter("::").split("::").random(random)
            }
            "roll" -> {
                val dice = raw.substringAfter(':').trimStart(':').lowercase().split('d')
                if (dice.size != 2) return null
                val n = dice.first().ifEmpty { "1" }.toIntOrNull()?.takeIf { it in 1..100 } ?: return null
                val faces = dice.last().toIntOrNull()?.takeIf { it in 1..10000 } ?: return null
                (1..n).sumOf { random.nextInt(1, faces + 1) }.toString()
            }
            else -> return null
        }
        if (result.length > remaining) {
            warnings += "变量展开达到 2 Mi 字符上限，已停止展开"
            return ""
        }
        remaining -= result.length
        return result
    }
}
