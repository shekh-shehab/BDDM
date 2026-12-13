package com.shekh.bddm.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val PAIRING_HINT = "On your PC, open BDDM, go to Settings, then Phone link, then Pair a phone."
private const val PAIRING_REASON = "BDDM uses the camera only to read the pairing QR code."

/**
 * Item 62: full-screen camera view that reads one QR code and hands its text to [onText].
 * Item 196: also used by the browser ("Scan QR code"), with a flashlight toggle and an optional
 * "Pick image" button that reads a QR code from a photo. Everything works offline (ZXing).
 * It asks for the camera permission first; without it, it explains how to continue.
 */
@Composable
fun QrScannerDialog(
    onText: (String) -> Unit,
    onClose: () -> Unit,
    hint: String = PAIRING_HINT,
    reason: String = PAIRING_REASON,
    allowPickImage: Boolean = false,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var decodingImage by remember { mutableStateOf(false) }
    val latest by rememberUpdatedState(onText)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        decodingImage = true
        scope.launch {
            val text = withContext(Dispatchers.IO) { decodeQrFromImage(ctx, uri) }
            decodingImage = false
            if (text != null) latest(text) else message = "No QR code found in this image."
        }
    }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(message) {
        if (message != null) { kotlinx.coroutines.delay(2500); message = null }
    }
    val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize()) {
                if (granted) {
                    CameraQr(onText = { latest(it) }, onCamera = { camera = it })
                    Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(24.dp)))
                } else {
                    Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Camera permission needed", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (denied) "$reason Allow the camera in Android settings, or try again."
                            else reason,
                            color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center, fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                        if (denied) {
                            TextButton(onClick = {
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            }) { Text("Open settings", color = Color.White) }
                        }
                    }
                }
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f))
                        .statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                    Column(Modifier.weight(1f).padding(top = 8.dp)) {
                        Text("Scan QR code", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        if (hint.isNotBlank()) Text(hint, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                    }
                    if (granted && hasFlash) {
                        IconButton(onClick = {
                            val next = !torchOn
                            camera?.cameraControl?.enableTorch(next)
                            torchOn = next
                        }) {
                            Icon(if (torchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                if (torchOn) "Turn off flashlight" else "Turn on flashlight", tint = Color.White)
                        }
                    }
                }
                val msg = message
                if (msg != null || decodingImage) {
                    Text(
                        if (decodingImage) "Reading image…" else msg.orEmpty(),
                        color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.Center).offset(y = 160.dp)
                            .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Row(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (allowPickImage) {
                        FilledTonalButton(onClick = { runCatching { pick.launch("image/*") } }, shape = RoundedCornerShape(50)) {
                            Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pick image")
                        }
                    }
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    ) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun CameraQr(onText: (String) -> Unit, onCamera: (Camera?) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val latest by rememberUpdatedState(onText)
    val latestCam by rememberUpdatedState(onCamera)
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        val view = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        val future = ProcessCameraProvider.getInstance(c)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { img ->
                    val text = if (done.get()) null else decodeQr(img)
                    img.close()
                    if (text != null && done.compareAndSet(false, true)) {
                        ContextCompat.getMainExecutor(c).execute { latest(text) }
                    }
                }
                provider.unbindAll()
                val cam = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                latestCam(cam)
            } catch (_: Exception) {
                latestCam(null)
            }
        }, ContextCompat.getMainExecutor(c))
        view
    })
}

private val qrHints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

private fun decodeSource(src: LuminanceSource): String? {
    val reader = QRCodeReader()
    return try {
        reader.decode(BinaryBitmap(HybridBinarizer(src)), qrHints).text
    } catch (_: Exception) {
        reader.reset()
        try { reader.decode(BinaryBitmap(HybridBinarizer(src.invert())), qrHints).text } catch (_: Exception) { null }
    }
}

/** Reads a QR code from one camera frame (only the brightness plane is needed). */
private fun decodeQr(img: ImageProxy): String? {
    val plane = img.planes.firstOrNull() ?: return null
    val buf = plane.buffer
    val rowStride = plane.rowStride
    val w = img.width
    val h = img.height
    val data = ByteArray(rowStride * h)
    buf.rewind()
    buf.get(data, 0, minOf(data.size, buf.remaining()))
    return decodeSource(PlanarYUVLuminanceSource(data, rowStride, h, 0, 0, w, h, false))
}

/** Item 196: reads a QR code from a picked photo or screenshot (scaled down to keep memory low). */
private fun decodeQrFromImage(ctx: Context, uri: Uri): String? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (bounds.outWidth / sample > 2000 || bounds.outHeight / sample > 2000) sample *= 2
    val bmp = ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    if (bmp == null) null else {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val src = RGBLuminanceSource(bmp.width, bmp.height, px)
        bmp.recycle()
        decodeSource(src)
    }
} catch (_: Throwable) {
    null
}
