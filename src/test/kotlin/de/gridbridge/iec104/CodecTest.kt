package de.gridbridge.iec104

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class CodecTest {
    private fun hex(s: String): ByteArray = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `U-frames match the bytes from the standard`() {
        assertArrayEquals(hex("68 04 07 00 00 00"), ApciCodec.encode(Frame.U(UFunction.STARTDT_ACT)))
        assertArrayEquals(hex("68 04 0B 00 00 00"), ApciCodec.encode(Frame.U(UFunction.STARTDT_CON)))
        assertArrayEquals(hex("68 04 43 00 00 00"), ApciCodec.encode(Frame.U(UFunction.TESTFR_ACT)))
        assertEquals(Frame.U(UFunction.STOPDT_CON), ApciCodec.decode(hex("68 04 23 00 00 00")))
    }

    @Test
    fun `sequence numbers use 15 bits across two octets`() {
        val frame = Frame.I(sendSeq = 300, recvSeq = 32767, asdu = byteArrayOf(1, 2, 3, 4, 5, 6))
        val bytes = ApciCodec.encode(frame)
        assertEquals(0x58, bytes[2].toInt() and 0xFF) // 300 << 1 = 600 = 0x258 -> low 0x58
        assertEquals(0x02, bytes[3].toInt() and 0xFF)
        assertEquals(frame, ApciCodec.decode(bytes))
        assertEquals(Frame.S(1234), ApciCodec.decode(ApciCodec.encode(Frame.S(1234))))
    }

    @Test
    fun `malformed frames are rejected`() {
        assertThrows(ProtocolException::class.java) { ApciCodec.decode(hex("67 04 07 00 00 00")) }
        assertThrows(ProtocolException::class.java) { ApciCodec.decode(hex("68 05 07 00 00 00")) }
        assertThrows(ProtocolException::class.java) { ApciCodec.decode(hex("68 04 07 00 01 00")) }
        assertThrows(ProtocolException::class.java) { ApciCodec.decode(hex("68 04 00 00 00 00")) } // I-frame without ASDU
        assertThrows(ProtocolException::class.java) { ApciCodec.decode(hex("68 04 FF 00 00 00")) }
    }

    @Test
    fun `frame reader reassembles a byte stream split at any point`() {
        val asdu = AsduCodec.encode(Asdu(TypeId.M_ME_NC_1, Cot.SPONTANEOUS, 7, listOf(InfoObject.ShortFloat(4001, 12.5f))))
        val stream = ApciCodec.encode(Frame.U(UFunction.TESTFR_ACT)) + ApciCodec.encode(Frame.I(0, 0, asdu)) + ApciCodec.encode(Frame.S(1))
        for (split in 1 until stream.size) {
            val reader = FrameReader()
            val frames = reader.feed(stream.copyOfRange(0, split)) + reader.feed(stream.copyOfRange(split, stream.size))
            assertEquals(3, frames.size, "split at $split")
            assertEquals(0, reader.pending)
        }
    }

    @Test
    fun `measured value short float round-trips with quality and IOA`() {
        val asdu = Asdu(TypeId.M_ME_NC_1, Cot.INTERROGATED, 0x1234, listOf(InfoObject.ShortFloat(0x0A0B0C, -42.25f, Quality.NOT_TOPICAL)))
        val bytes = AsduCodec.encode(asdu)
        assertArrayEquals(hex("0D 01 14 00 34 12 0C 0B 0A 00 00 29 C2 40"), bytes)
        val back = AsduCodec.decode(bytes)
        assertEquals(asdu, back)
        assertTrue((back.objects.single() as InfoObject.ShortFloat).quality.notTopical)
        assertFalse((back.objects.single() as InfoObject.ShortFloat).quality.good)
    }

    @Test
    fun `set-point command carries the select bit and the negative flag`() {
        val select = Asdu(TypeId.C_SE_NC_1, Cot.ACTIVATION_CON, 3, listOf(InfoObject.SetpointFloat(6001, 25f, select = true)), negative = true)
        val bytes = AsduCodec.encode(select)
        assertEquals(0x47, bytes[2].toInt() and 0xFF) // COT 7 + negative bit
        assertEquals(0x80, bytes.last().toInt() and 0xFF)
        assertEquals(select, AsduCodec.decode(bytes))
    }

    @Test
    fun `time-tagged values round-trip through CP56Time2a`() {
        val t = Instant.parse("2026-11-26T13:45:12.345Z")
        val asdu = Asdu(TypeId.M_ME_TF_1, Cot.SPONTANEOUS, 1, listOf(InfoObject.ShortFloat(10, 1.5f, Quality.GOOD, t)))
        assertEquals(asdu, AsduCodec.decode(AsduCodec.encode(asdu)))
        assertEquals(t, Cp56Time2a.decode(Cp56Time2a.encode(t)))
    }

    @Test
    fun `sequence of objects (SQ=1) expands to consecutive addresses`() {
        // M_SP_NA_1, SQ=1, 3 objects, COT 20, CA 1, first IOA 100, values on/off/on
        val bytes = hex("01 83 14 00 01 00 64 00 00 01 00 01")
        val asdu = AsduCodec.decode(bytes)
        assertEquals(listOf(100, 101, 102), asdu.objects.map { it.ioa })
        assertEquals(listOf(true, false, true), asdu.objects.map { (it as InfoObject.SinglePoint).on })
    }

    @Test
    fun `unknown type identification is reported so it can be mirrored`() {
        val e = assertThrows(UnknownTypeException::class.java) { AsduCodec.decode(hex("58 01 06 00 01 00 00 00 00 00")) }
        assertEquals(88, e.typeCode)
        assertThrows(ProtocolException::class.java) { AsduCodec.decode(hex("0D 01 14 00 01 00 01 00 00")) } // truncated
    }
}
