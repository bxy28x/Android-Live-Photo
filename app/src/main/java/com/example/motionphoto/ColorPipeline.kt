package com.example.motionphoto

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.TonemapCurve
import android.util.Rational
import kotlin.math.pow
import kotlin.math.roundToInt

/** Renk modu: doygunluk (CCM), kontrast eğrisi, gama ve sıcaklık. Üreticilerin resmi profili değil, benzeri. */
data class Look(val id: String, val label: String, val sat: Float, val contrast: Float, val gamma: Float, val warm: Float)

object Looks {
    val all = listOf(
        Look("off", "Orijinal", 1f, 0f, 1f, 1f),
        Look("natural", "Doğal", 1.05f, 0.25f, 0.95f, 1f),
        Look("vivid", "Canlı", 1.3f, 0.5f, 0.92f, 1f),
        Look("leica", "Leica tarzı", 0.88f, 0.8f, 0.9f, 1.03f)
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
