package ru.greenmain.chat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

object Notify {
    private const val CH_RUNNING = "running"
    private const val CH_REPLY = "reply"
    const val ID_RUNNING = 1

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val running = NotificationChannel(CH_RUNNING, "Модель отвечает", NotificationManager.IMPORTANCE_LOW)
        running.description = "Показывается, пока модель пишет ответ"
        val reply = NotificationChannel(CH_REPLY, "Готовые ответы", NotificationManager.IMPORTANCE_DEFAULT)
        reply.description = "Сообщает, что ответ модели готов"
        nm.createNotificationChannel(running)
        nm.createNotificationChannel(reply)
    }

    private fun openIntent(ctx: Context, chatId: String?, requestCode: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (chatId != null) putExtra("chatId", chatId)
        }
        return PendingIntent.getActivity(
            ctx,
            requestCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun running(ctx: Context): Notification =
        NotificationCompat.Builder(ctx, CH_RUNNING)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("GreenMain")
            .setContentText("Модель отвечает…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setContentIntent(openIntent(ctx, null, 0))
            .build()

    @SuppressLint("MissingPermission")
    fun done(ctx: Context, chatId: String, title: String, text: String) {
        ensureChannels(ctx)
        val n = NotificationCompat.Builder(ctx, CH_REPLY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text.take(200))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(600)))
            .setContentIntent(openIntent(ctx, chatId, chatId.hashCode()))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(chatId.hashCode(), n)
        } catch (e: SecurityException) {
            // уведомления запрещены пользователем
        }
    }
}

/** Держит приложение живым, пока модель пишет ответ в фоне. */
class ChatService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notify.ensureChannels(this)
        ServiceCompat.startForeground(
            this,
            Notify.ID_RUNNING,
            Notify.running(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        started = true
        if (stopRequested) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        started = false
        super.onDestroy()
    }

    companion object {
        @Volatile private var started = false
        @Volatile private var stopRequested = false

        fun start(ctx: Context) {
            stopRequested = false
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ChatService::class.java))
            } catch (e: Exception) {
                // не удалось запустить фоновую службу — ответ всё равно придёт, пока приложение открыто
            }
        }

        fun stop(ctx: Context) {
            stopRequested = true
            if (started) ctx.stopService(Intent(ctx, ChatService::class.java))
        }
    }
}
