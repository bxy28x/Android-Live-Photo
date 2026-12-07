package com.example.motionphoto

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.HdrOff
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun CameraScreen(
    engine: CameraEngine,
    cfg: MotionConfig,
    initialMode: CamMode,
    onHome: () -> Unit,
    onSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(initialMode) }
    var front by remember { mutableStateOf(cfg.camera == "front") }
    var hdr by remember { mutableStateOf(cfg.hdr) }
    var grid by remember { mutableStateOf(cfg.grid) }
    var timer by remember { mutableIntStateOf(0) }
    var showPro by remember { mutableStateOf(false) }
    var lensId by remember { mutableStateOf<String?>(null) }
    var multi by remember { mutableStateOf(cfg.multiFrame) }
    var raw by remember { mutableStateOf(cfg.raw) }
    var countdown by remember { mutableIntStateOf(0) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }

    fun granted(p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    var camGranted by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { camGranted = granted(Manifest.permission.CAMERA) }
    val locLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    // Başlangıç flaş değeri config'ten (bağlamadan önce çalışsın diye ilk sırada)
    LaunchedEffect(Unit) {
        engine.flash.value = when (cfg.flash) {
            "on" -> FlashSetting.ON
            "auto" -> FlashSetting.AUTO
            else -> FlashSetting.OFF
        }
        if (!camGranted) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    // Konum etiketi açıksa konum izni iste (kamera izninden sonra)
    LaunchedEffect(cfg.geotag, camGranted) {
        if (camGranted && cfg.geotag &&
            !granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            locLauncher.launch(arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    LaunchedEffect(camGranted, mode, front, hdr, lensId, multi, raw, cfg) {
        if (camGranted) engine.bind(previewView, mode, front, hdr, lensId, multi, raw, cfg)
    }
    DisposableEffect(Unit) {
        onDispose {
            engine.onVolumeKey = null
            engine.unbind()
        }
    }

    fun startAction() {
        if (mode == CamMode.VIDEO) {
            if (engine.isRecording.value) engine.stopVideo(cfg) else engine.startVideo(cfg)
        } else {
            engine.capture(cfg)
        }
    }

    fun onShutter() {
        if (engine.isRecording.value) { engine.stopVideo(cfg); return }
        if (countdownJob?.isActive == true) {
            countdownJob?.cancel()
            countdown = 0
            return
        }
        if (timer == 0) {
            startAction()
        } else {
            countdownJob = scope.launch {
                for (i in timer downTo 1) {
                    countdown = i
                    delay(1000)
                }
                countdown = 0
                startAction()
            }
        }
    }

    // Ses tuşları: deklanşör veya zoom
    SideEffect {
        engine.onVolumeKey = { code ->
            when (cfg.volumeKey) {
                "shutter" -> { onShutter(); true }
                "zoom" -> {
                    val k = if (code == KeyEvent.KEYCODE_VOLUME_UP) 1.2f else 1f / 1.2f
                    engine.setZoom(engine.zoomRatio.floatValue * k)
                    true
                }
                else -> false
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!camGranted) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Kamera izni gerekli", color = TextHi, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(16.dp))
                Button(onClick = {
                    permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                }) { Text("İzin ver") }
                Spacer(Modifier.height(8.dp))
                Button(onClick = onHome) { Text("Geri") }
            }
        } else {
            val isVideo = mode == CamMode.VIDEO
            val previewMod = Modifier
                .align(Alignment.TopCenter)
                .then(if (isVideo) Modifier else Modifier.statusBarsPadding().padding(top = 64.dp))
                .fillMaxWidth()
                .aspectRatio(if (isVideo) 9f / 16f else 3f / 4f)
                .clip(RoundedCornerShape(if (isVideo) 0.dp else 20.dp))

            // ---------- Önizleme ----------
            Box(previewMod) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

                // Dokun: odak, çift dokun: zoom, iki parmak: zoom
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(cfg.doubleTap) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (cfg.doubleTap == "zoom") {
                                        engine.setZoom(if (engine.zoomRatio.floatValue < 1.5f) 2f else 1f)
                                    }
                                },
                                onTap = { off ->
                                    engine.focus(previewView, off.x, off.y)
                                    focusPoint = off
                                }
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, _, zoom, _ ->
                                if (zoom != 1f) engine.setZoom(engine.zoomRatio.floatValue * zoom)
                            }
                        }
                )

                if (grid != "off") GridOverlay(grid)

                focusPoint?.let { p ->
                    FocusRing(p)
                    LaunchedEffect(p) {
                        delay(900)
                        focusPoint = null
                    }
                }

                if (countdown > 0) {
                    Text(
                        countdown.toString(), fontSize = 96.sp, fontWeight = FontWeight.Bold,
                        color = Color.White, modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            // ---------- Üst çubuk ----------
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp)
                    .height(56.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BarIcon(Icons.Rounded.Close) { onHome() }

                val f = engine.flash.value
                BarIcon(
                    when (f) {
                        FlashSetting.OFF -> Icons.Rounded.FlashOff
                        FlashSetting.AUTO -> Icons.Rounded.FlashAuto
                        FlashSetting.ON -> Icons.Rounded.FlashOn
                    },
                    tint = if (f == FlashSetting.OFF) Color.White else Accent
                ) {
                    engine.setFlash(
                        when (f) {
                            FlashSetting.OFF -> if (isVideo) FlashSetting.ON else FlashSetting.AUTO
                            FlashSetting.AUTO -> FlashSetting.ON
                            FlashSetting.ON -> FlashSetting.OFF
                        }
                    )
                }

                val hdrOk = engine.hdrAvailable.value
                BarIcon(
                    if (hdr && hdrOk) Icons.Rounded.HdrOn else Icons.Rounded.HdrOff,
                    tint = if (hdr && hdrOk) Accent else Color.White,
                    alpha = if (hdrOk) 1f else 0.4f
                ) {
                    when {
                        mode == CamMode.LIVE ->
                            Toast.makeText(context, "Hareketli fotoğrafta HDR kullanılamıyor", Toast.LENGTH_SHORT).show()
                        mode == CamMode.PHOTO && (multi || raw) ->
                            Toast.makeText(context, "Çoklu kare veya RAW açıkken HDR kullanılamaz", Toast.LENGTH_SHORT).show()
                        !hdrOk ->
                            Toast.makeText(context, "Bu telefon HDR desteklemiyor", Toast.LENGTH_SHORT).show()
                        else -> hdr = !hdr
                    }
                }

                BarIcon(
                    if (timer == 0) Icons.Rounded.TimerOff else Icons.Rounded.Timer,
                    tint = if (timer == 0) Color.White else Accent,
                    label = if (timer == 0) null else "${timer}s"
                ) { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }

                BarIcon(
                    if (grid == "off") Icons.Rounded.GridOff else Icons.Rounded.GridOn,
                    tint = if (grid == "off") Color.White else Accent,
                    label = when (grid) { "3x3" -> "3"; "4x4" -> "4"; "golden" -> "φ"; else -> null }
                ) {
                    grid = when (grid) { "off" -> "3x3"; "3x3" -> "4x4"; "4x4" -> "golden"; else -> "off" }
                }

                BarIcon(Icons.Rounded.Tune, tint = if (showPro) Accent else Color.White) { showPro = !showPro }

                BarIcon(Icons.Rounded.Settings) { onSettings() }
            }

            // ---------- Kayıt süresi ----------
            if (engine.isRecording.value) {
                val s = engine.recordMs.longValue / 1000
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 64.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Rec))
                    Spacer(Modifier.width(8.dp))
                    Text("%02d:%02d".format(s / 60, s % 60), color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }

            // ---------- Alt panel ----------
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                    .navigationBarsPadding()
                    .padding(top = 24.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (showPro) {
                    ProPanel(engine, mode, multi, { multi = it }, raw, { raw = it })
                    Spacer(Modifier.height(8.dp))
                }

                // Lens seçici (telefonda birden fazla arka kamera varsa)
                val lensList = engine.lenses.value
                if (!front && lensList.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        lensList.forEach { l ->
                            val sel = if (lensId == null) l.isMain else l.id == lensId
                            PillChip(l.label, sel) { lensId = if (l.isMain) null else l.id }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                // Zoom
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val z = engine.zoomRatio.floatValue
                    val presets = listOf(0.5f, 1f, 2f, 5f).filter {
                        it >= engine.minZoom.floatValue - 0.01f && it <= engine.maxZoom.floatValue + 0.01f
                    }
                    presets.forEach { p ->
                        val sel = abs(z - p) < 0.05f
                        ZoomChip(if (p < 1f) "0.5" else p.toInt().toString(), sel) { engine.setZoom(p) }
                    }
                    if (presets.none { abs(z - it) < 0.05f }) {
                        ZoomChip("%.1f".format(z), true) { engine.setZoom(1f) }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Mod seçici
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    listOf(CamMode.PHOTO to "FOTO", CamMode.LIVE to "HAREKETLİ", CamMode.VIDEO to "VİDEO")
                        .forEach { (m, label) ->
                            Text(
                                label,
                                color = if (m == mode) Accent else Color.White.copy(alpha = 0.7f),
                                fontWeight = if (m == mode) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !engine.isRecording.value) {
                                        countdownJob?.cancel()
                                        countdown = 0
                                        mode = m
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GalleryThumb(engine.lastUri.value, engine.lastIsVideo.value)
                    ShutterButton(
                        mode = mode,
                        recording = engine.isRecording.value,
                        busy = engine.processing.value || !engine.ready.value,
                        onClick = { onShutter() }
                    )
                    Box(
                        Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.15f))
                            .clickable(enabled = !engine.isRecording.value) { front = !front },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Cameraswitch, null, tint = Color.White)
                    }
                }
            }

            // Ön kamera ekran flaşı
            if (engine.screenFlashOn.value) {
                Box(Modifier.fillMaxSize().background(Color.White))
            }
        }
    }
}

// ================= Pro panel =================

@Composable
private fun ProPanel(
    engine: CameraEngine,
    mode: CamMode,
    multi: Boolean, onMulti: (Boolean) -> Unit,
    raw: Boolean, onRaw: (Boolean) -> Unit
) {
    val sliderColors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .heightIn(max = 300.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (mode == CamMode.PHOTO) {
            ProSwitch("Çoklu kare HDR+ (hafif)", multi) { onMulti(it); if (it) onRaw(false) }
            if (multi) {
                Text(
                    "Ardışık kareler hizalanıp birleştirilir. Çıktı 1920×1440, flaş yok, birleştirme birkaç saniye sürer.",
                    color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp
                )
            }
            if (engine.rawAvailable.value) {
                ProSwitch("RAW (DNG) + JPEG", raw && !multi) { onRaw(it); if (it) onMulti(false) }
            }
        }

        if (engine.evSupported.value) {
            ProLabel("Pozlama (EV)", "${engine.evIndex.intValue}")
            Slider(
                value = engine.evIndex.intValue.toFloat(),
                onValueChange = { engine.setEv(it.roundToInt()) },
                valueRange = engine.evLower.intValue.toFloat()..engine.evUpper.intValue.toFloat(),
                steps = (engine.evUpper.intValue - engine.evLower.intValue - 1).coerceAtLeast(0),
                colors = sliderColors
            )
        }

        ProLabel("Beyaz dengesi", "")
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            engine.awbChoices().forEach { (m, label) ->
                PillChip(label, engine.wbPresetId.value == null && engine.awbMode.intValue == m) { engine.setAwb(m) }
            }
        }

        if (engine.postProcAvailable.value) {
            ProLabel("LMC ışık kaynağı (R/G, B/G kazançları)", "")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                wbPresets.forEach { p ->
                    val sel = engine.wbPresetId.value == p.id
                    PillChip(p.label, sel) { engine.setWbPreset(if (sel) null else p.id) }
                }
            }

            ProLabel("Renk modu (CCM + ton eğrisi)", "")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Looks.all.filter { it.id != "lmc" || engine.lmcAvailable.value }.forEach { l ->
                    PillChip(l.label, engine.lookId.value == l.id) { engine.setLook(l.id) }
                }
                if (engine.profileAvailable.value) {
                    PillChip("LMC profili", engine.lookId.value == "profile") { engine.setLook("profile") }
                }
            }
        } else {
            Text(
                "Bu telefon manuel renk ayarını (CCM, ton eğrisi, özel kazanç) desteklemiyor.",
                color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp
            )
        }

        if (engine.nrModes.value.isNotEmpty()) {
            ProLabel("Gürültü azaltma", "")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PillChip("Varsayılan", engine.nrMode.intValue == -1) { engine.setNr(-1) }
                engine.nrModes.value.forEach { m ->
                    PillChip(engine.nrLabel(m), engine.nrMode.intValue == m) { engine.setNr(m) }
                }
            }
        }

        if (engine.edgeModes.value.isNotEmpty()) {
            ProLabel("Keskinlik", "")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PillChip("Varsayılan", engine.edgeMode.intValue == -1) { engine.setEdge(-1) }
                engine.edgeModes.value.forEach { m ->
                    PillChip(engine.edgeLabel(m), engine.edgeMode.intValue == m) { engine.setEdge(m) }
                }
            }
        }

        if (engine.oisAvailable.value) {
            ProSwitch("OIS (optik görüntü sabitleme)", engine.oisMode.intValue == 1) { engine.setOis(it) }
        }

        if (engine.focusAvailable.value) {
            ProSwitch("Manuel odak", engine.manualFocus.value) { engine.setManualFocus(it) }
            if (engine.manualFocus.value) {
                ProLabel("Uzak  ←→  Yakın", "${"%.1f".format(engine.focusDiopter.floatValue)} dpt")
                Slider(
                    value = engine.focusDiopter.floatValue,
                    onValueChange = { engine.setFocus(it) },
                    valueRange = 0f..engine.minFocusDiopter.floatValue,
                    colors = sliderColors
                )
            }
        }

        if (engine.expAvailable.value) {
            ProSwitch("Manuel poz (ISO ve enstantane)", engine.manualExposure.value) { engine.setManualExposure(it) }
            if (engine.manualExposure.value) {
                ProLabel("ISO", "${engine.iso.intValue}")
                Slider(
                    value = engine.iso.intValue.toFloat(),
                    onValueChange = { engine.setIso(it.roundToInt()) },
                    valueRange = engine.isoMin.intValue.toFloat()..engine.isoMax.intValue.toFloat(),
                    colors = sliderColors
                )
                val minNs = engine.expMinNs.longValue.toDouble()
                val maxNs = engine.expMaxNs.longValue.toDouble()
                if (maxNs > minNs) {
                    val t = (ln(engine.shutterNs.longValue / minNs) / ln(maxNs / minNs))
                        .toFloat().coerceIn(0f, 1f)
                    ProLabel("Enstantane", shutterLabel(engine.shutterNs.longValue))
                    Slider(
                        value = t,
                        onValueChange = {
                            engine.setShutter((minNs * (maxNs / minNs).pow(it.toDouble())).toLong())
                        },
                        colors = sliderColors
                    )
                }
            }
        }
    }
}

private fun shutterLabel(ns: Long): String {
    val s = ns / 1e9
    return if (s >= 0.5) "%.1f sn".format(s) else "1/${(1.0 / s).roundToInt()}"
}

@Composable
private fun ProLabel(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(value, color = Accent, fontSize = 13.sp)
    }
}

@Composable
private fun ProSwitch(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Bg)
        )
    }
}

@Composable
private fun PillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Accent else Color.White.copy(alpha = 0.15f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

// ================= Küçük parçalar =================

@Composable
private fun BarIcon(
    icon: ImageVector,
    tint: Color = Color.White,
    label: String? = null,
    alpha: Float = 1f,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = tint.copy(alpha = alpha), modifier = Modifier.size(24.dp))
        if (label != null) {
            Text(
                label, color = tint, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 3.dp)
            )
        }
    }
}

@Composable
private fun ZoomChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(if (selected) Color.Black.copy(alpha = 0.6f) else Color.Black.copy(alpha = 0.3f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label + if (selected) "×" else "",
            color = if (selected) Accent else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ShutterButton(mode: CamMode, recording: Boolean, busy: Boolean, onClick: () -> Unit) {
    val inner by animateDpAsState(if (recording) 34.dp else 64.dp, label = "inner")
    Box(
        Modifier
            .size(82.dp)
            .clip(CircleShape)
            .clickable(enabled = !busy || recording, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(82.dp).border(4.dp, Color.White, CircleShape))
        Box(
            Modifier
                .size(inner)
                .clip(if (recording) RoundedCornerShape(8.dp) else CircleShape)
                .background(if (mode == CamMode.VIDEO) Rec else Color.White)
        )
        if (busy && !recording) {
            CircularProgressIndicator(Modifier.size(82.dp), color = Accent, strokeWidth = 3.dp)
        }
    }
}

@Composable
private fun GalleryThumb(uri: Uri?, isVideo: Boolean) {
    val context = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, uri) {
        value = if (uri == null) null else withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(uri, Size(160, 160), null).asImageBitmap()
            }.getOrNull()
        }
    }
    Box(
        Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Surface2)
            .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape)
            .clickable { openGallery(context, uri, isVideo) },
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) {
            Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Rounded.PhotoLibrary, null, tint = Color.White)
        }
    }
}

@Composable
private fun GridOverlay(type: String) {
    val fractions = when (type) {
        "4x4" -> listOf(0.25f, 0.5f, 0.75f)
        "golden" -> listOf(0.382f, 0.618f)
        else -> listOf(1f / 3f, 2f / 3f)
    }
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.35f)
        for (f in fractions) {
            val x = size.width * f
            val y = size.height * f
            drawLine(c, Offset(x, 0f), Offset(x, size.height), 1.5f)
            drawLine(c, Offset(0f, y), Offset(size.width, y), 1.5f)
        }
    }
}

@Composable
private fun FocusRing(p: Offset) {
    Box(
        Modifier
            .offset { IntOffset((p.x - 36.dp.toPx()).roundToInt(), (p.y - 36.dp.toPx()).roundToInt()) }
            .size(72.dp)
            .border(2.dp, Accent, CircleShape)
    )
}
