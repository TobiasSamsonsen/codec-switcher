package app.codecswitcher

import android.net.ssl.SSLSockets
import android.os.Build
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket

class WrongCodeException : IOException("The pairing code was not accepted")

private const val TIMEOUT_MS = 10_000

private fun connect(address: InetSocketAddress) = Socket().apply {
    try {
        connect(address, TIMEOUT_MS)
        soTimeout = TIMEOUT_MS
        tcpNoDelay = true
    } catch (e: IOException) {
        close()
        throw e
    }
}

private fun Socket.startTls(key: AdbKey): SSLSocket {
    val tls = key.sslContext().socketFactory.createSocket(this, inetAddress.hostAddress, port, true) as SSLSocket
    tls.startHandshake()
    return tls
}

/**
 * Pairs with Wireless debugging using the code it shows, after which it accepts [key]. Blocking.
 * Follows pairing_connection.cpp and pairing_auth.cpp in Android's adb.
 */
fun pairWithAdb(address: InetSocketAddress, code: String, key: AdbKey) {
    connect(address).use { socket ->
        socket.startTls(key).use { tls ->
            val input = DataInputStream(tls.inputStream)
            fun send(type: Int, payload: ByteArray) {
                tls.outputStream.write(
                    ByteBuffer.allocate(6 + payload.size).put(1).put(type.toByte()).putInt(payload.size).put(payload).array(),
                )
                tls.outputStream.flush()
            }
            fun receive(type: Int): ByteArray {
                val version = input.readByte().toInt()
                val actual = input.readByte().toInt()
                val size = input.readInt()
                if (version != 1 || actual != type || size !in 1..2 * PEER_INFO_SIZE) throw IOException("Unexpected pairing reply")
                return ByteArray(size).also(input::readFully)
            }

            // Mixing in the TLS session ties the code to this connection.
            val secret = Spake2(code.toByteArray() + exportKeyingMaterial(tls)).use { exchange ->
                send(MESSAGE, exchange.message)
                exchange.finish(receive(MESSAGE))
            }
            val aes = SecretKeySpec(hkdf(secret, "adb pairing_auth aes-128-gcm key".toByteArray(), 16), "AES")
            // The nonce counts messages in each direction, and there is only one each way.
            fun crypt(mode: Int, data: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(mode, aes, GCMParameterSpec(128, ByteArray(12))) }
                .doFinal(data)

            // First byte 0 means "RSA public key"; the rest is padded with zeros.
            val peerInfo = (byteArrayOf(0) + key.publicKeyLine("CodecSwitcher")).copyOf(PEER_INFO_SIZE)
            send(PEER_INFO, crypt(Cipher.ENCRYPT_MODE, peerInfo))
            try {
                crypt(Cipher.DECRYPT_MODE, receive(PEER_INFO))
            } catch (_: GeneralSecurityException) {
                throw WrongCodeException()
            } catch (_: EOFException) {
                // adb hangs up when it cannot decrypt what we sent.
                throw WrongCodeException()
            }
        }
    }
}

private const val MESSAGE = 0
private const val PEER_INFO = 1
private const val PEER_INFO_SIZE = 8192

private fun exportKeyingMaterial(socket: SSLSocket): ByteArray {
    val label = "adb-label\u0000"
    val size = 64
    if (Build.VERSION.SDK_INT >= 37) return checkNotNull(SSLSockets.exportKeyingMaterial(socket, label, null, size))
    // The same function, before it was public.
    return Class.forName("com.android.org.conscrypt.Conscrypt")
        .getMethod("exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.java)
        .invoke(null, socket, label, null, size) as ByteArray
}

/** One run of the key exchange in spake2.c. */
private class Spake2(password: ByteArray) : Closeable {
    val message = ByteArray(32)
    private val handle = create(password, message)

    init {
        check(handle != 0L) { "Could not start the key exchange" }
    }

    fun finish(peerMessage: ByteArray): ByteArray =
        process(handle, peerMessage) ?: throw IOException("Invalid key exchange message")

    override fun close() = free(handle)

    private external fun create(password: ByteArray, outMessage: ByteArray): Long
    private external fun process(handle: Long, peerMessage: ByteArray): ByteArray?
    private external fun free(handle: Long)

    private companion object {
        init {
            System.loadLibrary("spake2")
        }
    }
}

/** Runs one shell command through Wireless debugging and returns its output. Blocking. */
fun runAdbShell(address: InetSocketAddress, key: AdbKey, command: String): String {
    connect(address).use { plain ->
        plain.sendAdb(AdbMessage(CNXN, ADB_VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray()))
        if (plain.receiveAdb().command != STLS) throw IOException("Wireless debugging did not offer TLS")
        plain.sendAdb(AdbMessage(STLS, STLS_VERSION, 0))
        plain.startTls(key).use { tls ->
            if (tls.receiveAdb().command != CNXN) throw IOException("Wireless debugging did not accept the pairing")
            val id = 1
            tls.sendAdb(AdbMessage(OPEN, id, 0, "shell:$command\u0000".toByteArray()))
            val output = StringBuilder()
            while (true) {
                val message = tls.receiveAdb()
                when (message.command) {
                    WRTE -> {
                        output.append(String(message.data))
                        tls.sendAdb(AdbMessage(OKAY, id, message.arg0))
                    }
                    CLSE -> return output.toString().trim()
                }
            }
        }
    }
}

private fun tag(name: String) = ByteBuffer.wrap(name.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getInt()
private val CNXN = tag("CNXN")
private val STLS = tag("STLS")
private val OPEN = tag("OPEN")
private val OKAY = tag("OKAY")
private val WRTE = tag("WRTE")
private val CLSE = tag("CLSE")
private const val ADB_VERSION = 0x01000001
private const val STLS_VERSION = 0x01000000
private const val MAX_PAYLOAD = 256 * 1024

private class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray = ByteArray(0))

private fun Socket.sendAdb(message: AdbMessage) {
    val packet = ByteBuffer.allocate(24 + message.data.size).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(message.command).putInt(message.arg0).putInt(message.arg1).putInt(message.data.size)
        .putInt(message.data.sumOf { it.toInt() and 0xff })
        .putInt(message.command.inv())
        .put(message.data)
    outputStream.write(packet.array())
    outputStream.flush()
}

private fun Socket.receiveAdb(): AdbMessage {
    val input = DataInputStream(inputStream)
    val header = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
    val command = header.getInt()
    val arg0 = header.getInt()
    val arg1 = header.getInt()
    val size = header.getInt()
    if (size !in 0..MAX_PAYLOAD) throw IOException("Unexpected adb reply")
    return AdbMessage(command, arg0, arg1, ByteArray(size).also(input::readFully))
}
