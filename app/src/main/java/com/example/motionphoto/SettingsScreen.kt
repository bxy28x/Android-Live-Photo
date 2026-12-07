@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.motionphoto

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    cfg: MotionConfig,
    onChange: (MotionConfig) -> Unit,
    onReset: () -> Unit,
    onImport: (Uri) -> Unit,
    onExport: (Uri) -> Unit,
    onBack: () -> Unit
) {
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImport(uri)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/xml")) { uri ->
        if (uri != null) onExport(uri)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = TextHi)
            }
            Text("Ayarlar", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TextHi)
        }

        SettingsCard("Hareketli Fotoğraf") {
            SliderRow("Deklanşörden önce", "${cfg.preRollMs} ms", cfg.preRollMs.toFloat(), 0f..3000f, 29) {
                onChange(cfg.copy(preRollMs = it.roundToInt()))
            }
            SliderRow("Deklanşörden sonra", "${cfg.postRollMs} ms", cfg.postRollMs.toFloat(), 0f..3000f, 29) {
                onChange(cfg.copy(postRollMs = it.roundToInt()))
            }
            val hevcOk = remember { hevcAvailable() }
            ChoiceRow(
                if (hevcOk) "Video codec" else "Video codec (bu telefonda HEVC yok)",
                if (hevcOk) listOf("avc" to "H.264 (uyumlu)", "hevc" to "HEVC (küçük dosya)")
                else listOf("avc" to "H.264"),
                if (hevcOk) cfg.liveCodec else "avc"
            ) { onChange(cfg.copy(liveCodec = it)) }
        }

        SettingsCard("Fotoğraf") {
            SliderRow("JPEG kalitesi", "${cfg.jpegQuality}", cfg.jpegQuality.toFloat(), 50f..100f, 49) {
                onChange(cfg.copy(jpegQuality = it.roundToInt()))
            }
            ChoiceRow(
                "Çekim modu",
                listOf("quality" to "Kalite", "latency" to "Hız"),
                cfg.captureMode
            ) { onChange(cfg.copy(captureMode = it)) }
            SwitchRow("HDR başlangıçta açık", cfg.hdr) { onChange(cfg.copy(hdr = it)) }
            SwitchRow("Çoklu kare HDR+ (hafif)", cfg.multiFrame) {
                onChange(cfg.copy(multiFrame = it, raw = if (it) false else cfg.raw))
            }
            if (cfg.multiFrame) {
                SliderRow("Birleştirilecek kare", "${cfg.multiFrameCount}", cfg.multiFrameCount.toFloat(), 3f..10f, 6) {
                    onChange(cfg.copy(multiFrameCount = it.roundToInt()))
                }
            }
            SwitchRow("RAW (DNG) + JPEG", cfg.raw) {
                onChange(cfg.copy(raw = it, multiFrame = if (it) false else cfg.multiFrame))
            }
            SwitchRow("Ön kamera aynalı kaydet", cfg.selfieMirror) { onChange(cfg.copy(selfieMirror = it)) }
            SwitchRow("Konum etiketi (GPS)", cfg.geotag) { onChange(cfg.copy(geotag = it)) }
        }

        SettingsCard("Video") {
            ChoiceRow(
                "Çözünürlük",
                listOf("hd" to "HD", "fhd" to "Full HD", "uhd" to "4K"),
                cfg.videoQuality
            ) { onChange(cfg.copy(videoQuality = it)) }
            ChoiceRow(
                "Kare hızı",
                listOf("24" to "24", "30" to "30", "60" to "60"),
                cfg.recordFps.toString()
            ) { onChange(cfg.copy(recordFps = it.toInt())) }
            SliderRow(
                "Bitrate",
                if (cfg.recordBitrateMbps == 0) "Otomatik" else "${cfg.recordBitrateMbps} Mbps",
                cfg.recordBitrateMbps.toFloat(), 0f..60f, 59
            ) { onChange(cfg.copy(recordBitrateMbps = it.roundToInt())) }
            SwitchRow("Ses kaydı", cfg.audio) { onChange(cfg.copy(audio = it)) }
            SwitchRow("Ses zoom (deneysel)", cfg.audioZoom) { onChange(cfg.copy(audioZoom = it)) }
        }

        SettingsCard("Kontroller") {
            ChoiceRow(
                "Izgara",
                listOf("off" to "Kapalı", "3x3" to "3×3", "4x4" to "4×4", "golden" to "Altın oran"),
                cfg.grid
            ) { onChange(cfg.copy(grid = it)) }
            ChoiceRow(
                "Çift dokunuş",
                listOf("zoom" to "Zoom", "none" to "Yok"),
                cfg.doubleTap
            ) { onChange(cfg.copy(doubleTap = it)) }
            ChoiceRow(
                "Ses tuşları",
                listOf("shutter" to "Deklanşör", "zoom" to "Zoom", "none" to "Yok"),
                cfg.volumeKey
            ) { onChange(cfg.copy(volumeKey = it)) }
            SliderRow("En yüksek zoom", "${cfg.maxZoom}×", cfg.maxZoom.toFloat(), 2f..30f, 27) {
                onChange(cfg.copy(maxZoom = it.roundToInt()))
            }
        }

        SettingsCard("Genel") {
            SwitchRow("Deklanşör sesi", cfg.shutterSound) { onChange(cfg.copy(shutterSound = it)) }
            SwitchRow("OIS açık başla (destekleyen telefonlarda)", cfg.ois) { onChange(cfg.copy(ois = it)) }
            ChoiceRow(
                "Başlangıç kamerası",
                listOf("back" to "Arka", "front" to "Ön"),
                cfg.camera
            ) { onChange(cfg.copy(camera = it)) }
        }

        SettingsCard("XML config (${cfg.name})") {
            Text(
                "Kendi XML'ini veya bir LMC (Google Camera) config dosyasını seçebilirsin. " +
                    "LMC dosyasından uygulamanın desteklediği ayarlar alınır, gerisi yok sayılır.",
                color = TextLo, fontSize = 13.sp
            )
            if (cfg.lookRgb.isNotEmpty() || cfg.lookSat.isNotEmpty() || cfg.lookHue != 0f) {
                Text(
                    "LMC renk profili yüklü. Kamerada Pro paneli > Renk modu > LMC profili.",
                    color = Accent, fontSize = 13.sp
                )
            }
            if (cfg.lmcMatrix.isNotEmpty()) {
                Text(
                    "LMC renk matrisi yüklü. Kamerada Pro paneli > Renk modu > LMC matrisi.",
                    color = Accent, fontSize = 13.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { importer.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) {
                    Text("XML yükle")
                }
                OutlinedButton(
                    onClick = { exporter.launch("motioncam_config.xml") },
                    modifier = Modifier.weight(1f)
                ) { Text("Dışa aktar") }
            }
            TextButton(onClick = onReset) { Text("Varsayılana dön", color = Rec) }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Surface1)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Accent)
        content()
    }
}

@Composable
private fun SliderRow(
    label: String, valueText: String, value: Float,
    range: ClosedFloatingPointRange<Float>, steps: Int, onValue: (Float) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = TextHi, fontSize = 14.sp)
            Text(valueText, color = TextLo, fontSize = 14.sp)
        }
        Slider(
            value = value, onValueChange = onValue, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent)
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextHi, fontSize = 14.sp)
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Bg)
        )
    }
}

@Composable
private fun ChoiceRow(
    label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = TextHi, fontSize = 14.sp)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { (value, text) ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    label = { Text(text) }
                )
            }
        }
    }
}
