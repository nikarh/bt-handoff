package dev.nikarh.bthandoff.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import dev.nikarh.bthandoff.proto.Pairing
import dev.nikarh.bthandoff.service.HandoffService

/** Settings: this phone's name, the household key, the relay; and what the app can do here. */
class MainActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)

    /** A scanned text given by a test over adb, in debug builds only (see docs/testing.md). */
    private var injected by mutableStateOf<String?>(null)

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
        inject(intent)
        setContent {
            AppTheme {
                Settings(
                    store = store,
                    permitted = permitted,
                    onGrant = { requestPermissions.launch(permissions()) },
                    onSaved = { HandoffService.start(this, restart = true) },
                    onPicker = { startActivity(Intent(this, PickerActivity::class.java)) },
                    clipboard = getSystemService(ClipboardManager::class.java),
                    injected = injected,
                    consumeInjected = { injected = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        inject(intent)
    }

    private fun inject(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        intent?.getStringExtra(EXTRA_SCANNED)?.let { injected = it }
    }

    override fun onResume() {
        super.onResume()
        permitted = HandoffService.permitted(this)
    }

    private companion object {
        const val EXTRA_SCANNED = "dev.nikarh.bthandoff.SCANNED"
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
    injected: String?,
    consumeInjected: () -> Unit,
) {
    val status by HandoffService.status.collectAsStateWithLifecycle()
    var saved by remember { mutableStateOf(Triple(store.name, store.key, store.relay)) }
    var name by remember { mutableStateOf(saved.first) }
    var key by remember { mutableStateOf(saved.second) }
    var relay by remember { mutableStateOf(saved.third) }
    val keyValid = key.isEmpty() || Household.parseKey(key) != null
    val relayValid = relay.isEmpty() || relay.startsWith("https://") || relay.startsWith("http://")
    val changed = Triple(name, key, relay) != saved
    var useRoot by remember { mutableStateOf(store.useRoot) }
    var scanning by remember { mutableStateOf(false) }
    var replaceWith by remember { mutableStateOf<ByteArray?>(null) }
    var joinSecret by remember { mutableStateOf<ByteArray?>(null) }
    var showQr by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }

    fun saveKey(k: ByteArray) {
        store.key = Household.formatKey(k)
        saved = Triple(saved.first, store.key, saved.third)
        key = store.key
        onSaved()
        info = "Key saved: this phone is in the household now"
    }

    fun scanned(text: String) {
        scanning = false
        when (val code = Pairing.parse(text)) {
            is Pairing.Code.Key -> {
                val current = Household.parseKey(store.key)
                when {
                    current == null -> saveKey(code.key)
                    current.contentEquals(code.key) -> info = "This phone already has that key"
                    else -> replaceWith = code.key
                }
            }

            is Pairing.Code.Join -> {
                if (store.household() == null) {
                    info = "Scan or set the household key first: there's nothing to hand over yet"
                } else {
                    joinSecret = code.secret
                }
            }

            null -> {
                info = "Not a BT handoff code"
            }
        }
    }

    LaunchedEffect(injected) {
        injected?.let {
            consumeInjected()
            scanned(it)
        }
    }

    if (scanning) {
        ScanScreen(found = ::scanned, cancel = { scanning = false })
        return
    }
    replaceWith?.let { k ->
        AlertDialog(
            onDismissRequest = { replaceWith = null },
            title = { Text("Replace the household key?") },
            text = {
                Text(
                    "This phone has a different key. With the new one it joins the household that code is from, and leaves the one it is in now.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    replaceWith = null
                    saveKey(k)
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = { replaceWith = null }) { Text("Keep") } },
        )
    }
    joinSecret?.let { secret ->
        val k = Household.parseKey(store.key)
        if (k != null) JoinDialog(k, secret, close = { joinSecret = null })
    }
    if (showQr) {
        Household.parseKey(store.key)?.let { KeyQrDialog(Pairing.keyCode(it), close = { showQr = false }) }
    }
    info?.let { msg ->
        AlertDialog(
            onDismissRequest = { info = null },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { info = null }) { Text("OK") } },
        )
    }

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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scanning = true }) { Text("Scan QR") }
                OutlinedButton(onClick = { showQr = true }, enabled = Household.parseKey(saved.second) != null) { Text("Show QR") }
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

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use root")
                    Text(
                        "Moves gamepads and keyboards too. Asks for root access (su).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = useRoot, onCheckedChange = {
                    useRoot = it
                    store.useRoot = it
                    onSaved()
                })
            }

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
