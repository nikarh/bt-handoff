package dev.nikarh.bthandoff.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.service.HandoffService

/** The devices this phone can move, where each is, and "Move here"; settings behind the gear. */
class MainActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)
    private var hasKey by mutableStateOf(false)
    private var pending: String? = null

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permitted = HandoffService.permitted(this)
            HandoffService.start(this)
        }

    private val enableBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val mac = pending
            pending = null
            if (r.resultCode == RESULT_OK && mac != null) HandoffService.agent.value?.take(mac)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        edgeToEdge()
        super.onCreate(savedInstanceState)
        Demo.handle(this, intent)
        HandoffService.start(this)
        setContent {
            AppTheme {
                Home(
                    permitted = permitted,
                    hasKey = hasKey,
                    onGrant = { requestPermissions.launch(permissionsToAsk()) },
                    onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                    onMove = ::move,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Demo.handle(this, intent)
    }

    override fun onStart() {
        super.onStart()
        permitted = HandoffService.permitted(this)
        hasKey = Store(this).household() != null
    }

    private fun move(mac: String) {
        if (Demo.move(mac)) return
        if (!HandoffService.status.value.bluetooth) {
            pending = mac
            enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            HandoffService.agent.value?.take(mac)
        }
    }
}

/** The runtime permissions the app asks for: Bluetooth, and notifications where they are one. */
fun permissionsToAsk(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        HandoffService.PERMISSIONS + Manifest.permission.POST_NOTIFICATIONS
    } else {
        HandoffService.PERMISSIONS
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(
    permitted: Boolean,
    hasKey: Boolean,
    onGrant: () -> Unit,
    onSettings: () -> Unit,
    onMove: (String) -> Unit,
) {
    val l = listing()
    val list = rememberLazyListState()
    val devices = rememberShownOrder(l.movable, list)
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("BT handoff") },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
        ) {
            when {
                l.demo -> {}

                !permitted -> {
                    item(key = "setup") {
                        SetupCard(
                            icon = R.drawable.ic_bluetooth,
                            title = "Allow Bluetooth access",
                            text = "To see your devices, move them here, and find your other hosts nearby.",
                            action = "Allow",
                            onAction = onGrant,
                        )
                    }
                }

                !hasKey -> {
                    item(key = "setup") {
                        SetupCard(
                            icon = R.drawable.ic_key,
                            title = "Join your household",
                            text = "Scan the code of a host you have, or paste its key. Your hosts move devices only among themselves.",
                            action = "Set up",
                            onAction = onSettings,
                        )
                    }
                }
            }
            if (l.running && permitted && devices.isEmpty()) {
                item(key = "empty") { NoDevices(l.tier, Modifier.fillParentMaxHeight(0.75f).fillMaxWidth()) }
            } else {
                items(devices, key = { it.device.mac }) { d ->
                    DeviceRow(d, onMove = { onMove(d.device.mac) }, modifier = Modifier.animateItem())
                }
            }
            if (controlNote(l).isNotEmpty() && (devices.isNotEmpty() || (!l.running && permitted && hasKey))) {
                item(key = "note") {
                    Text(
                        controlNote(l),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupCard(
    icon: Int,
    title: String,
    text: String,
    action: String,
    onAction: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 40.dp))
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Button(onClick = onAction) { Text(action) }
            }
        }
    }
}
