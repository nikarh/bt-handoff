package dev.nikarh.bthandoff.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.set
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import dev.nikarh.bthandoff.R
import dev.nikarh.bthandoff.bt.JoinClient
import dev.nikarh.bthandoff.proto.Pairing
import java.util.concurrent.atomic.AtomicBoolean

/** Scans a bthandoff: QR code with the camera (ZXing, on the device). Other codes are ignored. */
@Composable
fun ScanScreen(
    found: (String) -> Unit,
    cancel: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    DisposableEffect(Unit) { onDispose { provider?.unbindAll() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { viewContext ->
                val view = PreviewView(viewContext)
                val future = ProcessCameraProvider.getInstance(viewContext)
                future.addListener({
                    val p = future.get()
                    provider = p
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    val reader = QRCodeReader()
                    val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    val done = AtomicBoolean(false)
                    analysis.setAnalyzer(ContextCompat.getMainExecutor(viewContext)) { image ->
                        image.use {
                            if (done.get()) return@use
                            val plane = it.planes[0]
                            val bytes = ByteArray(plane.buffer.remaining()).also { b -> plane.buffer.get(b) }
                            val source = PlanarYUVLuminanceSource(bytes, plane.rowStride, it.height, 0, 0, it.width, it.height, false)
                            val text = decodeQr(reader, source)
                            if (text != null && text.startsWith("bthandoff:") && done.compareAndSet(false, true)) {
                                p.unbindAll()
                                found(text)
                            }
                        }
                    }
                    p.unbindAll()
                    p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }, ContextCompat.getMainExecutor(viewContext))
                view
            })
        } else {
            Text(
                "Scanning needs the camera",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
        }
        Column(
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Point at a BT handoff code", color = Color.White)
            Spacer(Modifier.height(12.dp))
            Button(onClick = cancel) { Text("Cancel") }
        }
    }
}

/** The household key as a QR code, for another phone to scan. */
@Composable
fun KeyQrDialog(
    text: String,
    close: () -> Unit,
) {
    val bitmap = remember(text) { qrBitmap(text) }
    AlertDialog(
        onDismissRequest = close,
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
        title = { Text("Household key") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.size(260.dp).background(Color.White), contentAlignment = Alignment.Center) {
                    bitmap?.let {
                        Image(
                            it.asImageBitmap(),
                            contentDescription = "QR code",
                            modifier = Modifier.size(260.dp),
                            filterQuality = FilterQuality.None,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Scan it in BT handoff on another phone. Anyone who scans it joins your devices.")
            }
        },
    )
}

private fun qrBitmap(text: String): Bitmap? =
    runCatching {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
        val b = createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
        for (y in 0 until m.height) {
            for (x in 0 until m.width) b[x, y] = if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        b
    }.getOrNull()

/** Asks before acting on a code that came from another app: any app or web page can open one. */
@Composable
fun ConfirmCodeDialog(
    code: Pairing.Code,
    close: () -> Unit,
    accept: () -> Unit,
) {
    val join = code is Pairing.Code.Key
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(painterResource(R.drawable.ic_key), contentDescription = null) },
        title = { Text(if (join) "Join this household?" else "Add this host?") },
        text = {
            Text(
                if (join) {
                    "Its hosts can then take devices from this phone. Join only if you just scanned the code of a host of yours."
                } else {
                    "It gets your household key, and can then take your devices. Add it only if you just scanned the code it shows."
                },
            )
        },
        confirmButton = { TextButton(onClick = accept) { Text(if (join) "Join" else "Add") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** Hands the key to a new host that shows a join code, and says how it went. */
@Composable
fun JoinDialog(
    key: ByteArray,
    secret: ByteArray,
    close: () -> Unit,
) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(JoinClient.Step.SEARCHING) }
    var result by remember { mutableStateOf<JoinClient.Result?>(null) }
    LaunchedEffect(secret) {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        result =
            if (adapter == null) {
                JoinClient.Result.Failed("This phone has no Bluetooth")
            } else {
                JoinClient(context, adapter).run(key, secret, { step = it })
            }
    }
    val r = result
    val text =
        when {
            r is JoinClient.Result.Done -> "The new host has the key"
            r is JoinClient.Result.Failed -> r.reason
            step == JoinClient.Step.SEARCHING -> "Looking for the new host…"
            step == JoinClient.Step.CONNECTING -> "Connecting…"
            else -> "Sending the key…"
        }
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {
            // Same width whichever label: nothing in the dialog moves when it finishes.
            TextButton(onClick = close, modifier = Modifier.width(112.dp)) { Text(if (r == null) "Cancel" else "Close") }
        },
        title = { Text("Add a host") },
        text = {
            Row(
                Modifier.fillMaxWidth().height(72.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    when (r) {
                        null -> {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                        }

                        else -> {
                            Icon(
                                painterResource(if (r is JoinClient.Result.Done) R.drawable.ic_check else R.drawable.ic_error),
                                contentDescription = null,
                                tint =
                                    if (r is JoinClient.Result.Done) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                }
                Text(text, maxLines = 2, modifier = Modifier.weight(1f))
            }
        },
    )
}

/**
 * The text of the QR code in [source], also when it is inverted: `bt-handoff pair` draws its code for a dark terminal,
 * so on a light one it shows light modules on dark.
 */
internal fun decodeQr(
    reader: QRCodeReader,
    source: LuminanceSource,
): String? =
    listOf(source, source.invert()).firstNotNullOfOrNull {
        runCatching { reader.decode(BinaryBitmap(HybridBinarizer(it))).text }.getOrNull()
    }
