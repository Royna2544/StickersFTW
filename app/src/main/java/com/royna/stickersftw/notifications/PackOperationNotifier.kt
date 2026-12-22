package com.royna.stickersftw.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.royna.stickersftw.MainActivity
import com.royna.stickersftw.R

/** Progress belongs to the foreground service. Results use a separate tag
 * so dismissing one can never cancel a new operation on the same pack. */
object PackOperationNotifier {
    private const val CHANNEL_ID = "pack_operations"
    private const val RESULT_TAG = "pack_operation_result"

    fun ensureChannel(context: Context, createIfMissing: Boolean = true) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val name = context.getString(R.string.notification_channel_pack_operations)
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing == null && !createIfMissing) return
        if (existing?.name == name) return
        // Re-registering the same ID updates its name after a language change.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                name,
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    /** The foreground service's own notification. Returned rather than
     * posted, because a foreground service updates its notification by
     * re-calling startForeground with it -- posting separately would leave
     * the service holding a frozen copy. */
    fun buildProgress(context: Context, packId: String, packTitle: String, stage: String, fraction: Float): Notification =
        baseBuilder(context, packId, packTitle)
            .setContentText(stage)
            .setProgress(100, (fraction * 100).toInt().coerceIn(0, 100), false)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()

    fun idFor(packId: String): Int = notificationId(packId)

    /** Clears a notification whose operation is no longer running. Needed
     * because a process that dies mid-operation never reaches
     * stopForeground, leaving an ongoing notification with nothing behind
     * it. */
    fun cancel(context: Context, packId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(packId))
    }

    fun dismissResult(context: Context, packId: String) {
        NotificationManagerCompat.from(context).cancel(RESULT_TAG, notificationId(packId))
    }

    /** The process may have died or finished several packs while the user
     * was away. Android still knows about all the outstanding results. */
    fun dismissResults(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (notice in manager.activeNotifications) {
            if (notice.tag == RESULT_TAG) manager.cancel(RESULT_TAG, notice.id)
        }
    }

    fun showSuccess(context: Context, packId: String, packTitle: String, message: String) {
        post(context, packId, baseBuilder(context, packId, packTitle)
            .setContentText(message)
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build())
    }

    fun showFailure(context: Context, packId: String, packTitle: String, message: String) {
        post(context, packId, baseBuilder(context, packId, packTitle)
            .setContentText(message)
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build())
    }

    private fun baseBuilder(context: Context, packId: String, packTitle: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(packTitle)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent(context, packId))

    private fun contentIntent(context: Context, packId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_PACK_ID, packId)
        }
        return PendingIntent.getActivity(
            context,
            notificationId(packId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notificationId(packId: String): Int = packId.hashCode()

    private fun post(context: Context, packId: String, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        NotificationManagerCompat.from(context).notify(RESULT_TAG, notificationId(packId), notification)
    }
}
