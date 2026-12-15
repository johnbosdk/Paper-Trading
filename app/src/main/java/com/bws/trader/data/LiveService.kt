package com.bws.trader.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bws.trader.R
import com.bws.trader.core.minuteOfDay
import com.bws.trader.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Keeps the paper trader updating every 1 second, 30 seconds, 1 minute or 5 minutes, also when the app is closed.
 * Android only allows this with a visible notification (a "foreground service").
 * Works 9:00 AM - 11:45 PM on trading days (NSE + MCX); outside those hours it just waits.
 */
class LiveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || Store.liveSec(this) <= 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val n = notification(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, n)
        if (loop == null) loop = scope.launch {
            val ctx = this@LiveService
            var lastFull = 0L
            while (isActive) {
                val sec = Store.liveSec(ctx)
                if (sec <= 0) break
                val now = Instant.now().epochSecond
                val mod = minuteOfDay(now)
                if (Market.isTradingDay(now) && mod >= 9 * 60 && mod <= 23 * 60 + 45) {
                    if (sec < 30 && now - lastFull < 30) {
                        runCatching { Runner.fastTick(ctx) }          // 1-second mode: quick price + stop check
                    } else {
                        if (Store.needsScan(ctx)) runCatching { AutoLists.scanIfDue(ctx) }
                        runCatching { Runner.runCycle(ctx) }
                        lastFull = now
                    }
                }
                // 30 s / 60 s: run a few seconds after the mark (candles close on the minute). 1 s: every second.
                val ms = sec * 1000L
                delay(ms - System.currentTimeMillis() % ms + if (sec >= 30) 3_000 else 0)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "bws_live"
        private const val NOTE_ID = 7001
        private const val ACTION_STOP = "com.bws.trader.STOP_LIVE"

        /** Start or stop the service to match the "Price updates" setting. Call while the app is open. */
        fun sync(ctx: Context) {
            val i = Intent(ctx, LiveService::class.java)
            if (Store.liveSec(ctx) > 0) runCatching { ContextCompat.startForegroundService(ctx, i) }
            else runCatching { ctx.startService(i.setAction(ACTION_STOP)) }
        }

        private fun notification(ctx: Context): Notification {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.getSystemService(NotificationManager::class.java)
                    .createNotificationChannel(NotificationChannel(CHANNEL, "Live price updates", NotificationManager.IMPORTANCE_MIN))
            }
            val pi = PendingIntent.getActivity(
                ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val sec = Store.liveSec(ctx)
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("BWS Trader live")
                .setContentText("Paper trading · updating every ${when (sec) { 1 -> "second"; 30 -> "30 seconds"; 300 -> "5 minutes"; else -> "minute" }}")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setContentIntent(pi)
                .build()
        }
    }
}
