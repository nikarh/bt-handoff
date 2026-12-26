package dev.nikarh.bthandoff.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.proto.Household
import dev.nikarh.bthandoff.proto.Pairing
import dev.nikarh.bthandoff.service.HandoffService
import dev.nikarh.bthandoff.service.Updater
import kotlinx.coroutines.launch
import android.provider.Settings as SystemSettings

/** Settings: this phone's name and root, the household key and its QR codes, the relay, and what runs. */
class SettingsActivity : ComponentActivity() {
    private var permitted by mutableStateOf(false)

    /** Exempt from battery optimization: some phones stop background apps that aren't. */
    private var unrestricted by mutableStateOf(false)

    /** A scanned text given by a test over adb, in debug builds only (see docs/testing.md). */
    private var injected by mutableStateOf<String?>(null)

    /** The text of a code that another app opened, such as the camera. */
    private var opened by mutableStateOf<String?>(null)

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permitted = HandoffService.permitted(this)
            HandoffService.start(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        edgeToEdge()
        super.onCreate(savedInstanceState)
        val store = Store(this)
        permitted = HandoffService.permitted(this)
        inject(intent)
        // Not again when the activity is recreated
        if (savedInstanceState == null) open(intent)
        setContent {
            AppTheme {
                Settings(
                    store = store,
                    permitted = permitted,
                    unrestricted = unrestricted,
                    onGrant = { requestPermissions.launch(permissionsToAsk()) },
                    onBattery = ::askUnrestricted,
                    restart = { HandoffService.start(this, restart = true) },
                    onBack = ::back,
                    clipboard = getSystemService(ClipboardManager::class.java),
                    injected = injected,
                    consumeInjected = { injected = null },
                    opened = opened,
                    consumeOpened = { opened = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        inject(intent)
        open(intent)
    }

    override fun onResume() {
        super.onResume()
        permitted = HandoffService.permitted(this)
        unrestricted = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true
    }

    // Asking for the exemption directly is what Google Play restricts; this app isn't on it, and a handoff that comes
    // too late is useless
    @SuppressLint("BatteryLife")
    private fun askUnrestricted() {
        startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
    }

    /** The code of a link, unless it's an old one: the recent apps start the activity with the intent it had. */
    private fun open(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let { opened = it }
    }

    /** To the app's main screen, also when a code opened settings without it. */
    private fun back() {
        if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun inject(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        intent?.getStringExtra(EXTRA_SCANNED)?.let { injected = it }
    }

    private companion object {
        const val EXTRA_SCANNED = "dev.nikarh.bthandoff.SCANNED"
    }
}

/** What is being edited in a dialog. */
private enum class Editing { NAME, KEY, RELAY }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Settings(
    store: Store,
    permitted: Boolean,
    unrestricted: Boolean,
    onGrant: () -> Unit,
    onBattery: () -> Unit,
    restart: () -> Unit,
    onBack: () -> Unit,
    clipboard: ClipboardManager?,
    injected: String?,
    consumeInjected: () -> Unit,
    opened: String?,
    consumeOpened: () -> Unit,
) {
    val status by HandoffService.status.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(store.name) }
    var key by remember { mutableStateOf(store.key) }
    var relay by remember { mutableStateOf(store.relay) }
    var useRoot by remember { mutableStateOf(store.useRoot) }
    var relayAlways by remember { mutableStateOf(store.relayAlways) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var replaceWith by remember { mutableStateOf<ByteArray?>(null) }
    var joinSecret by remember { mutableStateOf<ByteArray?>(null) }
    var confirm by remember { mutableStateOf<Pairing.Code?>(null) }
    var showQr by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    val keyBytes = Household.parseKey(key)
    val ctx = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val version = remember { Updater.version(ctx) }
    val available by Updater.available.collectAsStateWithLifecycle()
    val progress by Updater.progress.collectAsStateWithLifecycle()
    var checkUpdates by remember { mutableStateOf(store.checkUpdates) }
    var checking by remember { mutableStateOf(false) }

    fun checkNow() {
        if (checking) return
        checking = true
        coroutines.launch {
            val now = System.currentTimeMillis()
            if (Updater.check(ctx)) store.updateChecked = now
            checking = false
        }
    }

    fun saveKey(k: String) {
        store.key = k
        key = store.key
        restart()
    }

    fun join(k: ByteArray) {
        saveKey(Household.formatKey(k))
        info = "Key saved: this phone is in the household now"
    }

    /** Acts on a code. One from [outside] the app is asked about first: it may not be one the user scanned. */
    fun scanned(
        text: String,
        outside: Boolean = false,
    ) {
        scanning = false
        // It may have changed since this screen was opened
        key = store.key
        val current = Household.parseKey(key)
        when (val code = Pairing.parse(text)) {
            is Pairing.Code.Key -> {
                when {
                    current == null -> {
                        if (outside) confirm = code else join(code.key)
                    }

                    current.contentEquals(code.key) -> {
                        info = "This phone already has that key"
                    }

                    else -> {
                        replaceWith = code.key
                    }
                }
            }

            is Pairing.Code.Join -> {
                when {
                    current == null -> info = "Scan or set the household key first: there's nothing to hand over yet"
                    outside -> confirm = code
                    else -> joinSecret = code.secret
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
    LaunchedEffect(opened) {
        opened?.let {
            consumeOpened()
            editing = null
            scanned(it, outside = true)
        }
    }

    if (scanning) {
        BackHandler { scanning = false }
        ScanScreen(found = ::scanned, cancel = { scanning = false })
        return
    }

    when (editing) {
        Editing.NAME -> {
            TextDialog(
                title = "This phone's name",
                initial = name,
                help = "Shown on your other devices",
                check = { if (it.isBlank()) "A name can't be empty" else null },
                close = { editing = null },
                save = {
                    store.name = it
                    name = store.name
                    // Every host hears the new name at once; nothing else changes, so the service keeps running.
                    HandoffService.agent.value?.setName(name)
                },
            )
        }

        Editing.KEY -> {
            KeyDialog(key, clipboard, close = { editing = null }, save = ::saveKey)
        }

        Editing.RELAY -> {
            TextDialog(
                title = "Relay",
                initial = relay,
                help = "An ntfy server, for hosts out of reach of Bluetooth and the network. Empty: off.",
                placeholder = "https://ntfy.sh",
                check = { if (it.isEmpty() || it.startsWith("https://") || it.startsWith("http://")) null else "Starts with https://" },
                keyboard = KeyboardType.Uri,
                close = { editing = null },
                save = {
                    store.relay = it
                    relay = store.relay
                    restart()
                },
            )
        }

        null -> {}
    }
    replaceWith?.let { k ->
        AlertDialog(
            onDismissRequest = { replaceWith = null },
            icon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
            title = { Text("Replace the household key?") },
            text = {
                Text(
                    "This phone has a different key. With the new one it joins the household that code is from, and leaves the one it is in now.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    replaceWith = null
                    join(k)
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = { replaceWith = null }) { Text("Keep") } },
        )
    }
    confirm?.let { code ->
        ConfirmCodeDialog(
            code,
            close = { confirm = null },
            accept = {
                confirm = null
                when (code) {
                    is Pairing.Code.Key -> join(code.key)
                    is Pairing.Code.Join -> joinSecret = code.secret
                }
            },
        )
    }
    joinSecret?.let { secret ->
        if (keyBytes != null) JoinDialog(keyBytes, secret, close = { joinSecret = null })
    }
    if (showQr && keyBytes != null) KeyQrDialog(Pairing.keyCode(keyBytes), close = { showQr = false })
    info?.let { msg ->
        AlertDialog(
            onDismissRequest = { info = null },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { info = null }) { Text("OK") } },
        )
    }

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
        ) {
            group("This phone") {
                Item(R.drawable.ic_smartphone, "Name", name, onClick = { editing = Editing.NAME })
                SwitchItem(
                    R.drawable.ic_shield,
                    "Use root",
                    "Moves gamepads and mice too, and keeps a device from coming back by itself. Asks for root access (su).",
                    checked = useRoot,
                    onChange = {
                        useRoot = it
                        store.useRoot = it
                        restart()
                    },
                )
            }
            group("Household") {
                Item(
                    R.drawable.ic_key,
                    "Household key",
                    // A secret: never shown, only whether there is one. Copy and Paste in its dialog carry it.
                    if (key.isEmpty()) "Not set" else MASKED,
                    onClick = { editing = Editing.KEY },
                )
                Item(
                    R.drawable.ic_qr_scan,
                    "Scan a code",
                    "Join a household, or add a computer that shows a code to yours",
                    onClick = { scanning = true },
                )
                Item(
                    R.drawable.ic_qr_code,
                    "Show the key as a code",
                    if (keyBytes != null) "For a new phone to scan" else "Set the key first",
                    enabled = keyBytes != null,
                    onClick = { showQr = true },
                )
            }
            group("Network") {
                Item(
                    R.drawable.ic_cloud,
                    "Relay",
                    relay.ifEmpty { "Off: the local network and Bluetooth only" },
                    onClick = { editing = Editing.RELAY },
                )
                SwitchItem(
                    R.drawable.ic_swap,
                    "Always use the relay",
                    "Otherwise only for hosts not heard over Bluetooth or the network in the last 10 minutes",
                    checked = relayAlways,
                    enabled = relay.isNotEmpty(),
                    onChange = {
                        relayAlways = it
                        store.relayAlways = it
                        restart()
                    },
                )
            }
            group("Updates") {
                SwitchItem(
                    R.drawable.ic_update,
                    "Check for updates",
                    "Once a day, from the releases on GitHub",
                    checked = checkUpdates,
                    onChange = {
                        checkUpdates = it
                        store.checkUpdates = it
                        if (it) checkNow() else Updater.available.value = null
                    },
                )
                val update = available
                Item(
                    R.drawable.ic_check,
                    "Version",
                    when {
                        progress != null -> progress!!
                        update != null -> "$version · ${update.version} is out: tap to install"
                        checking -> "$version · checking…"
                        else -> version
                    },
                    onClick = {
                        if (update == null) {
                            checkNow()
                        } else if (Updater.mayInstall(ctx)) {
                            coroutines.launch { Updater.install(ctx, update) }
                        }
                    },
                )
            }
            group("Status") {
                Item(
                    R.drawable.ic_bluetooth,
                    "Bluetooth",
                    when {
                        !permitted -> "Not allowed: tap to allow"
                        status.bluetooth -> "On"
                        else -> "Off"
                    },
                    onClick = if (permitted) null else onGrant,
                )
                Item(
                    R.drawable.ic_power,
                    "Service",
                    when {
                        !status.running -> status.note.ifEmpty { "Not running" }
                        status.tier == "root" -> "Running, with root: every device"
                        useRoot -> "Running without root, refused or not there: headphones and speakers"
                        else -> "Running: headphones and speakers"
                    },
                )
                Item(
                    R.drawable.ic_battery,
                    "Battery",
                    if (unrestricted) {
                        "Unrestricted: runs in the background"
                    } else {
                        "Optimized: tap to let it run in the background, which some phones stop otherwise"
                    },
                    onClick = if (unrestricted) null else onBattery,
                )
                Item(R.drawable.ic_tag, "This phone's id", Household.idHex(store.sender), monospace = true)
            }
        }
    }
}

private const val MASKED = "••••••••••••••••"

/** A titled group of settings on a rounded surface, with the screen's 16 dp margins. */
private fun LazyListScope.group(
    title: String,
    content: @Composable () -> Unit,
) {
    item(key = title) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
            )
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) { Column(Modifier.padding(vertical = 4.dp)) { content() } }
        }
    }
}

@Composable
private fun Item(
    icon: Int,
    title: String,
    summary: String,
    enabled: Boolean = true,
    monospace: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val alpha = if (enabled) 1f else 0.38f
    ListItem(
        supportingContent = {
            Text(
                summary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                fontFamily = if (monospace) FontFamily.Monospace else null,
            )
        },
        leadingContent = {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier,
    ) { Text(title, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)) }
}

@Composable
private fun SwitchItem(
    icon: Int,
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val alpha = if (enabled) 1f else 0.38f
    ListItem(
        supportingContent = { Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)) },
        leadingContent = {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    ) { Text(title, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)) }
}

/** Edits one text value. The help line is always there and turns into the error, so the dialog keeps its size. */
@Composable
private fun TextDialog(
    title: String,
    initial: String,
    help: String,
    check: (String) -> String?,
    close: () -> Unit,
    save: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    placeholder: String? = null,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val text = value.text.trim()
    val error = check(text)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                placeholder = placeholder?.let { { Text(it) } },
                isError = error != null && text.isNotEmpty(),
                // Two lines whichever it shows, so the dialog keeps its size.
                supportingText = { Text(error?.takeIf { text.isNotEmpty() } ?: help, minLines = 2, maxLines = 2) },
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                save(text)
                close()
            }, enabled = error == null && text != initial) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** Edits the household key: masked, with Paste, Copy and (when empty) Generate. */
@Composable
private fun KeyDialog(
    initial: String,
    clipboard: ClipboardManager?,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    val field = rememberTextFieldState(initial)
    val key = field.text.trim().toString()
    val valid = key.isEmpty() || Household.parseKey(key) != null
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
        title = { Text("Household key") },
        text = {
            Column {
                OutlinedSecureTextField(
                    state = field,
                    isError = !valid,
                    supportingText = {
                        Text(if (valid) "The same on all your devices. Keep it secret." else "Not a valid key", minLines = 2, maxLines = 2)
                    },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                    trailingIcon = {
                        IconButton(onClick = {
                            clipboard
                                ?.primaryClip
                                ?.getItemAt(0)
                                ?.text
                                ?.let { field.setTextAndPlaceCursorAtEnd(it.toString().trim()) }
                        }) { Icon(painterResource(R.drawable.ic_paste), contentDescription = "Paste") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton(onClick = { clipboard?.setPrimaryClip(secretClip(key)) }, enabled = key.isNotEmpty()) {
                        Icon(
                            painterResource(R.drawable.ic_copy),
                            contentDescription = null,
                            modifier = Modifier.padding(end = 8.dp).size(ButtonDefaults.IconSize),
                        )
                        Text("Copy")
                    }
                    TextButton(
                        onClick = { field.setTextAndPlaceCursorAtEnd(Household.generateKey()) },
                        enabled = key.isEmpty(),
                    ) { Text("Generate") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                save(key)
                close()
            }, enabled = valid && key != initial) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** A clip the system doesn't preview, as it is a secret. */
private fun secretClip(key: String): ClipData =
    ClipData.newPlainText("Household key", key).apply {
        description.extras =
            PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
    }
