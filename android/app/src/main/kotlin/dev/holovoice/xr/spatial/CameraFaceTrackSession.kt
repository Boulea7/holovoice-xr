package dev.holovoice.xr.spatial

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Real Camera2 + hardware face-landmark tracker for Full Space MR Stage speaker anchoring.
 *
 * - Strictly requires runtime `CAMERA` permission; never synthesizes fake faces or sine waves.
 * - Derives anchor height from cranium landmarks (`leftEyePosition` + `rightEyePosition` midpoint,
 *   or upper 35% of face bounding rect when eye landmarks are absent) — NEVER chin landmark 152,
 *   so anchored captions never bob vertically during speech.
 * - Estimates lip-motion `jawOpen` energy from temporal mouth-to-eye vertical ratio variation
 *   and timestamps every observation using the exact sensor capture clock for `StagePoseHistory.atCapture()`.
 */
class CameraFaceTrackSession {

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var activeArray: Rect = Rect(0, 0, 1280, 960)
    private var running = false

    private val baselineMouthRatioByFaceId = mutableMapOf<String, Float>()

    @SuppressLint("MissingPermission")
    fun start(
        context: Context,
        onTracks: (List<CraniumFaceTrack>) -> Unit,
        onStateChanged: (FaceTrackingSensorState) -> Unit,
    ) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onStateChanged(FaceTrackingSensorState.CAMERA_PERMISSION_REQUIRED)
            return
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
            return
        }

        val selected = selectBestFaceDetectCamera(manager)
        if (selected == null) {
            onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
            return
        }
        val (cameraId, faceDetectMode, sensorRect) = selected
        activeArray = sensorRect

        val bgThread = HandlerThread("holovoice-face-track").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        thread = bgThread
        handler = bgHandler
        running = true

        runCatching {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!running) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        createFaceDetectSession(camera, faceDetectMode, bgHandler, onTracks, onStateChanged)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        stop()
                        onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        stop()
                        onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
                    }
                },
                bgHandler,
            )
        }.onFailure {
            stop()
            onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
        }
    }

    private fun createFaceDetectSession(
        camera: CameraDevice,
        faceDetectMode: Int,
        bgHandler: Handler,
        onTracks: (List<CraniumFaceTrack>) -> Unit,
        onStateChanged: (FaceTrackingSensorState) -> Unit,
    ) {
        runCatching {
            val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, bgHandler)
            }
            imageReader = reader
            val surface = reader.surface

            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceDetectMode)
            }

            @Suppress("DEPRECATION")
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!running) {
                            session.close()
                            return
                        }
                        captureSession = session
                        onStateChanged(FaceTrackingSensorState.ACTIVE_STAGE)
                        runCatching {
                            session.setRepeatingRequest(
                                requestBuilder.build(),
                                object : CameraCaptureSession.CaptureCallback() {
                                    override fun onCaptureCompleted(
                                        session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        result: TotalCaptureResult,
                                    ) {
                                        val tracks = extractCraniumTracks(result)
                                        onTracks(tracks)
                                    }
                                },
                                bgHandler,
                            )
                        }.onFailure {
                            onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
                    }
                },
                bgHandler,
            )
        }.onFailure {
            onStateChanged(FaceTrackingSensorState.SHARED_SPACE_FALLBACK)
        }
    }

    private fun extractCraniumTracks(result: TotalCaptureResult): List<CraniumFaceTrack> {
        val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return emptyList()
        if (faces.isEmpty()) return emptyList()

        val captureNs = result.get(CaptureResult.SENSOR_TIMESTAMP)
            ?: SystemClock.elapsedRealtimeNanos()
        val width = activeArray.width().coerceAtLeast(1).toFloat()
        val height = activeArray.height().coerceAtLeast(1).toFloat()

        return faces.mapIndexed { idx, face ->
            val bounds = face.bounds
            val trackId = if (face.id >= 0) "face_${face.id}" else "face_slot_$idx"
            val leftEye = face.leftEyePosition
            val rightEye = face.rightEyePosition
            val mouth = face.mouthPosition

            val craniumX: Float
            val craniumY: Float
            val craniumWidth: Float

            if (leftEye != null && rightEye != null) {
                craniumX = (((leftEye.x + rightEye.x) * 0.5f) - activeArray.left) / width
                craniumY = (((leftEye.y + rightEye.y) * 0.5f) - activeArray.top) / height
                val interOcularPx = hypot(
                    (rightEye.x - leftEye.x).toDouble(),
                    (rightEye.y - leftEye.y).toDouble(),
                ).toFloat()
                craniumWidth = (interOcularPx / width * 2.1f).coerceIn(0.05f, 0.85f)
            } else {
                // Upper 35% of face rect approximates cranium/eye-line without chin motion coupling.
                craniumX = (bounds.exactCenterX() - activeArray.left) / width
                craniumY = ((bounds.top + bounds.height() * 0.35f) - activeArray.top) / height
                craniumWidth = (bounds.width().toFloat() / width).coerceIn(0.05f, 0.85f)
            }

            // Estimate jawOpen energy from temporal mouth-to-eye vertical ratio variation
            val jawOpen = if (mouth != null && leftEye != null && rightEye != null && bounds.height() > 0) {
                val eyeMidY = (leftEye.y + rightEye.y) * 0.5f
                val ratio = ((mouth.y - eyeMidY) / bounds.height().toFloat()).coerceIn(0.15f, 0.85f)
                val baseline = baselineMouthRatioByFaceId[trackId] ?: ratio
                val updatedBaseline = baseline * 0.92f + ratio * 0.08f
                baselineMouthRatioByFaceId[trackId] = updatedBaseline
                (abs(ratio - updatedBaseline) * 9.5f).coerceIn(0f, 1f)
            } else {
                0.2f
            }

            CraniumFaceTrack(
                faceTrackId = trackId,
                craniumNormX = craniumX.coerceIn(0.02f, 0.98f),
                craniumNormY = craniumY.coerceIn(0.02f, 0.98f),
                craniumWidthNorm = craniumWidth,
                jawOpenEnergy = jawOpen,
                confidence = (face.score / 100f).coerceIn(0.5f, 1f),
                captureTimestampNs = captureNs,
            )
        }
    }

    private fun selectBestFaceDetectCamera(manager: CameraManager): Triple<String, Int, Rect>? {
        var fallback: Triple<String, Int, Rect>? = null
        for (id in manager.cameraIdList) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val modes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: continue
            val mode = when {
                modes.contains(CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_FULL) ->
                    CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_FULL
                modes.contains(CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_SIMPLE) ->
                    CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_SIMPLE
                else -> continue
            }
            val rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 1280, 960)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val candidate = Triple(id, mode, rect)
            if (facing == CameraCharacteristics.LENS_FACING_BACK || facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                return candidate
            }
            if (fallback == null) fallback = candidate
        }
        return fallback
    }

    fun stop() {
        running = false
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
        baselineMouthRatioByFaceId.clear()
    }
}
