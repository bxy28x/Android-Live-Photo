package com.example.motionphoto

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.TonemapCurve
import android.util.Rational
import kotlin.math.pow
import kotlin.math.roundToInt

/** Renk modu: doygunluk (CCM), kontrast eğrisi, gama ve sıcaklık. Üreticilerin resmi profili değil, benzeri. */
data class Look(
    val id: String, val label: String,
    val sat: Float, val contrast: Float, val gamma: Float, val warm: Float,
    val rgb: FloatArray = floatArrayOf(1f, 1f, 1f),   // R,G,B kanal çarpanı (renk kayması)
    val satRgb: FloatArray? = null,                    // kanal başına doygunluk
    val hue: Float = 0f                                // ton kaydırma (derece)
)

object Looks {
    val all = listOf(
        Look("off", "Orijinal", 1f, 0f, 1f, 1f),
        Look("natural", "Doğal", 1.05f, 0.25f, 0.95f, 1f),
        Look("vivid", "Canlı", 1.3f, 0.5f, 0.92f, 1f),
        Look("leica", "Leica tarzı", 0.88f, 0.8f, 0.9f, 1.03f),
        // Aşağıdakilerde renk kayması, doygunluk ve ton LMC dosyalarından; kontrast eğrisi bana ait
        Look("bluesky", "Blue Sky", 1f, 0.3f, 0.95f, 1f, rgb = floatArrayOf(0.84f, 0.86f, 1.05f)),
        Look("cloudy", "Cloudy Sky", 1.05f, 0.3f, 0.95f, 1f, rgb = floatArrayOf(0.8f, 0.9f, 0.9f)),
        Look("colortone", "Color Tone X", 1.1f, 0.3f, 0.95f, 1f, rgb = floatArrayOf(0.9f, 1f, 1f)),
        Look("iphone17", "iPhone 17", 1f, 0.35f, 0.93f, 1f,
            satRgb = floatArrayOf(1.26f, 1.35f, 1.17f), hue = 1.2f),
        Look("lmc", "LMC matrisi (deneysel)", 1f, 0.35f, 0.95f, 1f)
    )
    fun byId(id: String): Look = all.firstOrNull { it.id == id } ?: all[0]
}

/** LMC dosyasındaki ışık kaynağı oranları (R/G ve B/G) ve yaklaşık renk sıcaklığı (K). */
data class WbPreset(val id: String, val label: String, val rg: Float, val bg: Float, val cct: Float)

val wbPresets = listOf(
    WbPreset("h", "H", 1.07277f, 0.27259f, 2300f),
    WbPreset("a", "A", 0.87653f, 0.33315f, 2856f),
    WbPreset("tl84", "TL84", 0.66994f, 0.40975f, 4000f),
    WbPreset("cw", "CW", 0.5925f, 0.38687f, 4200f),
    WbPreset("f", "F", 0.63122f, 0.39831f, 4150f),
    WbPreset("d50", "D50", 0.56849f, 0.52432f, 5003f),
    WbPreset("d65", "D65", 0.48314f, 0.62205f, 6504f),
    WbPreset("d75", "D75", 0.44877f, 0.6526f, 7504f)
)

object ColorPipeline {

    // XYZ (D50) -> doğrusal sRGB
    private val xyz2srgb = floatArrayOf(
        3.1338561f, -1.6168667f, -0.4906146f,
        -0.9787684f, 1.9161415f, 0.0334540f,
        0.0719453f, -0.2289914f, 1.4052427f
    )

    /** 3x3 çarpım (satır öncelikli): a × b */
    fun mul(a: FloatArray, b: FloatArray): FloatArray = FloatArray(9) { i ->
        val r = i / 3
        val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    /** Kanal başına doygunluk matrisi (satır toplamları 1) */
    fun satRgbMatrix(sr: Float, sg: Float, sb: Float): FloatArray {
        val l = floatArrayOf(0.2126f, 0.7152f, 0.0722f)
        val s = floatArrayOf(sr, sg, sb)
        return FloatArray(9) { i ->
            val r = i / 3
            val c = i % 3
            (1f - s[r]) * l[c] + (if (r == c) s[r] else 0f)
        }
    }

    /** Parlaklığı koruyan ton döndürme (derece) */
    fun hueMatrix(deg: Float): FloatArray {
        val a = Math.toRadians(deg.toDouble())
        val c = Math.cos(a).toFloat()
        val s = Math.sin(a).toFloat()
        return floatArrayOf(
            0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f,
            0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f,
            0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f
        )
    }

    /** Bir modun renk matrisi: ton × doygunluk */
    fun lookMatrix(look: Look): FloatArray {
        val sr = look.satRgb ?: floatArrayOf(look.sat, look.sat, look.sat)
        val sat = satRgbMatrix(sr[0], sr[1], sr[2])
        return if (look.hue != 0f) mul(hueMatrix(look.hue), sat) else sat
    }

    /** Beyaz dengesi kazançlarına kanal çarpanı uygular (yeşil sabit, parlaklık değişmez) */
    fun scaleGains(g: RggbChannelVector, rgb: FloatArray): RggbChannelVector {
        val gm = if (rgb[1] > 0f) rgb[1] else 1f
        return RggbChannelVector(g.red * rgb[0] / gm, g.greenEven, g.greenOdd, g.blue * rgb[2] / gm)
    }

    private fun triple(s: String): FloatArray? {
        val p = s.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return if (p.size == 3) p.toFloatArray() else null
    }

    /** İçe aktarılan LMC config'inden renk profili (varsa) */
    fun profileFromConfig(cfg: MotionConfig): Look? {
        val rgb = triple(cfg.lookRgb)
        val sat = triple(cfg.lookSat)
        if (rgb == null && sat == null && cfg.lookHue == 0f) return null
        return Look("profile", "LMC profili", 1f, 0.3f, 0.95f, 1f,
            rgb = rgb ?: floatArrayOf(1f, 1f, 1f), satRgb = sat, hue = cfg.lookHue)
    }

    /** "a,b,c,d,e,f,g,h,i" biçimindeki 9 sayıyı 3x3 matrise çevirir */
    fun parseMatrix(s: String): FloatArray? {
        val p = s.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return if (p.size == 9) p.toFloatArray() else null
    }

    /** Doygunluk matrisi (doğrusal sRGB). Satır toplamları 1, yani gri değişmez. */
    fun satMatrix(s: Float): FloatArray {
        val lr = 0.2126f
        val lg = 0.7152f
        val lb = 0.0722f
        return floatArrayOf(
            lr * (1 - s) + s, lg * (1 - s), lb * (1 - s),
            lr * (1 - s), lg * (1 - s) + s, lb * (1 - s),
            lr * (1 - s), lg * (1 - s), lb * (1 - s) + s
        )
    }

    fun toFloats(t: ColorSpaceTransform): FloatArray {
        val arr = arrayOfNulls<Rational>(9)
        t.copyElements(arr, 0)
        return FloatArray(9) { arr[it]!!.toFloat() }
    }

    fun toTransform(m: FloatArray): ColorSpaceTransform =
        ColorSpaceTransform(Array(9) { Rational((m[it] * 10000f).roundToInt(), 10000) })

    private fun illuminantCct(ill: Int): Float = when (ill) {
        17, 3 -> 2856f          // standart A, tungsten
        21 -> 6504f             // D65
        23 -> 5003f             // D50
        22 -> 7504f             // D75
        20 -> 5503f             // D55
        1, 4, 9 -> 5500f        // gün ışığı, flaş, güzel hava
        10 -> 6500f             // bulutlu
        11 -> 7500f             // gölge
        12 -> 6430f
        13 -> 5000f
        14 -> 4200f
        15 -> 3500f
        2 -> 4200f              // floresan
        18 -> 4874f
        19 -> 6774f
        24 -> 3200f
        else -> 6504f
    }

    /** Sensörün forward matrisini (beyaz dengeli sensör RGB -> XYZ D50) verilen CCT için karıştırır. */
    fun forwardMatrix(ch: CameraCharacteristics, cct: Float): FloatArray? {
        val fm1 = ch.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)?.let { toFloats(it) } ?: return null
        val fm2 = ch.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)?.let { toFloats(it) } ?: return fm1
        val c1 = illuminantCct((ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.toInt()) ?: 17)
        val c2 = illuminantCct((ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()) ?: 21)
        if (c1 == c2) return fm1
        val t = ((1f / cct - 1f / c1) / (1f / c2 - 1f / c1)).coerceIn(0f, 1f)
        return FloatArray(9) { fm1[it] + t * (fm2[it] - fm1[it]) }
    }

    /** sensör RGB -> doğrusal sRGB matrisi, verilen CCT için */
    fun srgbMatrix(ch: CameraCharacteristics, cct: Float): FloatArray? =
        forwardMatrix(ch, cct)?.let { mul(xyz2srgb, it) }

    fun gains(rg: Float, bg: Float, warm: Float = 1f): RggbChannelVector =
        RggbChannelVector(warm / rg, 1f, 1f, 1f / (bg * warm))

    /** Kontrast eğrisi (S eğrisi + gama). n nokta, (x,y) çiftleri. */
    fun toneCurve(look: Look, points: Int): TonemapCurve {
        val n = points.coerceIn(8, 64)
        val c = FloatArray(n * 2)
        for (i in 0 until n) {
            val x = i / (n - 1f)
            val g = x.pow(look.gamma)
            val s = g * g * (3f - 2f * g)
            c[2 * i] = x
            c[2 * i + 1] = (g + look.contrast * (s - g)).coerceIn(0f, 1f)
        }
        return TonemapCurve(c, c, c)
    }
}
