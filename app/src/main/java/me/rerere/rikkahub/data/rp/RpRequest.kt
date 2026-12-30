package me.rerere.rikkahub.data.rp

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

// The program is fixed. Patterns, replacements and text enter only as JSON values.
// No JS from a preset, WebView, host callbacks, file access or network APIs.
private const val APPLY = """
(input => {
  const rules = input.rules.map(r => ({...r, re: new RegExp(r.source, r.flags)}));
  let work = 4000000;
  return JSON.stringify(input.items.map(item => {
    let value = item.text;
    for (const rule of rules) {
      if (!rule[item.target] || item.depth < rule.min || item.depth > rule.max) continue;
      work -= value.length + 1;
      if (work < 0) throw Error("budget");
      rule.re.lastIndex = 0;
      value = value.replace(rule.re, rule.replacement);
      if (value.length > 65536) throw Error("output");
    }
    return value;
  }));
})
"""

internal suspend fun assembleRpRequest(
    config: RpConfig,
    history: List<UIMessage>,
    mvuHistory: List<UIMessage> = history,
    worldContextTokens: Int? = null,
    worldTrigger: String = "normal",
): RpAssembler.Result =
    withContext(Dispatchers.Default) {
        val ext = config.extensions
        val rules = ext.rules.filter { it.enabled && it.request && !it.choiceTemplate && !it.staticHtml }
        if (!config.enabled || !ext.rulesEnabled || rules.none { it.extendedRequest || it.worldInfo }) {
            return@withContext RpAssembler.assemble(config, history, mvuHistory, worldContextTokens, worldTrigger)
        }
        val base = RpAssembler.assemble(config.copy(extensions = ext.copy(rulesEnabled = false)), history, mvuHistory, worldContextTokens, worldTrigger)
        val depths = history.asReversed().filter {
            !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) &&
                (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT)
        }.mapIndexed { index, msg -> msg.id to index }.toMap()
        try {
            require(rules.size <= 32)
            val items = buildJsonArray {
                base.messages.forEachIndexed { i, msg ->
                    val target = when {
                        msg.id in depths -> if (msg.role == MessageRole.USER) "user" else "assistant"
                        base.sources[i].startsWith("世界书 · ") -> "world"
                        else -> return@forEachIndexed
                    }
                    msg.parts.filterIsInstance<UIMessagePart.Text>().forEach { part ->
                        require(part.text.length <= 65536)
                        add(buildJsonObject {
                            put("target", target)
                            put("depth", depths[msg.id] ?: 0)
                            put("text", part.text)
                        })
                    }
                }
            }
            if (items.isEmpty()) return@withContext base
            val input = buildJsonObject {
                put("items", items)
                put("rules", buildJsonArray {
                    rules.forEach { rule ->
                        add(buildJsonObject {
                            put("source", rule.expression)
                            put("flags", rule.flags)
                            put("user", rule.user)
                            put("assistant", rule.assistant)
                            put("world", rule.worldInfo)
                            put("min", rule.minDepth)
                            put("max", rule.maxDepth)
                            put("replacement", rule.replacement)
                        })
                    }
                })
            }.toString()
            require(input.length <= 2_000_000)
            val result = quickJs(Dispatchers.Default) {
                memoryLimit = 32L * 1024 * 1024
                maxStackSize = 512L * 1024
                evaluationTimeoutMillis = 500L
                evaluate<String>(APPLY + "(" + input + ")")
            }
            val outputs = Json.parseToJsonElement(result).jsonArray
            check(outputs.size == items.size)
            var cursor = 0
            base.copy(messages = base.messages.mapIndexed { index, message ->
                if (message.id !in depths && !base.sources[index].startsWith("世界书 · ")) message
                else message.copy(parts = message.parts.map { part ->
                    if (part is UIMessagePart.Text) part.copy(text = outputs[cursor++].jsonPrimitive.content) else part
                })
            }, warnings = if (base.worldBudget != null && rules.any { it.worldInfo })
                base.warnings + "世界书预算按请求正则前的展开内容估算；请核对实际发送预览，最终请求预算独立校验"
            else base.warnings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed privacy-related filter must not silently send unfiltered text.
            throw IllegalStateException("请求正则执行失败或超出限制，未发送。请检查扩展页规则。", e)
        }
    }
