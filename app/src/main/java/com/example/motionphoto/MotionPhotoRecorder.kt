package com.example.motionphoto

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.io.File
import java.nio.ByteBuffer

/**
 * Kamera karelerini sürekli H.264'e çevirir ve son ~1,5 sn'yi halka tamponda tutur.
 * Deklanşörde freeze() ile tampon dondurulur, writeVideo() ile MP4 yazılır.
 */
class MotionPhotoRecorder(
    private val preRollUs: Long = 1_500_000L,
    private val bitrate: Int = 8_000_000,
    private val fps: Int = 30,
    private val mime: String = MediaFormat.MIMETYPE_VIDEO_AVC
) : ImageAnalysis.Analyzer {

    private class Frame(val data: ByteArray, val ptsUs: Long, val key: Boolean)

    private val lock = Any()
    private val frames = ArrayDeque<Frame>()
    private var codec: MediaCodec? = null
    private var format: MediaFormat? = null
    private var rotation = 0
    private var frozen = false
    private var lastPtsUs = 0L
    private var momentPtsUs = 0L
    private val info = MediaCodec.BufferInfo()
    private var rowBuf = ByteArray(0)

    fun freeze() = synchronized(lock) { frozen = true }
    fun unfreeze() = synchronized(lock) { frozen = false }
    fun markMoment() = synchronized(lock) { momentPtsUs = lastPtsUs }

    override fun analyze(image: ImageProxy) {
        try {
            if (codec == null) startCodec(image.width, image.height)
            val c = codec ?: return
            rotation = image.imageInfo.rotationDegrees
            val idx = c.dequeueInputBuffer(0)
            if (idx >= 0) {
                val buf = c.getInputBuffer(idx)!!
                buf.clear()
                val size = toNv12(image, buf)
                c.queueInputBuffer(idx, 0, size, image.imageInfo.timestamp / 1000, 0)
            }
            drain(c)
        } finally {
            image.close()
        }
    }

    private fun startCodec(w: Int, h: Int) {
        val fmt = MediaFormat.createVideoFormat(mime, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = MediaCodec.createEncoderByType(mime).also {
            it.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            it.start()
        }
        rowBuf = ByteArray(w)
    }

    /** YUV_420_888 -> NV12 (stride'lara dikkat ederek) */
    private fun toNv12(img: ImageProxy, out: ByteBuffer): Int {
        val w = img.width
        val h = img.height
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer
        for (r in 0 until h) {
            yb.position(r * yP.rowStride)
            yb.get(rowBuf, 0, w)
            out.put(rowBuf, 0, w)
        }
        val ub = uP.buffer; val vb = vP.buffer
        for (r in 0 until h / 2) {
            for (c in 0 until w / 2) {
                out.put(ub.get(r * uP.rowStride + c * uP.pixelStride))
                out.put(vb.get(r * vP.rowStride + c * vP.pixelStride))
            }
        }
        return w * h * 3 / 2
    }

    private fun drain(c: MediaCodec) {
        while (true) {
            val i = c.dequeueOutputBuffer(info, 0)
            when {
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = c.outputFormat
                i == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                i >= 0 -> {
                    val out = c.getOutputBuffer(i)!!
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (info.size > 0 && !isConfig) {
                        val data = ByteArray(info.size)
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        out.get(data)
                        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        addFrame(Frame(data, info.presentationTimeUs, key))
                    }
                    c.releaseOutputBuffer(i, false)
                }
                else -> return
            }
        }
    }

    private fun addFrame(f: Frame) {
        synchronized(lock) {
            frames.addLast(f)
            lastPtsUs = f.ptsUs
            if (frozen) return
            // En eski GOP'u, geri kalan tampon hâlâ preRoll'u karşılıyorsa at
            while (true) {
                val second = frames.withIndex().firstOrNull { it.index > 0 && it.value.key } ?: break
                if (lastPtsUs - second.value.ptsUs < preRollUs) break
                repeat(second.index) { frames.removeFirst() }
            }
        }
    }

    /** Tamponu MP4'e yazar. Dönüş: fotoğraf anının videodaki konumu (µs), hata olursa null. */
    fun writeVideo(outFile: File): Long? {
        val snapshot: List<Frame>
        val fmt: MediaFormat?
        val rot: Int
        val moment: Long
        synchronized(lock) {
            snapshot = frames.toList()
            fmt = format
            rot = rotation
            moment = momentPtsUs
            frozen = false
        }
        if (snapshot.isEmpty() || fmt == null) return null

        val base = snapshot.first().ptsUs
        val muxer = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(rot)
        val track = muxer.addTrack(fmt)
        muxer.start()
        val bi = MediaCodec.BufferInfo()
        for (f in snapshot) {
            bi.set(0, f.data.size, f.ptsUs - base,
                if (f.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(track, ByteBuffer.wrap(f.data), bi)
        }
        muxer.stop()
        muxer.release()
        return (moment - base).coerceAtLeast(0L)
    }

    fun release() {
        codec?.let { runCatching { it.stop() }; it.release() }
        codec = null
    }
}


/** Telefonda HEVC (H.265) kodlayıcı var mı? */
fun hevcAvailable(): Boolean = try {
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
        ci.isEncoder && ci.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
    }
} catch (e: Exception) {
    false
}
