package app.archdrop.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class ReceiveService : Service() {
    private val receiver get() = (application as ArchDrop).receiver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var activeId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        val id = requireNotNull(intent.getStringExtra("id"))
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("receive", "Transfers", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "receive")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Receiving files")
            .setContentText("Open ArchDrop for progress or to cancel.")
            .setContentIntent(open).setOngoing(true).build()
        startForeground(1, notification)
        if (receiver.accept(id, Downloads(contentResolver, intent.data)) || receiver.transfer.value?.id == id) {
            activeId = id
            scope.launch {
                receiver.transfer.first { it?.id != id }
                stopSelf(startId)
            }
        } else if (receiver.transfer.value?.accepted != true) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        activeId?.let { receiver.stop(it, "Transfer stopped.") }
        scope.cancel()
        super.onDestroy()
    }
}
