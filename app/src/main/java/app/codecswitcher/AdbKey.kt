package app.codecswitcher

import android.annotation.SuppressLint
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * An identity for talking to adb. It only ever exists in memory: once setup ends it is gone, and
 * the pairing it was used for is useless to anyone.
 */
class AdbKey(private val pair: KeyPair = generate()) {
    val certificate: X509Certificate = selfSigned(pair)

    /** What adb stores as an authorised key: the encoded key, a space and a display name. */
    fun publicKeyLine(name: String): ByteArray {
        val encoded = Base64.getEncoder().encodeToString(encodeForAdb(pair.public as RSAPublicKey))
        return "$encoded $name\u0000".toByteArray()
    }

    fun sslContext(): SSLContext =
        SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(Identity()), arrayOf(AcceptAll), null) }

    /** Always offers our certificate. The default manager would reject the issuer list adb sends. */
    private inner class Identity : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = pair.private
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    /**
     * adb's certificate is self-signed, so there is nothing to check it against. Pairing is
     * authenticated by the code instead, and we only ever connect to this phone's own addresses.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AcceptAll : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val ALIAS = "adb"

        fun generate(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()
    }
}

private const val KEY_BITS = 2048

/** The RSAPublicKey struct from Android's libcrypto_utils: little-endian, with precomputed values. */
internal fun encodeForAdb(key: RSAPublicKey): ByteArray {
    val bytes = KEY_BITS / 8
    val word = BigInteger.ONE.shiftLeft(32)
    val n0inv = word - key.modulus.modInverse(word)
    val rr = BigInteger.ONE.shiftLeft(2 * KEY_BITS).mod(key.modulus)
    fun littleEndian(value: BigInteger) = value.toByteArray().reversedArray().copyOf(bytes)
    return ByteBuffer.allocate(3 * Int.SIZE_BYTES + 2 * bytes).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(bytes / Int.SIZE_BYTES)
        .putInt(n0inv.toInt())
        .put(littleEndian(key.modulus))
        .put(littleEndian(rr))
        .putInt(key.publicExponent.toInt())
        .array()
}

/** Android has no public API to create a certificate, so this writes the few DER fields by hand. */
private fun selfSigned(pair: KeyPair): X509Certificate {
    fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val size = parts.sumOf { it.size }
        val length = when {
            size < 0x80 -> byteArrayOf(size.toByte())
            size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }
        return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
    }
    val sequence = 0x30
    val one = byteArrayOf(1)
    val two = byteArrayOf(2)
    val sha256WithRsa = der(
        sequence,
        der(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 1, 1, 11)),
        der(0x05),
    )
    val commonName = der(sequence, der(0x06, byteArrayOf(0x55, 4, 3)), der(0x0c, "Codec Switcher".toByteArray()))
    val name = der(sequence, der(0x31, commonName))
    val validity = der(sequence, der(0x17, "200101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray()))
    val body = der(
        sequence,
        der(0xa0, der(0x02, two)), // version 3
        der(0x02, one), // serial number
        sha256WithRsa,
        name,
        validity,
        name,
        pair.public.encoded,
    )
    val signature = Signature.getInstance("SHA256withRSA").run {
        initSign(pair.private)
        update(body)
        sign()
    }
    val certificate = der(sequence, body, sha256WithRsa, der(0x03, byteArrayOf(0), signature))
    return CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
}

/** HKDF-SHA256 with no salt, for outputs of at most one hash block. */
internal fun hkdf(secret: ByteArray, info: ByteArray, size: Int): ByteArray {
    fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    require(size <= 32)
    return hmac(hmac(ByteArray(32), secret), info + 1).copyOf(size)
}
