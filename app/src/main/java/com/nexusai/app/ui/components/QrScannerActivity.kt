package com.nexusai.app.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.QrCodeDecoder
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal Quiet-Luxury QR scanner using native Camera2 + ZXing core.
 * Features single-flight Camera2 open guard, high-resolution YUV analysis on a dedicated decoder
 * thread, tap-to-focus, torch toggle, and gallery screenshot import fallback.
 */
class QrScannerActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MiloQrScanner"
        const val EXTRA_QR_RESULT = "extra_qr_result"

        fun createIntent(context: Context): Intent = Intent(context, QrScannerActivity::class.java)

        fun isAcceptedConnectionQr(text: String): Boolean {
            val s = text.trim()
            if (s.isEmpty()) return false
            if (MiloOfferCodec.isOfferInput(s)) return true
            return s.startsWith("ws://", ignoreCase = true) ||
                s.startsWith("wss://", ignoreCase = true) ||
                s.startsWith("http://", ignoreCase = true) ||
                s.startsWith("https://", ignoreCase = true)
        }

        internal fun extractPackedLuma(
            yBuf: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
        ): ByteArray {
            val luma = ByteArray(width * height)
            val dup = yBuf.duplicate()
            dup.rewind()
            val limit = dup.limit()
            if (pixelStride == 1 && rowStride == width) {
                dup.get(luma, 0, minOf(luma.size, limit))
                return luma
            }
            val rowBuf = ByteArray(rowStride.coerceAtLeast(width))
            for (row in 0 until height) {
                val rowStart = row * rowStride
                if (rowStart >= limit) break
                dup.position(rowStart)
                val toRead = minOf(rowBuf.size, limit - rowStart)
                if (toRead <= 0) break
                dup.get(rowBuf, 0, toRead)
                val dstOffset = row * width
                if (pixelStride == 1) {
                    System.arraycopy(rowBuf, 0, luma, dstOffset, minOf(width, toRead))
                } else {
                    for (col in 0 until width) {
                        val srcIdx = col * pixelStride
                        if (srcIdx < toRead) luma[dstOffset + col] = rowBuf[srcIdx]
                    }
                }
            }
            return luma
        }
    }

    private lateinit var rootFrame: FrameLayout
    private lateinit var textureView: TextureView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var permissionCard: LinearLayout
    private lateinit var flashBtn: FrameLayout
    private lateinit var flashIcon: ImageView

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var decodeExecutor: ExecutorService? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var previewSize: Size = Size(1920, 1080)
    private var sensorOrientation = 90
    private var supportedAfMode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    private var hasFlash = false
    private var torchEnabled = false
    private var isResumedState = false

    private val cameraOpening = AtomicBoolean(false)
    private val decodingInFlight = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)
    private val frameCounter = AtomicInteger(0)
    private val lastDecodeMs = AtomicLong(0L)
    private val lastInvalidToastMs = AtomicLong(0L)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            permissionCard.visibility = View.GONE
            if (isResumedState) startCameraIfReady()
        } else {
            permissionCard.visibility = View.VISIBLE
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) decodeQrFromGallery(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        WindowCompat.getInsetsController(window, window.decorView)?.apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        buildUi()
        setContentView(rootFrame)

        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(12f), sys.top + dp(10f), dp(12f), dp(10f))
            bottomBar.setPadding(dp(20f), dp(14f), dp(20f), sys.bottom + dp(28f))
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionCard.visibility = View.GONE
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        startBackgroundWorkers()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionCard.visibility = View.GONE
            startCameraIfReady()
        }
    }

    override fun onPause() {
        isResumedState = false
        closeCamera()
        stopBackgroundWorkers()
        super.onPause()
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF0B0B0E.toInt())
        }

        textureView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    configurePreviewTransform(width, height)
                    if (isResumedState) startCameraIfReady()
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    configurePreviewTransform(width, height)
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                triggerAutofocus()
            }
        }
        rootFrame.addView(
            textureView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        rootFrame.addView(
            ViewfinderOverlayView(this),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        // Top bar: Close + Title + Torch
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(40f), dp(12f), dp(10f))
        }
        val closeBtn = FrameLayout(this).apply {
            contentDescription = L("关闭扫码", "Close scanner")
            background = roundedBg(0x55181920, dpF(22f))
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                finish()
            }
            addView(
                ImageView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(AppIcon.CLOSE, Color.WHITE, dpF(2.1f)))
                },
            )
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))

        topBar.addView(
            TextView(this).apply {
                text = L("扫码连接", "Scan to Connect")
                textSize = 16.5f
                typeface = fontSemibold
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        flashIcon = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
            setImageDrawable(AppIconDrawable(AppIcon.ZAP, Color.WHITE, dpF(1.9f)))
        }
        flashBtn = FrameLayout(this).apply {
            contentDescription = L("手电筒", "Flashlight")
            background = roundedBg(0x55181920, dpF(22f))
            visibility = View.INVISIBLE
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                toggleTorch()
            }
            addView(flashIcon)
        }
        topBar.addView(flashBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        rootFrame.addView(
            topBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        // Permission fallback card (only visible if user denied CAMERA)
        permissionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            background = roundedBg(0xE81C1C22.toInt(), dpF(18f), dp(1f), 0x26FFFFFF)
            setPadding(dp(22f), dp(20f), dp(22f), dp(20f))
        }
        permissionCard.addView(
            TextView(this).apply {
                text = L("需要相机权限", "Camera Permission Required")
                textSize = 16f
                typeface = fontSemibold
                setTextColor(Color.WHITE)
            },
        )
        val openSettingsBtn = TextView(this).apply {
            text = L("去开启权限", "Open Settings")
            textSize = 14f
            typeface = fontSemibold
            setTextColor(0xFF0D0D0F.toInt())
            gravity = Gravity.CENTER
            background = roundedBg(Color.WHITE, dpF(12f))
            setPadding(dp(20f), dp(11f), dp(20f), dp(11f))
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    },
                )
            }
        }
        permissionCard.addView(
            openSettingsBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14f)
            },
        )
        rootFrame.addView(
            permissionCard,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )

        // Bottom bar: Gallery QR import fallback
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(14f), dp(20f), dp(36f))
        }
        val galleryPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = L("从相册选择二维码", "Choose QR code from gallery")
            background = roundedBg(0x701C1C22, dpF(22f), dp(1f), 0x28FFFFFF)
            setPadding(dp(18f), dp(11f), dp(18f), dp(11f))
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                pickImageLauncher.launch("image/*")
            }
            addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply { marginEnd = dp(8f) }
                    setImageDrawable(AppIconDrawable(AppIcon.IMAGE, Color.WHITE, dpF(1.85f)))
                },
            )
            addView(
                TextView(context).apply {
                    text = L("相册选图", "From Gallery")
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(Color.WHITE)
                },
            )
        }
        bottomBar.addView(galleryPill)
        rootFrame.addView(
            bottomBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
    }

    private fun startBackgroundWorkers() {
        if (cameraThread == null) {
            cameraThread = HandlerThread("milo-qr-cam").also {
                it.start()
                cameraHandler = Handler(it.looper)
            }
        }
        if (decodeExecutor == null || decodeExecutor?.isShutdown == true) {
            decodeExecutor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "milo-qr-decode").apply { isDaemon = true }
            }
        }
    }

    private fun stopBackgroundWorkers() {
        decodeExecutor?.shutdownNow()
        decodeExecutor = null
        decodingInFlight.set(false)
        cameraThread?.quitSafely()
        runCatching { cameraThread?.join(500) }
        cameraThread = null
        cameraHandler = null
    }

    @SuppressLint("MissingPermission")
    private fun startCameraIfReady() {
        if (!isResumedState || cameraDevice != null || !textureView.isAvailable) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (!cameraOpening.compareAndSet(false, true)) return

        startBackgroundWorkers()
        val handler = cameraHandler ?: run {
            cameraOpening.set(false)
            return
        }
        val mgr = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: run {
            cameraOpening.set(false)
            return
        }
        val camId = selectBackCameraId(mgr) ?: run {
            cameraOpening.set(false)
            runOnUiThread { MiloToast.show(this, L("未检测到可用摄像头，可使用相册选图", "No camera available. You can pick an image from Gallery")) }
            return
        }
        val chars = runCatching { mgr.getCameraCharacteristics(camId) }.getOrNull() ?: run {
            cameraOpening.set(false)
            return
        }
        hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
        supportedAfMode = when {
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            CaptureRequest.CONTROL_AF_MODE_AUTO in afModes -> CaptureRequest.CONTROL_AF_MODE_AUTO
            else -> CaptureRequest.CONTROL_AF_MODE_OFF
        }
        runOnUiThread {
            flashBtn.visibility = if (hasFlash) View.VISIBLE else View.INVISIBLE
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val previewChoices = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        previewSize = chooseOptimalSize(previewChoices, 1920, 1080)
        val analysisChoices = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val analysisSize = chooseOptimalSize(analysisChoices, 1920, 1080)
        Log.d(TAG, "Opening camera=$camId preview=${previewSize.width}x${previewSize.height} analysis=${analysisSize.width}x${analysisSize.height} orient=$sensorOrientation af=$supportedAfMode")

        runOnUiThread {
            configurePreviewTransform(textureView.width, textureView.height)
        }

        synchronized(imageReaderLock) {
            runCatching { imageReader?.close() }
            imageReader = ImageReader.newInstance(analysisSize.width, analysisSize.height, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ reader ->
                    synchronized(imageReaderLock) {
                        if (imageReader !== reader || !isResumedState) return@setOnImageAvailableListener
                        val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                        try {
                            enqueueCameraFrame(img)
                        } catch (_: IllegalStateException) {
                        } finally {
                            runCatching { img.close() }
                        }
                    }
                }, handler)
            }
        }

        val opened = runCatching {
            mgr.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraOpening.set(false)
                        if (!isResumedState || isFinishing || isDestroyed) {
                            runCatching { camera.close() }
                            return
                        }
                        cameraDevice = camera
                        createCameraPreviewSession(camera)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        cameraOpening.set(false)
                        runCatching { camera.close() }
                        if (cameraDevice === camera) cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        cameraOpening.set(false)
                        Log.w(TAG, "Camera onError=$error")
                        runCatching { camera.close() }
                        if (cameraDevice === camera) cameraDevice = null
                        runOnUiThread { MiloToast.show(this@QrScannerActivity, L("相机启动异常，可重试或使用相册选图", "Camera error. Retry or pick an image from Gallery")) }
                    }
                },
                handler,
            )
            true
        }.getOrElse { err ->
            Log.w(TAG, "openCamera failed: ${err.message}")
            cameraOpening.set(false)
            runOnUiThread { MiloToast.show(this, L("无法打开相机，可使用相册选图", "Unable to open camera. You can pick an image from Gallery")) }
            false
        }
        if (!opened) {
            runCatching { imageReader?.close() }
            imageReader = null
        }
    }

    @Suppress("DEPRECATION")
    private fun createCameraPreviewSession(camera: CameraDevice) {
        val st = textureView.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface?.release()
        val pSurface = Surface(st)
        previewSurface = pSurface
        val readerSurface = imageReader?.surface ?: return

        val builder = runCatching { camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW) }.getOrNull() ?: return
        builder.addTarget(pSurface)
        builder.addTarget(readerSurface)
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, supportedAfMode)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        previewRequestBuilder = builder

        runCatching {
            camera.createCaptureSession(
                listOf(pSurface, readerSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice !== camera || !isResumedState) {
                            runCatching { session.close() }
                            return
                        }
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(builder.build(), null, cameraHandler)
                            Log.d(TAG, "Camera capture session started")
                        }.onFailure { err ->
                            Log.w(TAG, "setRepeatingRequest failed: ${err.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.w(TAG, "Camera session configure failed")
                        runOnUiThread { MiloToast.show(this@QrScannerActivity, L("相机预览初始化失败，请使用相册选图", "Camera preview failed. Please pick an image from Gallery")) }
                    }
                },
                cameraHandler,
            )
        }.onFailure { err ->
            Log.w(TAG, "createCaptureSession failed: ${err.message}")
        }
    }

    private fun triggerAutofocus() {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        val handler = cameraHandler ?: return
        if (supportedAfMode == CaptureRequest.CONTROL_AF_MODE_OFF) return
        runCatching {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), null, handler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), null, handler)
        }
    }

    private fun toggleTorch() {
        if (!hasFlash) return
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        torchEnabled = !torchEnabled
        builder.set(
            CaptureRequest.FLASH_MODE,
            if (torchEnabled) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF,
        )
        runCatching { session.setRepeatingRequest(builder.build(), null, cameraHandler) }
        flashBtn.background = roundedBg(if (torchEnabled) Color.WHITE else 0x55181920, dpF(22f))
        flashIcon.setImageDrawable(
            AppIconDrawable(AppIcon.ZAP, if (torchEnabled) 0xFF0D0D0F.toInt() else Color.WHITE, dpF(1.9f)),
        )
    }

    private val imageReaderLock = Any()

    private fun closeCamera() {
        cameraOpening.set(false)
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        synchronized(imageReaderLock) {
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { imageReader?.close() }
            imageReader = null
        }
        runCatching { previewSurface?.release() }
        previewSurface = null
        previewRequestBuilder = null
        torchEnabled = false
    }

    private fun enqueueCameraFrame(image: Image) {
        if (delivered.get()) return
        val now = System.currentTimeMillis()
        if (now - lastDecodeMs.get() < 120L) return
        if (!decodingInFlight.compareAndSet(false, true)) return
        lastDecodeMs.set(now)

        val yPlane = image.planes.firstOrNull() ?: run {
            decodingInFlight.set(false)
            return
        }
        val w = image.width
        val h = image.height
        val luma = extractPackedLuma(yPlane.buffer, w, h, yPlane.rowStride, yPlane.pixelStride)
        val frameNo = frameCounter.incrementAndGet()
        if (frameNo == 1) {
            Log.d(TAG, "First YUV frame received: ${w}x${h} stride=${yPlane.rowStride} pix=${yPlane.pixelStride}")
        }
        val exec = decodeExecutor ?: run {
            decodingInFlight.set(false)
            return
        }
        runCatching {
            exec.execute {
                try {
                    if (delivered.get()) return@execute
                    val decoded = QrCodeDecoder.decodeYuvLuma(
                        yData = luma,
                        width = w,
                        height = h,
                        useGlobalHistogram = (frameNo % 2 == 1),
                        tryInverted = (frameNo % 3 == 0),
                    )
                    if (decoded != null) {
                        Log.d(TAG, "Decoded QR on frame #$frameNo (len=${decoded.length})")
                        handleDecodedQr(decoded)
                    }
                } finally {
                    decodingInFlight.set(false)
                }
            }
        }.onFailure {
            decodingInFlight.set(false)
        }
    }

    private fun decodeQrFromGallery(uri: Uri) {
        Thread {
            val decoded = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = com.nexusai.app.core.AttachmentMediaPreview.calculateInSampleSize(
                        bounds.outWidth,
                        bounds.outHeight,
                        1600,
                        1600,
                    )
                }
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream, null, opts) ?: return@use null
                    try {
                        QrCodeDecoder.decodeBitmap(bmp)
                    } finally {
                        bmp.recycle()
                    }
                }
            }.getOrNull()
            runOnUiThread {
                if (decoded == null) {
                    MiloToast.show(this, L("未识别到二维码", "No QR code detected"))
                } else {
                    handleDecodedQr(decoded)
                }
            }
        }.start()
    }

    private fun handleDecodedQr(raw: String) {
        val clean = raw.trim()
        if (!isAcceptedConnectionQr(clean)) {
            val now = System.currentTimeMillis()
            if (now - lastInvalidToastMs.get() > 2200L) {
                lastInvalidToastMs.set(now)
                runOnUiThread { MiloToast.show(this, L("请扫描电脑端 Milo 二维码", "Please scan the Milo QR code on your computer")) }
            }
            return
        }
        if (!delivered.compareAndSet(false, true)) return
        runOnUiThread {
            HapticsEngine.confirmAction(rootFrame)
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_QR_RESULT, clean))
            finish()
        }
    }

    private fun selectBackCameraId(mgr: CameraManager): String? {
        val ids = runCatching { mgr.cameraIdList }.getOrNull().orEmpty()
        for (id in ids) {
            val facing = runCatching {
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            }.getOrNull()
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return ids.firstOrNull()
    }

    private fun chooseOptimalSize(choices: List<Size>, targetW: Int, targetH: Int): Size {
        if (choices.isEmpty()) return Size(targetW, targetH)
        val filtered = choices.filter { it.width <= 2560 && it.height <= 1920 }
        val pool = if (filtered.isNotEmpty()) filtered else choices
        return pool.minByOrNull { sz ->
            val areaDiff = kotlin.math.abs(sz.width * sz.height - targetW * targetH)
            val tooSmallPenalty = if (sz.width < 960 || sz.height < 720) 8_000_000 else 0
            areaDiff + tooSmallPenalty
        } ?: Size(targetW, targetH)
    }

    private fun configurePreviewTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        val swapDims = (sensorOrientation == 90 || sensorOrientation == 270)
        val bufW = (if (swapDims) previewSize.height else previewSize.width).toFloat()
        val bufH = (if (swapDims) previewSize.width else previewSize.height).toFloat()
        val scale = maxOf(viewW / bufW, viewH / bufH)
        val matrix = Matrix().apply {
            setScale(bufW * scale / viewW, bufH * scale / viewH, viewW / 2f, viewH / 2f)
        }
        textureView.setTransform(matrix)
    }

    private class ViewfinderOverlayView(context: Context) : View(context) {
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x8C000000.toInt()
            style = Paint.Style.FILL
        }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = context.dpF(3f)
            strokeCap = Paint.Cap.ROUND
        }
        private val frameRect = RectF()
        private val cornerPath = Path()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val boxSize = (minOf(w, h) * 0.68f).coerceAtMost(context.dpF(276f))
            val left = (w - boxSize) / 2f
            val top = (h - boxSize) / 2f - context.dpF(22f)
            val cornerR = context.dpF(20f)
            frameRect.set(left, top, left + boxSize, top + boxSize)

            canvas.drawRect(0f, 0f, w, h, scrimPaint)
            canvas.drawRoundRect(frameRect, cornerR, cornerR, clearPaint)

            val seg = context.dpF(26f)
            cornerPath.reset()
            // Top-left
            cornerPath.moveTo(left, top + seg)
            cornerPath.lineTo(left, top + cornerR)
            cornerPath.quadTo(left, top, left + cornerR, top)
            cornerPath.lineTo(left + seg, top)
            // Top-right
            cornerPath.moveTo(frameRect.right - seg, top)
            cornerPath.lineTo(frameRect.right - cornerR, top)
            cornerPath.quadTo(frameRect.right, top, frameRect.right, top + cornerR)
            cornerPath.lineTo(frameRect.right, top + seg)
            // Bottom-right
            cornerPath.moveTo(frameRect.right, frameRect.bottom - seg)
            cornerPath.lineTo(frameRect.right, frameRect.bottom - cornerR)
            cornerPath.quadTo(frameRect.right, frameRect.bottom, frameRect.right - cornerR, frameRect.bottom)
            cornerPath.lineTo(frameRect.right - seg, frameRect.bottom)
            // Bottom-left
            cornerPath.moveTo(left + seg, frameRect.bottom)
            cornerPath.lineTo(left + cornerR, frameRect.bottom)
            cornerPath.quadTo(left, frameRect.bottom, left, frameRect.bottom - cornerR)
            cornerPath.lineTo(left, frameRect.bottom - seg)
            canvas.drawPath(cornerPath, cornerPaint)
        }
    }
}
