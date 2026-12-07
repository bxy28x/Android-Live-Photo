package com.example.motionphoto

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.tanh

/**
 * Deneysel ses zoom. Video CameraX ile sessiz kaydedilir, ses bu sınıfla ayrıca alınır
 * (CAMCORDER mikrofonu + yön/alan ipucu + yazılım odaklama) ve sonda videoyla birleştirilir.
 */
class AudioZoomRecorder {
    private val sampleRate = 48000
    private var record: AudioRecord? = null
    private var codec: MediaCodec? = null
    private var thread: Thread? = null
    private var channels = 2
    private var format: MediaFormat? = null
    private val chunks = ArrayList<Pair<ByteArray, Long>>()

    @Volatile private var running = false
    @Volatile private var zoom = 0f          // 0..1

    /** 0 = zoom yok, 1 = en yüksek zoom */
    fun setZoom(fraction: Float) {
        zoom = fraction.coerceIn(0f, 1f)
        try {
            record?.setPreferredMicrophoneFieldDimension(zoom)
        } catch (e: Exception) { /* bazı telefonlar desteklemez */ }
    }

    private fun makeRecord(mask: Int): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        return try {
            val r = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(mask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(min * 4)
                .build()
            if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
        } catch (e: Exception) {
            null
        }
    }

    fun start(front: Boolean): Boolean {
        var r = makeRecord(AudioFormat.CHANNEL_IN_STEREO)
        channels = 2
        if (r == null) {
            r = makeRecord(AudioFormat.CHANNEL_IN_MONO)
            channels = 1
        }
        if (r == null) return false
        record = r

        try {
            r.setPreferredMicrophoneDirection(
                if (front) MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER
                else MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER)
            r.setPreferredMicrophoneFieldDimension(zoom)
        } catch (e: Exception) { }
        try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(r.audioSessionId)?.enabled = true
        } catch (e: Exception) { }

        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 2) 128_000 else 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val c = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
        } catch (e: Exception) {
            r.release()
            record = null
            return false
        }
        codec = c

        running = true
        r.startRecording()
        thread = Thread { loop(r, c) }.also { it.start() }
        return true
    }

    private fun loop(r: AudioRecord, c: MediaCodec) {
        val buf = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        var totalFrames = 0L                  // örnek sayısı (kanal başına)
        val hpPrevIn = FloatArray(channels)
        val hpPrevOut = FloatArray(channels)
        val hpA = 0.9895f                     // yaklaşık 80 Hz yüksek geçiren filtre (rüzgar/uğultu)

        fun drain() {
            while (true) {
                val o = c.dequeueOutputBuffer(info, 0)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = c.outputFormat
                    o >= 0 -> {
                        val out = c.getOutputBuffer(o)!!
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (info.size > 0 && !isConfig) {
                            val data = ByteArray(info.size)
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            out.get(data)
                            synchronized(chunks) { chunks.add(Pair(data, info.presentationTimeUs)) }
                        }
                        c.releaseOutputBuffer(o, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                    }
                    else -> return
                }
            }
        }

        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n <= 0) continue
            process(buf, n, hpPrevIn, hpPrevOut, hpA)
            var off = 0
            while (off < n) {
                val idx = c.dequeueInputBuffer(10_000)
                if (idx < 0) { drain(); continue }
                val ib = c.getInputBuffer(idx)!!
                ib.clear()
                val len = minOf(n - off, ib.remaining())
                ib.put(buf, off, len)
                val pts = totalFrames * 1_000_000L / sampleRate
                c.queueInputBuffer(idx, 0, len, pts, 0)
                totalFrames += len / (2 * channels)
                off += len
            }
            drain()
        }

        // bitir: EOS gönder ve kalanları boşalt
        val idx = c.dequeueInputBuffer(100_000)
        if (idx >= 0) {
            c.queueInputBuffer(idx, 0, 0, totalFrames * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        var guard = 0
        while (guard++ < 200) {
            val o = c.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { format = c.outputFormat; continue }
            if (o >= 0) {
                val out = c.getOutputBuffer(o)!!
                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                if (info.size > 0 && !isConfig) {
                    val data = ByteArray(info.size)
                    out.position(info.offset)
                    out.limit(info.offset + info.size)
                    out.get(data)
                    synchronized(chunks) { chunks.add(Pair(data, info.presentationTimeUs)) }
                }
                c.releaseOutputBuffer(o, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
    }

    /** Yüksek geçiren filtre, zoom arttıkça artan kazanç, stereo'yu merkeze doğru daraltma, yumuşak sınırlama */
    private fun process(buf: ByteArray, bytes: Int, pIn: FloatArray, pOut: FloatArray, a: Float) {
        val z = zoom
        val gain = 1f + 1.5f * z
        val focus = 0.8f * z
        var i = 0
        val frameBytes = 2 * channels
        while (i + frameBytes <= bytes) {
            val s = FloatArray(channels)
            for (ch in 0 until channels) {
                val p = i + ch * 2
                val x = ((buf[p + 1].toInt() shl 8) or (buf[p].toInt() and 0xFF)).toShort().toFloat() / 32768f
                val y = a * (pOut[ch] + x - pIn[ch])
                pIn[ch] = x
                pOut[ch] = y
                s[ch] = y
            }
            if (channels == 2 && focus > 0f) {
                val mid = (s[0] + s[1]) * 0.5f
                s[0] = s[0] * (1f - focus) + mid * focus
                s[1] = s[1] * (1f - focus) + mid * focus
            }
            for (ch in 0 until channels) {
                var v = s[ch] * gain
                if (abs(v) > 0.8f) v = (if (v > 0) 1f else -1f) * (0.8f + 0.2f * tanh((abs(v) - 0.8f) / 0.2f))
                val q = (v * 32767f).toInt().coerceIn(-32768, 32767)
                val p = i + ch * 2
                buf[p] = (q and 0xFF).toByte()
                buf[p + 1] = ((q shr 8) and 0xFF).toByte()
            }
            i += frameBytes
        }
    }

    fun stop() {
        running = false
        try { thread?.join(3000) } catch (e: Exception) { }
        thread = null
        try { record?.stop() } catch (e: Exception) { }
        record?.release()
        record = null
        try { codec?.stop() } catch (e: Exception) { }
        codec?.release()
        codec = null
    }

    /** Sessiz videoyu ve kodlanmış sesi tek MP4'te birleştirir. */
    fun muxInto(videoFile: File, outFile: File): Boolean {
        val aFmt = format ?: return false
        val list = synchronized(chunks) { ArrayList(chunks) }
        if (list.isEmpty()) return false

        val ex = MediaExtractor()
        try {
            ex.setDataSource(videoFile.path)
            var vTrack = -1
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) { vTrack = i; break }
            }
            if (vTrack < 0) return false
            ex.selectTrack(vTrack)
            val vFmt = ex.getTrackFormat(vTrack)

            var rotation = 0
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(videoFile.path)
                rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } finally {
                mmr.release()
            }

            val muxer = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)
            val vOut = muxer.addTrack(vFmt)
            val aOut = muxer.addTrack(aFmt)
            muxer.start()

            val buf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var ai = 0
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val t = ex.sampleTime
                // bu video karesinden önceki ses parçalarını yaz (araya serpiştir)
                while (ai < list.size && list[ai].second <= t) {
                    val (data, pts) = list[ai]
                    info.set(0, data.size, pts, 0)
                    muxer.writeSampleData(aOut, ByteBuffer.wrap(data), info)
                    ai++
                }
                val key = (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                info.set(0, n, t, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(vOut, buf, info)
                ex.advance()
            }
            while (ai < list.size) {
                val (data, pts) = list[ai]
                info.set(0, data.size, pts, 0)
                muxer.writeSampleData(aOut, ByteBuffer.wrap(data), info)
                ai++
            }
            muxer.stop()
            muxer.release()
            return true
        } catch (e: Exception) {
            return false
        } finally {
            ex.release()
        }
    }
}
