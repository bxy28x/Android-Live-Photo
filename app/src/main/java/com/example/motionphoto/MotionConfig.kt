package com.example.motionphoto

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import kotlin.math.abs

/** Uygulama ayarları. Kendi XML'inden veya LMC (GCam) XML'inden okunur. */
data class MotionConfig(
    val name: String = "Varsayilan",
    val preRollMs: Int = 1500,
    val postRollMs: Int = 1500,
    val flash: String = "off",             // on | auto | off  (başlangıç değeri)
    val camera: String = "back",           // back | front     (başlangıç değeri)
    val videoBitrate: Int = 8_000_000,     // hareketli fotoğraf videosu
    val videoFps: Int = 30,
    val analysisWidth: Int = 1280,
    val analysisHeight: Int = 960,
    val jpegQuality: Int = 95,
    val captureMode: String = "quality",   // quality | latency
    val saveFolder: String = "MotionCam",
    val filePrefix: String = "MC_",
    val videoQuality: String = "fhd",      // hd | fhd | uhd
    val audio: Boolean = true,
    val shutterSound: Boolean = true,
    val hdr: Boolean = false,              // başlangıçta HDR açık mı
    val selfieMirror: Boolean = false,     // ön kamera fotoğrafı aynalı kaydedilsin mi
    val grid: String = "off",              // off | 3x3 | 4x4 | golden
    val doubleTap: String = "zoom",        // zoom | none
    val volumeKey: String = "shutter",     // shutter | zoom | none
    val geotag: Boolean = false,           // fotoğrafa konum yaz
    val recordFps: Int = 30,               // video kare hızı: 24 | 30 | 60
    val recordBitrateMbps: Int = 0,        // video bitrate (Mbps), 0 = otomatik
    val maxZoom: Int = 10,                 // en yüksek zoom
    val audioZoom: Boolean = false,        // videoda ses zoom (deneysel)
    val liveCodec: String = "avc",         // hareketli foto videosu: avc | hevc
    val multiFrame: Boolean = false,       // çoklu kare HDR+ (hafif), fotoğraf modunda
    val multiFrameCount: Int = 6,          // kaç kare birleştirilsin (3-10)
    val raw: Boolean = false,              // RAW (DNG) + JPEG
    val ois: Boolean = false,              // OIS başlangıçta açık
    val lmcMatrix: String = "",            // 9 sayı: 3x3 renk matrisi (LMC rr..bb)
    val lookRgb: String = "",              // 3 sayı: R,G,B kanal çarpanı (LMC red/green/blue_key)
    val lookSat: String = "",              // 3 sayı: R,G,B doygunluk (LMC satCCT)
    val lookHue: Float = 0f                // renk tonu kaydırma (derece)
) {
    fun toXml(): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")
        fun onOff(b: Boolean) = if (b) "on" else "off"
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<config name=\"${esc(name)}\">\n")
        fun p(k: String, v: String) { sb.append("    <param key=\"$k\" value=\"${esc(v)}\"/>\n") }
        p("preRollMs", preRollMs.toString())
        p("postRollMs", postRollMs.toString())
        p("flash", flash)
        p("camera", camera)
        p("videoBitrate", videoBitrate.toString())
        p("videoFps", videoFps.toString())
        p("analysisWidth", analysisWidth.toString())
        p("analysisHeight", analysisHeight.toString())
        p("jpegQuality", jpegQuality.toString())
        p("captureMode", captureMode)
        p("saveFolder", saveFolder)
        p("filePrefix", filePrefix)
        p("videoQuality", videoQuality)
        p("audio", onOff(audio))
        p("shutterSound", onOff(shutterSound))
        p("hdr", onOff(hdr))
        p("selfieMirror", onOff(selfieMirror))
        p("grid", grid)
        p("doubleTap", doubleTap)
        p("volumeKey", volumeKey)
        p("geotag", onOff(geotag))
        p("recordFps", recordFps.toString())
        p("recordBitrateMbps", recordBitrateMbps.toString())
        p("maxZoom", maxZoom.toString())
        p("audioZoom", onOff(audioZoom))
        p("liveCodec", liveCodec)
        p("multiFrame", onOff(multiFrame))
        p("multiFrameCount", multiFrameCount.toString())
        p("raw", onOff(raw))
        p("ois", onOff(ois))
        if (lmcMatrix.isNotEmpty()) p("lmcMatrix", lmcMatrix)
        if (lookRgb.isNotEmpty()) p("lookRgb", lookRgb)
        if (lookSat.isNotEmpty()) p("lookSat", lookSat)
        if (lookHue != 0f) p("lookHue", lookHue.toString())
        sb.append("</config>\n")
        return sb.toString()
    }

    companion object {
        fun parse(input: InputStream): MotionConfig = parseWithReport(input).first

        /** Dönüş: (config, LMC'den alınan ayarların listesi). Kendi XML'inde liste boştur. */
        fun parseWithReport(input: InputStream): Pair<MotionConfig, List<String>> {
            val p = Xml.newPullParser()
            p.setInput(input, "UTF-8")
            var ev = p.eventType
            while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = p.next()
            require(ev == XmlPullParser.START_TAG) { "Geçersiz XML" }
            return when (p.name) {
                "map" -> parseLmc(p)
                "config" -> Pair(parseOwn(p), emptyList())
                else -> throw IllegalArgumentException("Tanınmayan XML: <${p.name}>")
            }
        }

        private fun parseOwn(p: XmlPullParser): MotionConfig {
            val map = HashMap<String, String>()
            val name = p.getAttributeValue(null, "name")
            var ev = p.next()
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "param") {
                    val k = p.getAttributeValue(null, "key")
                    val v = p.getAttributeValue(null, "value")
                    if (k != null && v != null) map[k.trim()] = v.trim()
                }
                ev = p.next()
            }
            return from(map, name)
        }

        /** LMC 8.x (Google Camera port) ayar dosyası: <map><string name=".."> ... */
        private fun parseLmc(p: XmlPullParser): Pair<MotionConfig, List<String>> {
            val raw = HashMap<String, String>()
            var ev = p.next()
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    val key = p.getAttributeValue(null, "name")
                    when (p.name) {
                        "string" -> {
                            val t = try { p.nextText() } catch (e: Exception) { "" }
                            if (key != null) raw[key] = t.trim()
                        }
                        "boolean", "int", "long", "float" ->
                            if (key != null) raw[key] = p.getAttributeValue(null, "value") ?: ""
                    }
                }
                ev = p.next()
            }

            val map = HashMap<String, String>()
            val used = ArrayList<String>()
            fun take(lmcKey: String, ourKey: String, conv: (String) -> String? = { it }) {
                val v = raw[lmcKey] ?: return
                val out = conv(v) ?: return
                map[ourKey] = out
                used.add("$lmcKey -> $ourKey = $out")
            }
            fun onOff(v: String) = if (v == "1" || v.lowercase() == "on" || v.lowercase() == "true") "on" else "off"

            take("pref_qjpg_key", "jpegQuality")
            take("pref_camera_grid_lines_mode", "grid") { if (it == "0") "off" else "3x3" }
            take("pref_double_tap_key", "doubleTap") { if (it == "zoom") "zoom" else "none" }
            take("pref_volume_key_action", "volumeKey") {
                when (it) { "shutter" -> "shutter"; "zoom" -> "zoom"; else -> "none" }
            }
            take("pref_camera_selfie_mirror_key", "selfieMirror") { onOff(it) }
            val snd = raw["pref_camera_single_shot_sound_key"] ?: raw["pref_camera_sounds_key"]
            if (snd != null) {
                map["shutterSound"] = onOff(snd)
                used.add("pref_camera_single_shot_sound_key -> shutterSound = ${onOff(snd)}")
            }
            take("pref_camera_recordlocation_key", "geotag") { onOff(it) }
            take("pref_camera_hdr_plus_key", "hdr") { onOff(it) }
            take("pref_video_resolution", "videoQuality") {
                when {
                    it.contains("2160") -> "uhd"
                    it.contains("1080") -> "fhd"
                    it.contains("720") -> "hd"
                    else -> null
                }
            }
            take("pref_video_fps_4k_key", "recordFps") { v -> v.filter { c -> c.isDigit() }.ifEmpty { null } }
            take("pref_max_zoom_key", "maxZoom")
            take("pref_camera_raw_output_key", "raw") { onOff(it) }
            take("pref_audio_zoom_key", "audioZoom") { onOff(it) }
            take("pref_ois_key", "ois") { onOff(it) }
            take("pref_frames_hdr_key", "multiFrameCount")
            take("pref_video_hevc_setting_key", "liveCodec") { if (it == "1") "hevc" else "avc" }
            // LMC özel renk matrisi: rr rg rb / gr gg gb / br bg bb
            val matrixNames = listOf("rr", "rg", "rb", "gr", "gg", "gb", "br", "bg", "bb")
            val nums = matrixNames.mapNotNull { raw["${it}_0_key"]?.toFloatOrNull() }
            if (nums.size == 9) {
                map["lmcMatrix"] = nums.joinToString(",")
                used.add("rr..bb -> lmcMatrix = ${nums.joinToString(",")}")
            }
            // LMC renk ayarları: kanal çarpanları, doygunluk, ton kaydırma
            val rgbN = listOf("red_key_main", "green_key_main", "blue_key_main").map { raw[it]?.toFloatOrNull() ?: 1f }
            if (rgbN.any { abs(it - 1f) > 0.001f }) {
                map["lookRgb"] = rgbN.joinToString(",")
                used.add("red/green/blue_key -> lookRgb = ${rgbN.joinToString(",")}")
            }
            val satGlobal = raw["pref_satCCT_key"]?.toFloatOrNull() ?: 1f
            val satN = listOf("pref_satCCT_R_key", "pref_satCCT_G_key", "pref_satCCT_B_key")
                .map { (raw[it]?.toFloatOrNull() ?: 1f) * satGlobal }
            if (satN.any { abs(it - 1f) > 0.001f }) {
                map["lookSat"] = satN.joinToString(",")
                used.add("satCCT -> lookSat = ${satN.joinToString(",")}")
            }
            val hueN = raw["pref_global_hue_key"]?.toFloatOrNull() ?: 0f
            if (abs(hueN) > 0.001f) {
                map["lookHue"] = hueN.toString()
                used.add("pref_global_hue_key -> lookHue = $hueN")
            }

            return Pair(from(map, "LMC"), used)
        }

        private fun from(map: Map<String, String>, name: String?): MotionConfig {
            val d = MotionConfig()
            fun int(k: String, def: Int, lo: Int, hi: Int) =
                (map[k]?.toIntOrNull() ?: def).coerceIn(lo, hi)
            fun choice(k: String, def: String, allowed: List<String>) =
                map[k]?.lowercase()?.takeIf { it in allowed } ?: def
            fun clean(k: String, def: String, extra: String) =
                map[k]?.filter { it.isLetterOrDigit() || it in extra }?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: def
            fun bool(k: String, def: Boolean) =
                map[k]?.lowercase()?.let { it == "on" || it == "true" || it == "1" || it == "yes" } ?: def

            fun triple(v: String?): String {
                val p = v?.split(",")?.mapNotNull { it.trim().toFloatOrNull() } ?: return ""
                return if (p.size == 3) p.joinToString(",") else ""
            }
            val fps = int("recordFps", d.recordFps, 24, 60)
            val snappedFps = listOf(24, 30, 60).minByOrNull { abs(it - fps) } ?: 30

            return MotionConfig(
                name = name?.takeIf { it.isNotBlank() } ?: "Config",
                preRollMs = int("preRollMs", d.preRollMs, 0, 3000),
                postRollMs = int("postRollMs", d.postRollMs, 0, 3000),
                flash = choice("flash", d.flash, listOf("on", "auto", "off")),
                camera = choice("camera", d.camera, listOf("back", "front")),
                videoBitrate = int("videoBitrate", d.videoBitrate, 1_000_000, 30_000_000),
                videoFps = int("videoFps", d.videoFps, 15, 60),
                analysisWidth = int("analysisWidth", d.analysisWidth, 320, 1920),
                analysisHeight = int("analysisHeight", d.analysisHeight, 240, 1440),
                jpegQuality = int("jpegQuality", d.jpegQuality, 50, 100),
                captureMode = choice("captureMode", d.captureMode, listOf("quality", "latency")),
                saveFolder = clean("saveFolder", d.saveFolder, "_- "),
                filePrefix = clean("filePrefix", d.filePrefix, "_-"),
                videoQuality = choice("videoQuality", d.videoQuality, listOf("hd", "fhd", "uhd")),
                audio = bool("audio", d.audio),
                shutterSound = bool("shutterSound", d.shutterSound),
                hdr = bool("hdr", d.hdr),
                selfieMirror = bool("selfieMirror", d.selfieMirror),
                grid = choice("grid", d.grid, listOf("off", "3x3", "4x4", "golden")),
                doubleTap = choice("doubleTap", d.doubleTap, listOf("zoom", "none")),
                volumeKey = choice("volumeKey", d.volumeKey, listOf("shutter", "zoom", "none")),
                geotag = bool("geotag", d.geotag),
                recordFps = snappedFps,
                recordBitrateMbps = int("recordBitrateMbps", d.recordBitrateMbps, 0, 100),
                maxZoom = int("maxZoom", d.maxZoom, 2, 30),
                audioZoom = bool("audioZoom", d.audioZoom),
                liveCodec = choice("liveCodec", d.liveCodec, listOf("avc", "hevc")),
                multiFrame = bool("multiFrame", d.multiFrame),
                multiFrameCount = int("multiFrameCount", d.multiFrameCount, 3, 10),
                raw = bool("raw", d.raw),
                ois = bool("ois", d.ois),
                lmcMatrix = map["lmcMatrix"]?.let { m ->
                    val parts = m.split(",").mapNotNull { it.trim().toFloatOrNull() }
                    if (parts.size == 9) parts.joinToString(",") else ""
                } ?: "",
                lookRgb = triple(map["lookRgb"]),
                lookSat = triple(map["lookSat"]),
                lookHue = (map["lookHue"]?.toFloatOrNull() ?: 0f).coerceIn(-180f, 180f)
            )
        }
    }
}

object ConfigStore {
    private const val FILE = "config.xml"

    fun load(ctx: Context): MotionConfig {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return MotionConfig()
        return runCatching { f.inputStream().use { MotionConfig.parse(it) } }
            .getOrDefault(MotionConfig())
    }

    fun save(ctx: Context, cfg: MotionConfig) {
        File(ctx.filesDir, FILE).writeText(cfg.toXml())
    }

    fun reset(ctx: Context) {
        File(ctx.filesDir, FILE).delete()
    }
}
