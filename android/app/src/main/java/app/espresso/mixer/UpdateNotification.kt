package app.espresso.mixer

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlin.math.roundToInt

internal const val OPEN_UPDATES = "app.espresso.mixer.action.OPEN_UPDATES"
private const val CHANNEL = "apk-download"
private const val PROGRESS_ID = 490
private const val READY_ID = 491
private const val SESSION = "session"

internal class UpdateNotification(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private val session = System.nanoTime()

    private fun canNotify(): Boolean = manager.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    private fun createChannel() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Descargas de actualizaciones", NotificationManager.IMPORTANCE_LOW))
    }

    fun progress(fraction: Float?, verifying: Boolean = false) {
        if (!canNotify() || dismissedSession == session) return
        createChannel()
        val percent = fraction?.let { (it.coerceIn(0f, 1f) * 100).roundToInt() }
        val title = if (verifying) "Verificando actualización" else "Descargando Espresso"
        val builder = builder(title)
            .setOngoing(true)
            .setDeleteIntent(PendingIntent.getBroadcast(context, PROGRESS_ID,
                Intent(context, UpdateNotificationDismissed::class.java).putExtra(SESSION, session),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (Build.VERSION.SDK_INT >= 36) {
            builder.setStyle(NotificationCompat.ProgressStyle()
                .setProgress(percent ?: 0)
                .setProgressIndeterminate(percent == null))
                .setRequestPromotedOngoing(true)
            percent?.let { builder.setShortCriticalText("$it%") }
        } else {
            builder.setProgress(100, percent ?: 0, percent == null)
        }
        manager.notify(PROGRESS_ID, builder.build())
    }

    fun finish() { manager.cancel(PROGRESS_ID) }

    fun ready() {
        if (!canNotify()) return
        createChannel()
        manager.notify(READY_ID, builder("Actualización lista para instalar")
            .setContentText("Toca para volver a Espresso.")
            .setAutoCancel(true).build())
    }

    fun clearReady() { manager.cancel(READY_ID) }

    private fun builder(title: String) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_update_coffee)
        .setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(context, PROGRESS_ID,
            Intent(context, MainActivity::class.java).setAction(OPEN_UPDATES)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .setOnlyAlertOnce(true)
        .setShowWhen(false)

    companion object {
        @Volatile private var dismissedSession: Long = 0
        fun dismiss(session: Long) { dismissedSession = session }
    }
}

class UpdateNotificationDismissed : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UpdateNotification.dismiss(intent.getLongExtra(SESSION, 0))
    }
}
