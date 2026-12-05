package moe.rukamori.archivetune.updates

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import moe.rukamori.archivetune.R
import moe.rukamori.archivetune.utils.AppUpdateInstaller
import java.io.File

internal class EspressoUpdateService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager by lazy { requireNotNull(getSystemService(NotificationManager::class.java)) }
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) return START_NOT_STICKY
        val task = transfer
        if (task == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Actualizaciones de Espresso",
            NotificationManager.IMPORTANCE_DEFAULT))
        try {
            startForeground(PROGRESS_ID, progressNotification(null))
        } catch (error: RuntimeException) {
            task.result.completeExceptionally(error)
            transfer = null
            stopSelf(startId)
            return START_NOT_STICKY
        }
        job = scope.launch {
            try {
                val apk = AppUpdateInstaller.download(applicationContext, task.url) { progress ->
                    task.progress.value = progress
                    val percent = progress.totalBytes.takeIf { it > 0 }?.let {
                        (progress.downloadedBytes * 100 / it).toInt().coerceIn(0, 100)
                    }
                    manager.notify(PROGRESS_ID, progressNotification(percent))
                }
                try {
                    withContext(Dispatchers.IO) { verifyApk(apk) }
                } catch (error: Exception) {
                    apk.delete()
                    throw error
                }
                val installer = AppUpdateInstaller.createInstallIntent(this@EspressoUpdateService, apk)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val install = PendingIntent.getActivity(this@EspressoUpdateService, READY_ID, installer,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                manager.notify(READY_ID, notification("Actualización lista para instalar")
                    .setContentIntent(install).setAutoCancel(true).build())
                task.result.complete(apk)
            } catch (error: Exception) {
                task.result.completeExceptionally(error)
                if (error is CancellationException) throw error
                manager.notify(READY_ID, notification("No se pudo descargar la actualización")
                    .setAutoCancel(true).build())
            } finally {
                transfer = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(apk: File) {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = packageManager.getPackageInfo(packageName, flag)
        val candidate = checkNotNull(packageManager.getPackageArchiveInfo(apk.path, flag))
        fun PackageInfo.version() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
        fun PackageInfo.certificates() = (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures)
            .orEmpty().map { it.toCharsString() }.toSet()
        check(candidate.packageName == packageName && candidate.version() > installed.version() &&
            candidate.certificates().isNotEmpty() && candidate.certificates() == installed.certificates())
    }

    private fun notification(title: String): NotificationCompat.Builder =
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.espresso_update_coffee)
            .setContentTitle(title).setOnlyAlertOnce(true).setShowWhen(false)

    private fun progressNotification(percent: Int?) = notification("Descargando Espresso")
        .setOngoing(true)
        .setContentText(percent?.let { "$it%" })
        .apply {
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                setContentIntent(PendingIntent.getActivity(this@EspressoUpdateService, PROGRESS_ID, it,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            if (Build.VERSION.SDK_INT >= 36) {
                setStyle(NotificationCompat.ProgressStyle().setProgress(percent ?: 0)
                    .setProgressIndeterminate(percent == null))
                setRequestPromotedOngoing(true)
            } else setProgress(100, percent ?: 0, percent == null)
        }.build()

    private class Transfer(val url: String) {
        val progress = MutableStateFlow<AppUpdateInstaller.Progress?>(null)
        val result = CompletableDeferred<File>()
    }

    companion object {
        private const val CHANNEL = "espresso-updates"
        private const val PROGRESS_ID = 490
        private const val READY_ID = 491
        private var transfer: Transfer? = null

        suspend fun download(context: Context, url: String, onProgress: (AppUpdateInstaller.Progress) -> Unit): File =
            withContext(Dispatchers.Main.immediate) {
                require(url.startsWith("https://github.com/ViolettaXeon/espresso/releases/download/"))
                val active = transfer?.also { check(it.url == url) } ?: Transfer(url).also {
                    transfer = it
                    try {
                        ContextCompat.startForegroundService(context, Intent(context, EspressoUpdateService::class.java))
                    } catch (error: Exception) {
                        transfer = null
                        throw error
                    }
                }
                val observer = launch { active.progress.collect { it?.let(onProgress) } }
                try { active.result.await() } finally { observer.cancel() }
            }
    }
}
