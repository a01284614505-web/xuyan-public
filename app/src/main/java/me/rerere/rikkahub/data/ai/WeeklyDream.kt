package me.rerere.rikkahub.data.ai

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import org.koin.core.context.GlobalContext

/** Local consent is separate from exported conversations. The worker UUID is the grant. */
class WeeklyDream(context: Context) {
    private val prefs = context.getSharedPreferences("weekly_dream", Context.MODE_PRIVATE)
    private val work by lazy { WorkManager.getInstance(context) }
    fun active(id: Uuid) = prefs.contains("$id")
    fun status(id: Uuid) = prefs.getString("$id.status", null).orEmpty()
    fun matches(id: Uuid, grant: String) = prefs.getString("$id", null) == grant

    fun start(id: Uuid, route: String) {
        val job = PeriodicWorkRequestBuilder<WeeklyDreamWorker>(7, TimeUnit.DAYS)
            .setInitialDelay(7, TimeUnit.DAYS)
            .setInputData(workDataOf("chat" to id.toString(), "route" to route)).build()
        check(prefs.edit().putString("$id", job.id.toString()).putString("$id.status", "等待下周整理").commit())
        try {
            work.enqueueUniquePeriodicWork("dream-$id", ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, job).result.get()
        } catch (e: Exception) {
            stop(id)
            throw e
        }
    }

    fun stop(id: Uuid) {
        if (!active(id)) return
        check(prefs.edit().remove("$id").remove("$id.status").commit())
        work.cancelUniqueWork("dream-$id")
    }

    internal fun select(id: Uuid, pending: List<String>, eligible: List<String>): WeeklyTurnSelection =
        selectWeeklyTurns(
            pending, eligible,
            legacyClaimed = { prefs.contains("$id.$it") },
            turnClaimed = { prefs.contains("$id.turn.$it") },
        )

    // Atomically reserve every outbound turn before transport. Never replay an uncertain request.
    @Synchronized fun claim(id: Uuid, grant: String, turns: List<String>): Boolean {
        if (!matches(id, grant) || turns.isEmpty() || turns.any { prefs.contains("$id.turn.$it") }) return false
        val edit = prefs.edit()
        turns.forEach { edit.putBoolean("$id.turn.$it", true) }
        return edit.putString("$id.status", "已提交批次，不自动重试").commit()
    }

    fun report(id: Uuid, grant: String, text: String) {
        if (matches(id, grant)) prefs.edit().putString("$id.status", text).apply()
    }
}

class WeeklyDreamWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val chat = Uuid.parse(inputData.getString("chat") ?: return Result.failure())
        val grant = id.toString()
        val koin = GlobalContext.get()
        val plan = koin.get<WeeklyDream>()
        if (!plan.matches(chat, grant)) return Result.success()
        val status = try {
            koin.get<MemoryConsolidator>().weekly(chat, grant, inputData.getString("route").orEmpty())
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            "未完成，请检查记忆授权与专用模型。已发批次不重试。"
        }
        plan.report(chat, grant, status)
        return Result.success()
    }
}
