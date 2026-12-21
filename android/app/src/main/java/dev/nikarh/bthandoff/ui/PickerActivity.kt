package dev.nikarh.bthandoff.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.core.DeviceState
import dev.nikarh.bthandoff.core.Kind
import dev.nikarh.bthandoff.core.Where
import dev.nikarh.bthandoff.service.HandoffService
import kotlinx.coroutines.flow.MutableStateFlow

/** The picker: this phone's paired devices, where each is now, and "Move here". Opened by the tile. */
class PickerActivity : ComponentActivity() {
    private var pending: String? = null

    private val enableBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val mac = pending
            pending = null
            if (r.resultCode == RESULT_OK && mac != null) HandoffService.agent.value?.take(mac)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        HandoffService.start(this)
        setContent {
            AppTheme {
                Picker(
                    onClose = ::finish,
                    onSettings = {
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
                    },
                    onMove = ::move,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        HandoffService.agent.value?.where()
    }

    private fun move(mac: String) {
        if (!HandoffService.status.value.bluetooth) {
            pending = mac
            enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            HandoffService.agent.value?.take(mac)
        }
    }
}

private val ROW = 64.dp
private const val VISIBLE_ROWS = 5

@Composable
private fun Picker(
    onClose: () -> Unit,
    onSettings: () -> Unit,
    onMove: (String) -> Unit,
) {
    val agent by HandoffService.agent.collectAsStateWithLifecycle()
    val status by HandoffService.status.collectAsStateWithLifecycle()
    val empty = remember { MutableStateFlow(emptyList<DeviceState>()) }
    val devices by (agent?.state ?: empty).collectAsState()
    LaunchedEffect(agent) { agent?.where() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
    ) {
        Surface(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            tonalElevation = 2.dp,
        ) {
            Column(
                Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
            ) {
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Move a device here", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onSettings) { Text("Settings") }
                }
                // Always the height of five rows, whatever there is to show, so nothing below moves.
                Box(Modifier.fillMaxWidth().height(ROW * VISIBLE_ROWS)) {
                    val a = agent
                    if (a == null) {
                        Text(
                            status.note.ifEmpty { "Starting…" },
                            modifier = Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (devices.isEmpty()) {
                        Text(
                            "No paired headphones, speakers or gamepads",
                            modifier = Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(devices, key = { it.device.mac }) { d ->
                                DeviceRow(d, canInput = status.tier == "root", onMove = { onMove(d.device.mac) })
                            }
                        }
                    }
                }
                Text(
                    footer(status),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        }
    }
}

private fun footer(s: HandoffService.Status): String =
    when {
        !s.running -> s.note.ifEmpty { "Not running" }
        !s.bluetooth -> "Bluetooth is off: it is turned on when you move a device here"
        s.tier == "root" -> "Control: root, every device"
        else -> "Control: app, headphones and speakers (gamepads need root)"
    }

@Composable
private fun DeviceRow(
    d: DeviceState,
    canInput: Boolean,
    onMove: () -> Unit,
) {
    val input = d.device.kind == Kind.INPUT
    val status =
        when {
            d.moving -> "Moving here…"
            d.where == Where.Here -> "Connected here"
            d.where is Where.On -> "On ${d.where.host}"
            else -> "Not connected"
        }
    Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(if (input) R.drawable.ic_gamepad else R.drawable.ic_headset),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(d.device.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(
                status,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        // A fixed box: the button, its disabled form and the progress take the same place.
        Box(Modifier.width(124.dp).height(40.dp), contentAlignment = Alignment.Center) {
            if (d.moving) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            } else {
                FilledTonalButton(
                    onClick = onMove,
                    enabled = d.where != Where.Here && (!input || canInput),
                    modifier = Modifier.fillMaxSize(),
                ) { Text(if (d.where == Where.Here) "Here" else "Move here", maxLines = 1) }
            }
        }
    }
}
