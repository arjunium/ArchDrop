package app.archdrop.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val allowed = MutableStateFlow(false)
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed.value = it
    }

    private fun canDiscover() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        allowed.value = canDiscover()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val discovery = Discovery(applicationContext)
        allowed.value = canDiscover()
        if (!allowed.value && savedInstanceState == null && Build.VERSION.SDK_INT >= 37) {
            request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                allowed.collectLatest { if (it) discovery.run() }
            }
        }
        setContent {
            val enabled by allowed.collectAsState()
            val state by discovery.state.collectAsState()
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xff78f2ca))
                else lightColorScheme(primary = Color(0xff174f51))
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    DiscoveryScreen(enabled, state) {
                        if (enabled) discovery.refresh()
                        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryScreen(enabled: Boolean, state: DiscoveryState, action: () -> Unit) {
    LazyColumn(
        modifier = Modifier.safeDrawingPadding(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(24.dp))
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primary) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text("This phone", style = MaterialTheme.typography.labelLarge)
                    Text(Build.MODEL, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text(if (enabled) state.status else "Allow local network access in Settings to find nearby devices.")
                }
            }
        }
        item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Nearby devices", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = action) { Text(if (enabled) "Refresh" else "Settings") }
            }
        }
        if (enabled && state.peers.isEmpty()) {
            item { Text("Open ArchDrop or LocalSend on another device on the same Wi-Fi.") }
        }
        if (enabled) items(state.peers, key = { it.peer.fingerprint }) { device ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text(device.peer.alias, style = MaterialTheme.typography.titleMedium)
                    Text(device.ip, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
