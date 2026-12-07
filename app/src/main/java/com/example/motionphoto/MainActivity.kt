package com.example.motionphoto

import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayInputStream

enum class Screen { WELCOME, CAMERA, SETTINGS }

class MainActivity : ComponentActivity() {

    private lateinit var engine: CameraEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        engine = CameraEngine(this)
        engine.toast = { msg ->
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        }
        setContent {
            MotionCamTheme { MotionCamApp(engine) }
        }
    }

    // Ses tuşları (kamera ekranındayken deklanşör veya zoom)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val handler = engine.onVolumeKey
            if (handler != null) {
                if ((event?.repeatCount ?: 0) == 0) {
                    if (handler(keyCode)) return true
                } else {
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.destroy()
    }
}

@Composable
fun MotionCamApp(engine: CameraEngine) {
    val context = LocalContext.current
    var screen by remember { mutableStateOf(Screen.WELCOME) }
    var settingsFrom by remember { mutableStateOf(Screen.WELCOME) }
    var mode by remember { mutableStateOf(CamMode.PHOTO) }
    var cfg by remember { mutableStateOf(ConfigStore.load(context)) }

    fun openSettings() {
        settingsFrom = screen
        screen = Screen.SETTINGS
    }

    BackHandler(enabled = screen != Screen.WELCOME) {
        screen = if (screen == Screen.SETTINGS) settingsFrom else Screen.WELCOME
    }

    when (screen) {
        Screen.WELCOME -> WelcomeScreen(
            onMode = { m -> mode = m; screen = Screen.CAMERA },
            onSettings = { openSettings() },
            onGallery = { openGallery(context, engine.lastUri.value, engine.lastIsVideo.value) }
        )

        Screen.CAMERA -> CameraScreen(
            engine = engine,
            cfg = cfg,
            initialMode = mode,
            onHome = { screen = Screen.WELCOME },
            onSettings = { openSettings() }
        )

        Screen.SETTINGS -> SettingsScreen(
            cfg = cfg,
            onChange = { c -> cfg = c; ConfigStore.save(context, c) },
            onReset = {
                ConfigStore.reset(context)
                cfg = MotionConfig()
                engine.toast("Varsayılan ayarlar")
            },
            onImport = { uri ->
                try {
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    val (c, used) = MotionConfig.parseWithReport(ByteArrayInputStream(bytes))
                    cfg = c
                    ConfigStore.save(context, c)
                    if (used.isEmpty()) engine.toast("Config yüklendi: ${c.name}")
                    else engine.toast("LMC config yüklendi: ${used.size} ayar alındı")
                } catch (e: Exception) {
                    engine.toast("Config hatalı: ${e.message}")
                }
            },
            onExport = { uri ->
                try {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(cfg.toXml().toByteArray(Charsets.UTF_8))
                    }
                    engine.toast("Config kaydedildi")
                } catch (e: Exception) {
                    engine.toast("Kaydedilemedi: ${e.message}")
                }
            },
            onBack = { screen = settingsFrom }
        )
    }
}
