package com.tello.control

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private val telloIp = "192.168.10.1"
    private val telloPort = 8889

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 60, 40, 80)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val title = TextView(this).apply {
            text = "Tello Control (SDK Oficial)"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 20)
        }
        root.addView(title)

        statusText = TextView(this).apply {
            text = "Status: Aguardando conexão no Wi-Fi TELLO-XXXXXX"
            textSize = 15f
            setTextColor(Color.parseColor("#4CAF50"))
            setPadding(0, 0, 0, 32)
        }
        root.addView(statusText)

        val commands = listOf(
            // Conexão e voo principal
            "1. Conectar (Ativar SDK)" to "command",
            "Decolar" to "takeoff",
            "Pousar" to "land",
            "PARADA DE EMERGÊNCIA" to "emergency",

            // Altitude e deslocamento (cm)
            "Subir 30 cm" to "up 30",
            "Descer 30 cm" to "down 30",
            "Frente 50 cm" to "forward 50",
            "Trás 50 cm" to "back 50",
            "Esquerda 50 cm" to "left 50",
            "Direita 50 cm" to "right 50",

            // Rotação (graus)
            "Girar 90° Direita (CW)" to "cw 90",
            "Girar 90° Esquerda (CCW)" to "ccw 90",

            // Manobras (Flip)
            "Flip Frente" to "flip f",
            "Flip Trás" to "flip b",
            "Flip Esquerda" to "flip l",
            "Flip Direita" to "flip r",

            // Velocidade (cm/s)
            "Velocidade Baixa (20 cm/s)" to "speed 20",
            "Velocidade Média (50 cm/s)" to "speed 50",
            "Velocidade Alta (100 cm/s)" to "speed 100",

            // Consultas de estado (como no app oficial)
            "Ver Bateria (%)" to "battery?",
            "Ver Velocidade Atual" to "speed?",
            "Ver Tempo de Voo" to "time?",
            "Ver Sinal Wi-Fi (SNR)" to "wifi?",
            "Ver Versão do SDK" to "sdk?",
            "Ver Número de Série" to "sn?"
        )

        for ((label, cmd) in commands) {
            val btn = Button(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                setBackgroundColor(
                    when {
                        cmd == "emergency" -> Color.parseColor("#B71C1C")
                        cmd == "command" -> Color.parseColor("#1565C0")
                        cmd == "takeoff" || cmd == "land" -> Color.parseColor("#2E7D32")
                        cmd.endsWith("?") -> Color.parseColor("#37474F")
                        else -> Color.parseColor("#2C2C2C")
                    }
                )
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 10, 0, 10)
                }
                layoutParams = params
                setOnClickListener { sendCommand(cmd) }
            }
            root.addView(btn)
        }

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun sendCommand(cmd: String) {
        statusText.setTextColor(Color.parseColor("#FFD54F"))
        statusText.text = "Enviando: $cmd ..."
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

                runOnUiThread {
                    statusText.setTextColor(Color.parseColor("#4CAF50"))
                    statusText.text = "Comando [$cmd] -> Resposta: $reply"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusText.setTextColor(Color.parseColor("#FF5252"))
                    statusText.text = "Sem resposta do drone ($cmd): ${e.message}"
                }
            }
        }.start()
    }
}
