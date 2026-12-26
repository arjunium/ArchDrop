package app.archdrop.android

import android.app.*
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.*

class SendService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sender: Sender? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        val outgoing = (application as ArchDrop).outgoing
        val task = outgoing.task
        if (task == null || task.id != intent.getStringExtra("id")) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("receive", "Transfers", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "receive")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Sending to ${task.device.peer.alias}")
            .setContentText("Open ArchDrop for progress or to cancel.")
            .setContentIntent(open).setOngoing(true).build()
        startForeground(2, notification)
        sender = task.sender
        scope.launch {
            try { outgoing.run(task) } finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() {
        sender?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
