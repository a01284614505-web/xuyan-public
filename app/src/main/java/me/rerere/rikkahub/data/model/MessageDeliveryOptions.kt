package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import kotlin.random.Random

/**
 * Opt-in delivery behavior for one assistant. Absent fields in older settings default to
 * ordinary request/response, including for RP. Never infer permission from the former global flag.
 */
@Serializable
data class MessageDeliveryOptions(
    val continuous: Boolean = false,
    val rpContinuous: Boolean = false,
    val realtime: Boolean = false,
    val count: Int = 5,
    val low: Int = 600,
    val high: Int = 1800,
    // 0 disables the optional idle hold. Never triggers a model request by itself.
    val realtimeWaitSeconds: Int = 30,
) {
    val maxBubbles: Int get() = count.coerceIn(1, 5)

    fun enabled(rp: Boolean, persistentReasoning: Boolean = false): Boolean = continuous && !persistentReasoning && (!rp || rpContinuous)
    fun realtimeAvailable(rp: Boolean, persistentReasoning: Boolean = false): Boolean = !persistentReasoning && (!rp || rpContinuous)
    fun realtimeEnabled(rp: Boolean, persistentReasoning: Boolean = false): Boolean = realtime && realtimeAvailable(rp, persistentReasoning)

    fun delayMs(): Long {
        val minimum = low.coerceIn(200, 5000)
        val maximum = high.coerceIn(minimum, 8000)
        return Random.nextLong(minimum.toLong(), maximum.toLong() + 1L)
    }

    fun instruction(): String =
        "通常只回一条完整消息，非必要不要拆成多条。不要机械地按句号、段落或长度切分正文。" +
            "只有像真实聊天那样自然停顿、补充另一件事，才分多条。" +
            "最终回复使用 1 到 ${maxBubbles} 个 <bubble>正文</bubble> 元素；不凑条数，工具调用保持原格式。"
}
