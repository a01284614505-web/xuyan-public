package me.rerere.rikkahub.data.plugin

import android.content.Context
import android.content.SharedPreferences

/** The built-in compatibility runtime is available on a clean install, not an imported script. */
internal object TavernHelperPlugin {
    const val ID = "xuyan.tavern-helper.v1"
    const val DEFAULT_ENABLED = true
    private const val ENABLED = "$ID.enabled"
    private const val REVISION = "$ID.revision"

    data class Snapshot(val enabled: Boolean = DEFAULT_ENABLED, val revision: Long = 0) {
        /** A disable/re-enable cycle also rejects an already-running event's old result. */
        fun permits(current: Snapshot): Boolean = enabled && this == current
    }

    fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("local_plugins", Context.MODE_PRIVATE)

    @Synchronized
    fun snapshot(context: Context): Snapshot = read(preferences(context))

    internal fun read(prefs: SharedPreferences): Snapshot =
        try {
            Snapshot(prefs.getBoolean(ENABLED, DEFAULT_ENABLED), prefs.getLong(REVISION, 0L))
        } catch (_: ClassCastException) {
            // Corrupt/unknown persisted settings must not unexpectedly enable a disabled plugin.
            Snapshot(false)
        }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) = setEnabled(preferences(context), enabled)

    @Synchronized
    internal fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        val previous = read(prefs)
        if (previous.enabled == enabled) return
        prefs.edit().putBoolean(ENABLED, enabled).putLong(REVISION, previous.revision + 1).apply()
    }

    /** Snapshot validation and non-suspending session state publication are one gate operation. */
    @Synchronized
    fun <T> commitIfCurrent(context: Context, started: Snapshot, block: () -> T): T? =
        if (started.permits(read(preferences(context)))) block() else null
}
