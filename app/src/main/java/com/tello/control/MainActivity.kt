package com.tello.control

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var videoSurface: SurfaceView
    private var surfaceReady = false

    private val telloIp = "192.168.10.1"
    private val telloPort = 8889
    private val videoPort = 11111

    @Volatile
    private var isStreaming = false
    private var videoSocket: DatagramSocket? = null
    private var decoder: MediaCodec? = null

    private var isRecording = false
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private var leftX = 0 // yaw (d)
    private var leftY = 0 // throttle up/down (c)
    private var rightX = 0 // roll left/right (a)
    private var rightY = 0 // pitch forward/back (b)
    private var rcLoopActive = false

    private val rcSenderRunnable = object : Runnable {
        override fun run() {
            if (!rcLoopActive) return
            val hasInput = leftX != 0 || leftY != 0 || rightX != 0 || rightY != 0
            if (hasInput) {
                sendCommand("rc $rightX $rightY $leftY $leftX", silent = true)
            }
            uiHandler.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0D1117"))
        }

        // Fundo: área de vídeo da câmera
        videoSurface = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        videoSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                stopVideoStream()
            }
        })
        root.addView(videoSurface)

        // Camada superior de controles (HUD estilo app oficial)
        val hudContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding(18, 14, 18, 14)
        }

        // Barra superior: Conexão, Câmera, Foto, Gravar, Bateria, Emergência e Status
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val topScroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isHorizontalScrollBarEnabled = false
        }

        val topButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        topButtons.addView(hudButton("SDK", Color.parseColor("#1565C0")) {
            sendCommand("command")
        })
        topButtons.addView(hudButton("Câm ON", Color.parseColor("#00695C")) {
            startVideoStream()
        })
        topButtons.addView(hudButton("Câm OFF", Color.parseColor("#37474F")) {
            stopVideoStream()
        })
        topButtons.addView(hudButton("Foto", Color.parseColor("#6A1B9A")) {
            takePhoto()
        })
        topButtons.addView(hudButton("Gravar", Color.parseColor("#C62828")) { btn ->
            toggleRecording(btn)
        })
        topButtons.addView(hudButton("Bat %", Color.parseColor("#2E7D32")) {
            sendCommand("battery?")
        })
        topButtons.addView(hudButton("EMERGÊNCIA", Color.parseColor("#D50000")) {
            sendCommand("emergency")
        })

        topScroll.addView(topButtons)
        topBar.addView(topScroll)

        statusText = TextView(this).apply {
            text = "Wi-Fi TELLO | Pronto"
            textSize = 12f
            setTextColor(Color.parseColor("#4CAF50"))
            setBackgroundColor(Color.parseColor("#CC111111"))
            setPadding(14, 8, 14, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(10, 0, 0, 0)
            }
        }
        topBar.addView(statusText)
        hudContainer.addView(topBar)

        // Área central: Joystick Esquerdo (Altitude/Giro) e Joystick Direito (Frente/Trás/Lados)
        val joysticksRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val leftStick = JoystickView(this, "SUBIR/DESCER\nGIRAR").apply {
            onMove = { nx, ny ->
                leftX = (nx * 100).roundToInt().coerceIn(-100, 100)
                leftY = (-ny * 100).roundToInt().coerceIn(-100, 100)
                ensureRcLoop()
                if (leftX == 0 && leftY == 0) {
                    sendCommand("rc $rightX $rightY 0 0", silent = true)
                }
            }
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        val rightStick = JoystickView(this, "FRENTE/TRÁS\nLADOS").apply {
            onMove = { nx, ny ->
                rightX = (nx * 100).roundToInt().coerceIn(-100, 100)
                rightY = (-ny * 100).roundToInt().coerceIn(-100, 100)
                ensureRcLoop()
                if (rightX == 0 && rightY == 0) {
                    sendCommand("rc 0 0 $leftY $leftX", silent = true)
                }
            }
        }

        joysticksRow.addView(leftStick)
        joysticksRow.addView(spacer)
        joysticksRow.addView(rightStick)
        hudContainer.addView(joysticksRow)

        // Barra inferior: Decolar, Pousar, Manobras, Velocidade e Telemetria
        val bottomScroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            isHorizontalScrollBarEnabled = false
        }

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        bottomBar.addView(hudButton("Decolar", Color.parseColor("#2E7D32")) {
            sendCommand("takeoff")
        })
        bottomBar.addView(hudButton("Pousar", Color.parseColor("#0277BD")) {
            sendCommand("land")
        })
        bottomBar.addView(hudButton("Flip Frente", Color.parseColor("#2C2C2C")) {
            sendCommand("flip f")
        })
        bottomBar.addView(hudButton("Flip Trás", Color.parseColor("#2C2C2C")) {
            sendCommand("flip b")
        })
        bottomBar.addView(hudButton("Flip Esq", Color.parseColor("#2C2C2C")) {
            sendCommand("flip l")
        })
        bottomBar.addView(hudButton("Flip Dir", Color.parseColor("#2C2C2C")) {
            sendCommand("flip r")
        })
        bottomBar.addView(hudButton("Vel 20", Color.parseColor("#37474F")) {
            sendCommand("speed 20")
        })
        bottomBar.addView(hudButton("Vel 50", Color.parseColor("#37474F")) {
            sendCommand("speed 50")
        })
        bottomBar.addView(hudButton("Vel 100", Color.parseColor("#37474F")) {
            sendCommand("speed 100")
        })
        bottomBar.addView(hudButton("Tempo?", Color.parseColor("#455A64")) {
            sendCommand("time?")
        })
        bottomBar.addView(hudButton("Wi-Fi?", Color.parseColor("#455A64")) {
            sendCommand("wifi?")
        })
        bottomBar.addView(hudButton("Vel?", Color.parseColor("#455A64")) {
            sendCommand("speed?")
        })

        bottomScroll.addView(bottomBar)
        hudContainer.addView(bottomScroll)

        root.addView(hudContainer)
        setContentView(root)
    }

    private fun ensureRcLoop() {
        if (!rcLoopActive) {
            rcLoopActive = true
            uiHandler.post(rcSenderRunnable)
        }
    }

    private fun hudButton(label: String, bgColor: Int, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(bgColor)
            alpha = 0.92f
            setPadding(22, 10, 22, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 8, 0)
            }
            setOnClickListener { onClick(this) }
        }
    }

    private fun startVideoStream() {
        if (isStreaming) return
        if (!surfaceReady) {
            updateStatus("Superfície de vídeo indisponível", "#FF5252")
            return
        }

        sendCommand("streamon")
        isStreaming = true

        Thread {
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 720)
                val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(format, videoSurface.holder.surface, null, 0)
                codec.start()
                decoder = codec

                val socket = DatagramSocket(videoPort)
                socket.soTimeout = 1000
                videoSocket = socket

                val buffer = ByteArray(65536)
                while (isStreaming) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        if (packet.length > 0) {
                            feedDecoder(codec, packet.data, packet.length)
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                updateStatus("Erro vídeo: ${e.message}", "#FF5252")
            } finally {
                cleanupStream()
            }
        }.start()
    }

    private fun feedDecoder(codec: MediaCodec, data: ByteArray, length: Int) {
        val inputIndex = codec.dequeueInputBuffer(10000)
        if (inputIndex >= 0) {
            val inputBuffer = codec.getInputBuffer(inputIndex)
            if (inputBuffer != null) {
                inputBuffer.clear()
                inputBuffer.put(data, 0, length)
                codec.queueInputBuffer(inputIndex, 0, length, System.nanoTime() / 1000, 0)
            }
        }
        val info = MediaCodec.BufferInfo()
        var outputIndex = codec.dequeueOutputBuffer(info, 0)
        while (outputIndex >= 0) {
            codec.releaseOutputBuffer(outputIndex, true)
            outputIndex = codec.dequeueOutputBuffer(info, 0)
        }
    }

    private fun stopVideoStream() {
        isStreaming = false
        if (isRecording) {
            stopRecordingInternal()
        }
        sendCommand("streamoff")
        cleanupStream()
    }

    private fun cleanupStream() {
        try {
            videoSocket?.close()
        } catch (_: Exception) {
        }
        videoSocket = null

        try {
            decoder?.stop()
            decoder?.release()
        } catch (_: Exception) {
        }
        decoder = null
    }

    private fun takePhoto() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            updateStatus("Foto exige Android 8.0+", "#FF5252")
            return
        }

        val width = videoSurface.width
        val height = videoSurface.height
        if (width <= 0 || height <= 0 || !surfaceReady) {
            updateStatus("Ligue a câmera antes", "#FF5252")
            return
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(videoSurface, bitmap, { copyResult ->
                if (copyResult == PixelCopy.SUCCESS) {
                    val savedPath = saveBitmapToGallery(bitmap)
                    if (savedPath != null) {
                        updateStatus("Foto salva: $savedPath", "#4CAF50")
                    } else {
                        updateStatus("Falha ao salvar foto", "#FF5252")
                    }
                } else {
                    updateStatus("Falha PixelCopy ($copyResult)", "#FF5252")
                }
            }, uiHandler)
        } catch (e: Exception) {
            updateStatus("Erro foto: ${e.message}", "#FF5252")
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap): String? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "TELLO_$timestamp.jpg"

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TelloControl")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                "Pictures/TelloControl/$filename"
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "TelloControl")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, filename)
                FileOutputStream(file).use { out: OutputStream ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                file.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun toggleRecording(button: Button) {
        if (!isRecording) {
            startRecording(button)
        } else {
            stopRecording(button)
        }
    }

    private fun startRecording(button: Button) {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "TelloControl")
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "TELLO_$timestamp.mp4")
            currentVideoFile = outFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(960, 720)
            recorder.setVideoFrameRate(30)
            recorder.setVideoEncodingBitRate(2_000_000)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.prepare()
            recorder.start()

            mediaRecorder = recorder
            isRecording = true
            button.text = "Parar"
            button.setBackgroundColor(Color.parseColor("#FF6F00"))
            updateStatus("Gravando: ${outFile.name}", "#FFD54F")
        } catch (e: Exception) {
            updateStatus("Erro gravar: ${e.message}", "#FF5252")
        }
    }

    private fun stopRecording(button: Button) {
        stopRecordingInternal()
        button.text = "Gravar"
        button.setBackgroundColor(Color.parseColor("#C62828"))
        updateStatus("Vídeo salvo: ${currentVideoFile?.name ?: "OK"}", "#4CAF50")
    }

    private fun stopRecordingInternal() {
        isRecording = false
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
    }

    private fun updateStatus(msg: String, colorHex: String) {
        runOnUiThread {
            statusText.setTextColor(Color.parseColor(colorHex))
            statusText.text = msg
        }
    }

    private fun sendCommand(cmd: String, silent: Boolean = false) {
        if (!silent) {
            updateStatus("Enviando: $cmd...", "#FFD54F")
        }
        Thread {
            try {
                val socket = DatagramSocket()
                socket.soTimeout = 2000

                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        network.bindSocket(socket)
                        break
                    }
                }

                val address = InetAddress.getByName(telloIp)
                val data = cmd.toByteArray()
                val packet = DatagramPacket(data, data.size, address, telloPort)
                socket.send(packet)

                if (!silent) {
                    val buffer = ByteArray(1024)
                    val responsePacket = DatagramPacket(buffer, buffer.size)
                    socket.receive(responsePacket)
                    val reply = String(responsePacket.data, 0, responsePacket.length).trim()
                    updateStatus("[$cmd] -> $reply", "#4CAF50")
                }
                socket.close()
            } catch (e: Exception) {
                if (!silent) {
                    updateStatus("Sem resposta ($cmd)", "#FF5252")
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        rcLoopActive = false
        uiHandler.removeCallbacks(rcSenderRunnable)
        stopVideoStream()
    }

    private class JoystickView(
        context: Context,
        private val hintLabel: String
    ) : View(context) {

        var onMove: ((nx: Float, ny: Float) -> Unit)? = null

        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66000000")
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DD1E88E5")
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B3FFFFFF")
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }

        private var centerX = 0f
        private var centerY = 0f
        private var maxRadius = 0f
        private var knobX = 0f
        private var knobY = 0f

        init {
            val sizePx = (165 * context.resources.displayMetrics.density).roundToInt()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            centerX = w / 2f
            centerY = h / 2f
            maxRadius = min(w, h) * 0.36f
            resetKnob()
        }

        private fun resetKnob() {
            knobX = centerX
            knobY = centerY
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(centerX, centerY, maxRadius + 18f, basePaint)
            canvas.drawCircle(centerX, centerY, maxRadius, ringPaint)

            val lines = hintLabel.split("\n")
            lines.forEachIndexed { idx, line ->
                canvas.drawText(line, centerX, centerY - 12f + (idx * 28f), textPaint)
            }

            canvas.drawCircle(knobX, knobY, maxRadius * 0.38f, knobPaint)
            canvas.drawCircle(knobX, knobY, maxRadius * 0.38f, ringPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - centerX
                    val dy = event.y - centerY
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist <= maxRadius) {
                        knobX = event.x
                        knobY = event.y
                    } else {
                        val angle = atan2(dy.toDouble(), dx.toDouble())
                        knobX = centerX + (cos(angle) * maxRadius).toFloat()
                        knobY = centerY + (sin(angle) * maxRadius).toFloat()
                    }
                    invalidate()
                    val nx = ((knobX - centerX) / maxRadius).coerceIn(-1f, 1f)
                    val ny = ((knobY - centerY) / maxRadius).coerceIn(-1f, 1f)
                    onMove?.invoke(nx, ny)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resetKnob()
                    onMove?.invoke(0f, 0f)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
