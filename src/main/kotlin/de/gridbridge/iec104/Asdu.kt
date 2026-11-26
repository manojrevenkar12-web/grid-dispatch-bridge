package de.gridbridge.iec104

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Type identifications this gateway speaks. Anything else is rejected with COT 44 (unknown type). */
enum class TypeId(val code: Int, val elementSize: Int, val timeTagged: Boolean = false) {
    M_SP_NA_1(1, 1),
    M_ME_NC_1(13, 5),
    M_SP_TB_1(30, 1, timeTagged = true),
    M_ME_TF_1(36, 5, timeTagged = true),
    C_SC_NA_1(45, 1),
    C_SE_NC_1(50, 5),
    C_IC_NA_1(100, 1),
    ;

    val isCommand: Boolean get() = code >= 45

    companion object {
        fun of(code: Int): TypeId? = entries.firstOrNull { it.code == code }
    }
}

/** Cause of transmission (6 bits) plus the P/N (negative) and T (test) flags. */
object Cot {
    const val PERIODIC = 1
    const val SPONTANEOUS = 3
    const val ACTIVATION = 6
    const val ACTIVATION_CON = 7
    const val DEACTIVATION = 8
    const val ACTIVATION_TERM = 10
    const val INTERROGATED = 20
    const val UNKNOWN_TYPE = 44
    const val UNKNOWN_COT = 45
    const val UNKNOWN_CA = 46
    const val UNKNOWN_IOA = 47
    const val NEGATIVE = 0x40
    const val TEST = 0x80
}

/** IEC quality descriptor bits (QDS). Any of IV, NT, SB, BL set means the value is not fit to dispatch on. */
@JvmInline
value class Quality(val bits: Int) {
    val overflow: Boolean get() = bits and 0x01 != 0
    val blocked: Boolean get() = bits and 0x10 != 0
    val substituted: Boolean get() = bits and 0x20 != 0
    val notTopical: Boolean get() = bits and 0x40 != 0
    val invalid: Boolean get() = bits and 0x80 != 0
    val good: Boolean get() = bits and 0xF1 == 0

    companion object {
        val GOOD = Quality(0)
        val INVALID = Quality(0x80)
        val NOT_TOPICAL = Quality(0x40)
    }
}

/** One information object: address plus a typed element. */
sealed interface InfoObject {
    val ioa: Int

    data class SinglePoint(override val ioa: Int, val on: Boolean, val quality: Quality = Quality.GOOD, val time: Instant? = null) : InfoObject

    data class ShortFloat(override val ioa: Int, val value: Float, val quality: Quality = Quality.GOOD, val time: Instant? = null) : InfoObject

    /** Single command (C_SC_NA_1). select=true is the select step of select-before-operate. */
    data class SingleCommand(override val ioa: Int, val on: Boolean, val select: Boolean) : InfoObject

    /** Set-point command, short float (C_SE_NC_1), with the S/E bit of its qualifier. */
    data class SetpointFloat(override val ioa: Int, val value: Float, val select: Boolean) : InfoObject

    /** Interrogation command (C_IC_NA_1); qoi 20 = station interrogation. */
    data class Interrogation(override val ioa: Int = 0, val qoi: Int = 20) : InfoObject
}

data class Asdu(
    val type: TypeId,
    val cause: Int,
    val commonAddress: Int,
    val objects: List<InfoObject>,
    val negative: Boolean = false,
    val test: Boolean = false,
    val originator: Int = 0,
) {
    init {
        require(objects.isNotEmpty()) { "ASDU needs at least one information object" }
        require(objects.size <= 127) { "VSQ allows at most 127 objects" }
        require(commonAddress in 0..0xFFFF) { "common address out of range" }
    }
}

/**
 * Encodes and decodes ASDUs with the IEC 104 profile field sizes: COT 2 octets (cause + originator),
 * common address 2 octets, information object address 3 octets. Every object carries its own IOA
 * (VSQ SQ bit = 0); a received SQ=1 sequence is expanded into consecutive addresses.
 */
object AsduCodec {
    fun encode(asdu: Asdu): ByteArray {
        val buf = ByteBuffer.allocate(MAX_APDU_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(asdu.type.code.toByte())
        buf.put(asdu.objects.size.toByte())
        var cot = asdu.cause and 0x3F
        if (asdu.negative) cot = cot or Cot.NEGATIVE
        if (asdu.test) cot = cot or Cot.TEST
        buf.put(cot.toByte())
        buf.put(asdu.originator.toByte())
        buf.putShort(asdu.commonAddress.toShort())
        for (obj in asdu.objects) {
            putIoa(buf, obj.ioa)
            when (obj) {
                is InfoObject.SinglePoint -> {
                    buf.put(((if (obj.on) 1 else 0) or (obj.quality.bits and 0xF0)).toByte())
                    if (asdu.type.timeTagged) buf.put(Cp56Time2a.encode(obj.time ?: error("time-tagged type needs a time")))
                }
                is InfoObject.ShortFloat -> {
                    buf.putFloat(obj.value)
                    buf.put(obj.quality.bits.toByte())
                    if (asdu.type.timeTagged) buf.put(Cp56Time2a.encode(obj.time ?: error("time-tagged type needs a time")))
                }
                is InfoObject.SingleCommand -> buf.put(((if (obj.on) 1 else 0) or (if (obj.select) 0x80 else 0)).toByte())
                is InfoObject.SetpointFloat -> {
                    buf.putFloat(obj.value)
                    buf.put((if (obj.select) 0x80 else 0).toByte())
                }
                is InfoObject.Interrogation -> buf.put(obj.qoi.toByte())
            }
        }
        if (buf.position() + 4 > MAX_APDU_LENGTH) throw ProtocolException("ASDU exceeds APDU size")
        return buf.array().copyOf(buf.position())
    }

    fun decode(bytes: ByteArray): Asdu {
        if (bytes.size < 6) throw ProtocolException("ASDU shorter than its 6-byte header")
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val typeCode = buf.get().u()
        val type = TypeId.of(typeCode) ?: throw UnknownTypeException(typeCode, bytes)
        val vsq = buf.get().u()
        val count = vsq and 0x7F
        val sequence = vsq and 0x80 != 0
        if (count == 0) throw ProtocolException("VSQ count 0")
        val cot = buf.get().u()
        val originator = buf.get().u()
        val ca = buf.short.toInt() and 0xFFFF
        val elementBytes = type.elementSize + if (type.timeTagged) 7 else 0
        val expected = 6 + if (sequence) 3 + count * elementBytes else count * (3 + elementBytes)
        if (bytes.size != expected) throw ProtocolException("ASDU type ${type.code} with $count objects needs $expected bytes, got ${bytes.size}")
        val objects = ArrayList<InfoObject>(count)
        var ioa = if (sequence) getIoa(buf) else 0
        repeat(count) { i ->
            val address = if (sequence) ioa + i else getIoa(buf)
            objects += readElement(type, address, buf)
        }
        return Asdu(type, cot and 0x3F, ca, objects, negative = cot and Cot.NEGATIVE != 0, test = cot and Cot.TEST != 0, originator = originator)
    }

    private fun readElement(type: TypeId, ioa: Int, buf: ByteBuffer): InfoObject =
        when (type) {
            TypeId.M_SP_NA_1, TypeId.M_SP_TB_1 -> {
                val siq = buf.get().u()
                val time = if (type.timeTagged) Cp56Time2a.decode(ByteArray(7).also { buf.get(it) }) else null
                InfoObject.SinglePoint(ioa, siq and 0x01 != 0, Quality(siq and 0xF0), time)
            }
            TypeId.M_ME_NC_1, TypeId.M_ME_TF_1 -> {
                val value = buf.float
                val qds = buf.get().u()
                val time = if (type.timeTagged) Cp56Time2a.decode(ByteArray(7).also { buf.get(it) }) else null
                InfoObject.ShortFloat(ioa, value, Quality(qds), time)
            }
            TypeId.C_SC_NA_1 -> {
                val sco = buf.get().u()
                InfoObject.SingleCommand(ioa, sco and 0x01 != 0, sco and 0x80 != 0)
            }
            TypeId.C_SE_NC_1 -> {
                val value = buf.float
                val qos = buf.get().u()
                InfoObject.SetpointFloat(ioa, value, qos and 0x80 != 0)
            }
            TypeId.C_IC_NA_1 -> InfoObject.Interrogation(ioa, buf.get().u())
        }

    private fun putIoa(buf: ByteBuffer, ioa: Int) {
        require(ioa in 0..0xFFFFFF) { "IOA out of range: $ioa" }
        buf.put((ioa and 0xFF).toByte())
        buf.put(((ioa shr 8) and 0xFF).toByte())
        buf.put(((ioa shr 16) and 0xFF).toByte())
    }

    private fun getIoa(buf: ByteBuffer): Int = buf.get().u() or (buf.get().u() shl 8) or (buf.get().u() shl 16)
}

/** Raised for a type identification this gateway does not implement, so the caller can mirror it back negatively. */
class UnknownTypeException(val typeCode: Int, val raw: ByteArray) : RuntimeException("unknown type identification $typeCode")

/**
 * CP56Time2a: milliseconds (2 octets, includes seconds), minutes (6 bits + IV), hours (5 bits + SU),
 * day of month (5 bits) + day of week (3 bits), month (4 bits), year (7 bits, 2000-based). UTC here.
 */
object Cp56Time2a {
    fun encode(instant: Instant): ByteArray {
        val t = LocalDateTime.ofInstant(instant, ZoneOffset.UTC)
        val ms = t.second * 1000 + t.nano / 1_000_000
        return byteArrayOf(
            (ms and 0xFF).toByte(),
            (ms shr 8).toByte(),
            t.minute.toByte(),
            t.hour.toByte(),
            (t.dayOfMonth or (t.dayOfWeek.value shl 5)).toByte(),
            t.monthValue.toByte(),
            (t.year - 2000).toByte(),
        )
    }

    fun decode(b: ByteArray): Instant {
        require(b.size == 7) { "CP56Time2a is 7 octets" }
        if (b[2].u() and 0x80 != 0) throw ProtocolException("CP56Time2a marked invalid")
        val ms = b[0].u() or (b[1].u() shl 8)
        val t = LocalDateTime.of(2000 + (b[6].u() and 0x7F), b[5].u() and 0x0F, b[4].u() and 0x1F, b[3].u() and 0x1F, b[2].u() and 0x3F, ms / 1000, (ms % 1000) * 1_000_000)
        return t.toInstant(ZoneOffset.UTC)
    }
}
