package com.evenly.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class InviteScannerActivity : Activity() {
    private val night = Color.rgb(15, 26, 21)
    private val tint = Color.rgb(226, 239, 140)
    private val pale = Color.rgb(225, 233, 218)
    private lateinit var preview: TextureView
    private lateinit var guidance: TextView
    private lateinit var torchButton: Button
    private lateinit var cameraButton: Button
    private lateinit var frame: ScannerFrame
    private val owner = AtomicInteger()
    private val done = AtomicBoolean()
    private val cameraThread = HandlerThread("Evenly invite camera")
    private lateinit var cameraHandler: Handler
    private var visible = false
    private var requested = false
    private var opening = false
    // Camera resources are owned by the camera handler.
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var images: ImageReader? = null
    private var surface: Surface? = null
    private var request: CaptureRequest.Builder? = null
    private var torchOn = false
    private var canTorch = false
    private var nextFrame = 0L
    private var lastWrong = 0L
    private var luma = ByteArray(0)
    private data class PreviewSpec(val buffer: Size, val sensorDegrees: Int, val displayDegrees: Int)
    private var previewSpec: PreviewSpec? = null
    @Volatile private var scanFraction = 0.72f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requested = state?.getBoolean("cameraRequested") ?: false
        cameraThread.start()
        cameraHandler = Handler(cameraThread.looper)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        window.statusBarColor = night
        window.navigationBarColor = night
        val root = FrameLayout(this).apply { setBackgroundColor(night) }
        preview = TextureView(this)
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        frame = ScannerFrame()
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
        val surfaceUi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(surfaceUi, FrameLayout.LayoutParams(-1, -1))
        if (Build.VERSION.SDK_INT >= 30) surfaceUi.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), 0)
        }
        top.addView(control("Back") { finish() })
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), 0, dp(8), 0)
        }
        title.addView(text("EVENLY INVITES", 10f, tint).apply { letterSpacing = .18f })
        title.addView(text("Scan to join", 21f, Color.WHITE).apply { typeface = Typeface.create("serif", Typeface.NORMAL) })
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        torchButton = control("Light off") { toggleTorch() }.apply {
            visibility = View.INVISIBLE
            contentDescription = "Turn flashlight on"
        }
        top.addView(torchButton)
        surfaceUi.addView(top)
        surfaceUi.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(9), dp(18), dp(13))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        guidance = text("Place your group invite inside the frame.", 14f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            minHeight = dp(42)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        bottom.addView(guidance, LinearLayout.LayoutParams(-1, -2))
        bottom.addView(text("Only Evenly invite QR codes are accepted.", 12f, pale).apply { gravity = Gravity.CENTER })
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(11), 0, 0) }
        cameraButton = control("Enable camera", true) { requestOrOpenSettings() }.apply { visibility = View.GONE }
        actions.addView(cameraButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        actions.addView(control("Paste invite") {
            setResult(RESULT_OK, Intent().putExtra(InviteQr.resultPaste, true))
            finish()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(actions, LinearLayout.LayoutParams(-1, -2))
        surfaceUi.addView(bottom)
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) { maybeOpen() }
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) {
                previewSpec?.let { transform(w, h, it) }
            }
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                closing()
                return true
            }
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        setContentView(root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("cameraRequested", requested)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        when {
            cameraAllowed() -> maybeOpen()
            !requested -> requestOrOpenSettings()
            else -> permissionMessage()
        }
    }

    override fun onPause() {
        visible = false
        closing()
        super.onPause()
    }

    override fun onDestroy() {
        closing()
        cameraThread.quitSafely()
        super.onDestroy()
    }

    private fun cameraAllowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun requestOrOpenSettings() {
        if (requested && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName))) }
            return
        }
        requested = true
        requestPermissions(arrayOf(Manifest.permission.CAMERA), 61)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 61) return
        if (cameraAllowed()) maybeOpen() else permissionMessage()
    }

    private fun permissionMessage() {
        frame.active = false
        cameraButton.visibility = View.VISIBLE
        cameraButton.text = if (requested && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
            "Camera settings" else "Enable camera"
        guidance.text = "Enable camera access or paste the group invite."
    }

    @SuppressLint("MissingPermission")
    private fun maybeOpen() {
        if (!visible || opening || done.get() || !preview.isAvailable || !cameraAllowed()) return
        val texture = preview.surfaceTexture ?: return
        val w = preview.width
        val h = preview.height
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
                       else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
        opening = true
        cameraButton.visibility = View.GONE
        guidance.text = "Opening camera…"
        val generation = owner.incrementAndGet()
        cameraHandler.post {
            if (owner.get() != generation) return@post
            try {
                val manager = getSystemService(CameraManager::class.java) ?: error("No camera service")
                val ids = manager.cameraIdList
                val id = ids.firstOrNull {
                    manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: ids.firstOrNull() ?: error("No camera")
                val capabilities = manager.getCameraCharacteristics(id)
                val config = capabilities.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: error("No camera streams")
                val imageSize = pick(config.getOutputSizes(ImageFormat.YUV_420_888), 640, 480)
                val previewSize = pick(config.getOutputSizes(SurfaceTexture::class.java), 1280, 960)
                val sensor = capabilities.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                canTorch = capabilities.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val autofocus = capabilities.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
                texture.setDefaultBufferSize(previewSize.width, previewSize.height)
                val target = Surface(texture)
                val reader = ImageReader.newInstance(imageSize.width, imageSize.height, ImageFormat.YUV_420_888, 2)
                surface = target
                images = reader
                reader.setOnImageAvailableListener({ source ->
                    try {
                        source.acquireLatestImage()?.use { image ->
                            if (owner.get() == generation && !done.get()) process(image, generation)
                        }
                    } catch (_: IllegalStateException) { /* The Activity has already closed this reader. */ }
                }, cameraHandler)
                postIfCurrent(generation) {
                    val spec = PreviewSpec(previewSize, sensor, rotation * 90)
                    previewSpec = spec
                    transform(preview.width.takeIf { it > 0 } ?: w, preview.height.takeIf { it > 0 } ?: h, spec)
                }
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (owner.get() != generation) { camera.close(); return }
                        device = camera
                        configure(camera, target, reader.surface, generation, autofocus)
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (owner.get() == generation) unavailable(generation)
                    }
                    override fun onError(camera: CameraDevice, error: Int) = onDisconnected(camera)
                }, cameraHandler)
            } catch (_: Exception) {
                unavailable(generation)
            }
        }
    }

    private fun pick(sizes: Array<Size>, wantWidth: Int, wantHeight: Int): Size {
        val ideal = wantWidth.toFloat() / wantHeight
        return (sizes.filter { it.width <= wantWidth && it.height <= wantHeight }.ifEmpty { sizes.toList() })
            .minByOrNull {
                abs(it.width.toFloat() / it.height - ideal) * 2 +
                    abs(it.width.toFloat() * it.height - wantWidth * wantHeight) / (wantWidth * wantHeight)
            } ?: error("Camera has no compatible size")
    }

    @Suppress("DEPRECATION")
    private fun configure(camera: CameraDevice, target: Surface, analysis: Surface, generation: Int, autofocus: Boolean) {
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(target); addTarget(analysis)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                if (autofocus) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            request = builder
            camera.createCaptureSession(listOf(target, analysis), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(value: CameraCaptureSession) {
                    if (generation != owner.get()) { value.close(); return }
                    session = value
                    try {
                        value.setRepeatingRequest(builder.build(), null, cameraHandler)
                        postIfCurrent(generation) {
                            guidance.text = "Place your group invite inside the frame."
                            torchButton.visibility = if (canTorch) View.VISIBLE else View.INVISIBLE
                            torchLabel(false)
                            frame.active = true
                        }
                    } catch (_: Exception) {
                        unavailable(generation)
                    }
                }
                override fun onConfigureFailed(value: CameraCaptureSession) {
                    value.close()
                    unavailable(generation)
                }
            }, cameraHandler)
        } catch (_: Exception) {
            unavailable(generation)
        }
    }

    private fun toggleTorch() {
        val generation = owner.get()
        cameraHandler.post {
            val current = session ?: return@post
            val builder = request ?: return@post
            if (generation != owner.get() || !canTorch) return@post
            val target = !torchOn
            try {
                builder.set(CaptureRequest.FLASH_MODE, if (target) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                current.setRepeatingRequest(builder.build(), null, cameraHandler)
                torchOn = target
                postIfCurrent(generation) { torchLabel(target) }
            } catch (_: Exception) {
                postIfCurrent(generation) { guidance.text = "The flashlight is unavailable on this camera." }
            }
        }
    }

    private fun torchLabel(enabled: Boolean) {
        torchButton.text = if (enabled) "Light on" else "Light off"
        torchButton.contentDescription = if (enabled) "Turn flashlight off" else "Turn flashlight on"
    }

    private fun transform(w: Int, h: Int, spec: PreviewSpec) {
        if (w == 0 || h == 0) return
        // TextureView already accounts for sensor orientation; undo its default non-uniform
        // stretching and apply an aspect-preserving center crop before rotating for the display.
        // https://developer.android.com/codelabs/android-camera2-preview
        val sensorSwap = spec.sensorDegrees % 180 != 0
        val orientedW = if (sensorSwap) spec.buffer.height else spec.buffer.width
        val orientedH = if (sensorSwap) spec.buffer.width else spec.buffer.height
        val displaySwap = spec.displayDegrees % 180 != 0
        val apparentW = if (displaySwap) orientedH else orientedW
        val apparentH = if (displaySwap) orientedW else orientedH
        val fill = max(w.toFloat() / apparentW, h.toFloat() / apparentH)
        preview.setTransform(Matrix().apply {
            setScale(orientedW * fill / w, orientedH * fill / h, w / 2f, h / 2f)
            postRotate(-spec.displayDegrees.toFloat(), w / 2f, h / 2f)
        })
        // Analyze the centered square under the visible guide, with breathing room for a QR margin.
        val guide = min(w * 0.69f, h * 0.47f)
        scanFraction = (guide * 1.16f / fill / min(spec.buffer.width, spec.buffer.height)).coerceIn(0.25f, 1f)
    }

    private fun process(image: Image, generation: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextFrame) return
        nextFrame = now + 145L
        val width = image.width
        val height = image.height
        val plane = image.planes[0]
        val buffer = plane.buffer
        val start = buffer.position()
        val side = (min(width, height) * scanFraction).toInt().coerceIn(1, min(width, height))
        val left = (width - side) / 2
        val top = (height - side) / 2
        if (luma.size != side * side) luma = ByteArray(side * side)
        try {
            if (plane.pixelStride == 1) {
                for (y in 0 until side) {
                    buffer.position(start + (top + y) * plane.rowStride + left)
                    buffer.get(luma, y * side, side)
                }
            } else {
                for (y in 0 until side) for (x in 0 until side) {
                    luma[y * side + x] = buffer.get(start + (top + y) * plane.rowStride + (left + x) * plane.pixelStride)
                }
            }
        } catch (_: RuntimeException) { return }
        val raw = InviteQr.decode(luma, side, side) ?: return
        val code = InviteQr.parse(raw, linkOnly = true)
        if (code == null) {
            if (now >= lastWrong + 1800L) {
                lastWrong = now
                postIfCurrent(generation) { guidance.text = "Not an Evenly invite. Try a group invite QR." }
            }
            return
        }
        postIfCurrent(generation) {
            if (!done.compareAndSet(false, true)) return@postIfCurrent
            frame.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
            setResult(RESULT_OK, Intent().putExtra(InviteQr.resultCode, code))
            finish()
        }
    }

    private fun postIfCurrent(generation: Int, block: () -> Unit) = runOnUiThread {
        if (generation == owner.get() && visible && !isFinishing) block()
    }

    private fun unavailable(generation: Int) {
        if (owner.get() != generation) return
        disposeCamera()
        postIfCurrent(generation) {
            opening = false
            frame.active = false
            torchButton.visibility = View.INVISIBLE
            guidance.text = "Camera unavailable. Paste the invite instead."
        }
    }

    private fun disposeCamera() {
        session?.close(); session = null
        device?.close(); device = null
        images?.close(); images = null
        surface?.release(); surface = null
        request = null
        torchOn = false
        canTorch = false
    }

    private fun closing() {
        owner.incrementAndGet()
        opening = false
        previewSpec = null
        if (::frame.isInitialized) frame.active = false
        if (::cameraHandler.isInitialized) cameraHandler.post { disposeCamera() }
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()
    private fun text(copy: String, sp: Float, color: Int): TextView = TextView(this).apply {
        text = copy; textSize = sp; setTextColor(color)
    }

    private fun control(copy: String, primary: Boolean = false, click: () -> Unit): Button {
        val fill = if (primary) tint else Color.rgb(39, 56, 47)
        val shape = GradientDrawable().apply { setColor(fill); cornerRadius = dp(14).toFloat() }
        return Button(this).apply {
            text = copy; isAllCaps = false; textSize = 14f
            setTextColor(if (primary) night else Color.WHITE)
            minHeight = dp(49); minimumWidth = 0
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape, null)
            setOnClickListener { click() }
        }
    }

    private inner class ScannerFrame : View(this@InviteScannerActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mask = Color.argb(171, 8, 19, 14)
        private val started = SystemClock.uptimeMillis()
        private val animate = android.animation.ValueAnimator.areAnimatorsEnabled()
        var active = false
            set(value) { field = value; invalidate() }
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas: Canvas) {
            val side = min(width * 0.69f, height * 0.47f)
            if (side < dp(60)) return
            val left = (width - side) / 2f
            val top = (height - side) / 2f
            val right = left + side
            val bottom = top + side
            paint.style = Paint.Style.FILL
            paint.color = mask
            canvas.drawRect(0f, 0f, width.toFloat(), top, paint)
            canvas.drawRect(0f, top, left, bottom, paint)
            canvas.drawRect(right, top, width.toFloat(), bottom, paint)
            canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), paint)
            val cap = dp(24).toFloat()
            paint.color = tint
            paint.strokeWidth = dp(4).toFloat()
            paint.strokeCap = Paint.Cap.ROUND
            for (x in listOf(left, right)) for (y in listOf(top, bottom)) {
                canvas.drawLine(x, y, x + (if (x == left) cap else -cap), y, paint)
                canvas.drawLine(x, y, x, y + (if (y == top) cap else -cap), paint)
            }
            if (active) {
                val phase = if (animate) (SystemClock.uptimeMillis() - started).rem(3600L).toFloat()/1800f else 0.5f
                val y = top + dp(9) + (side - dp(18)) * (if (phase <= 1f) phase else 2f - phase)
                paint.strokeWidth = dp(2).toFloat()
                paint.color = Color.argb(195, 226, 239, 140)
                canvas.drawLine(left + dp(12), y, right - dp(12), y, paint)
                if (animate) postInvalidateDelayed(34L)
            }
        }
    }
}
