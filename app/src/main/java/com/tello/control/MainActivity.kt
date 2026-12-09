package com.tello.control

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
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
import android.widget.LinearLayout
import android.widget.RelativeLayout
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
    private lateinit var shutterButton: Button
    private lateinit var modeSwitchButton: Button
    private var surfaceReady = false
    private var isPhotoMode = true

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
    private var leftX = 0
    private var leftY = 0
    private var rightX = 0
    private var rightY = 0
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

        val root = RelativeLayout(this).apply {
            setBackgroundColor(Color.parseColor("#141414"))
        }

        // Background: imagem ao vivo da câmera do drone
        videoSurface = SurfaceView(this).apply {
            id = View.generateViewId()
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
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

        // Canto superior esquerdo: Decolar/Pousar, Modos/Manobras, Ajustes/SDK
        val topLeftGroup = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 12, 8, 8)
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.ALIGN_PARENT_LEFT)
            }
        }

        topLeftGroup.addView(circleActionButton("VOAR", Color.parseColor("#88000000"), 44) {
            showTakeoffLandDialog()
        })
        topLeftGroup.addView(circleActionButton("FLIP", Color.parseColor("#88000000"), 44) {
            showFlipMenu()
        })
        topLeftGroup.addView(circleActionButton("SDK", Color.parseColor("#881565C0"), 44) {
            showSettingsMenu()
        })
        root.addView(topLeftGroup)

        // Canto superior direito: Alternar Foto/Vídeo, Câmera ON/OFF, Botão Principal Foto/Gravar
        val topRightGroup = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 12, 16, 8)
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            }
        }

        modeSwitchButton = circleActionButton("FOTO", Color.parseColor("#88000000"), 42) {
            isPhotoMode = !isPhotoMode
            modeSwitchButton.text = if (isPhotoMode) "FOTO" else "VÍDEO"
            shutterButton.text = if (isPhotoMode) "●" else "REC"
        }

        shutterButton = circleActionButton("●", Color.parseColor("#CCFFFFFF"), 50).apply {
            setTextColor(Color.parseColor("#C62828"))
            setOnClickListener {
                if (isPhotoMode) {
                    takePhoto()
                } else {
                    if (!isRecording) {
                        startRecording()
                        shutterButton.text = "■"
                    } else {
                        stopRecording()
                        shutterButton.text = "REC"
                    }
                }
            }
        }

        topRightGroup.addView(circleActionButton("CÂM", Color.parseColor("#8800695C"), 42) {
            if (!isStreaming) startVideoStream() else stopVideoStream()
        })
        topRightGroup.addView(modeSwitchButton)
        topRightGroup.addView(shutterButton)
        root.addView(topRightGroup)

        // Centro superior: barra de telemetria e status (Bateria, Wi-Fi, Velocidade/Status)
        val telemetryBar = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#B3181818"))
            setPadding(12, 6, 12, 6)
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.CENTER_HORIZONTAL)
                setMargins(0, 14, 0, 0)
            }
        }

        telemetryBar.addView(miniBadge("BAT", Color.parseColor("#E53935")) {
            sendCommand("battery?")
        })
        telemetryBar.addView(miniBadge("WI-FI", Color.parseColor("#1E88E5")) {
            sendCommand("wifi?")
        })
        telemetryBar.addView(miniBadge("VEL", Color.parseColor("#43A047")) {
            showSpeedMenu()
        })
        telemetryBar.addView(miniBadge("STOP", Color.parseColor("#D50000")) {
            sendCommand("emergency")
        })

        statusText = TextView(this).apply {
            text = "HS 0.0m/s | Pronto"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(10, 2, 4, 2)
        }
        telemetryBar.addView(statusText)
        root.addView(telemetryBar)

        // Joystick Esquerdo (inferior esquerdo: subir/descer e girar)
        val leftStick = JoystickView(this, "▲ ▼\n↺ ↻").apply {
            layoutParams = RelativeLayout.LayoutParams(sizePx, sizePx).apply {
                addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                addRule(RelativeLayout.ALIGN_PARENT_LEFT)
                setMargins(24, 0, 0, 18)
            }
            onMove = { nx, ny ->
                leftX = (nx * 100).roundToInt().coerceIn(-100, 100)
                leftY = (-ny * 100).roundToInt().coerceIn(-100, 100)
                ensureRcLoop()
                if (leftX == 0 && leftY == 0) {
                    sendCommand("rc $rightX $rightY 0 0", silent = true)
                }
            }
        }
        root.addView(leftStick)

        // Joystick Direito (inferior direito: frente/trás e esquerda/direita)
        val rightStick = JoystickView(this, "▲\n◀️ ● ▶️\n▼").apply {
            layoutParams = RelativeLayout.LayoutParams(sizePx, sizePx).apply {
                addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
                setMargins(0, 0, 24, 18)
            }
            onMove = { nx, ny ->
                rightX = (nx * 100).roundToInt().coerceIn(-100, 100)
                rightY = (-ny * 100).roundToInt().coerceIn(-100, 100)
                ensureRcLoop()
                if (rightX == 0 && rightY == 0) {
                    sendCommand("rc 0 0 $leftY $leftX", silent = true)
                }
            }
        }
        root.addView(rightStick)

        setContentView(root)
    }

    private fun circleActionButton(label: String, fillColor: Int, sizeDp: Int, onClick: () -> Unit): Button {
        val px = (sizeDp * resources.displayMetrics.density).roundToInt()
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke((1.5f * resources.displayMetrics.density).roundToInt(), Color.parseColor("#CCFFFFFF"))
        }
        return Button(this).apply {
            text = label
            textSize = 10f
            setTextColor(Color.WHITE)
            background = drawable
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(px, px).apply {
                setMargins(0, 0, 10, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun miniBadge(label: String, bgColor: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(bgColor)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(10, 4, 10, 4)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 6, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showTakeoffLandDialog() {
        val options = arrayOf("Decolar (Takeoff)", "Pousar (Land)")
        val cmds = arrayOf("takeoff", "land")
        AlertDialog.Builder(this)
            .setTitle("Voo")
            .setItems(options) { _, which -> sendCommand(cmds[which]) }
            .show()
    }

    private fun showFlipMenu() {
        val labels = arrayOf("Flip Frente", "Flip Trás", "Flip Esquerda", "Flip Direita")
        val cmds = arrayOf("flip f", "flip b", "flip l", "flip r")
        AlertDialog.Builder(this)
            .setTitle("Manobras")
            .setItems(labels) { _, which -> sendCommand(cmds[which]) }
            .show()
    }

    private fun showSpeedMenu() {
        val labels = arrayOf("Baixa (20 cm/s)", "Média (50 cm/s)", "Alta (100 cm/s)", "Consultar Velocidade Atual")
        val cmds = arrayOf("speed 20", "speed 50", "speed 100", "speed?")
        AlertDialog.Builder(this)
            .setTitle("Velocidade")
            .setItems(labels) { _, which -> sendCommand(cmds[which]) }
            .show()
    }

    private fun showSettingsMenu() {
        val labels = arrayOf(
            "1. Conectar / Ativar SDK",
            "Ligar Câmera",
            "Desligar Câmera",
            "Tempo de Voo",
            "Versão do SDK",
            "Número de Série"
        )
        AlertDialog.Builder(this)
            .setTitle("Conexão e Info")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> sendCommand("command")
                    1 -> startVideoStream()
                    2 -> stopVideoStream()
                    3 -> sendCommand("time?")
                    4 -> sendCommand("sdk?")
                    5 -> sendCommand("sn?")
                }
            }
            .show()
    }

    private fun ensureRcLoop() {
        if (!rcLoopActive) {
            rcLoopActive = true
            uiHandler.post(rcSenderRunnable)
        }
    }

    private fun startVideoStream() {
        if (isStreaming) return
        if (!surfaceReady) {
            updateStatus("Superfície indisponível", "#FF5252")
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

    private fun startRecording() {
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
            updateStatus("Gravando: ${outFile.name}", "#FFD54F")
        } catch (e: Exception) {
            updateStatus("Erro gravar: ${e.message}", "#FF5252")
        }
    }

    private fun stopRecording() {
        stopRecordingInternal()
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

        val sizePx = (142 * context.resources.displayMetrics.density).roundToInt()
        var onMove: ((nx: Float, ny: Float) -> Unit)? = null

        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55000000")
            style = Paint.Style.FILL
        }
        private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CCFFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99FFFFFF")
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99FFFFFF")
            textSize = 18f
            textAlign = Paint.Align.CENTER
        }

        private var centerX = 0f
        private var centerY = 0f
        private var maxRadius = 0f
        private var knobX = 0f
        private var knobY = 0f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            centerX = w / 2f
            centerY = h / 2f
            maxRadius = min(w, h) * 0.37f
            resetKnob()
        }

        private fun resetKnob() {
            knobX = centerX
            knobY = centerY
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(centerX, centerY, maxRadius + 12f, basePaint)
            canvas.drawCircle(centerX, centerY, maxRadius, outerRingPaint)

            val lines = hintLabel.split("\n")
            val startY = centerY - ((lines.size - 1) * 11f)
            lines.forEachIndexed { idx, line ->
                canvas.drawText(line, centerX, startY + (idx * 22f), textPaint)
            }

            canvas.drawCircle(knobX, knobY, maxRadius * 0.34f, knobPaint)
            canvas.drawCircle(knobX, knobY, maxRadius * 0.34f, outerRingPaint)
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
