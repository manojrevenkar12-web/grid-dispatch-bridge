package de.gridbridge.iec104

/**
 * IEC 60870-5-104 application protocol control information (APCI).
 *
 * Every APDU starts with 0x68, a length octet (bytes that follow, 4..253) and four control octets.
 * The control octets make the frame an I-frame (numbered information transfer, carries an ASDU),
 * an S-frame (numbered supervisory: acknowledges received I-frames) or a U-frame (unnumbered
 * control: STARTDT, STOPDT, TESTFR, each as activation or confirmation).
 */
const val START: Int = 0x68
const val MAX_APDU_LENGTH: Int = 253
const val SEQ_MODULO: Int = 32768

sealed interface Frame {
    /** Numbered information transfer: send sequence number, receive sequence number, the ASDU bytes. */
    data class I(val sendSeq: Int, val recvSeq: Int, val asdu: ByteArray) : Frame {
        override fun equals(other: Any?): Boolean =
            other is I && other.sendSeq == sendSeq && other.recvSeq == recvSeq && other.asdu.contentEquals(asdu)

        override fun hashCode(): Int = (sendSeq * 31 + recvSeq) * 31 + asdu.contentHashCode()
    }

    /** Supervisory: acknowledges every I-frame up to (not including) recvSeq. */
    data class S(val recvSeq: Int) : Frame

    data class U(val function: UFunction) : Frame
}

enum class UFunction(val code: Int) {
    STARTDT_ACT(0x07),
    STARTDT_CON(0x0B),
    STOPDT_ACT(0x13),
    STOPDT_CON(0x23),
    TESTFR_ACT(0x43),
    TESTFR_CON(0x83),
    ;

    companion object {
        fun of(code: Int): UFunction =
            entries.firstOrNull { it.code == code } ?: throw ProtocolException("unknown U-frame function 0x%02X".format(code))
    }
}

class ProtocolException(message: String) : RuntimeException(message)

object ApciCodec {
    fun encode(frame: Frame): ByteArray =
        when (frame) {
            is Frame.I -> {
                require(frame.asdu.size + 4 <= MAX_APDU_LENGTH) { "ASDU of ${frame.asdu.size} bytes is too long" }
                val ns = frame.sendSeq and 0x7FFF
                val nr = frame.recvSeq and 0x7FFF
                byteArrayOf(
                    START.toByte(),
                    (frame.asdu.size + 4).toByte(),
                    ((ns shl 1) and 0xFE).toByte(),
                    (ns shr 7).toByte(),
                    ((nr shl 1) and 0xFE).toByte(),
                    (nr shr 7).toByte(),
                ) + frame.asdu
            }
            is Frame.S -> {
                val nr = frame.recvSeq and 0x7FFF
                byteArrayOf(START.toByte(), 4, 0x01, 0, ((nr shl 1) and 0xFE).toByte(), (nr shr 7).toByte())
            }
            is Frame.U -> byteArrayOf(START.toByte(), 4, frame.function.code.toByte(), 0, 0, 0)
        }

    /** Decodes one complete APDU (start byte included). */
    fun decode(apdu: ByteArray): Frame {
        if (apdu.size < 6) throw ProtocolException("APDU shorter than 6 bytes")
        if (apdu[0].u() != START) throw ProtocolException("APDU does not start with 0x68")
        val length = apdu[1].u()
        if (length < 4 || length > MAX_APDU_LENGTH || length != apdu.size - 2) {
            throw ProtocolException("length octet $length does not match ${apdu.size - 2} bytes")
        }
        val c1 = apdu[2].u()
        val c2 = apdu[3].u()
        val c3 = apdu[4].u()
        val c4 = apdu[5].u()
        return when {
            c1 and 0x01 == 0 -> {
                if (length == 4) throw ProtocolException("I-frame without ASDU")
                Frame.I((c1 shr 1) or (c2 shl 7), (c3 shr 1) or (c4 shl 7), apdu.copyOfRange(6, apdu.size))
            }
            c1 and 0x03 == 0x01 -> {
                if (length != 4) throw ProtocolException("S-frame with payload")
                Frame.S((c3 shr 1) or (c4 shl 7))
            }
            else -> {
                if (length != 4 || c2 != 0 || c3 != 0 || c4 != 0) throw ProtocolException("malformed U-frame")
                Frame.U(UFunction.of(c1))
            }
        }
    }
}

/**
 * Reassembles APDUs from a TCP byte stream: bytes arrive in arbitrary chunks, several APDUs may
 * share one read and one APDU may span several reads.
 */
class FrameReader {
    private var buffer = ByteArray(0)

    fun feed(chunk: ByteArray, count: Int = chunk.size): List<Frame> {
        buffer += chunk.copyOf(count)
        val out = mutableListOf<Frame>()
        while (buffer.size >= 2) {
            if (buffer[0].u() != START) throw ProtocolException("stream out of sync: 0x%02X instead of 0x68".format(buffer[0].u()))
            val total = buffer[1].u() + 2
            if (buffer.size < total) break
            out += ApciCodec.decode(buffer.copyOfRange(0, total))
            buffer = buffer.copyOfRange(total, buffer.size)
        }
        return out
    }

    val pending: Int get() = buffer.size
}

internal fun Byte.u(): Int = toInt() and 0xFF
