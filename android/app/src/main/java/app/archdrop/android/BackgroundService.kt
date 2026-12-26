package app.archdrop.android

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

class BackgroundService : Service() {
    private val app get() = application as ArchDrop
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val manager by lazy { getSystemService(NotificationManager::class.java)!! }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        if (intent.action == "stop") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (app.background.value) return START_NOT_STICKY
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, BackgroundService::class.java)
            .setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        manager.createNotificationChannel(NotificationChannel("discovery", "Background discovery", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("requests", "Incoming requests", NotificationManager.IMPORTANCE_HIGH))
        startForeground(3, Notification.Builder(this, "discovery")
            .setContentTitle("archdrop is listening on Wi-Fi")
            .setContentText("Tap to open archdrop. Transfers need your approval.")
            .setSmallIcon(R.drawable.ic_archdrop).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop listening", stop).build()).build())
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel("requests").importance == NotificationManager.IMPORTANCE_NONE ||
            (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)) {
            app.receiver.message.value = "Allow notifications and local network access to listen in the background."
            stopSelf()
            return START_NOT_STICKY
        }
        app.background.value = true
        scope.launch {
            combine(app.visible, app.receiver.transfer) { visible, request ->
                request?.takeIf { !visible && !it.accepted }?.id
            }.distinctUntilChanged().collect { id ->
                if (id == null) manager.cancel(4)
                else if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                    manager.notify(4, Notification.Builder(this@BackgroundService, "requests")
                        .setContentTitle("Incoming transfer")
                        .setContentText("Open archdrop to review and accept or reject.")
                        .setSmallIcon(android.R.drawable.stat_sys_download)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setContentIntent(open).setAutoCancel(true).build())
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        app.background.value = false
        if (!app.visible.value) app.receiver.transfer.value?.takeUnless { it.accepted }?.let {
            app.receiver.stop(it.id, "Background listening stopped.")
        }
        manager.cancel(4)
        super.onDestroy()
    }
}
