package com.pulselens.hr.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Range
import android.util.Size
import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.pulselens.hr.R
import com.pulselens.hr.data.HistoryStore
import com.pulselens.hr.data.Measurement
import com.pulselens.hr.ppg.HeartRateAnalyzer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * PulseLens main screen — v1.1.0
 *
 * Measurement pipeline:
 *   Camera2 (rear camera + torch, YUV_420_888, max frame rate, fixed-size ImageReader)
 *     -> per-frame mean luminance of the central region of the Y plane + saturation + R/G ratio
 *     -> warm-up: wait for exposure to stabilise, then **LOCK auto-exposure & white balance**
 *        (auto-exposure "hunting" oscillates inside the heart-rate band and is the #1 source
 *         of fake pulses on non-living objects — see RESEARCH_ROUND2.md)
 *     -> timestamped PPG series
 *     -> HeartRateAnalyzer: resample @30 Hz -> band-pass 0.5–4 Hz -> spectral + ACF fusion
 *        -> liveness gate (perfusion index, skewness, beat-template correlation, beats, quality)
 *     -> live UI + final result saved to history. Non-physiological signals are rejected.
 */
class MainActivity : Activity() {

    private enum class State { IDLE, WARMUP, MEASURING, DONE }

    // ---------- UI ----------
    private lateinit var ring: PulseRingView
    private lateinit var bpmText: TextView
    private lateinit var statusText: TextView
    private lateinit var idleBox: View
    private lateinit var liveBox: View
    private lateinit var wave: SignalWaveView
    private lateinit var qualityBar: QualityBarView
    private lateinit var qualityText: TextView
    private lateinit var hintText: TextView
    private lateinit var resultCard: View
    private lateinit var resultBpm: TextView
    private lateinit var resultCategory: TextView
    private lateinit var resultMeta: TextView
    private lateinit var resultNote: TextView
    private lateinit var btnStart: TextView
    private lateinit var btnStop: TextView
    private lateinit var btnHistory: TextView

    // ---------- state ----------
    @Volatile
    private var state = State.IDLE
    private var pendingStart = false

    // ---------- camera ----------
    private val mainHandler = Handler(Looper.getMainLooper())
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var cameraManager: CameraManager? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var cameraId: String? = null
    @Volatile
    private var aeLocked = false
    private var bestFpsRange: Range<Int>? = null

    // ---------- signal data ----------
    private val samplesLock = Any()
    private val samples = ArrayList<HeartRateAnalyzer.Sample>(2048)
    private val analyzer = HeartRateAnalyzer(fsHz = 30.0)
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var analysisInFlight = false
    private var analysisSeq = 0

    // live stats
    private var waveBaseline = Double.NaN
    private var waveDev = 0.0
    private var lastFrameT = 0.0
    @Volatile
    private var lastMean = -1.0
    @Volatile
    private var lastSatFrac = 0.0
    @Volatile
    private var lastRgRatio = 0.0

    // measurement bookkeeping
    private var measureStartMs = 0L
    private var displayBpm: Double? = null
    private var displayQuality = 0.0
    private var recentGoodBpms = ArrayList<Double>()
    private var lastAnalysis: HeartRateAnalyzer.Analysis? = null
    private var beatRunning = false
    private var everPhysiological = false
    private var warmupStableMs = 0L
    private var warmupPrevMean = -1.0
    private var rewarmScheduled = false

    private lateinit var historyStore: HistoryStore

    companion object {
        private const val REQ_CAMERA = 41
        private const val WARMUP_STABLE_MS = 1100L       // exposure must stay in range this long
        private const val LOCK_SETTLE_MS = 600L           // frames discarded after locking
        private const val MIN_MEASURE_MS = 12_000L
        private const val MAX_MEASURE_MS = 40_000L
        private const val ANALYSIS_TICK_MS = 700L
        private const val WARMUP_TICK_MS = 100L
        private const val MAX_WINDOW_SAMPLES = 900       // ~30 s at 30 fps
        private const val MIN_MEAN = 26.0                // usable exposure window (0..255)
        private const val MAX_MEAN = 232.0
        private const val MIN_MEAN_HARD = 12.0           // re-lock trigger
        private const val MAX_SAT_FRAC = 0.6
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        ring = findViewById(R.id.ring)
        bpmText = findViewById(R.id.bpmText)
        statusText = findViewById(R.id.statusText)
        idleBox = findViewById(R.id.idleBox)
        liveBox = findViewById(R.id.liveBox)
        wave = findViewById(R.id.wave)
        qualityBar = findViewById(R.id.qualityBar)
        qualityText = findViewById(R.id.qualityText)
        hintText = findViewById(R.id.hintText)
        resultCard = findViewById(R.id.resultCard)
        resultBpm = findViewById(R.id.resultBpm)
        resultCategory = findViewById(R.id.resultCategory)
        resultMeta = findViewById(R.id.resultMeta)
        resultNote = findViewById(R.id.resultNote)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnHistory = findViewById(R.id.btnHistory)

        historyStore = HistoryStore(File(filesDir, "measurements.json"))

        btnStart.setOnClickListener {
            if (state == State.IDLE || state == State.DONE) startMeasurementFlow()
        }
        btnStop.setOnClickListener { cancelMeasurement(true) }
        btnHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager

        val ht = HandlerThread("cam").apply { start() }
        camThread = ht
        camHandler = Handler(ht.looper)

        showIdleUi()
    }

    override fun onStop() {
        super.onStop()
        if (state == State.WARMUP || state == State.MEASURING) cancelMeasurement(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        camThread?.quitSafely()
    }

    // =====================================================================
    //  Permission flow
    // =====================================================================

    private fun startMeasurementFlow() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingStart = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        beginMeasurement()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted && pendingStart) {
                pendingStart = false
                beginMeasurement()
            } else if (!granted) {
                pendingStart = false
                statusText.text = "Camera permission is needed to measure your pulse"
                Toast.makeText(this, "Camera permission is required for the PPG sensor", Toast.LENGTH_LONG).show()
            }
        }
    }

    // =====================================================================
    //  Measurement lifecycle
    // =====================================================================

    private fun beginMeasurement() {
        val id = findFlashCamera() ?: run {
            Toast.makeText(this, "This phone's camera flash is not available", Toast.LENGTH_LONG).show()
            statusText.text = "No camera flash found"
            return
        }
        cameraId = id

        // reset everything
        analysisSeq++
        synchronized(samplesLock) { samples.clear() }
        recentGoodBpms = ArrayList()
        displayBpm = null
        displayQuality = 0.0
        lastAnalysis = null
        everPhysiological = false
        waveBaseline = Double.NaN
        waveDev = 0.0
        lastMean = -1.0
        lastSatFrac = 0.0
        lastRgRatio = 0.0
        warmupStableMs = 0
        warmupPrevMean = -1.0
        rewarmScheduled = false
        wave.clear()
        qualityBar.value = 0f
        qualityText.text = "--"
        bpmText.text = "--"
        resultCard.visibility = View.GONE
        idleBox.visibility = View.GONE
        liveBox.visibility = View.VISIBLE
        btnStart.visibility = View.GONE
        btnStop.visibility = View.VISIBLE
        ring.progress = 0f
        statusText.text = "Starting camera…"
        hintText.text = "Cover the rear camera and flash completely with your fingertip"

        state = State.WARMUP
        openCamera(id)
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(id: String) {
        val manager = cameraManager ?: return
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray<Size>()
            val target = 640 * 480
            val size = sizes.minByOrNull { abs(it.width * it.height - target) } ?: Size(640, 480)

            // pick the highest supported frame-rate range (PPG wants light samples per second)
            bestFpsRange = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.maxByOrNull { it.upper * 1000 + it.lower } // prefer max upper, then max lower (fixed fps)

            imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
            imageReader!!.setOnImageAvailableListener({ reader -> onFrameAvailable(reader) }, camHandler)

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (state != State.WARMUP) {
                        try { camera.close() } catch (_: Exception) { }
                        return
                    }
                    cameraDevice = camera
                    createSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    mainHandler.post { failMeasurement("Camera error ($error). Try again.") }
                }
            }, camHandler)
        } catch (e: Exception) {
            failMeasurement("Could not open the camera: ${e.message}")
        }
    }

    private fun createSession(camera: CameraDevice) {
        val reader = imageReader ?: return
        try {
            camera.createCaptureSession(
                listOf(reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (state != State.WARMUP) {
                            try { session.close() } catch (_: Exception) { }
                            try { cameraManager?.setTorchMode(camera.id, false) } catch (_: Exception) { }
                            return
                        }
                        captureSession = session
                        try {
                            applyCaptureRequest(lock = false) // auto-exposure ON during warm-up
                            try { cameraManager?.setTorchMode(camera.id, true) } catch (_: Exception) { }
                            mainHandler.post { onCameraReady() }
                        } catch (e: Exception) {
                            mainHandler.post { failMeasurement("Camera configuration failed: ${e.message}") }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        mainHandler.post { failMeasurement("Camera session failed. Try again.") }
                    }
                },
                camHandler
            )
        } catch (e: Exception) {
            failMeasurement("Camera session error: ${e.message}")
        }
    }

    /**
     * Build and submit the repeating capture request. With lock = true the request asks
     * Camera2 to FREEZE auto-exposure and (API 28+) auto-white-balance — this eliminates the
     * AE "hunting" oscillation that otherwise produces fake heart-rate peaks in the 0.5–4 Hz band.
     */
    private fun applyCaptureRequest(lock: Boolean) {
        val session = captureSession ?: return
        val camera = cameraDevice ?: return
        val reader = imageReader ?: return
        try {
            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            req.addTarget(reader.surface)
            req.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            try { req.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF) } catch (_: Exception) { }
            try {
                req.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            } catch (_: Exception) { }
            try {
                req.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            } catch (_: Exception) { }
            try { bestFpsRange?.let { req.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) } } catch (_: Exception) { }
            try { req.set(CaptureRequest.CONTROL_AE_LOCK, lock) } catch (_: Exception) { }
            if (Build.VERSION.SDK_INT >= 28) {
                try { req.set(CaptureRequest.CONTROL_AWB_LOCK, lock) } catch (_: Exception) { }
            }
            session.setRepeatingRequest(req.build(), null, camHandler)
        } catch (_: Exception) { }
        aeLocked = lock
    }

    private fun onCameraReady() {
        if (state != State.WARMUP) return
        statusText.text = "Adjusting exposure…"
        warmupStableMs = 0
        warmupPrevMean = -1.0
        mainHandler.postDelayed(warmupTick, WARMUP_TICK_MS)
    }

    /** Warm-up tick: wait until the auto-exposed frame is usable and stable, then lock AE/AWB. */
    private val warmupTick = object : Runnable {
        override fun run() {
            if (state != State.WARMUP) return
            val mean = lastMean
            val sat = lastSatFrac
            val usable = mean in MIN_MEAN..MAX_MEAN && sat <= MAX_SAT_FRAC
            if (usable) {
                if (warmupPrevMean > 0 && abs(mean - warmupPrevMean) < 3.0) warmupStableMs += WARMUP_TICK_MS
                else warmupStableMs = 0
                warmupPrevMean = mean
            } else {
                warmupStableMs = 0
                warmupPrevMean = -1.0
                statusText.text = when {
                    mean in 0.0..MIN_MEAN -> "Too dark — cover the camera and flash with your fingertip"
                    sat > MAX_SAT_FRAC -> "Too bright — relax your grip slightly"
                    else -> "Adjusting exposure…"
                }
            }

            if (warmupStableMs >= WARMUP_STABLE_MS) {
                // exposure is good and steady -> freeze it
                camHandler?.post { applyCaptureRequest(lock = true) }
                statusText.text = "Locking exposure…"
                mainHandler.postDelayed({
                    if (state != State.WARMUP) return@postDelayed
                    synchronized(samplesLock) { samples.clear() }
                    measureStartMs = SystemClock.elapsedRealtime()
                    recentGoodBpms = ArrayList()
                    displayBpm = null
                    displayQuality = 0.0
                    everPhysiological = false
                    lastAnalysis = null
                    wave.clear()
                    state = State.MEASURING
                    statusText.text = "Measuring… keep still"
                    mainHandler.postDelayed(analysisTick, ANALYSIS_TICK_MS)
                    startBeatTicker()
                }, LOCK_SETTLE_MS)
                return
            }
            mainHandler.postDelayed(this, WARMUP_TICK_MS)
        }
    }

    /** Re-run the warm-up (used when the locked frame goes dark or saturated mid-measurement). */
    private fun reWarmup(reason: String) {
        if (state != State.MEASURING) return
        if (rewarmScheduled) return
        rewarmScheduled = true
        analysisSeq++
        synchronized(samplesLock) { samples.clear() }
        displayBpm = null
        displayQuality = 0.0
        wave.clear()
        qualityBar.value = 0f
        qualityText.text = "--"
        bpmText.text = "--"
        statusText.text = reason
        state = State.WARMUP
        camHandler?.post { applyCaptureRequest(lock = false) } // unlock and re-adapt
        mainHandler.postDelayed({
            rewarmScheduled = false
            onCameraReady()
        }, 400)
    }

    private fun cancelMeasurement(userAsked: Boolean) {
        analysisSeq++
        mainHandler.removeCallbacksAndMessages(null)
        beatRunning = false
        releaseCamera()
        state = State.IDLE
        showIdleUi()
        if (userAsked) statusText.text = "Ready"
    }

    private fun failMeasurement(message: String) {
        analysisSeq++
        mainHandler.removeCallbacksAndMessages(null)
        beatRunning = false
        releaseCamera()
        state = State.IDLE
        idleBox.visibility = View.VISIBLE
        liveBox.visibility = View.GONE
        resultCard.visibility = View.GONE
        btnStart.visibility = View.VISIBLE
        btnStart.text = "Try again"
        btnStop.visibility = View.GONE
        ring.progress = 0f
        bpmText.text = "--"
        statusText.text = message
    }

    private fun showIdleUi() {
        idleBox.visibility = View.VISIBLE
        liveBox.visibility = View.GONE
        btnStart.visibility = View.VISIBLE
        btnStop.visibility = View.GONE
        ring.progress = 0f
        bpmText.text = "--"
        statusText.text = "Ready"
    }

    private fun releaseCamera() {
        try { captureSession?.close() } catch (_: Exception) { }
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) { }
        cameraDevice = null
        try { imageReader?.close() } catch (_: Exception) { }
        imageReader = null
        try { cameraId?.let { cameraManager?.setTorchMode(it, false) } } catch (_: Exception) { }
        aeLocked = false
    }

    // =====================================================================
    //  Camera frames -> luminance signal
    // =====================================================================

    private fun onFrameAvailable(reader: ImageReader) {
        val image: Image = try { reader.acquireLatestImage() } catch (e: Exception) { return } ?: return
        try {
            val s = state
            if (s != State.MEASURING && s != State.WARMUP) return
            val stats = extractStats(image) ?: return
            val (mean, satFrac, rg) = stats
            lastMean = mean
            lastSatFrac = satFrac
            lastRgRatio = rg

            if (s == State.WARMUP) return // warm-up: stats only, frames are not sampled

            val t = image.timestamp / 1e9

            // If the locked exposure no longer fits the scene (finger moved / lifted), re-warm.
            if (aeLocked && (mean < MIN_MEAN_HARD || satFrac > MAX_SAT_FRAC) &&
                SystemClock.elapsedRealtime() - measureStartMs > 1500
            ) {
                mainHandler.post { reWarmup("Adjusting exposure…") }
                return
            }

            synchronized(samplesLock) {
                if (samples.size >= MAX_WINDOW_SAMPLES + 600) samples.removeAt(0)
                samples.add(HeartRateAnalyzer.Sample(t, mean))
            }

            // live waveform normalisation (slow baseline + deviation)
            if (waveBaseline.isNaN()) {
                waveBaseline = mean
                waveDev = 1e-3
            } else {
                val dt = if (lastFrameT == 0.0) 0.033 else (t - lastFrameT).coerceIn(0.001, 0.5)
                val alpha = 1.0 - exp(-dt / 1.5)
                val antes = mean - waveBaseline
                waveBaseline += alpha * antes
                waveDev += alpha * (abs(antes) - waveDev)
                val normalised = (antes / (3.0 * waveDev + 1e-6)).toFloat()
                wave.post { wave.push(normalised) }
            }
            lastFrameT = t
        } catch (_: Exception) {
            // ignore corrupt frames
        } finally {
            try { image.close() } catch (_: Exception) { }
        }
    }

    /**
     * Per-frame statistics from the central region of the YUV frame:
     *  - mean luminance (Y plane, stride-4 sampling -> ~4800 pixels averaged)
     *  - saturated-pixel fraction (Y >= 250)
     *  - R/G ratio (soft "is this a fingertip?" hint: blood absorbs green under torch light)
     */
    private fun extractStats(image: Image): Triple<Double, Double, Double>? {
        val yPlane = image.planes[0]
        val yBuf = yPlane.buffer
        val w = image.width
        val h = image.height
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride

        val x0 = w / 4
        val x1 = w * 3 / 4
        val y0 = h / 4
        val y1 = h * 3 / 4
        val step = 4

        var sum = 0.0
        var count = 0
        var saturated = 0
        var y = y0
        while (y < y1) {
            val rowBase = y * rowStride
            var x = x0
            while (x < x1) {
                val idx = rowBase + x * pixelStride
                if (idx < yBuf.limit()) {
                    val v = yBuf.get(idx).toInt() and 0xFF
                    sum += v
                    count++
                    if (v >= 250) saturated++
                }
                x += step
            }
            y += step
        }
        if (count == 0) return null
        val mean = sum / count
        val satFrac = saturated.toDouble() / count

        // R/G ratio from the chroma planes (subsampled x2 relative to luma usage)
        var rg = 0.0
        try {
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            var rSum = 0.0
            var gSum = 0.0
            var c = 0
            val cStep = 8
            var yy = y0
            while (yy < y1) {
                val yRow = yy * rowStride
                val uRow = (yy / 2) * uPlane.rowStride
                val vRow = (yy / 2) * vPlane.rowStride
                var xx = x0
                while (xx < x1) {
                    val yi = yRow + xx * pixelStride
                    val ui = uRow + (xx / 2) * uPlane.pixelStride
                    val vi = vRow + (xx / 2) * vPlane.pixelStride
                    if (yi < yBuf.limit() && ui < uBuf.limit() && vi < vBuf.limit()) {
                        val yv = (yBuf.get(yi).toInt() and 0xFF).toDouble()
                        val uv = (uBuf.get(ui).toInt() and 0xFF).toDouble() - 128.0
                        val vv = (vBuf.get(vi).toInt() and 0xFF).toDouble() - 128.0
                        val r = yv + 1.402 * vv
                        val g = yv - 0.344136 * uv - 0.714136 * vv
                        rSum += r.coerceAtLeast(1.0)
                        gSum += g.coerceAtLeast(1.0)
                        c++
                    }
                    xx += cStep
                }
                yy += cStep
            }
            if (c > 0 && gSum > 0) rg = rSum / gSum
        } catch (_: Exception) { }

        return Triple(mean, satFrac, rg)
    }

    // =====================================================================
    //  Periodic analysis
    // =====================================================================

    private val analysisTick = object : Runnable {
        override fun run() {
            if (state != State.MEASURING) return
            val elapsed = SystemClock.elapsedRealtime() - measureStartMs

            ring.progress = (elapsed.toFloat() / MAX_MEASURE_MS).coerceIn(0f, 0.97f)

            val mean = lastMean
            val sat = lastSatFrac
            val rg = lastRgRatio
            when {
                mean in 0.0..14.0 -> hintText.text = "Cover the flash completely with your fingertip"
                sat > 0.5 -> hintText.text = "Too bright — loosen your grip slightly"
                rg > 0.0 && rg < 1.06 && elapsed > 5000 ->
                    hintText.text = "No pulse detected — make sure this is your fingertip (not an object or surface)"
                elapsed > 9000 && displayQuality < 0.3 ->
                    hintText.text = "No pulse detected — rest your fingertip (not an object) on the camera and flash"
                elapsed > 5000 && displayQuality < 0.55 ->
                    hintText.text = "Signal weak — press gently and keep your hand completely still"
                else -> hintText.text = "Keep your fingertip still, fully covering camera + flash"
            }

            maybeAnalyze()
            mainHandler.postDelayed(this, ANALYSIS_TICK_MS)
        }
    }

    private fun maybeAnalyze() {
        if (analysisInFlight) return
        var snapshot: List<HeartRateAnalyzer.Sample>? = null
        synchronized(samplesLock) {
            if (samples.size >= 120) { // need at least ~4 s of frames
                val from = (samples.size - MAX_WINDOW_SAMPLES).coerceAtLeast(0)
                snapshot = ArrayList(samples.subList(from, samples.size))
            }
        }
        val snap = snapshot ?: return
        if (snap.size < 120) return
        analysisInFlight = true
        val seq = analysisSeq
        analysisExecutor.execute {
            val t0 = snap.first().tSec
            val rel = snap.map { HeartRateAnalyzer.Sample(it.tSec - t0, it.value) }
            val result = try { analyzer.analyze(rel) } catch (e: Exception) { null }
            mainHandler.post {
                analysisInFlight = false
                if (seq != analysisSeq || state != State.MEASURING || result == null) return@post
                onAnalysis(result)
            }
        }
    }

    private fun onAnalysis(result: HeartRateAnalyzer.Analysis) {
        lastAnalysis = result
        val elapsed = SystemClock.elapsedRealtime() - measureStartMs

        val bpm = result.bpm // non-null only when the physiological gate passed
        if (result.physiological && bpm != null) {
            everPhysiological = true
            displayBpm = if (displayBpm == null) bpm else 0.55 * displayBpm!! + 0.45 * bpm
            displayQuality = result.quality
            bpmText.text = displayBpm!!.roundToInt().toString()
            qualityBar.value = result.quality.toFloat()
            qualityText.text = "${(result.quality * 100).roundToInt()}%"
            statusText.text = "Measuring… keep still"
            recentGoodBpms.add(bpm)
            if (recentGoodBpms.size > 6) recentGoodBpms.removeAt(0)
        } else {
            // non-physiological window: do not show a number; show liveness/quality feedback
            qualityBar.value = result.quality.toFloat()
            qualityText.text = "${(result.quality * 100).roundToInt()}%"
            if (elapsed > 4000) {
                statusText.text = if (!everPhysiological) "No pulse detected yet…" else "Signal unstable…"
            }
        }

        // ---- completion rules ----
        val stable = recentGoodBpms.size >= 3 &&
            (recentGoodBpms.max() - recentGoodBpms.min()) <= 5.0
        if (elapsed >= MIN_MEASURE_MS && stable && displayBpm != null && displayQuality >= 0.5) {
            finishMeasurement(true)
        } else if (elapsed >= MAX_MEASURE_MS) {
            val consistent = recentGoodBpms.size >= 2 &&
                (recentGoodBpms.max() - recentGoodBpms.min()) <= 8.0
            if (everPhysiological && consistent && displayBpm != null) finishMeasurement(true)
            else finishMeasurement(false)
        }
    }

    private fun finishMeasurement(success: Boolean) {
        analysisSeq++
        mainHandler.removeCallbacksAndMessages(null)
        beatRunning = false
        releaseCamera()

        if (!success) {
            val msg = if (!everPhysiological) {
                "No pulse detected — make sure your fingertip (not an object or surface) fully covers the camera and flash, then try again."
            } else {
                "Couldn't get a stable reading. Press gently, stay still, and try again."
            }
            failMeasurement(msg)
            return
        }

        state = State.DONE
        val bpm = (displayBpm ?: return).roundToInt()
        val qualityPct = (displayQuality * 100).roundToInt().coerceIn(0, 100)
        val confidence = when {
            displayQuality >= 0.65 -> "high"
            displayQuality >= 0.5 -> "medium"
            else -> "low"
        }

        ring.progress = 1f
        bpmText.text = bpm.toString()
        statusText.text = "Done"
        liveBox.visibility = View.GONE

        resultCard.visibility = View.VISIBLE
        resultBpm.text = bpm.toString()
        resultCategory.text = Measurement.categoryFor(bpm)
        resultCategory.setTextColor(
            when {
                bpm < 60 -> getColor(R.color.orange)
                bpm <= 100 -> getColor(R.color.green)
                else -> getColor(R.color.accent2)
            }
        )
        val dateStr = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date())
        resultMeta.text = "Confidence: $confidence · Quality: $qualityPct% · $dateStr"

        val note = when {
            confidence == "low" -> "The signal was noisy, so treat this reading as rough. Try again with your hand resting on a table."
            bpm < 60 -> "A resting rate under 60 is common in fit or athletic people. If you feel dizzy, faint or unwell, consult a doctor."
            bpm > 100 -> "A high resting rate can follow exercise, stress, caffeine, fever or dehydration. If it stays high at rest, consult a doctor."
            else -> ""
        }
        if (note.isNotEmpty()) {
            resultNote.visibility = View.VISIBLE
            resultNote.text = note
        } else {
            resultNote.visibility = View.GONE
        }

        btnStart.visibility = View.VISIBLE
        btnStart.text = "Measure again"
        btnStop.visibility = View.GONE

        historyStore.add(
            Measurement(
                timestampMs = System.currentTimeMillis(),
                bpm = bpm,
                quality = qualityPct,
                confidence = confidence,
                beats = lastAnalysis?.beats ?: 0,
            )
        )

        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vib.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) { }
    }

    // =====================================================================
    //  Beat animation ticker (visual pulse synced to current estimate)
    // =====================================================================

    private fun startBeatTicker() {
        if (beatRunning) return
        beatRunning = true
        mainHandler.post(beatRunnable)
    }

    private val beatRunnable = object : Runnable {
        override fun run() {
            if (!beatRunning || state != State.MEASURING) return
            val b = displayBpm
            if (b != null && b > 30) {
                ring.beat()
                val period = (60_000.0 / b).toLong().coerceIn(260, 1500)
                mainHandler.postDelayed(this, period)
            } else {
                mainHandler.postDelayed(this, 400)
            }
        }
    }

    // =====================================================================
    //  Helpers
    // =====================================================================

    /** Prefer a back-facing camera with a flash unit. */
    private fun findFlashCamera(): String? {
        val manager = cameraManager ?: return null
        return try {
            var fallback: String? = null
            for (id in manager.cameraIdList) {
                val ch = manager.getCameraCharacteristics(id)
                val hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = ch.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
                if (fallback == null) fallback = id
            }
            fallback
        } catch (e: Exception) {
            null
        }
    }
}
