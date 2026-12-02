package com.shekh.bddm.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Item 62: full-screen camera view that reads one QR code and hands its text to [onText].
 * It asks for the camera permission first; without it, it explains how to continue.
 */
@Composable
fun QrScannerDialog(onText: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize()) {
                if (granted) {
                    CameraQr(onText)
                    Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(24.dp)))
                } else {
                    Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Camera permission needed", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (denied) "BDDM uses the camera only to read the pairing QR code. Allow the camera in Android settings, or try again."
                            else "BDDM uses the camera only to read the pairing QR code.",
                            color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center, fontSize = 14.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                    }
                }
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(16.dp)) {
                    Text("Scan QR code", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text("On your PC, open BDDM, go to Settings, then Phone link, then Pair a phone.",
                        color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun CameraQr(onText: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val latest by rememberUpdatedState(onText)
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
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(c))
        view
    })
}

private val qrReader = QRCodeReader()
private val qrHints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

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
    val src = PlanarYUVLuminanceSource(data, rowStride, h, 0, 0, w, h, false)
    return try {
        qrReader.decode(BinaryBitmap(HybridBinarizer(src)), qrHints).text
    } catch (_: Exception) {
        try { qrReader.decode(BinaryBitmap(HybridBinarizer(src.invert())), qrHints).text } catch (_: Exception) { null }
    } finally {
        qrReader.reset()
    }
}
