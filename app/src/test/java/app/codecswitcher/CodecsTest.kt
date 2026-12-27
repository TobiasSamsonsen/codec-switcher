package app.codecswitcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecsTest {
    private val ldac = CodecConfig(Codec.LDAC, sampleRates = 0b1111, bits = 0b111, channels = 2)
    private val sbc = CodecConfig(Codec.SBC, sampleRates = 0b01, bits = 0b001, channels = 2)

    @Test fun `plan carries every supported setting`() {
        val plan = Profile(type = Codec.LDAC, sampleRate = 8, bits = 2, ldacQuality = LdacQuality.HIGH)
            .planFor(listOf(sbc, ldac))!!
        assertEquals(CodecConfig(Codec.LDAC, 8, 2, specific = 1000), plan.target)
        assertTrue(plan.unsupported.isEmpty())
    }

    @Test fun `plan is null when codec is not offered`() {
        assertNull(Profile(type = Codec.LDAC).planFor(listOf(sbc)))
    }

    @Test fun `unsupported settings fall back to automatic and are reported`() {
        val plan = Profile(type = Codec.SBC, sampleRate = 8, bits = 2).planFor(listOf(sbc))!!
        assertEquals(CodecConfig(Codec.SBC), plan.target)
        assertEquals(listOf("96 kHz", "24-bit"), plan.unsupported)
    }

    @Test fun `ldac quality is never sent to another codec`() {
        val plan = Profile(type = Codec.SBC, ldacQuality = LdacQuality.HIGH).planFor(listOf(sbc))!!
        assertEquals(0L, plan.target.specific)
    }

    @Test fun `satisfies ignores unspecified values only`() {
        val active = CodecConfig(Codec.LDAC, 8, 2, 2, LdacQuality.HIGH)
        assertTrue(active.satisfies(CodecConfig(Codec.LDAC)))
        assertTrue(active.satisfies(CodecConfig(Codec.LDAC, 8, 2, specific = LdacQuality.HIGH)))
        assertFalse(active.satisfies(CodecConfig(Codec.LDAC, 4)))
        assertFalse(active.satisfies(CodecConfig(Codec.LDAC, specific = LdacQuality.MOBILE)))
        assertFalse(active.satisfies(CodecConfig(Codec.AAC)))
    }

    @Test fun `ldac bitrate depends on sample rate family`() {
        assertEquals("990 kbps", CodecConfig(Codec.LDAC, 8, specific = LdacQuality.HIGH).bitrateLabel())
        assertEquals("909 kbps", CodecConfig(Codec.LDAC, 4, specific = LdacQuality.HIGH).bitrateLabel())
        assertEquals("Adaptive, up to 990 kbps", CodecConfig(Codec.LDAC, 2).bitrateLabel())
    }

    @Test fun `bitrate-only change detours through another rate of the same family`() {
        val active = CodecConfig(Codec.LDAC, 2, 4, 2, LdacQuality.HIGH)
        val step = restartStep(active, CodecConfig(Codec.LDAC, 2, specific = LdacQuality.MOBILE), listOf(ldac))
        assertEquals(CodecConfig(Codec.LDAC, 8, 4, 2, LdacQuality.MOBILE), step)
        val automaticRate = CodecConfig(Codec.LDAC, specific = LdacQuality.MOBILE)
        assertEquals(4, restartStep(active.copy(sampleRates = 1), automaticRate, listOf(ldac))?.sampleRates)
    }

    @Test fun `no detour when the encoder restarts anyway or nothing changes`() {
        val active = CodecConfig(Codec.LDAC, 2, 4, 2, LdacQuality.HIGH)
        assertNull(restartStep(active, CodecConfig(Codec.LDAC, 8, specific = LdacQuality.MOBILE), listOf(ldac)))
        assertNull(restartStep(active, CodecConfig(Codec.LDAC, 2, specific = LdacQuality.HIGH), listOf(ldac)))
        assertNull(restartStep(active, CodecConfig(Codec.AAC), listOf(ldac)))
        assertNull(restartStep(CodecConfig(Codec.AAC, 1, 1), CodecConfig(Codec.LDAC, specific = 1000), listOf(ldac)))
    }

    @Test fun `labels and masks`() {
        assertEquals(listOf("44.1 kHz", "48 kHz", "88.2 kHz", "96 kHz"), SampleRate.split(0b1111).map(SampleRate::label))
        assertEquals(listOf("16-bit", "24-bit", "32-bit"), BitDepth.split(0b111).map(BitDepth::label))
        assertEquals("LHDC V5", Codec.name(12, "LHDC V5"))
    }
}
