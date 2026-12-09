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
            setPadding(40, 60, 40, 60)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val title = TextView(this).apply {
            text = "Tello Control (SDK Oficial)"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 24)
        }
        root.addView(title)

        statusText = TextView(this).apply {
            text = "Status: Aguardando conexão no Wi-Fi TELLO-XXXXXX"
            textSize = 15f
            setTextColor(Color.parseColor("#4CAF50"))
            setPadding(0, 0, 0, 36)
        }
        root.addView(statusText)

        val commands = listOf(
            "1. Conectar (Ativar SDK)" to "command",
            "Ver Bateria (%)" to "battery?",
            "Decolar" to "takeoff",
            "Pousar" to "land",
            "Subir 30 cm" to "up 30",
            "Descer 30 cm" to "down 30",
            "Frente 50 cm" to "forward 50",
            "Trás 50 cm" to "back 50",
            "Girar 90° Direita" to "cw 90",
            "PARADA DE EMERGÊNCIA" to "emergency"
        )

        for ((label, cmd) in commands) {
            val btn = Button(this).apply {
                text = label
                textSize = 16f
                setTextColor(Color.WHITE)
                setBackgroundColor(
                    if (cmd == "emergency") Color.parseColor("#B71C1C")
                    else if (cmd == "command") Color.parseColor("#1565C0")
                    else Color.parseColor("#2C2C2C")
                )
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 12, 0, 12)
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
