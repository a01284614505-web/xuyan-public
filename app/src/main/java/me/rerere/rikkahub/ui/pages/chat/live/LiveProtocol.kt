package me.rerere.rikkahub.ui.pages.chat.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Base64
import java.util.UUID

internal object LiveProtocol {
    const val MODEL = "gpt-live-1.2"
    const val RATE = 24000
    const val CHUNK_BYTES = 1920 // 40 ms, mono signed PCM16 little-endian
    const val MAX_AUDIO_BYTES = 48_000 // Bound one decoded event to one second.
    const val MAX_EVENT_CHARS = 100_000
    val json = Json { ignoreUnknownKeys = true }

    /** The official primary WS is server-owned. Never place a project key in the app. */
    fun relayEndpoint(raw: String): String {
        val value = raw.trim()
        require(value.length in 10..512) { "请输入可信的 WSS 中继地址" }
        val uri = URI(value)
        require(uri.scheme.equals("wss", true) && uri.host != null && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null) { "仅支持无账号、查询参数和片段的 WSS 地址" }
        require(!uri.host.trimEnd('.').equals("api.openai.com", true)) { "官方 Live WebSocket 需要可信服务端，请配置中继" }
        require(uri.path == "/v1/live/sessions") { "中继路径必须为 /v1/live/sessions" }
        return uri.toASCIIString()
    }

    fun relayToken(raw: String): String {
        val value = raw.trim()
        require(value.length in 16..512 && value.all { it.code in 33..126 } &&
            !value.startsWith("sk-", true)) { "请输入中继访问令牌，不要填写 OpenAI API Key" }
        return value
    }

    private fun command(type: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): String =
        buildJsonObject { put("type", type); put("event_id", UUID.randomUUID().toString()); body() }.toString()

    fun start(): String = command("session.start") {
        put("session", buildJsonObject {
            put("model", MODEL)
            put("instructions", "用自然、简洁的语言实时聊天。只讨论本次通话内容；没有外部工具或后台任务，不要发起委托。")
            put("audio", buildJsonObject {
                put("format", buildJsonObject { put("type", "audio/pcm"); put("rate", RATE) })
                put("output", buildJsonObject { put("voice", "marin") })
            })
            put("delegation", buildJsonObject { put("type", "client") })
        })
    }
    fun appendAudio(bytes: ByteArray, length: Int = bytes.size): String {
        require(length in 2..minOf(bytes.size, CHUNK_BYTES) && length % 2 == 0)
        return command("session.input_audio.append") {
            put("audio", Base64.getEncoder().encodeToString(bytes.copyOf(length)))
        }
    }
    fun mute(value: Boolean): String = command(if (value) "session.input_audio.mute" else "session.input_audio.unmute")
    fun close(): String = command("session.close")
    fun unsupportedDelegation(id: String): String {
        require(id.length in 1..512)
        return command("session.commentary.append") {
            put("delegation_id", id)
            put("content", "本次仅支持语音聊天，后端操作与工具未连接。请直接告诉用户此限制。")
        }
    }
    fun parse(raw: String): LiveEvent {
        require(raw.length <= MAX_EVENT_CHARS) { "实时音频包过大" }
        val event = json.parseToJsonElement(raw) as? JsonObject ?: error("实时协议事件格式错误")
        fun str(obj: JsonObject, key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when (str(event, "type")) {
            "session.started" -> {
                val session = event["session"] as? JsonObject ?: error("会话启动响应缺少 session")
                require(str(session, "model") == MODEL) { "中继未返回指定 GPT-Live 模型" }
                val mode = (session["delegation"] as? JsonObject)?.let { str(it, "type") }
                require(mode == "client") { "中继启用了未授权的后台模型" }
                val audio = session["audio"] as? JsonObject ?: error("中继未返回音频格式")
                val format = audio["format"] as? JsonObject ?: error("音频格式缺失")
                val output = audio["output"] as? JsonObject ?: error("输出配置缺失")
                require(str(format, "type") == "audio/pcm" && format["rate"]?.jsonPrimitive?.content == RATE.toString() &&
                    str(output, "voice") == "marin") { "中继使用未支持的格式或音色" }
                LiveEvent.Started
            }
            "session.output_audio.delta" -> {
                val delta = str(event, "delta") ?: error("语音包缺少 delta")
                require(delta.length <= MAX_AUDIO_BYTES * 4 / 3 + 4)
                val bytes = Base64.getDecoder().decode(delta)
                require(bytes.size in 2..MAX_AUDIO_BYTES && bytes.size % 2 == 0) { "语音包不是 PCM16" }
                LiveEvent.Audio(bytes)
            }
            "session.input_transcript.delta", "session.output_transcript.delta" -> {
                val text = str(event, "delta") ?: error("字幕片段缺少 delta")
                require(text.length <= 8_000)
                LiveEvent.Transcript(str(event, "type") == "session.input_transcript.delta", text)
            }
            "session.delegation.created" -> {
                val item = event["delegation"] as? JsonObject ?: error("委托事件缺少 delegation")
                require(str(item, "target") == "client") { "中继执行了未授权的后台委托" }
                LiveEvent.Delegation(str(item, "id")?.takeIf { it.length in 1..512 } ?: error("委托 ID 无效"))
            }
            "session.closed" -> LiveEvent.Closed((event["usage"] as? JsonObject)?.get("seconds")?.jsonPrimitive?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 })
            "error" -> LiveEvent.Error // Do not surface arbitrary server error text (may contain secrets).
            else -> LiveEvent.Other
        }
    }
}
internal sealed interface LiveEvent {
    data object Started : LiveEvent
    data class Audio(val pcm: ByteArray) : LiveEvent
    data class Transcript(val user: Boolean, val delta: String) : LiveEvent
    data class Delegation(val id: String) : LiveEvent
    data class Closed(val usageSeconds: Double?) : LiveEvent
    data object Error : LiveEvent
    data object Other : LiveEvent
}
