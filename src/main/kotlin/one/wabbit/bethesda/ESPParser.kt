@file:Suppress("MemberVisibilityCanBePrivate", "CanBeParameter", "unused")

package one.wabbit.bethesda

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

enum class PluginFormat {
    MORROWIND_TES3,
    TES4,
}

enum class GameType {
    MORROWIND,
    OBLIVION,
    FALLOUT_3,
    FALLOUT_NV,
    SKYRIM,
    SKYRIM_SE,
    FALLOUT_4,
    FALLOUT_76,
    STARFIELD,
}

/**
 * Primary entry point. Call [BethesdaPluginParser.parse] to parse any .esp/.esm/.esl from Morrowind
 * through Starfield. Detection logic will handle TES3 vs TES4, record headers, groups, compression,
 * etc.
 */
object BethesdaPluginParser {
    /**
     * Parse a Bethesda plugin file (Morrowind .esp/.esm, or TES4-based .esp/.esm/.esl).
     *
     * @param path Path to the plugin file
     * @return A [BethesdaPlugin] object containing the top-level metadata and all parsed records
     */
    @Throws(IOException::class)
    fun parse(path: String): BethesdaPlugin {
        RandomAccessFile(File(path), "r").use { raf ->
            raf.seek(0)

            // Peek first 4 bytes to see if it's "TES3" or "TES4"
            val first4 = ByteArray(4)
            if (!raf.tryReadFully(first4)) {
                throw IOException("File too short or empty: $path")
            }
            raf.seek(0)

            val magic = first4.decodeToString()
            return when (magic) {
                "TES3" -> TES3.parseMorrowind(raf, path)
                "TES4" -> parseTes4Family(raf, path)
                else ->
                    throw IOException(
                        "Unrecognized plugin signature '$magic' (expected TES3 or TES4). File: $path"
                    )
            }
        }
    }

    enum class Tes4Type {
        OBLIVION,
        FALLOUT_3_PLUS,
    }

    // -------------------------------------------------------------
    //  TES4-Family Parsing (Oblivion -> Starfield)
    // -------------------------------------------------------------

    /**
     * Parse any plugin with signature "TES4" (Oblivion, FO3/NV, Skyrim, FO4, FO76, Starfield,
     * etc.). The file begins with a "TES4" record (the file header), then zero or more GRUP or
     * normal records.
     */
    private fun parseTes4Family(raf: RandomAccessFile, path: String): BethesdaPlugin {
        val records = mutableListOf<Tes4Record>()

        // First record must be the TES4 header
        val tes4Header = parseTes4NormalRecord(raf, null)
        if (tes4Header.header.signature != "TES4") {
            throw IOException("File does not start with a 'TES4' record. Corrupt or unrecognized.")
        }

        require(tes4Header.subrecords.isNotEmpty()) {
            "TES4 header has no subrecords. This is unexpected."
        }

        // println("parseTes4Family: tes4Header.subrecords=${tes4Header.subrecords}")

        // Attempt to guess game version from subrecords in the TES4 header (HEDR, CNAM, etc.)
        val gameType = guessTes4GameType(tes4Header)

        val type =
            when (gameType) {
                GameType.MORROWIND -> error("impossible")
                GameType.OBLIVION -> Tes4Type.OBLIVION
                else -> Tes4Type.FALLOUT_3_PLUS
            }

        // Now read subsequent records and groups until EOF
        while (raf.filePointer < raf.length()) {
            val rec = parseOneTes4RecordOrGroup(raf, type, allowGrup = true) ?: break
            records.add(rec)
        }

        // Insert the TES4 header as the first record
        records.add(0, tes4Header)

        // Determine ESM/ESL flags from the TES4 record's header
        val pluginFlags = tes4Header.header.flags
        val isEsm = (pluginFlags and 0x00000001) != 0
        val isLocalized = (pluginFlags and 0x00000080) != 0
        val isLight =
            detectEslFlag(pluginFlags) // e.g. in FO4/Skyrim SE, the ESL bit is a higher bit

        // Build final plugin
        return BethesdaPlugin(
            format = PluginFormat.TES4,
            gameType = gameType,
            filePath = path,
            isEsm = isEsm,
            isLight = isLight,
            isLocalized = isLocalized,
            morrowindRecords = emptyList(),
            tes4Records = records,
        )
    }

    /**
     * Read either a single TES4 record or a GRUP record (and all of its children) from the current
     * file pointer. Returns null on EOF or incomplete data. If [allowGrup] is false, then we won't
     * parse a GRUP if we see it (used for the very first record).
     */
    private fun parseOneTes4RecordOrGroup(
        raf: RandomAccessFile,
        type: Tes4Type,
        allowGrup: Boolean,
    ): Tes4Record? {
        // println("parseOneTes4RecordOrGroup: filePointer=${raf.filePointer},
        // bytesRemaining=${raf.length() - raf.filePointer}")

        // Peek 4 bytes for signature
        if (raf.filePointer + 4 > raf.length()) return null
        val sigBytes = ByteArray(4)
        if (!raf.tryReadFully(sigBytes)) return null

        val signature = sigBytes.decodeToString()

        return if (signature == "GRUP") {
            // It's a group record
            if (!allowGrup) {
                throw IOException(
                    "Encountered a GRUP record in a context that does not allow it (TES4 header)."
                )
            }
            // parse group header
            raf.seek(raf.filePointer - 4) // move back to re-read the signature in the correct order
            parseGrupRecord(raf, type)
        } else {
            // It's a normal record. We parse the 20- or 24-byte header.
            raf.seek(raf.filePointer - 4) // revert pointer
            parseTes4NormalRecord(raf, type)
        }
    }

    /**
     * Parse a GRUP record, including all child records or subgroups within it. We'll read
     * [groupHeader] from disk, then parse all child structures until we've consumed
     * (groupSize - 24) bytes from the end of this header.
     */
    private fun parseGrupRecord(raf: RandomAccessFile, type: Tes4Type): Tes4GroupRecord {
        val startPos = raf.filePointer

        // read group header (24 bytes in FO3+, 20 in Oblivion, but we'll treat it as 24 if
        // possible)
        val gh = parseGroupHeader(raf, type)

        // groupSize includes the 24 bytes of the group header, so child data size is groupSize - 24
        val endPos = startPos + gh.groupSize

        val size =
            when (type) {
                Tes4Type.OBLIVION -> 20
                Tes4Type.FALLOUT_3_PLUS -> 24
            }
        if (gh.groupSize < size || endPos > raf.length()) {
            throw IOException("Invalid GRUP size: ${gh.groupSize}, file end at ${raf.length()}")
        }

        val children = mutableListOf<Tes4Record>()
        while (raf.filePointer < endPos) {
            val child = parseOneTes4RecordOrGroup(raf, type, allowGrup = true) ?: break
            children.add(child)
        }

        // Move file pointer exactly to the end of this group if not already there
        raf.seek(endPos.coerceAtMost(raf.length()))

        return Tes4GroupRecord(header = gh, children = children)
    }

    /**
     * Parse the group header (24 bytes in FO3+). For Oblivion, the official group header is 20
     * bytes, but many docs show 24 for FO3+. We'll read 24 bytes, though the last 4 may be zero if
     * it's truly old Oblivion format.
     */
    private fun parseGroupHeader(raf: RandomAccessFile, type: Tes4Type): GroupHeader {
        val startSig = ByteArray(4)
        raf.readFully(startSig)
        val sigStr = startSig.decodeToString() // should be "GRUP"

        val groupSize = raf.readIntLE()
        val label = raf.readIntLE() // might be formID or record type code
        val groupType = raf.readIntLE()
        val timeStamp = raf.readShortLE()
        val unknown = raf.readShortLE() // often zero

        val unknown2 =
            when (type) {
                Tes4Type.OBLIVION -> 0
                Tes4Type.FALLOUT_3_PLUS -> raf.readIntLE() // often zero, or absent in Oblivion
            }

        return GroupHeader(
            signature = sigStr,
            groupSize = groupSize,
            label = label,
            groupType = groupType,
            timeStamp = timeStamp,
            unknown = unknown,
            unknown2 = unknown2,
        )
    }

    /**
     * Parse a normal (non-GRUP) TES4 record (20 bytes in Oblivion, 24 bytes in FO3+). We'll read 24
     * bytes by default, then if we suspect Oblivion we can reinterpret the last 4.
     */
    private fun parseTes4NormalRecord(raf: RandomAccessFile, type: Tes4Type?): Tes4GenericRecord {
        // println("parseTes4NormalRecord: startOffset=${raf.filePointer},
        // bytesRemaining=${raf.length() - raf.filePointer}")

        // raf.dump()
        // read the first 16 bytes
        val sigBytes = ByteArray(4)
        raf.readFully(sigBytes)
        val signature = sigBytes.decodeToString()

        // println("parseTes4NormalRecord: signature=$signature (raw
        // sigBytes=${sigBytes.contentToString()})")
        // All signature bytes should be valid [A-Z0-9] ascii
        require(
            sigBytes.all {
                it in 'A'.code..'Z'.code || it in '0'.code..'9'.code || it.toInt() == '_'.code
            }
        ) {
            "Invalid signature bytes: ${sigBytes.joinToString(",")}"
        }

        val dataSize = raf.readIntLE()
        val flags = raf.readIntLE()
        val formId = raf.readIntLE()

        // println("parseTes4NormalRecord: dataSize=$dataSize, flags=$flags, formId=$formId")

        // Next we try reading 4 more bytes for the versionControlInfo
        // In Oblivion, the record header is 20 bytes total; in FO3+ it's 24.
        // We'll read 4 bytes, but might or might not interpret them fully.
        val versionControl =
            if (raf.filePointer + 4 <= raf.length()) {
                val vc = raf.readIntLE() // read a 4-byte field. Might be 0 in Oblivion, might be
                // formVersion+VC info in FO3+.
                // println("parseTes4NormalRecord: versionControl=$vc")
                vc
            } else {
                // println("parseTes4NormalRecord: not enough bytes for versionControl!")
                0
            }

        fun readPayload(): List<Tes4Subrecord> {
            // now we read the data payload
            val recordDataOffset = raf.filePointer
            if (recordDataOffset + dataSize.toLong() > raf.length()) {
                throw IOException("Record claims $dataSize bytes, but file ends sooner.")
            }

            // If compressed bit is set (0x00040000), we must read the first 4 bytes as uncompressed
            // size, then zlib-inflate
            val isCompressed = (flags and 0x00040000) != 0

            // println("parseTes4NormalRecord: isCompressed=$isCompressed")

            val rawData = ByteArray(dataSize)
            raf.readFully(rawData)

            val uncompressedData =
                if (isCompressed) {
                    // The first 4 bytes are the uncompressed size
                    val uncompressedSize = rawData.readIntLE(0)
                    val compressedBytes = rawData.copyOfRange(4, rawData.size)

                    // Decompress with zlib
                    decompressZlib(compressedBytes, uncompressedSize)
                } else {
                    rawData
                }

            // parse subrecords from the uncompressed data
            return parseTes4Subrecords(uncompressedData)
        }

        var subrecords: List<Tes4Subrecord>
        if (signature == "TES4") {
            require(type == null) { "Type is $type, but should be null." }
            // We have a slight problem here. We can't tell if it is oblivion-style or FO3+ style.
            val recordDataOffset = raf.filePointer
            try {
                subrecords = readPayload()
            } catch (e: Exception) {
                raf.seek(recordDataOffset + 4)
                subrecords = readPayload()
            }
        } else {
            require(type != null) { "Type is null, but should be $type." }
            // It's a normal record, not the TES4 header. We can read it normally.
            val recordDataOffset = raf.filePointer
            when (type) {
                Tes4Type.OBLIVION -> {}
                Tes4Type.FALLOUT_3_PLUS -> {
                    raf.seek(recordDataOffset + 4)
                }
            }
            subrecords = readPayload()
        }

        return Tes4GenericRecord(
            header =
                Tes4RecordHeader(
                    signature = signature,
                    dataSize = dataSize,
                    flags = flags,
                    formId = formId,
                    versionControlInfo = versionControl,
                ),
            subrecords = subrecords,
        )
    }

    /**
     * Parse subrecords from an uncompressed TES4 record data block. TES4 subrecords have:
     * - 4 bytes signature
     * - 2 bytes subSize
     * - subSize bytes of data If subSize > 0xFFFF, extended subrecord with 'XXXX' must appear to
     *   extend. We'll handle that here.
     */
    private fun parseTes4Subrecords(data: ByteArray): List<Tes4Subrecord> {
        val list = mutableListOf<Tes4Subrecord>()
        var offset = 0
        while (offset + 6 <= data.size) {
            val subSig = data.decodeAscii(offset, 4)
            require(subSig.drop(1).all { it in 'A'..'Z' || it in '0'..'9' || it == '_' }) {
                "Invalid subrecord signature: $subSig"
            }
            val subSizeLE = data.readUShortLE(offset + 4) // 2 bytes
            offset += 6

            // Extended subrecord check
            // If subSig == "XXXX", the next 4 bytes is an extended size, then the subrecord that
            // follows uses that size
            if (subSig == "XXXX") {
                // read 4 bytes -> extended size
                if (offset + 4 > data.size) break
                val extendedSize = data.readIntLE(offset)
                offset += 4
                // now next 4 bytes is the real subSig
                if (offset + 6 > data.size) break
                val realSig = data.decodeAscii(offset, 4)
                val realSubSizeLE = data.readUShortLE(offset + 4)
                offset += 6
                val realSize =
                    (extendedSize.toLong() and 0xFFFFFFFFL) + (realSubSizeLE.toLong() and 0xFFFF)
                if (realSize > data.size - offset) break
                val subData = data.copyOfRange(offset, (offset + realSize).toInt())
                offset += realSize.toInt()

                list.add(Tes4Subrecord(realSig, subData))
            } else {
                val subSize = subSizeLE.toInt() and 0xFFFF
                if (offset + subSize > data.size) break
                val subData = data.copyOfRange(offset, offset + subSize)
                offset += subSize
                list.add(Tes4Subrecord(subSig, subData))
            }
        }
        return list
    }

    /**
     * Attempt to detect if the ESL "light" plugin bit is set in the TES4 header flags. In
     * FO4/Skyrim SE, that bit can vary. Often modding tools track it. Some references say it's
     * 0x00000200 or a higher bit. We check the known common ones.
     */
    private fun detectEslFlag(flags: Int): Boolean {
        // One widely documented approach is to check for bit 0x00000200 or 0x200 for ESL.
        // In practice, xEdit checks the presence of "ESL" in the file extension OR that bit in
        // memory.
        // We'll do a broad check for known or rumored bits (0x200, 0x800).
        val likelyBits = listOf(0x00000200, 0x00080000, 0x20000000)
        return likelyBits.any { (flags and it) != 0 }
    }

    /**
     * Inspect the subrecords of the 'TES4' record to guess which game. We'll read 'HEDR' for a
     * version float that can hint if it's Oblivion, FO3, FNV, Skyrim, FO4, etc.
     *
     * This is a best-effort approach; for real production code, you might cross-check additional
     * fields, or let the user specify the game. Also note FO76, Starfield can have new values.
     */
    private fun guessTes4GameType(tes4Header: Tes4GenericRecord): GameType {
        // If there's an HEDR subrecord with at least 12 bytes, the first 4 bytes are a float
        // version.
        // For Oblivion, typical version is ~ 1.0 or 0.8something
        // For FO3/NV, maybe 1.32... or 0.94
        // For Skyrim, typically 0.94
        // FO4 can be 0.95, SSE can show 1.7, etc. This is all heuristic.

        val hedrSub = tes4Header.subrecords.find { it.signature == "HEDR" && it.data.size >= 12 }
        if (hedrSub != null) {
            val verFloat = java.lang.Float.intBitsToFloat(hedrSub.data.readIntLE(0))

            // val numRecords = hedrSub.data.readIntLE(4)
            // val nextObjId = hedrSub.data.readIntLE(8)
            // We'll just interpret verFloat
            return when {
                //                verFloat >= 1.5f -> GameType.STARFIELD_OR_NEWER // SSE or FO4 or
                // FO76 or Starfield
                //                verFloat >= 1.3f -> GameType.FALLOUT_3_OR_NV
                //                verFloat >= 1.0f -> GameType.OBLIVION
                verFloat == 0.94f -> GameType.FALLOUT_3
                verFloat == 0.95f -> GameType.FALLOUT_4
                verFloat == 0.96f -> GameType.STARFIELD
                verFloat == 1.0f -> GameType.OBLIVION
                verFloat == 1.32f -> GameType.FALLOUT_NV
                verFloat == 1.34f -> GameType.FALLOUT_NV
                verFloat == 1.7f -> GameType.SKYRIM
                verFloat == 1.71f -> GameType.SKYRIM
                else -> error("Unknown version float: $verFloat")
            }
        }

        error("No HEDR")
    }

    // -------------------------------------------------------------
    //  Data Models
    // -------------------------------------------------------------

    /**
     * Represents a loaded plugin file. Could be a Morrowind file (TES3) or a TES4-based file
     * (Oblivion -> Starfield).
     */
    data class BethesdaPlugin(
        val format: PluginFormat,
        val gameType: GameType,
        val filePath: String,
        // Common flags for TES4-based
        val isEsm: Boolean = false,
        val isLight: Boolean = false,
        val isLocalized: Boolean = false,
        // Morrowind structure if TES3
        val morrowindRecords: List<MorrowindRecord> = emptyList(),
        // TES4-based structure if TES4
        val tes4Records: List<Tes4Record> = emptyList(),
    )

    // ------------------- TES4 data classes ------------------------

    /** Sealed supertype for any TES4 record-like (generic record or group) */
    sealed interface Tes4Record

    /**
     * A normal data record in TES4-based files. E.g. NPC_, CELL, ARMO, etc. The first record in
     * every TES4-based file is typically "TES4" with subrecords describing the plugin header.
     */
    data class Tes4GenericRecord(
        val header: Tes4RecordHeader,
        val subrecords: List<Tes4Subrecord>,
    ) : Tes4Record

    /**
     * A "GRUP" record that contains child records. This is how Beth organizes data by type, world,
     * cell, etc.
     */
    data class Tes4GroupRecord(val header: GroupHeader, val children: List<Tes4Record>) : Tes4Record

    /**
     * TES4 record header (20 or 24 bytes). We unify them; if it's truly Oblivion, the last 4 may be
     * zero or an unused field.
     */
    data class Tes4RecordHeader(
        val signature: String,
        val dataSize: Int,
        val flags: Int,
        val formId: Int,
        val versionControlInfo: Int,
    )

    data class Tes4Subrecord(val signature: String, val data: ByteArray)

    /**
     * Group header for GRUP records (24 bytes in FO3+). In Oblivion, official doc says 20 bytes,
     * but we'll parse 24 and store the last 4 in [unknown2].
     */
    data class GroupHeader(
        val signature: String, // "GRUP"
        val groupSize: Int,
        val label: Int, // could be 4CC or FormID
        val groupType: Int, // 0..10 etc.
        val timeStamp: Short,
        val unknown: Short,
        val unknown2: Int,
    )
}
