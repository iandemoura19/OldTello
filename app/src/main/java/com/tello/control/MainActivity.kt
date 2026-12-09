package com.tello.control

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 80)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val title = TextView(this).apply {
            text = "Tello Control (SDK + Câmera)"
            textSize = 21f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 14)
        }
        root.addView(title)

        statusText = TextView(this).apply {
            text = "Status: Aguardando conexão no Wi-Fi TELLO-XXXXXX"
            textSize = 14f
            setTextColor(Color.parseColor("#4CAF50"))
            setPadding(0, 0, 0, 18)
        }
        root.addView(statusText)

        videoSurface = SurfaceView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                460
            ).apply {
                setMargins(0, 0, 0, 18)
            }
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

        val cameraRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, 10)
            }
        }

        val btnStreamOn = makeButton("Ligar Câmera", Color.parseColor("#00695C")) {
            startVideoStream()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 8, 0)
            }
        }

        val btnStreamOff = makeButton("Desligar Câmera", Color.parseColor("#455A64")) {
            stopVideoStream()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(8, 0, 0, 0)
            }
        }

        cameraRow.addView(btnStreamOn)
        cameraRow.addView(btnStreamOff)
        root.addView(cameraRow)

        val mediaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, 16)
            }
        }

        val btnPhoto = makeButton("Tirar Foto", Color.parseColor("#6A1B9A")) {
            takePhoto()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 8, 0)
            }
        }

        val btnRecord = makeButton("Gravar Vídeo", Color.parseColor("#C62828")) { btn ->
            toggleRecording(btn as Button)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(8, 0, 0, 0)
            }
        }

        mediaRow.addView(btnPhoto)
        mediaRow.addView(btnRecord)
        root.addView(mediaRow)

        val commands = listOf(
            "1. Conectar (Ativar SDK)" to "command",
            "Decolar" to "takeoff",
            "Pousar" to "land",
            "PARADA DE EMERGÊNCIA" to "emergency",

            "Subir 30 cm" to "up 30",
            "Descer 30 cm" to "down 30",
            "Frente 50 cm" to "forward 50",
            "Trás 50 cm" to "back 50",
            "Esquerda 50 cm" to "left 50",
            "Direita 50 cm" to "right 50",

            "Girar 90° Direita (CW)" to "cw 90",
            "Girar 90° Esquerda (CCW)" to "ccw 90",

            "Flip Frente" to "flip f",
            "Flip Trás" to "flip b",
            "Flip Esquerda" to "flip l",
            "Flip Direita" to "flip r",

            "Velocidade Baixa (20 cm/s)" to "speed 20",
            "Velocidade Média (50 cm/s)" to "speed 50",
            "Velocidade Alta (100 cm/s)" to "speed 100",

            "Ver Bateria (%)" to "battery?",
            "Ver Velocidade Atual" to "speed?",
            "Ver Tempo de Voo" to "time?",
            "Ver Sinal Wi-Fi (SNR)" to "wifi?",
            "Ver Versão do SDK" to "sdk?",
            "Ver Número de Série" to "sn?"
        )

        for ((label, cmd) in commands) {
            val bgColor = when {
                cmd == "emergency" -> Color.parseColor("#B71C1C")
                cmd == "command" -> Color.parseColor("#1565C0")
                cmd == "takeoff" || cmd == "land" -> Color.parseColor("#2E7D32")
                cmd.endsWith("?") -> Color.parseColor("#37474F")
                else -> Color.parseColor("#2C2C2C")
            }
            val btn = makeButton(label, bgColor) {
                sendCommand(cmd)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 8, 0, 8)
                }
            }
            root.addView(btn)
        }

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun makeButton(label: String, bgColor: Int, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(bgColor)
            setOnClickListener { onClick(this) }
        }
    }

    private fun startVideoStream() {
        if (isStreaming) return
        if (!surfaceReady) {
            updateStatus("Área de vídeo ainda não pronta", "#FF5252")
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
                        // Continua aguardando pacotes UDP do stream
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("Erro no stream de vídeo: ${e.message}", "#FF5252")
                }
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
            updateStatus("Captura de foto exige Android 8.0+", "#FF5252")
            return
        }

        val width = videoSurface.width
        val height = videoSurface.height
        if (width <= 0 || height <= 0 || !surfaceReady) {
            updateStatus("Ligue a câmera antes de tirar foto", "#FF5252")
            return
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(videoSurface, bitmap, { copyResult ->
                if (copyResult == PixelCopy.SUCCESS) {
                    val savedPath = saveBitmapToGallery(bitmap)
                    runOnUiThread {
                        if (savedPath != null) {
                            updateStatus("Foto salva: $savedPath", "#4CAF50")
                        } else {
                            updateStatus("Falha ao salvar foto na galeria", "#FF5252")
                        }
                    }
                } else {
                    runOnUiThread {
                        updateStatus("Não foi possível capturar o frame ($copyResult)", "#FF5252")
                    }
                }
            }, mainThreadHandler())
        } catch (e: Exception) {
            updateStatus("Erro ao tirar foto: ${e.message}", "#FF5252")
        }
    }

    private fun mainThreadHandler() = android.os.Handler(mainLooper)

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
            val dir = File(
                getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                "TelloControl"
            )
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
            button.text = "Parar Gravação"
            button.setBackgroundColor(Color.parseColor("#FF6F00"))
            updateStatus("Gravando vídeo em: ${outFile.name}", "#FFD54F")
        } catch (e: Exception) {
            updateStatus("Erro ao iniciar gravação: ${e.message}", "#FF5252")
        }
    }

    private fun stopRecording(button: Button) {
        stopRecordingInternal()
        button.text = "Gravar Vídeo"
        button.setBackgroundColor(Color.parseColor("#C62828"))
        val savedName = currentVideoFile?.absolutePath ?: "salvo"
        updateStatus("Vídeo salvo: $savedName", "#4CAF50")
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

    private fun sendCommand(cmd: String) {
        updateStatus("Enviando: $cmd ...", "#FFD54F")
        Thread {
            try {
                val socket = DatagramSocket()
                socket.soTimeout = 3000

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

                val buffer = ByteArray(1024)
                val responsePacket = DatagramPacket(buffer, buffer.size)
                socket.receive(responsePacket)
                val reply = String(responsePacket.data, 0, responsePacket.length).trim()
                socket.close()

                updateStatus("Comando [$cmd] -> Resposta: $reply", "#4CAF50")
            } catch (e: Exception) {
                updateStatus("Sem resposta do drone ($cmd): ${e.message}", "#FF5252")
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopVideoStream()
    }
}
