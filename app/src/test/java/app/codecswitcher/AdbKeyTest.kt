package app.codecswitcher

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbKeyTest {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val public = pair.public as RSAPublicKey

    @Test fun `certificate is valid and signed by its own key`() {
        val certificate = AdbKey(pair).certificate
        certificate.checkValidity()
        certificate.verify(public)
        assertEquals(public, certificate.publicKey)
    }

    @Test fun `public key has adb's layout`() {
        val encoded = ByteBuffer.wrap(encodeForAdb(public)).order(ByteOrder.LITTLE_ENDIAN)
        fun number() = BigInteger(1, ByteArray(256).also(encoded::get).reversedArray())
        assertEquals(524, encoded.remaining())
        assertEquals(64, encoded.getInt())
        // n0inv is -1/n modulo 2^32.
        assertEquals(-1, encoded.getInt() * public.modulus.toInt())
        assertEquals(public.modulus, number())
        assertEquals(BigInteger.TWO.pow(4096).mod(public.modulus), number())
        assertEquals(65537, encoded.getInt())
    }

    @Test fun `public key line ends with the name and a zero`() {
        assertTrue(String(AdbKey(pair).publicKeyLine("Me")).endsWith(" Me\u0000"))
    }

    @Test fun `hkdf matches RFC 5869 test case 3`() {
        val expected = "8da4e775a563c18f715f802a063c5a31".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(expected, hkdf(ByteArray(22) { 0x0b }, ByteArray(0), 16))
    }
}
