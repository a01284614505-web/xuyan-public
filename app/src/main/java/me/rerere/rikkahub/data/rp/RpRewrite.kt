package me.rerere.rikkahub.data.rp

/** One immutable draw per selection, including a null (legacy) seed. Owned by the dialog. */
internal class RpRewrite(private val previous: Int?) {
    class Choice(val seed: Int?, val redraw: Boolean)

    private var current: Choice? = null
    private var ready = false
    private var closed = false

    fun choose(redraw: Boolean, draw: () -> Int = { kotlin.random.Random.nextInt() }): Choice? {
        if (closed) return null
        ready = false
        return Choice(if (redraw) draw() else previous, redraw).also { current = it }
    }

    suspend fun preview(choice: Choice, render: suspend (Int?) -> String): String? {
        if (current !== choice) return null
        val report = render(choice.seed)
        if (current !== choice) return null
        ready = true
        return report
    }

    fun submit(choice: Choice, send: (Int?) -> Unit) {
        if (ready && current === choice) {
            close()
            send(choice.seed)
        }
    }

    fun close() {
        closed = true
        current = null
    }
}
