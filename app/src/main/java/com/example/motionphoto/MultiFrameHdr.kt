package com.example.motionphoto

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** Bir YUV kare: Y tam çözünürlük, U ve V yarım çözünürlük (düz diziler). */
class BurstFrame(
    val w: Int, val h: Int,
    val y: ByteArray, val u: ByteArray, val v: ByteArray,
    val rotation: Int
)

/** Deklanşöre basınca ardışık N kareyi kopyalar. */
class BurstCollector : ImageAnalysis.Analyzer {
    private val lock = Any()
    private val frames = ArrayList<BurstFrame>()
    private var need = 0
    private var callback: ((List<BurstFrame>) -> Unit)? = null

    fun start(count: Int, onDone: (List<BurstFrame>) -> Unit) {
        synchronized(lock) {
            frames.clear()
            need = count
            callback = onDone
        }
    }

    fun cancel() {
        synchronized(lock) {
            need = 0
            frames.clear()
            callback = null
        }
    }

    override fun analyze(image: ImageProxy) {
        try {
            val wanted = synchronized(lock) { need > 0 }
            if (!wanted) return
            val f = copy(image)
            val finished: Pair<List<BurstFrame>, ((List<BurstFrame>) -> Unit)?>? = synchronized(lock) {
                if (need > 0) {
                    frames.add(f)
                    need--
                    if (need == 0) {
                        val list = ArrayList(frames)
                        val cb = callback
                        callback = null
                        frames.clear()
                        Pair(list, cb)
                    } else null
                } else null
            }
            finished?.second?.invoke(finished.first)
        } finally {
            image.close()
        }
    }

    private fun copy(img: ImageProxy): BurstFrame {
        val w = img.width
        val h = img.height
        val yP = img.planes[0]
        val uP = img.planes[1]
        val vP = img.planes[2]
        val y = ByteArray(w * h)
        val yb = yP.buffer
        for (r in 0 until h) {
            yb.position(r * yP.rowStride)
            yb.get(y, r * w, w)
        }
        val cw = w / 2
        val ch = h / 2
        val u = ByteArray(cw * ch)
        val v = ByteArray(cw * ch)
        val ub = uP.buffer
        val vb = vP.buffer
        for (r in 0 until ch) {
            for (c in 0 until cw) {
                u[r * cw + c] = ub.get(r * uP.rowStride + c * uP.pixelStride)
                v[r * cw + c] = vb.get(r * vP.rowStride + c * vP.pixelStride)
            }
        }
        return BurstFrame(w, h, y, u, v, img.imageInfo.rotationDegrees)
    }
}

/**
 * Hafif HDR+ benzeri birleştirme:
 *  1) en keskin kareyi referans seç
 *  2) diğer kareleri referansa kaydır (önce 1/4 ölçekte, sonra tam ölçekte SAD araması)
 *  3) piksel piksel ağırlıklı ortalama (referanstan çok sapan piksel az ağırlık alır: hareket/gölge)
 *  4) gölgeleri açan ton eğrisi uygula, JPEG yaz
 */
object MultiFrameMerger {

    fun merge(frames: List<BurstFrame>, jpegQuality: Int, out: OutputStream): Boolean {
        if (frames.isEmpty()) return false
        val w = frames[0].w
        val h = frames[0].h
        val n = w * h
        val cw = w / 2
        val ch = h / 2

        // 1) referans
        var refIdx = 0
        var best = -1L
        for ((i, f) in frames.withIndex()) {
            val s = sharpness(f.y, w, h)
            if (s > best) { best = s; refIdx = i }
        }
        val ref = frames[refIdx]

        // 2-3) hizala ve birleştir
        val accY = FloatArray(n)
        val wsum = FloatArray(n)
        val accU = FloatArray(cw * ch)
        val accV = FloatArray(cw * ch)
        val wsumC = FloatArray(cw * ch)
        for (i in 0 until n) { accY[i] = (ref.y[i].toInt() and 0xFF).toFloat(); wsum[i] = 1f }
        for (i in 0 until cw * ch) {
            accU[i] = (ref.u[i].toInt() and 0xFF).toFloat()
            accV[i] = (ref.v[i].toInt() and 0xFF).toFloat()
            wsumC[i] = 1f
        }

        val sigma = 18f
        val lut = FloatArray(256) { d -> exp(-(d * d) / (2f * sigma * sigma)) }
        val refSmall = down4(ref.y, w, h)

        for ((idx, f) in frames.withIndex()) {
            if (idx == refIdx) continue
            val (dx, dy) = findShift(ref.y, refSmall, f.y, w, h)
            for (y in 0 until h) {
                val sy = y + dy
                if (sy < 0 || sy >= h) continue
                for (x in 0 until w) {
                    val sx = x + dx
                    if (sx < 0 || sx >= w) continue
                    val r = ref.y[y * w + x].toInt() and 0xFF
                    val v = f.y[sy * w + sx].toInt() and 0xFF
                    val wt = lut[abs(r - v)]
                    val i = y * w + x
                    accY[i] += wt * v
                    wsum[i] += wt
                    if ((x and 1) == 0 && (y and 1) == 0) {
                        val ci = (y shr 1) * cw + (x shr 1)
                        val si = (sy shr 1) * cw + (sx shr 1)
                        accU[ci] += wt * (f.u[si].toInt() and 0xFF)
                        accV[ci] += wt * (f.v[si].toInt() and 0xFF)
                        wsumC[ci] += wt
                    }
                }
            }
        }

        // 4) ton eğrisi: gölge aç + hafif kontrast
        val tone = IntArray(256) { i ->
            val x = i / 255f
            val g = x.pow(0.82f)
            val s = g * g * (3f - 2f * g)
            ((g + 0.25f * (s - g)) * 255f).roundToInt().coerceIn(0, 255)
        }
        val px = IntArray(n)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val yy = tone[(accY[i] / wsum[i]).roundToInt().coerceIn(0, 255)].toFloat()
                val ci = (y shr 1) * cw + (x shr 1)
                val u = (accU[ci] / wsumC[ci] - 128f) * 1.1f
                val v = (accV[ci] / wsumC[ci] - 128f) * 1.1f
                val r = (yy + 1.402f * v).roundToInt().coerceIn(0, 255)
                val g = (yy - 0.344136f * u - 0.714136f * v).roundToInt().coerceIn(0, 255)
                val b = (yy + 1.772f * u).roundToInt().coerceIn(0, 255)
                px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        var bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        if (ref.rotation != 0) {
            val m = Matrix().apply { postRotate(ref.rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
            bmp.recycle()
            bmp = rotated
        }
        val ok = bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
        bmp.recycle()
        return ok
    }

    /** Yatay gradyan toplamı (seyrek örnekleme) */
    private fun sharpness(y: ByteArray, w: Int, h: Int): Long {
        var s = 0L
        var j = 2
        while (j < h - 2) {
            var i = 2
            while (i < w - 2) {
                s += abs((y[j * w + i + 1].toInt() and 0xFF) - (y[j * w + i - 1].toInt() and 0xFF))
                i += 4
            }
            j += 4
        }
        return s
    }

    private fun down4(y: ByteArray, w: Int, h: Int): ByteArray {
        val sw = w / 4
        val sh = h / 4
        val o = ByteArray(sw * sh)
        for (j in 0 until sh) {
            for (i in 0 until sw) {
                var s = 0
                for (dj in 0 until 4) {
                    val row = (j * 4 + dj) * w + i * 4
                    for (di in 0 until 4) s += y[row + di].toInt() and 0xFF
                }
                o[j * sw + i] = (s shr 4).toByte()
            }
        }
        return o
    }

    /** (dx, dy): kare[x+dx, y+dy] referans[x, y] ile eşleşir. */
    private fun findShift(refY: ByteArray, refSmall: ByteArray, fy: ByteArray, w: Int, h: Int): Pair<Int, Int> {
        val sw = w / 4
        val sh = h / 4
        val small = down4(fy, w, h)
        // kaba arama: 1/4 ölçekte ±8 (tam ölçekte ±32 piksel)
        val (cx, cy) = search(refSmall, small, sw, sh, 0, 0, 8, 2, 10)
        // ince arama: tam ölçekte ±3
        return search(refY, fy, w, h, cx * 4, cy * 4, 3, 4, 40)
    }

    private fun search(
        a: ByteArray, b: ByteArray, w: Int, h: Int,
        cx: Int, cy: Int, range: Int, step: Int, margin: Int
    ): Pair<Int, Int> {
        var best = Long.MAX_VALUE
        var bx = cx
        var by = cy
        for (dy in cy - range..cy + range) {
            for (dx in cx - range..cx + range) {
                var sad = 0L
                var j = margin
                while (j < h - margin) {
                    var i = margin
                    val rowA = j * w
                    val rowB = (j + dy) * w + dx
                    while (i < w - margin) {
                        sad += abs((a[rowA + i].toInt() and 0xFF) - (b[rowB + i].toInt() and 0xFF))
                        i += step
                    }
                    j += step
                }
                if (sad < best) { best = sad; bx = dx; by = dy }
            }
        }
        return Pair(bx, by)
    }
}
