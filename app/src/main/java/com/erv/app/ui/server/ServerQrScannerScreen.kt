package com.erv.app.ui.server

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.erv.app.sync.ServerAddressParseResult
import com.erv.app.sync.ServerAddressParser
import com.erv.app.ui.theme.ervTopAppBarColors
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Private on-device QR scanner for StartOS server addresses.
 * Uses CameraX + ZXing core only (no ML Kit / no telemetry) and never logs decoded content,
 * because a user may accidentally point the camera at a WireGuard private-key QR code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServerQrScannerScreen(
    onResult: (ServerAddressParseResult) -> Unit,
    onTypeInstead: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val handled = remember { AtomicBoolean(false) }
    val disposed = remember { AtomicBoolean(false) }

    DisposableEffect(context, analysisExecutor) {
        onDispose {
            disposed.set(true)
            runCatching {
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({ runCatching { future.get().unbindAll() } }, mainExecutor)
            }
            analysisExecutor.shutdown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = ervTopAppBarColors(),
                title = { Text("Scan Server Code") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            AndroidView(
                factory = { ctx ->
                    val previewView = PreviewView(ctx)
                    val reader = MultiFormatReader().apply {
                        setHints(
                            EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                                put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
                            },
                        )
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener(
                        {
                            if (handled.get() || disposed.get()) return@addListener
                            val cameraProvider = runCatching { cameraProviderFuture.get() }.getOrNull()
                                ?: return@addListener
                            val preview = Preview.Builder().build().apply {
                                setSurfaceProvider(previewView.surfaceProvider)
                            }
                            val resolutionSelector = ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        Size(1280, 720),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                    ),
                                )
                                .build()
                            val analysis = ImageAnalysis.Builder()
                                .setResolutionSelector(resolutionSelector)
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                                try {
                                    if (handled.get() || disposed.get()) return@setAnalyzer
                                    val text = decodeQrFromImage(reader, imageProxy) ?: return@setAnalyzer
                                    val parsed = ServerAddressParser.parseQrCode(text)
                                    if (handled.compareAndSet(false, true)) {
                                        mainExecutor.execute { onResult(parsed) }
                                    }
                                } finally {
                                    imageProxy.close()
                                }
                            }
                            runCatching {
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    analysis,
                                )
                            }
                        },
                        mainExecutor,
                    )
                    previewView
                },
                modifier = Modifier.fillMaxSize(),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "In StartOS, open ERV, choose Interfaces and click QR next to the address.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(
                    onClick = onTypeInstead,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Type the address instead")
                }
            }
        }
    }
}

/** Decode a single QR code from the Y luminance plane, respecting rowStride and cropRect. */
private fun decodeQrFromImage(reader: MultiFormatReader, imageProxy: ImageProxy): String? {
    val plane = imageProxy.planes.firstOrNull() ?: return null
    val crop = imageProxy.cropRect
    val width = crop.width()
    val height = crop.height()
    if (width <= 0 || height <= 0) return null
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val data = ByteArray(width * height)
    if (pixelStride == 1 && rowStride == width && crop.left == 0 && crop.top == 0 && buffer.remaining() >= data.size) {
        buffer.rewind()
        buffer.get(data, 0, data.size)
    } else {
        val rowBuffer = ByteArray(rowStride)
        for (y in 0 until height) {
            val rowStart = (crop.top + y) * rowStride
            if (rowStart >= buffer.limit()) break
            buffer.position(rowStart)
            val copyLen = minOf(rowStride, buffer.remaining())
            buffer.get(rowBuffer, 0, copyLen)
            val outOffset = y * width
            for (x in 0 until width) {
                val srcIndex = (crop.left + x) * pixelStride
                if (srcIndex < copyLen) {
                    data[outOffset + x] = rowBuffer[srcIndex]
                }
            }
        }
    }
    val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
    val normal = BinaryBitmap(HybridBinarizer(source))
    return try {
        reader.decodeWithState(normal)?.text
    } catch (_: NotFoundException) {
        // Dark-mode screens or inverted QR codes occasionally need inverted luminance.
        try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert())))?.text
        } catch (_: NotFoundException) {
            null
        }
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}
