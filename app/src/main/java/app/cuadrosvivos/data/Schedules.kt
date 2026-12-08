package app.cuadrosvivos.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Programación de una escena: hora del día y días en que se aplica. days: all, weekdays o weekend. */
data class Schedule(
    val sceneId: String,
    val hour: Int,
    val minute: Int,
    val days: String,
    val lastRun: String = "",
) {
    val label: String
        get() {
            val time = "%02d:%02d".format(hour, minute)
            val which = when (days) {
                "weekdays" -> "de lunes a viernes"
                "weekend" -> "fines de semana"
                else -> "todos los días"
            }
            return "$time · $which"
        }
}

object Schedules {
    private const val FILE = "schedules.json"
    private const val CHECKED_FILE = "schedules_checked.txt"
    private val lock = Any()

    fun load(ctx: Context): List<Schedule> {
        synchronized(lock) {
            val f = File(ctx.filesDir, FILE)
            if (!f.exists()) return emptyList()
            return try {
                val arr = JSONArray(f.readText())
                val out = ArrayList<Schedule>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(
                        Schedule(
                            sceneId = o.getString("scene"),
                            hour = o.optInt("hour", 8),
                            minute = o.optInt("minute", 0),
                            days = o.optString("days", "all"),
                            lastRun = o.optString("lastRun"),
                        ),
                    )
                }
                out
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    private fun save(ctx: Context, list: List<Schedule>) {
        val arr = JSONArray()
        for (s in list) {
            val o = JSONObject()
            o.put("scene", s.sceneId)
            o.put("hour", s.hour)
            o.put("minute", s.minute)
            o.put("days", s.days)
            o.put("lastRun", s.lastRun)
            arr.put(o)
        }
        File(ctx.filesDir, FILE).writeText(arr.toString())
    }

    /** Momento de la última pasada en segundo plano, para poder comprobar que Android la ejecuta. */
    fun markChecked(ctx: Context) {
        try {
            File(ctx.filesDir, CHECKED_FILE).writeText(System.currentTimeMillis().toString())
        } catch (e: Exception) {
            // no crítico
        }
    }

    fun lastChecked(ctx: Context): Long {
        return try {
            File(ctx.filesDir, CHECKED_FILE).readText().trim().toLong()
        } catch (e: Exception) {
            0L
        }
    }

    /** Una programación por escena: la nueva sustituye a la anterior. */
    fun set(ctx: Context, schedule: Schedule): List<Schedule> {
        synchronized(lock) {
            val next = load(ctx).filter { it.sceneId != schedule.sceneId } + schedule
            save(ctx, next)
            return next
        }
    }

    fun remove(ctx: Context, sceneId: String): List<Schedule> {
        synchronized(lock) {
            val next = load(ctx).filter { it.sceneId != sceneId }
            save(ctx, next)
            return next
        }
    }
}
