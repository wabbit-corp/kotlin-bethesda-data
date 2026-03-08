package one.wabbit.bethesda

import java.io.EOFException
import java.io.RandomAccessFile
import java.util.zip.InflaterInputStream

// -------------------------------------------------------------
//  Utility methods
// -------------------------------------------------------------

/** Attempt a readFully of [dst], returns false if EOF occurs before reading everything. */
internal fun RandomAccessFile.tryReadFully(dst: ByteArray): Boolean =
    try {
        this.readFully(dst)
        true
    } catch (e: EOFException) {
        false
    }

internal fun RandomAccessFile.dump() {
    // prints the current file pointer, the previous 16 bytes, and the next 15 bytes
    // as well as the corresponding ASCII chars below
    // i.e.
    // 00000000:  4D 4F 52 52 4F 57 49 4E 47 00 00 00 00 00 00 00   MORROWING........
    // 00000010:  12 44 22 31 00 00 00 00 00 00 00 00 00 00 00 00   .D"1............
    val filePos = this.filePointer

    val start = maxOf(0, (filePos and 0xFFFFFFF0) - 16)
    val end = minOf((filePos and 0xFFFFFFF0) + 16, this.length())
    val size = (end - start).toInt()
    val currentIndex = (filePos - start).toInt()
    val bytes = ByteArray(size)
    this.seek(start)
    this.readFully(bytes)
    val hex = StringBuilder()
    val ascii = StringBuilder()

    for (i in bytes.indices) {
        val b = bytes[i]

        if (i == currentIndex) {
            hex.append(String.format("[%02X]", b.toInt() and 0xFF))
        } else {
            hex.append(String.format(" %02X ", b.toInt() and 0xFF))
        }

        ascii.append(b.toInt().toChar())
        if (i % 16 == 15) {
            println("${String.format("%08X", start + i - 15)}: $hex$ascii")
            hex.clear()
            ascii.clear()
        }
    }

    if (hex.isNotEmpty()) {
        println("${String.format("%08X", start + size - 1)}: $hex$ascii")
    }

    this.seek(filePos)
    println("Current file pointer: ${String.format("%08X", filePos)}")
}

/** Read a 16-bit little-endian from a byte array offset. */
internal fun ByteArray.readShortLE(offset: Int = 0): Short {
    val lo = (this[offset].toInt() and 0xFF)
    val hi = (this[offset + 1].toInt() and 0xFF)
    return ((hi shl 8) or lo).toShort()
}

/** Read a 16-bit unsigned little-endian, return as Int. */
internal fun ByteArray.readUShortLE(offset: Int = 0): Int {
    val lo = (this[offset].toInt() and 0xFF)
    val hi = (this[offset + 1].toInt() and 0xFF)
    return (hi shl 8) or lo
}

/** Read a 32-bit little-endian from a byte array offset. */
internal fun ByteArray.readIntLE(offset: Int = 0): Int {
    val b0 = (this[offset].toInt() and 0xFF)
    val b1 = (this[offset + 1].toInt() and 0xFF)
    val b2 = (this[offset + 2].toInt() and 0xFF)
    val b3 = (this[offset + 3].toInt() and 0xFF)
    return (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
}

/** decode ASCII substring */
internal fun ByteArray.decodeAscii(offset: Int, length: Int): String {
    val end = (offset + length).coerceAtMost(this.size)
    return buildString {
        for (i in offset until end) {
            append(this@decodeAscii[i].toInt().toChar())
        }
    }
}

/** readIntLE from RandomAccessFile */
internal fun RandomAccessFile.readIntLE(): Int {
    val b0 = this.readUnsignedByteSafe()
    val b1 = this.readUnsignedByteSafe()
    val b2 = this.readUnsignedByteSafe()
    val b3 = this.readUnsignedByteSafe()
    return (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
}

internal fun RandomAccessFile.readShortLE(): Short {
    val b0 = this.readUnsignedByteSafe()
    val b1 = this.readUnsignedByteSafe()
    return ((b1 shl 8) or b0).toShort()
}

/** readUnsignedByte with EOF check */
internal fun RandomAccessFile.readUnsignedByteSafe(): Int {
    val v = this.read()
    if (v < 0) throw EOFException("Unexpected EOF")
    return v
}

/** Simple zlib/deflate decompress using [InflaterInputStream]. */
internal fun decompressZlib(data: ByteArray, uncompressedSize: Int): ByteArray {
    InflaterInputStream(data.inputStream()).use { infl ->
        val out = ByteArray(uncompressedSize)
        var totalRead = 0
        while (totalRead < uncompressedSize) {
            val bytesRead = infl.read(out, totalRead, uncompressedSize - totalRead)
            if (bytesRead < 0) break
            totalRead += bytesRead
        }
        return out.copyOf(totalRead)
    }
}
