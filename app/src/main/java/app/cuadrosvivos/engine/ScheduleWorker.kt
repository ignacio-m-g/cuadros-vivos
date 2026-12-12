package app.cuadrosvivos.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Store
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Cada media hora comprueba si toca aplicar alguna escena programada. */
class ScheduleWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        try {
            Scheduler.runDue(applicationContext)
        } catch (e: Exception) {
            Store.log(applicationContext, "Programación: error ${e.message}")
        }
        return Result.success()
    }
}

object Scheduler {
    private const val WORK_NAME = "cuadros-vivos-escenas"
    /** Si el móvil no estaba disponible a la hora, se sigue intentando durante este margen. */
    private const val WINDOW_MINUTES = 180

    fun ensure(ctx: Context) {
        val request = PeriodicWorkRequestBuilder<ScheduleWorker>(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    suspend fun runDue(ctx: Context) {
        Looks.load(ctx)
        Schedules.markChecked(ctx)
        val cal = Calendar.getInstance()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY

        for (s in Schedules.load(ctx)) {
            if (s.lastRun == today) continue
            if (s.days == "weekdays" && weekend) continue
            if (s.days == "weekend" && !weekend) continue
            val at = s.hour * 60 + s.minute
            if (nowMinutes < at || nowMinutes - at > WINDOW_MINUTES) continue

            val scene = Scenes.list(ctx).firstOrNull { it.id == s.sceneId } ?: continue
            val list = Assistant.scenePendings(Store.load(ctx), scene)
            if (list.isEmpty()) continue
            Store.log(ctx, "Programación: aplicando la escena «${scene.name}»")
            val result = Assistant.send(ctx, list) { }
            Store.log(ctx, "Programación «${scene.name}»: ${result.first}")
            // Solo se da por hecha si llegó a algún cuadro; si no, se reintenta en la próxima pasada.
            if (result.second.isNotEmpty()) Schedules.set(ctx, s.copy(lastRun = today))
        }
    }
}
