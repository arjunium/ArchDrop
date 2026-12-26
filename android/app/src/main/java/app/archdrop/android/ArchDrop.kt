package app.archdrop.android

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class ArchDrop : Application() {
    val visible = MutableStateFlow(false)
    val outgoing by lazy { Outgoing(this) }
    val receiver = Receiver { visible.value && outgoing.progress.value == null }
    val discovery by lazy { Discovery(this, receiver) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            // Keep the same HTTPS listener through rotation, the folder picker and active uploads.
            combine(visible, receiver.transfer, outgoing.progress) { shown, transfer, send ->
                shown || transfer != null || send != null
            }
                .distinctUntilChanged()
                .transformLatest { running ->
                    if (!running) delay(1500) // Let the final HTTP response flush.
                    emit(running)
                }
                .distinctUntilChanged()
                .collectLatest { if (it) discovery.run() }
        }
        scope.launch {
            receiver.transfer.map { it != null }.distinctUntilChanged().collectLatest { active ->
                while (active) {
                    delay(1000)
                    receiver.expire()
                }
            }
        }
    }
}
