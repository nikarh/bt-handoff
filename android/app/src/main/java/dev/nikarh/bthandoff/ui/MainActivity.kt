package dev.nikarh.bthandoff.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.proto.Household
import dev.nikarh.bthandoff.service.HandoffService

/** Settings: this phone's name, the household key, the relay; and what the app can do here. */
class MainActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permitted = HandoffService.permitted(this)
            HandoffService.start(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = Store(this)
        permitted = HandoffService.permitted(this)
        HandoffService.start(this)
        setContent {
            AppTheme {
                Settings(
                    store = store,
                    permitted = permitted,
                    onGrant = { requestPermissions.launch(permissions()) },
                    onSaved = { HandoffService.start(this, restart = true) },
                    onPicker = { startActivity(Intent(this, PickerActivity::class.java)) },
                    clipboard = getSystemService(ClipboardManager::class.java),
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permitted = HandoffService.permitted(this)
    }

    private fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            HandoffService.PERMISSIONS + Manifest.permission.POST_NOTIFICATIONS
        } else {
            HandoffService.PERMISSIONS
        }
}

@Composable
private fun Settings(
    store: Store,
    permitted: Boolean,
    onGrant: () -> Unit,
    onSaved: () -> Unit,
    onPicker: () -> Unit,
    clipboard: ClipboardManager?,
) {
    val status by HandoffService.status.collectAsStateWithLifecycle()
    var saved by remember { mutableStateOf(Triple(store.name, store.key, store.relay)) }
    var name by remember { mutableStateOf(saved.first) }
    var key by remember { mutableStateOf(saved.second) }
    var relay by remember { mutableStateOf(saved.third) }
    val keyValid = key.isEmpty() || Household.parseKey(key) != null
    val relayValid = relay.isEmpty() || relay.startsWith("https://") || relay.startsWith("http://")
    val changed = Triple(name, key, relay) != saved

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("BT handoff", style = MaterialTheme.typography.headlineSmall)

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("This phone's name") },
                supportingText = { Text("Shown on your other devices") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = key,
                onValueChange = { key = it.trim() },
                label = { Text("Household key") },
                supportingText = {
                    Text(if (keyValid) "Same on all your devices" else "Not a valid key")
                },
                isError = !keyValid,
                singleLine = true,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                // A secret: shown as dots; Copy and Paste carry it.
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    clipboard
                        ?.primaryClip
                        ?.getItemAt(0)
                        ?.text
                        ?.let { key = it.toString().trim() }
                }) { Text("Paste") }
                OutlinedButton(
                    onClick = { clipboard?.setPrimaryClip(ClipData.newPlainText("Household key", key)) },
                    enabled = key.isNotEmpty(),
                ) { Text("Copy") }
                OutlinedButton(onClick = { key = Household.generateKey() }, enabled = key.isEmpty()) { Text("Generate") }
            }

            OutlinedTextField(
                value = relay,
                onValueChange = { relay = it.trim() },
                label = { Text("Relay (optional)") },
                supportingText = { Text("An ntfy server, such as https://ntfy.sh; empty: off") },
                isError = !relayValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    store.name = name
                    store.key = key
                    store.relay = relay
                    saved = Triple(store.name, store.key, store.relay)
                    name = saved.first
                    relay = saved.third
                    onSaved()
                },
                enabled = changed && keyValid && relayValid,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Line("Service", if (status.running) "running" else status.note.ifEmpty { "not running" })
                    Line(
                        "Control",
                        when (status.tier) {
                            "root" -> "root: every device"
                            "app" -> "app: audio devices only"
                            else -> "—"
                        },
                    )
                    Line("Bluetooth", if (status.bluetooth) "on" else "off")
                    Line("Sender id", Household.idHex(store.sender))
                }
            }

            Button(onClick = onGrant, enabled = !permitted, modifier = Modifier.fillMaxWidth()) {
                Text(if (permitted) "Permissions granted" else "Grant Bluetooth permissions")
            }
            OutlinedButton(onClick = onPicker, modifier = Modifier.fillMaxWidth()) { Text("Open the picker") }
        }
    }
}

@Composable
private fun Line(
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(0.35f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.weight(0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
