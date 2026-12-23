package dev.nikarh.bthandoff.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.core.DeviceState
import dev.nikarh.bthandoff.core.Kind
import dev.nikarh.bthandoff.core.LocalDevice
import dev.nikarh.bthandoff.core.Store
import dev.nikarh.bthandoff.core.Usage
import dev.nikarh.bthandoff.core.Where
import dev.nikarh.bthandoff.core.keepOrder
import dev.nikarh.bthandoff.core.usageOrder
import dev.nikarh.bthandoff.service.HandoffService
import kotlinx.coroutines.flow.MutableStateFlow

/** What the device lists show: the running agent's devices and what it can do with them. */
data class Listing(
    /** False until the agent runs: no key, no permissions, or starting; then [note] says why. */
    val running: Boolean,
    val devices: List<DeviceState>,
    val tier: String,
    val bluetooth: Boolean,
    val note: String,
    /** Made-up devices, for screenshots (see [Demo]). */
    val demo: Boolean = false,
) {
    /** The devices this phone can move: audio only, unless the root helper runs. */
    val movable: List<DeviceState> get() = devices.filter { it.device.kind == Kind.AUDIO || tier == "root" }
}

@Composable
fun listing(): Listing {
    val demo by Demo.listing.collectAsStateWithLifecycle()
    val agent by HandoffService.agent.collectAsStateWithLifecycle()
    val status by HandoffService.status.collectAsStateWithLifecycle()
    val none = remember { MutableStateFlow(emptyList<DeviceState>()) }
    val devices by (agent?.state ?: none).collectAsStateWithLifecycle()
    LaunchedEffect(agent) { agent?.where() }
    return demo ?: Listing(agent != null && status.running, devices, status.tier, status.bluetooth, status.note)
}

/**
 * [devices] in the order they had when the screen was shown (connected here first, then by how recently each was
 * connected, then by name), with devices that came since at the end. It is computed again each time the screen
 * starts, never while it is on screen, and [list] is then at the top.
 */
@Composable
fun rememberShownOrder(
    devices: List<DeviceState>,
    list: LazyListState,
): List<DeviceState> {
    val ctx = LocalContext.current
    val current by rememberUpdatedState(devices)

    fun load() = Demo.usage ?: Store(ctx).usage()

    fun sorted(by: Map<String, Usage>) = current.sortedWith(usageOrder(by)).map { it.device.mac }
    // Loaded before the first frame: a list that reorders after it scrolls along with the row that was first.
    var usage by remember { mutableStateOf(load()) }
    var order by remember { mutableStateOf(sorted(usage)) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        usage = load()
        order = sorted(usage)
        // Otherwise the list follows the row that was first to its new place.
        list.requestScrollToItem(0)
    }
    val shown = keepOrder(order, devices, usageOrder(usage))
    // Devices that came while the screen is on keep the place they got.
    LaunchedEffect(shown.map { it.device.mac }) {
        val missing = shown.map { it.device.mac }.filter { it !in order }
        if (missing.isNotEmpty()) order = order + missing
    }
    return shown
}

/** The spinner's place at the end of a row: kept in every state, so the text never shifts. */
private val SPINNER_SLOT = 24.dp

/** A device row's height: 72 dp, or its two lines of text and 8 dp above and below when the font is larger. */
@Composable
fun deviceRowHeight(): Dp {
    val t = MaterialTheme.typography
    val text = with(LocalDensity.current) { t.bodyLarge.lineHeight.toDp() + t.bodyMedium.lineHeight.toDp() }
    return maxOf(72.dp, text + 16.dp)
}

/** A device: its icon, name and where it is; a tap moves it here. The same height and places in every state. */
@Composable
fun DeviceRow(
    d: DeviceState,
    onMove: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
) {
    val here = d.where == Where.Here
    // Always a line, so the row is the same in every state and the name never moves.
    val status =
        when {
            d.moving -> "Moving here…"
            here -> "Connected"
            d.where is Where.On -> "On ${d.where.host ?: "another device"}"
            else -> "Not connected"
        }
    val colors = MaterialTheme.colorScheme
    val circle by animateColorAsState(if (here) colors.primaryContainer else colors.surfaceContainerHighest, label = "circle")
    val glyph by animateColorAsState(if (here) colors.onPrimaryContainer else colors.onSurfaceVariant, label = "glyph")
    val statusColor by animateColorAsState(if (here) colors.primary else colors.onSurfaceVariant, label = "status")
    Row(
        modifier
            .fillMaxWidth()
            .height(deviceRowHeight())
            .clickable(enabled = !here && !d.moving, onClickLabel = "Move here", onClick = onMove)
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(circle), contentAlignment = Alignment.Center) {
            Icon(
                deviceIcon(d.device),
                contentDescription = null,
                tint = glyph,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                d.device.name,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(16.dp))
        Box(Modifier.size(SPINNER_SLOT), contentAlignment = Alignment.Center) {
            if (d.moving) CircularProgressIndicator(Modifier.size(SPINNER_SLOT), strokeWidth = 2.5.dp)
        }
    }
}

/** No device this phone can move: says why, and leads to the Bluetooth settings to pair one. */
@Composable
fun NoDevices(
    tier: String,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    Column(
        modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_headset),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("No devices to move", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(
            if (tier == "root") {
                "Pair headphones, speakers, gamepads or keyboards with this phone, and they show here."
            } else {
                "Pair headphones or speakers with this phone, and they show here. Gamepads and keyboards need root."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = {
            ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Text("Bluetooth settings") }
    }
}

/** A line under the list, only when something is off: why nothing can move yet. */
fun controlNote(l: Listing): String =
    when {
        !l.running -> l.note.ifEmpty { "Starting…" }
        !l.bluetooth -> "Bluetooth is off: moving a device turns it on"
        else -> ""
    }

/**
 * The system's own icon for a device, the one Settings shows: loaded from the framework by name, so the app carries
 * none of them and they look like the rest of the phone. The app's own icon where a system doesn't have it.
 */
@SuppressLint("DiscouragedApi") // by name on purpose: these framework drawables have no public ids
@Composable
fun deviceIcon(d: LocalDevice): Painter {
    // Configuration-aware: a theme or density change loads the icon again
    val res = LocalResources.current
    val size = with(LocalDensity.current) { 24.dp.roundToPx() }
    val system =
        remember(d.icon, size, res) {
            if (d.icon.isEmpty()) return@remember null
            runCatching {
                val id = res.getIdentifier(d.icon, "drawable", "android")
                if (id == 0) {
                    null
                } else {
                    ResourcesCompat
                        .getDrawable(res, id, null)
                        ?.toBitmap(size, size)
                        ?.asImageBitmap()
                        ?.let { BitmapPainter(it) }
                }
            }.getOrNull()
        }
    return system ?: painterResource(if (d.kind == Kind.INPUT) R.drawable.ic_gamepad else R.drawable.ic_headset)
}
