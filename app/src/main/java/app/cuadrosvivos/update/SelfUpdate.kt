package app.cuadrosvivos.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import app.cuadrosvivos.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class UpdateInfo(val build: Int, val url: String)

/**
 * Actualización desde la propia app: consulta la última compilación publicada en GitHub,
 * descarga el APK y lo instala encima. Solo para la fase de pruebas (fuera de Google Play).
 */
object SelfUpdate {
    const val DEFAULT_RELEASE_URL = "https://api.github.com/repos/ignacio-m-g/cuadros-vivos/releases/tags/poc"

    /** Dirección de la publicación. Solo se cambia en las pruebas, para usar un servidor simulado. */
    @Volatile
    var releaseUrl: String = DEFAULT_RELEASE_URL

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun installedBuild(ctx: Context): Long {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info)
    }

    /** Devuelve la compilación publicada si es más nueva que la instalada. */
    suspend fun check(ctx: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(releaseUrl).header("Accept", "application/vnd.github+json").build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string()
                if (!resp.isSuccessful || text == null) {
                    null
                } else {
                    val json = JSONObject(text)
                    val build = json.optString("body").trim().toIntOrNull()
                    val url = json.optJSONArray("assets")?.optJSONObject(0)?.optString("browser_download_url")
                    if (build != null && !url.isNullOrBlank() && build > installedBuild(ctx)) {
                        UpdateInfo(build, url)
                    } else {
                        null
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun install(ctx: Context, info: UpdateInfo): String = withContext(Dispatchers.IO) {
        try {
            val apk = File(ctx.cacheDir, "update.apk")
            http.newCall(Request.Builder().url(info.url).build()).execute().use { resp ->
                val body = resp.body
                if (!resp.isSuccessful || body == null) throw IllegalStateException("descarga ${resp.code}")
                body.byteStream().use { input -> apk.outputStream().use { input.copyTo(it) } }
            }

            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                // Tras la primera actualización hecha desde la app, Android puede instalar las siguientes sin preguntar.
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(ctx, sessionId, intent, flags)
            session.commit(pending.intentSender)
            session.close()
            Store.log(ctx, "Actualización a la compilación ${info.build} enviada al instalador")
            "Instalando la compilación ${info.build}… la app se cerrará; vuelve a abrirla."
        } catch (e: Exception) {
            Store.log(ctx, "Actualización fallida: ${e.message}")
            "Error al actualizar: ${e.message}"
        }
    }
}

/** Recibe el resultado del instalador; si Android pide confirmación, abre su diálogo. */
class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirm)
                } catch (e: Exception) {
                    Store.log(context, "No se pudo abrir la confirmación de instalación: ${e.message}")
                }
            }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            Store.log(context, "Instalador: estado $status ($message)")
        }
    }
}
