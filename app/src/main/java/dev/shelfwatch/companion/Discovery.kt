package dev.shelfwatch.companion

import android.net.Network
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/** Antwortet auf die automatische Suche am PC (UDP-Broadcast "SHELFWATCH_DISCOVER"). */
class DiscoveryResponder private constructor(private val socket: DatagramSocket, private val reply: ByteArray) : Closeable {

    /** Blockiert, bis [close] aufgerufen wird. */
    fun run() {
        val buf = ByteArray(512)
        while (true) {
            val p = DatagramPacket(buf, buf.size)
            try {
                socket.receive(p)
            } catch (e: IOException) {
                return
            }
            if (String(p.data, 0, p.length, Charsets.UTF_8).trim() == QUESTION) {
                try {
                    socket.send(DatagramPacket(reply, reply.size, p.address, p.port))
                } catch (e: IOException) {
                    // Netz gerade weg; der PC fragt mehrfach
                }
            }
        }
    }

    override fun close() = socket.close()

    companion object {
        private const val QUESTION = "SHELFWATCH_DISCOVER"

        /** null = Suche nicht verfügbar; die Eingabe der Adresse am PC funktioniert trotzdem. */
        fun open(port: Int, network: Network?, reply: String): DiscoveryResponder? {
            val socket = try {
                DatagramSocket(null)
            } catch (e: IOException) {
                return null
            }
            return try {
                socket.reuseAddress = true
                socket.broadcast = true
                socket.bind(InetSocketAddress(port))
                bindTo(network, socket)
                DiscoveryResponder(socket, reply.toByteArray(Charsets.UTF_8))
            } catch (e: IOException) {
                socket.close()
                null
            }
        }

        private fun bindTo(network: Network?, socket: DatagramSocket) = try {
            network?.bindSocket(socket)
        } catch (e: IOException) {
            // Antwort geht dann über das Standardnetz
        }
    }
}
