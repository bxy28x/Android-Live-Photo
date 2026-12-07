package com.example.motionphoto

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.location.Location
import android.location.LocationManager
import android.media.ExifInterface
import android.media.MediaActionSound
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

enum class CamMode { PHOTO, LIVE, VIDEO }
enum class FlashSetting { OFF, AUTO, ON }

/** Telefondaki arka lenslerden biri (ör. 0.6×, 1×, 2×) */
data class LensInfo(val id: String, val label: String, val isMain: Boolean)

/** Kamera mantığı: bağlama, foto, hareketli foto, video, zoom, odak, pro kontroller. */
class CameraEngine(private val activity: ComponentActivity) {

    private val context: Context = activity
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val handler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val sound = MediaActionSound()

    // ---- Arayüzün izlediği durumlar ----
    val ready = mutableStateOf(false)
    val processing = mutableStateOf(false)
    val isRecording = mutableStateOf(false)
    val recordMs = mutableLongStateOf(0L)
    val zoomRatio = mutableFloatStateOf(1f)
    val minZoom = mutableFloatStateOf(1f)
    val maxZoom = mutableFloatStateOf(1f)
    val hdrAvailable = mutableStateOf(false)
    val rawAvailable = mutableStateOf(false)
    val lmcAvailable = mutableStateOf(false)
    val profileAvailable = mutableStateOf(false)
    val evSupported = mutableStateOf(false)
    val evLower = mutableIntStateOf(0)
    val evUpper = mutableIntStateOf(0)
    val evIndex = mutableIntStateOf(0)
    val flash = mutableStateOf(FlashSetting.OFF)
    val screenFlashOn = mutableStateOf(false)
    val lastUri = mutableStateOf<Uri?>(null)
    val lastIsVideo = mutableStateOf(false)
    val lenses = mutableStateOf<List<LensInfo>>(emptyList())

    // ---- Pro kontroller ----
    val awbMode = mutableIntStateOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
    val awbModes = mutableStateOf<List<Int>>(emptyList())
    val wbPresetId = mutableStateOf<String?>(null)
    val lookId = mutableStateOf("off")
    val postProcAvailable = mutableStateOf(false)
    val nrModes = mutableStateOf<List<Int>>(emptyList())
    val nrMode = mutableIntStateOf(-1)
    val edgeModes = mutableStateOf<List<Int>>(emptyList())
    val edgeMode = mutableIntStateOf(-1)
    val oisAvailable = mutableStateOf(false)
    val oisMode = mutableIntStateOf(-1)
    val focusAvailable = mutableStateOf(false)
    val manualFocus = mutableStateOf(false)
    val focusDiopter = mutableFloatStateOf(0f)
    val minFocusDiopter = mutableFloatStateOf(0f)
    val expAvailable = mutableStateOf(false)
    val manualExposure = mutableStateOf(false)
    val iso = mutableIntStateOf(400)
    val isoMin = mutableIntStateOf(100)
    val isoMax = mutableIntStateOf(3200)
    val shutterNs = mutableLongStateOf(16_666_666L)
    val expMinNs = mutableLongStateOf(100_000L)
    val expMaxNs = mutableLongStateOf(1_000_000_000L)

    var toast: (String) -> Unit = {}
    var onVolumeKey: ((Int) -> Boolean)? = null

    // ---- İç durum ----
    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var camera: Camera? = null
    private var chars: CameraCharacteristics? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recorder: MotionPhotoRecorder? = null
    private var burst: BurstCollector? = null
    private var recording: Recording? = null
    private var audioZoomRec: AudioZoomRecorder? = null
    private var videoOnlyFile: File? = null
    private var mode = CamMode.PHOTO
    private var front = false
    private var bindGen = 0
    private var zoomCap = 10f
    private var lmcMatrix: FloatArray? = null
    private var profileLook: Look? = null
    private var rawActive = false
    private var toneCurveOk = false
    private var toneMaxPoints = 0

    // Otomatik beyaz dengesinden gelen son kazanç ve matris (renk modları için)
    @Volatile private var lastGains: RggbChannelVector? = null
    @Volatile private var lastTransform: ColorSpaceTransform? = null
    @Volatile private var colorOverride = false

    private val resultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            if (colorOverride) return
            val g = result.get(android.hardware.camera2.CaptureResult.COLOR_CORRECTION_GAINS)
            val t = result.get(android.hardware.camera2.CaptureResult.COLOR_CORRECTION_TRANSFORM)
            if (g != null && t != null) {
                lastGains = g
                lastTransform = t
            }
        }
    }

    // Ön kamerada ekran flaşı (beyaz ekran)
    private val screenFlash = object : ImageCapture.ScreenFlash {
        override fun apply(expirationTimeMillis: Long, screenFlashListener: ImageCapture.ScreenFlashListener) {
            handler.post { screenFlashOn.value = true }
            handler.postDelayed({ screenFlashListener.onCompleted() }, 350)
        }
        override fun clear() {
            handler.post { screenFlashOn.value = false }
        }
    }

    // ================= Bağlama =================

    fun bind(
        previewView: PreviewView, mode: CamMode, front: Boolean, hdr: Boolean,
        lensId: String?, multi: Boolean, raw: Boolean, cfg: MotionConfig
    ) {
        val gen = ++bindGen
        ready.value = false
        val pf = ProcessCameraProvider.getInstance(context)
        pf.addListener({
            val p = try { pf.get() } catch (e: Exception) { toast("Kamera hazır değil"); return@addListener }
            provider = p
            if (gen != bindGen) return@addListener
            if (lenses.value.isEmpty()) refreshLenses(p)
            if (extensions != null) {
                doBind(gen, p, extensions, previewView, mode, front, hdr, lensId, multi, raw, cfg)
                return@addListener
            }
            val ef = try { ExtensionsManager.getInstanceAsync(context, p) } catch (e: Throwable) { null }
            if (ef == null) {
                doBind(gen, p, null, previewView, mode, front, hdr, lensId, multi, raw, cfg)
            } else {
                ef.addListener({
                    extensions = runCatching { ef.get() }.getOrNull()
                    doBind(gen, p, extensions, previewView, mode, front, hdr, lensId, multi, raw, cfg)
                }, mainExecutor)
            }
        }, mainExecutor)
    }

    /** Arka kameraları bulur ve 35mm eşdeğer odak uzaklığına göre 0.6× / 1× / 2× gibi etiketler verir. */
    private fun refreshLenses(p: ProcessCameraProvider) {
        try {
            class Raw(val id: String, val equiv: Float)
            val raws = ArrayList<Raw>()
            for (info in p.availableCameraInfos) {
                val c2 = Camera2CameraInfo.from(info)
                if (c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING) !=
                    CameraCharacteristics.LENS_FACING_BACK) continue
                val focal = c2.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                val size = c2.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
                val diag = sqrt(size.width * size.width + size.height * size.height)
                raws.add(Raw(c2.cameraId, focal * 43.27f / diag))
            }
            val main = raws.firstOrNull { it.id == "0" } ?: raws.firstOrNull() ?: return
            val list = raws.map {
                val r = it.equiv / main.equiv
                val label = if (abs(r - 1f) < 0.08f) "1×" else "%.1f×".format(r)
                Triple(it, r, LensInfo(it.id, label, it.id == main.id))
            }.filter { it.second in 0.3f..15f }.sortedBy { it.second }.map { it.third }
            lenses.value = if (list.size > 1) list else emptyList()
        } catch (e: Exception) {
            lenses.value = emptyList()
        }
    }

    private fun doBind(
        gen: Int, p: ProcessCameraProvider, ext: ExtensionsManager?, previewView: PreviewView,
        mode: CamMode, front: Boolean, hdr: Boolean, lensId: String?,
        multi: Boolean, raw: Boolean, cfg: MotionConfig
    ) {
        if (gen != bindGen) return
        this.mode = mode
        this.front = front
        zoomCap = cfg.maxZoom.toFloat()
        lmcMatrix = ColorPipeline.parseMatrix(cfg.lmcMatrix)
        lmcAvailable.value = lmcMatrix != null
        profileLook = ColorPipeline.profileFromConfig(cfg)
        profileAvailable.value = profileLook != null
        recording?.stop()
        recording = null
        isRecording.value = false
        releaseRecorder()
        burst?.cancel()
        burst = null
        p.unbindAll()

        val base: CameraSelector = when {
            front -> CameraSelector.DEFAULT_FRONT_CAMERA
            lensId != null -> CameraSelector.Builder()
                .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                .addCameraFilter(CameraFilter { infos ->
                    infos.filter { runCatching { Camera2CameraInfo.from(it).cameraId == lensId }.getOrDefault(false) }
                })
                .build()
            else -> CameraSelector.DEFAULT_BACK_CAMERA
        }
        val extHdr = runCatching { ext?.isExtensionAvailable(base, ExtensionMode.HDR) == true }.getOrDefault(false)
        val hlg = runCatching {
            p.getCameraInfo(base).querySupportedDynamicRanges(setOf(DynamicRange.HLG_10_BIT))
                .contains(DynamicRange.HLG_10_BIT)
        }.getOrDefault(false)
        val rawSupported = runCatching {
            ImageCapture.getImageCaptureCapabilities(p.getCameraInfo(base))
                .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
        }.getOrDefault(false)
        hdrAvailable.value = when (mode) {
            CamMode.PHOTO -> extHdr
            CamMode.VIDEO -> hlg
            CamMode.LIVE -> false
        }
        rawAvailable.value = rawSupported

        val multiOn = mode == CamMode.PHOTO && multi
        val rawOk = mode == CamMode.PHOTO && raw && rawSupported && !multiOn
        val extSelector = if (mode == CamMode.PHOTO && hdr && extHdr && !multiOn && !rawOk)
            ext?.getExtensionEnabledCameraSelector(base, ExtensionMode.HDR) else null
        val useHlg = mode == CamMode.VIDEO && hdr && hlg

        var cam: Camera? = null
        if (extSelector != null) cam = tryBind(p, extSelector, previewView, mode, false, false, false, cfg)
        if (cam == null) cam = tryBind(p, base, previewView, mode, useHlg, multiOn, rawOk, cfg)
        if (cam == null && (useHlg || rawOk)) cam = tryBind(p, base, previewView, mode, false, multiOn, false, cfg)
        if (cam == null && lensId != null && !front) {
            toast("Bu lens açılamadı, ana kameraya dönüldü")
            cam = tryBind(p, CameraSelector.DEFAULT_BACK_CAMERA, previewView, mode, false, multiOn, false, cfg)
        }
        if (cam == null) {
            toast("Kamera açılamadı")
            return
        }

        val bound: Camera = cam
        camera = bound
        zoomRatio.floatValue = 1f
        updateZoomLimits(bound)
        handler.postDelayed({ if (gen == bindGen) updateZoomLimits(bound) }, 500)
        val es = bound.cameraInfo.exposureState
        evSupported.value = es.isExposureCompensationSupported
        evLower.intValue = es.exposureCompensationRange.lower
        evUpper.intValue = es.exposureCompensationRange.upper
        evIndex.intValue = 0
        loadProInfo(bound)
        if (cfg.ois && oisAvailable.value) setOis(true)
        applyFlash()
        ready.value = true
    }

    private fun updateZoomLimits(cam: Camera) {
        cam.cameraInfo.zoomState.value?.let {
            minZoom.floatValue = it.minZoomRatio
            maxZoom.floatValue = minOf(it.maxZoomRatio, zoomCap)
        }
    }

    private fun tryBind(
        p: ProcessCameraProvider, selector: CameraSelector, previewView: PreviewView,
        mode: CamMode, useHlg: Boolean, multi: Boolean, raw: Boolean, cfg: MotionConfig
    ): Camera? {
        return try {
            p.unbindAll()
            releaseRecorder()
            burst = null
            rawActive = false
            val r43 = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            val r169 = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()

            val pb = Preview.Builder().setResolutionSelector(if (mode == CamMode.VIDEO) r169 else r43)
            if (useHlg) pb.setDynamicRange(DynamicRange.HLG_10_BIT)
            // Renk modları için otomatik beyaz dengesi sonuçlarını izle
            Camera2Interop.Extender(pb).setSessionCaptureCallback(resultCallback)
            val preview = pb.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val cases = ArrayList<UseCase>()
            cases.add(preview)
            imageCapture = null
            videoCapture = null

            when (mode) {
                CamMode.PHOTO, CamMode.LIVE -> {
                    if (!(mode == CamMode.PHOTO && multi)) {
                        val icb = ImageCapture.Builder()
                            .setResolutionSelector(r43)
                            .setCaptureMode(
                                if (cfg.captureMode == "latency") ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                                else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                            .setJpegQuality(cfg.jpegQuality)
                        if (raw) icb.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                        val ic = icb.build()
                        ic.setScreenFlash(screenFlash)
                        imageCapture = ic
                        cases.add(ic)
                    }
                }
                CamMode.VIDEO -> {
                    val q = when (cfg.videoQuality) {
                        "hd" -> Quality.HD
                        "uhd" -> Quality.UHD
                        else -> Quality.FHD
                    }
                    val rb = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(q, FallbackStrategy.lowerQualityOrHigherThan(q)))
                    if (cfg.recordBitrateMbps > 0) rb.setTargetVideoEncodingBitRate(cfg.recordBitrateMbps * 1_000_000)
                    val vb = VideoCapture.Builder(rb.build())
                    if (useHlg) vb.setDynamicRange(DynamicRange.HLG_10_BIT)
                    if (cfg.recordFps != 30) vb.setTargetFrameRate(Range(cfg.recordFps, cfg.recordFps))
                    val vc = vb.build()
                    videoCapture = vc
                    cases.add(vc)
                }
            }

            if (mode == CamMode.LIVE) {
                val liveMime = if (cfg.liveCodec == "hevc" && hevcAvailable())
                    MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
                val r = MotionPhotoRecorder(cfg.preRollMs * 1000L, cfg.videoBitrate, cfg.videoFps, liveMime)
                recorder = r
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy(
                                Size(cfg.analysisWidth, cfg.analysisHeight),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                            .build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build().also { it.setAnalyzer(analysisExecutor, r) }
                cases.add(analysis)
            } else if (mode == CamMode.PHOTO && multi) {
                val bc = BurstCollector()
                burst = bc
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy(
                                Size(1920, 1440),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                            .build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build().also { it.setAnalyzer(analysisExecutor, bc) }
                cases.add(analysis)
            }

            val cam = p.bindToLifecycle(activity, selector, *cases.toTypedArray())
            rawActive = raw
            cam
        } catch (e: Exception) {
            releaseRecorder()
            burst = null
            rawActive = false
            null
        }
    }

    fun unbind() {
        bindGen++
        recording?.stop()
        recording = null
        isRecording.value = false
        provider?.unbindAll()
        camera = null
        releaseRecorder()
        burst?.cancel()
        burst = null
        ready.value = false
        screenFlashOn.value = false
    }

    fun destroy() {
        unbind()
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
        sound.release()
    }

    private fun releaseRecorder() {
        val old = recorder
        recorder = null
        if (old != null && !analysisExecutor.isShutdown) analysisExecutor.execute { old.release() }
    }

    // ================= Kontroller =================

    fun setFlash(f: FlashSetting) {
        flash.value = f
        applyFlash()
    }

    private fun applyFlash() {
        val f = flash.value
        if (mode == CamMode.VIDEO) {
            camera?.cameraControl?.enableTorch(f == FlashSetting.ON && !front)
        } else {
            imageCapture?.flashMode = when (f) {
                FlashSetting.OFF -> ImageCapture.FLASH_MODE_OFF
                FlashSetting.AUTO -> ImageCapture.FLASH_MODE_AUTO
                FlashSetting.ON -> ImageCapture.FLASH_MODE_ON
            }
            camera?.cameraControl?.enableTorch(false)
        }
    }

    fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val z = cam.cameraInfo.zoomState.value ?: return
        val hi = minOf(z.maxZoomRatio, zoomCap)
        val v = ratio.coerceIn(z.minZoomRatio, maxOf(z.minZoomRatio, hi))
        cam.cameraControl.setZoomRatio(v)
        zoomRatio.floatValue = v
        audioZoomRec?.setZoom(((v - 1f) / (maxOf(maxZoom.floatValue, 1.01f) - 1f)).coerceIn(0f, 1f))
    }

    fun setEv(index: Int) {
        evIndex.intValue = index
        camera?.cameraControl?.setExposureCompensationIndex(index)
    }

    fun focus(previewView: PreviewView, x: Float, y: Float) {
        if (manualFocus.value) return
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    // ================= Pro kontroller (Camera2) =================

    private val awbLabels = listOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO to "Otomatik",
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to "Gün ışığı",
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Bulutlu",
        CaptureRequest.CONTROL_AWB_MODE_SHADE to "Gölge",
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to "Tungsten",
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT to "Floresan",
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT to "Sıcak floresan",
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT to "Alacakaranlık"
    )

    fun awbChoices(): List<Pair<Int, String>> =
        awbLabels.filter { it.first == CaptureRequest.CONTROL_AWB_MODE_AUTO || it.first in awbModes.value }

    fun nrLabel(m: Int) = when (m) {
        0 -> "Kapalı"; 1 -> "Hızlı"; 2 -> "Yüksek kalite"; 3 -> "Minimal"; else -> "Mod $m"
    }

    fun edgeLabel(m: Int) = when (m) {
        0 -> "Kapalı"; 1 -> "Hızlı"; 2 -> "Yüksek kalite"; else -> "Mod $m"
    }

    private fun loadProInfo(cam: Camera) {
        // Her bağlamada pro ayarlar sıfırlanır
        awbMode.intValue = CaptureRequest.CONTROL_AWB_MODE_AUTO
        wbPresetId.value = null
        lookId.value = "off"
        nrMode.intValue = -1
        edgeMode.intValue = -1
        oisMode.intValue = -1
        manualFocus.value = false
        manualExposure.value = false
        focusDiopter.floatValue = 0f
        colorOverride = false
        try {
            val id = Camera2CameraInfo.from(cam.cameraInfo).cameraId
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ch = cm.getCameraCharacteristics(id)
            chars = ch

            awbModes.value = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList() ?: emptyList()
            nrModes.value = (ch.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?.toList() ?: emptyList()).filter { it in 0..3 }
            edgeModes.value = (ch.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?.toList() ?: emptyList()).filter { it in 0..2 }
            oisAvailable.value = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

            postProcAvailable.value = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) == true
            toneCurveOk = ch.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
                ?.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE) == true
            toneMaxPoints = ch.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 0

            val minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            minFocusDiopter.floatValue = minFocus
            focusAvailable.value = minFocus > 0f
            val isoRange = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val expRange = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            if (isoRange != null && expRange != null) {
                isoMin.intValue = isoRange.lower
                isoMax.intValue = isoRange.upper
                expMinNs.longValue = expRange.lower
                expMaxNs.longValue = minOf(expRange.upper, 1_000_000_000L)
                iso.intValue = 400.coerceIn(isoRange.lower, isoRange.upper)
                shutterNs.longValue = 16_666_666L.coerceIn(expMinNs.longValue, expMaxNs.longValue)
                expAvailable.value = true
            } else {
                expAvailable.value = false
            }
        } catch (e: Exception) {
            chars = null
            awbModes.value = emptyList()
            nrModes.value = emptyList()
            edgeModes.value = emptyList()
            oisAvailable.value = false
            postProcAvailable.value = false
            focusAvailable.value = false
            expAvailable.value = false
        }
    }

    private fun applyPro() {
        val cam = camera ?: return
        try {
            val b = CaptureRequestOptions.Builder()
            var any = false
            fun <T : Any> put(key: CaptureRequest.Key<T>, v: T) {
                b.setCaptureRequestOption(key, v)
                any = true
            }

            // Android beyaz dengesi sabitleri
            if (wbPresetId.value == null && awbMode.intValue != CaptureRequest.CONTROL_AWB_MODE_AUTO) {
                put(CaptureRequest.CONTROL_AWB_MODE, awbMode.intValue)
            }

            // Renk hattı: LMC ışık kaynağı kazançları ve renk modları (CCM + ton eğrisi)
            val look = if (lookId.value == "profile") (profileLook ?: Looks.all[0]) else Looks.byId(lookId.value)
            val preset = wbPresets.firstOrNull { it.id == wbPresetId.value }
            var override = false
            if (postProcAvailable.value && (preset != null || look.id != "off")) {
                var gains: RggbChannelVector? = null
                var baseM: FloatArray? = null
                if (preset != null) {
                    gains = ColorPipeline.scaleGains(ColorPipeline.gains(preset.rg, preset.bg, look.warm), look.rgb)
                    baseM = chars?.let { ColorPipeline.srgbMatrix(it, preset.cct) }
                        ?: lastTransform?.let { ColorPipeline.toFloats(it) }
                } else {
                    val g = lastGains
                    val t = lastTransform
                    if (g != null && t != null) {
                        gains = ColorPipeline.scaleGains(
                            RggbChannelVector(g.red * look.warm, g.greenEven, g.greenOdd, g.blue / look.warm), look.rgb)
                        baseM = ColorPipeline.toFloats(t)
                    }
                }
                if (gains != null && baseM != null) {
                    val lookM = if (look.id == "lmc") (lmcMatrix ?: ColorPipeline.satMatrix(1f))
                                else ColorPipeline.lookMatrix(look)
                    val ccm = ColorPipeline.mul(lookM, baseM)
                    put(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
                    put(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                    put(CaptureRequest.COLOR_CORRECTION_GAINS, gains)
                    put(CaptureRequest.COLOR_CORRECTION_TRANSFORM, ColorPipeline.toTransform(ccm))
                    override = true
                }
                if (look.id != "off" && toneCurveOk && toneMaxPoints >= 8) {
                    put(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
                    put(CaptureRequest.TONEMAP_CURVE, ColorPipeline.toneCurve(look, minOf(32, toneMaxPoints)))
                }
            }
            colorOverride = override

            // Gürültü azaltma, keskinlik, OIS
            if (nrMode.intValue >= 0) put(CaptureRequest.NOISE_REDUCTION_MODE, nrMode.intValue)
            if (edgeMode.intValue >= 0) put(CaptureRequest.EDGE_MODE, edgeMode.intValue)
            if (oisMode.intValue >= 0) put(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode.intValue)

            // Manuel odak ve poz
            if (manualFocus.value) {
                put(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                put(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopter.floatValue)
            }
            if (manualExposure.value) {
                put(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                put(CaptureRequest.SENSOR_SENSITIVITY, iso.intValue)
                put(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs.longValue)
            }

            val ctl = Camera2CameraControl.from(cam.cameraControl)
            if (any) ctl.setCaptureRequestOptions(b.build()) else ctl.clearCaptureRequestOptions()
        } catch (e: Exception) {
            toast("Bu ayar desteklenmiyor")
        }
    }

    fun setAwb(mode: Int) { wbPresetId.value = null; awbMode.intValue = mode; applyPro() }
    fun setWbPreset(id: String?) {
        wbPresetId.value = id
        if (id != null) awbMode.intValue = CaptureRequest.CONTROL_AWB_MODE_AUTO
        applyPro()
    }
    fun setLook(id: String) { lookId.value = id; applyPro() }
    fun setNr(mode: Int) { nrMode.intValue = mode; applyPro() }
    fun setEdge(mode: Int) { edgeMode.intValue = mode; applyPro() }
    fun setOis(on: Boolean) {
        oisMode.intValue = if (on) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                           else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        applyPro()
    }
    fun setManualFocus(on: Boolean) { manualFocus.value = on; applyPro() }
    fun setFocus(diopter: Float) { focusDiopter.floatValue = diopter; applyPro() }
    fun setManualExposure(on: Boolean) { manualExposure.value = on; applyPro() }
    fun setIso(v: Int) { iso.intValue = v; applyPro() }
    fun setShutter(ns: Long) { shutterNs.longValue = ns; applyPro() }

    // ================= Çekim =================

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun lastLocation(cfg: MotionConfig): Location? {
        if (!cfg.geotag) return null
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
    }

    fun capture(cfg: MotionConfig) {
        if (!ready.value || processing.value) return
        when (mode) {
            CamMode.PHOTO -> if (burst != null) takeMulti(cfg) else takePhoto(cfg)
            CamMode.LIVE -> takeLive(cfg)
            CamMode.VIDEO -> Unit
        }
    }

    private fun takePhoto(cfg: MotionConfig) {
        val ic = imageCapture ?: return
        processing.value = true
        if (cfg.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        val s = stamp()
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${cfg.filePrefix}IMG_$s.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/${cfg.saveFolder}")
        }
        val meta = ImageCapture.Metadata().apply {
            isReversedHorizontal = front && cfg.selfieMirror
            location = lastLocation(cfg)
        }
        val opts = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).setMetadata(meta).build()

        if (rawActive) {
            // RAW (DNG) + JPEG birlikte: geri çağrı iki kez gelir
            val rawValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${cfg.filePrefix}IMG_$s.dng")
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/${cfg.saveFolder}")
            }
            val rawOpts = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, rawValues
            ).build()
            var done = 0
            ic.takePicture(rawOpts, opts, mainExecutor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    r.savedUri?.let { u ->
                        if (context.contentResolver.getType(u)?.startsWith("image/jpeg") == true) {
                            lastUri.value = u
                            lastIsVideo.value = false
                        }
                    }
                    done++
                    if (done >= 2) {
                        processing.value = false
                        toast("Fotoğraf ve RAW kaydedildi")
                    }
                }
                override fun onError(e: ImageCaptureException) {
                    processing.value = false
                    toast("Hata: ${e.message}")
                }
            })
            return
        }

        ic.takePicture(opts, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                processing.value = false
                lastUri.value = r.savedUri
                lastIsVideo.value = false
                toast("Fotoğraf kaydedildi")
            }
            override fun onError(e: ImageCaptureException) {
                processing.value = false
                toast("Hata: ${e.message}")
            }
        })
    }

    /** Çoklu kare HDR+ (hafif): ardışık kareleri hizala, birleştir, gölgeleri aç */
    private fun takeMulti(cfg: MotionConfig) {
        val bc = burst ?: run { toast("Hazır değil, tekrar dene"); return }
        processing.value = true
        if (cfg.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        bc.start(cfg.multiFrameCount) { frames -> ioExecutor.execute { saveMulti(frames, cfg) } }
    }

    private fun saveMulti(frames: List<BurstFrame>, cfg: MotionConfig) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${cfg.filePrefix}HDR_${stamp()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/${cfg.saveFolder}")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Galeriye eklenemedi")
            val ok = context.contentResolver.openOutputStream(uri)!!.use {
                MultiFrameMerger.merge(frames, cfg.jpegQuality, it)
            }
            if (!ok) error("JPEG yazılamadı")
            writeGps(uri, cfg)
            handler.post {
                lastUri.value = uri
                lastIsVideo.value = false
                processing.value = false
                toast("Çoklu kare fotoğraf kaydedildi")
            }
        } catch (e: Throwable) {
            handler.post {
                processing.value = false
                toast("Hata: ${e.message}")
            }
        }
    }

    /** Derece "d/1,m/1,s/1000" biçimine (EXIF) */
    private fun gpsRational(v: Double): String {
        val a = abs(v)
        val d = a.toInt()
        val mFull = (a - d) * 60.0
        val m = mFull.toInt()
        val sec = ((mFull - m) * 60.0 * 1000.0).toInt()
        return "$d/1,$m/1,$sec/1000"
    }

    private fun writeGps(uri: Uri, cfg: MotionConfig) {
        val loc = lastLocation(cfg) ?: return
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val ex = ExifInterface(pfd.fileDescriptor)
                ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE, gpsRational(loc.latitude))
                ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (loc.latitude >= 0) "N" else "S")
                ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, gpsRational(loc.longitude))
                ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (loc.longitude >= 0) "E" else "W")
                ex.saveAttributes()
            }
        } catch (e: Exception) { }
    }

    private fun takeLive(cfg: MotionConfig) {
        val ic = imageCapture ?: return
        val rec = recorder ?: run { toast("Hazır değil, tekrar dene"); return }
        processing.value = true
        if (cfg.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        rec.freeze()                                   // önceki saniyeler korunsun
        val photo = File(context.cacheDir, "photo.jpg")
        val meta = ImageCapture.Metadata().apply { location = lastLocation(cfg) }
        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(photo).setMetadata(meta).build(),
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    rec.markMoment()
                    // flaştan sonra postRollMs kadar kayıt devam etsin
                    handler.postDelayed({ ioExecutor.execute { saveLive(rec, photo, cfg) } }, cfg.postRollMs.toLong())
                }
                override fun onError(e: ImageCaptureException) {
                    rec.unfreeze()
                    processing.value = false
                    toast("Hata: ${e.message}")
                }
            })
    }

    private fun saveLive(rec: MotionPhotoRecorder, photo: File, cfg: MotionConfig) {
        try {
            val mp4 = File(context.cacheDir, "clip.mp4")
            val presentationUs = rec.writeVideo(mp4) ?: error("Video yazılamadı")
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${cfg.filePrefix}LIVE_${stamp()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/${cfg.saveFolder}")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Galeriye eklenemedi")
            context.contentResolver.openOutputStream(uri)!!.use {
                MotionPhotoWriter.write(photo, mp4, presentationUs, it)
            }
            handler.post {
                lastUri.value = uri
                lastIsVideo.value = false
                processing.value = false
                toast("Hareketli fotoğraf kaydedildi")
            }
        } catch (e: Exception) {
            rec.unfreeze()
            handler.post {
                processing.value = false
                toast("Hata: ${e.message}")
            }
        }
    }

    // ================= Video =================

    fun startVideo(cfg: MotionConfig) {
        val vc = videoCapture ?: return
        if (recording != null || !ready.value) return
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val audioZoom = cfg.audioZoom && cfg.audio && hasMic
        val name = "${cfg.filePrefix}VID_${stamp()}"

        var pending = if (audioZoom) {
            // Ses zoom: video sessiz kaydedilir, ses ayrı alınıp sonda birleştirilir
            val f = File(context.cacheDir, "$name-video.mp4")
            videoOnlyFile = f
            vc.output.prepareRecording(context, FileOutputOptions.Builder(f).build())
        } else {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/${cfg.saveFolder}")
            }
            val out = MediaStoreOutputOptions.Builder(
                context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            ).setContentValues(values).build()
            vc.output.prepareRecording(context, out)
        }
        if (!audioZoom && cfg.audio && hasMic) pending = pending.withAudioEnabled()
        if (cfg.shutterSound) sound.play(MediaActionSound.START_VIDEO_RECORDING)

        recording = pending.start(mainExecutor) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    isRecording.value = true
                    if (audioZoom) {
                        val az = AudioZoomRecorder()
                        az.setZoom(((zoomRatio.floatValue - 1f) / (maxOf(maxZoom.floatValue, 1.01f) - 1f)).coerceIn(0f, 1f))
                        if (az.start(front)) audioZoomRec = az else toast("Ses zoom başlatılamadı, ses kaydedilmeyecek")
                    }
                }
                is VideoRecordEvent.Status ->
                    recordMs.longValue = ev.recordingStats.recordedDurationNanos / 1_000_000
                is VideoRecordEvent.Finalize -> {
                    isRecording.value = false
                    recording = null
                    recordMs.longValue = 0
                    val az = audioZoomRec
                    audioZoomRec = null
                    val vf = videoOnlyFile
                    videoOnlyFile = null
                    if (ev.hasError()) {
                        ioExecutor.execute { az?.stop(); vf?.delete() }
                        toast("Video hatası (kod ${ev.error})")
                    } else if (vf != null) {
                        processing.value = true
                        ioExecutor.execute { finishAudioZoomVideo(az, vf, cfg, name) }
                    } else {
                        lastUri.value = ev.outputResults.outputUri
                        lastIsVideo.value = true
                        toast("Video kaydedildi")
                    }
                }
                else -> Unit
            }
        }
    }

    private fun finishAudioZoomVideo(az: AudioZoomRecorder?, vf: File, cfg: MotionConfig, name: String) {
        try {
            az?.stop()
            val merged = File(context.cacheDir, "$name-av.mp4")
            val ok = az != null && az.muxInto(vf, merged)
            val src = if (ok) merged else vf
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/${cfg.saveFolder}")
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Galeriye eklenemedi")
            context.contentResolver.openOutputStream(uri)!!.use { o ->
                src.inputStream().use { it.copyTo(o) }
            }
            merged.delete()
            vf.delete()
            handler.post {
                lastUri.value = uri
                lastIsVideo.value = true
                processing.value = false
                toast(if (ok) "Video kaydedildi (ses zoom)" else "Video kaydedildi (ses birleştirilemedi)")
            }
        } catch (e: Exception) {
            handler.post {
                processing.value = false
                toast("Hata: ${e.message}")
            }
        }
    }

    fun stopVideo(cfg: MotionConfig) {
        if (cfg.shutterSound && recording != null) sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
        recording?.stop()
    }
}
