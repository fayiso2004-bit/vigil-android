package com.vigil.scanner

import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/** Full-bleed camera, corner brackets, torch, tap to focus, a status chip. Always dark. */
@Composable
fun ScanScreen(
    status: String, warn: Boolean, onScan: (Scan) -> Unit, onMenu: () -> Unit,
    photoMode: Boolean = false, onPhoto: (ByteArray) -> Unit = {},
) {
    val act = LocalContext.current as ComponentActivity
    val cur by rememberUpdatedState(onScan)
    val curPhoto by rememberUpdatedState(onPhoto)
    var pv by remember { mutableStateOf<PreviewView?>(null) }
    var cam by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var camError by remember { mutableStateOf(false) }
    val exec = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        ScanAnalyzer(
            { s -> ContextCompat.getMainExecutor(act).execute { cur(s) } },
            { b -> ContextCompat.getMainExecutor(act).execute { curPhoto(b) } },
        )
    }
    LaunchedEffect(photoMode) { analyzer.photoMode = photoMode }
    DisposableEffect(Unit) { onDispose { exec.shutdown(); analyzer.close() } }

    DisposableEffect(pv) {
        val v = pv
        var provider: ProcessCameraProvider? = null
        var disposed = false
        if (v != null) {
            val f = ProcessCameraProvider.getInstance(act)
            f.addListener({
                try {
                    if (disposed) return@addListener
                    val p = f.get(); provider = p
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(v.surfaceProvider) }
                    val sel = ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()
                    val ia = ImageAnalysis.Builder().setResolutionSelector(sel)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    ia.setAnalyzer(exec, analyzer)
                    p.unbindAll()
                    cam = p.bindToLifecycle(act, CameraSelector.DEFAULT_BACK_CAMERA, preview, ia)
                    camError = false
                } catch (e: Exception) { camError = true }
            }, ContextCompat.getMainExecutor(act))
        }
        onDispose { disposed = true; try { provider?.unbindAll() } catch (e: Exception) { } }
    }
    LaunchedEffect(torch, cam) { try { cam?.cameraControl?.enableTorch(torch) } catch (e: Exception) { } }

    CompositionLocalProvider(LocalPal provides DarkPal) {
        Box(Modifier.fillMaxSize().background(C.s950)) {
            AndroidView(
                factory = { c -> PreviewView(c).also { it.keepScreenOn = true; pv = it } },
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures { o ->
                        val v = pv; val cm = cam
                        if (v != null && cm != null) {
                            try {
                                val pt = v.meteringPointFactory.createPoint(o.x, o.y)
                                cm.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
                            } catch (e: Exception) { }
                        }
                    }
                },
            )
            // thin corner brackets, no moving laser line
            Box(Modifier.align(Alignment.Center).fillMaxWidth(0.86f).aspectRatio(1.6f).drawBehind {
                val len = 34.dp.toPx(); val w = 3.dp.toPx(); val col = Color(0xCCE9E8E5)
                fun l(a: Offset, b: Offset) = drawLine(col, a, b, w, StrokeCap.Square)
                val r = size.width; val b = size.height
                l(Offset(0f, 0f), Offset(len, 0f)); l(Offset(0f, 0f), Offset(0f, len))
                l(Offset(r, 0f), Offset(r - len, 0f)); l(Offset(r, 0f), Offset(r, len))
                l(Offset(0f, b), Offset(len, b)); l(Offset(0f, b), Offset(0f, b - len))
                l(Offset(r, b), Offset(r - len, b)); l(Offset(r, b), Offset(r, b - len))
            })
            Row(
                Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn("Menu", onMenu) { MenuGlyph(C.s100) }
                    T("VIGIL", 26.sp, C.s100, Heavy, Modifier.padding(start = 4.dp), spacing = 3.sp)
                }
                Box(
                    Modifier.border(1.dp, if (warn) C.caution else C.s700, RoundedCornerShape(4.dp))
                        .background(Color(0xCC141516)).padding(horizontal = 10.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = status },
                ) { T(status.uppercase(), 12.sp, if (warn) C.caution else C.s400, Body, spacing = 1.sp) }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (camError) {
                    T("Camera not available. Close other apps that use the camera, then reopen Vigil.", 14.sp, C.caution,
                        align = TextAlign.Center, modifier = Modifier.padding(bottom = 16.dp))
                } else {
                    T("Hold the barcode or the printed code lines inside the frame", 14.sp, C.s100,
                        align = TextAlign.Center, modifier = Modifier.padding(bottom = 16.dp))
                }
                Box(
                    Modifier.border(1.5.dp, C.s100, RoundedCornerShape(4.dp)).background(Color(0xCC141516))
                        .clickable(role = Role.Button, onClickLabel = "Torch", onClick = { torch = !torch })
                        .semantics { contentDescription = if (torch) "Torch on" else "Torch off" }
                        .padding(horizontal = 28.dp, vertical = 16.dp),
                ) { T(if (torch) "TORCH ON" else "TORCH OFF", 16.sp, C.s100, Heavy, spacing = 2.sp) }
            }
        }
    }
}
