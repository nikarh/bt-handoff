package dev.nikarh.bthandoff.ui

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.service.HandoffService

/** The picker: this phone's movable devices, where each is now, and "Move here". Opened by the tile. */
class PickerActivity : ComponentActivity() {
    private var pending: String? = null

    private val enableBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val mac = pending
            pending = null
            if (r.resultCode == RESULT_OK && mac != null) HandoffService.agent.value?.take(mac)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        edgeToEdge()
        super.onCreate(savedInstanceState)
        HandoffService.start(this)
        setContent {
            AppTheme {
                Picker(
                    onClose = ::finish,
                    onSettings = {
                        startActivity(Intent(this, SettingsActivity::class.java))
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
        if (Demo.move(mac)) return
        if (!HandoffService.status.value.bluetooth) {
            pending = mac
            enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } else {
            HandoffService.agent.value?.take(mac)
        }
    }
}

private const val VISIBLE_ROWS = 5

@Composable
private fun Picker(
    onClose: () -> Unit,
    onSettings: () -> Unit,
    onMove: (String) -> Unit,
) {
    val l = listing()
    val list = rememberLazyListState()
    val devices = rememberShownOrder(l.movable, list)
    val row = deviceRowHeight()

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
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            // The surface runs under the navigation bar; its content stays above it.
            Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 8.dp)) {
                Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .width(32.dp)
                            .height(4.dp)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(2.dp)),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(64.dp).padding(start = 24.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Move a device here",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onSettings) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                    }
                }
                // Always the height of five rows, whatever there is to show, so nothing above it moves.
                Box(Modifier.fillMaxWidth().height(row * VISIBLE_ROWS)) {
                    when {
                        !l.running -> {
                            Text(
                                controlNote(l),
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        devices.isEmpty() -> {
                            NoDevices(l.tier, Modifier.fillMaxSize())
                        }

                        else -> {
                            LazyColumn(Modifier.fillMaxSize(), state = list) {
                                items(devices, key = { it.device.mac }) { d ->
                                    DeviceRow(
                                        d,
                                        onMove = { onMove(d.device.mac) },
                                        horizontalPadding = 24.dp,
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    if (l.running) controlNote(l) else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}
