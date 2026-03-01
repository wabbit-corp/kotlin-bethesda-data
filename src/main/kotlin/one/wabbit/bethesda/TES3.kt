package one.wabbit.bethesda

import java.io.RandomAccessFile
import one.wabbit.bethesda.BethesdaPluginParser.BethesdaPlugin

// ------------------- Morrowind data classes -------------------

/**
 * A single Morrowind record (flat structure). Example: name="TES3", dataSize=320, headerValue=0,
 * flags=0x20000, subrecords=...
 */
data class MorrowindRecord(
    val name: String,
    val dataSize: Int,
    val headerValue: Int,
    val flags: Int,
    val subrecords: List<MorrowindSubrecord>,
)

data class MorrowindSubrecord(val name: String, val data: ByteArray)

object TES3 {
    // -------------------------------------------------------------
    //  Morrowind (TES3) Parsing
    // -------------------------------------------------------------

    /**
     * Parse a Morrowind plugin/ESM file (signature = TES3). Morrowind's format is simpler: a flat
     * list of records, each with:
     * - 4-byte name (ASCII)
     * - 4-byte size (little-endian)
     * - 4-byte "header" or flags? (commonly zero or special bits)
     * - 4-byte record flags (like deleted/blocked)
     * - Then that many bytes of subrecord data.
     */
    internal fun parseMorrowind(raf: RandomAccessFile, path: String): BethesdaPlugin {
        val records = mutableListOf<MorrowindRecord>()
        var filePos = raf.filePointer
        val fileSize = raf.length()

        var tes3Header: MorrowindRecord? = null
        while (filePos < fileSize) {
            // Each record starts with 16 bytes of header in Morrowind
            if (filePos + 16 > fileSize) break // incomplete record at EOF

            val nameBytes = ByteArray(4)
            if (!raf.tryReadFully(nameBytes)) break
            val name = nameBytes.decodeToString()
            val dataSize = raf.readIntLE() // full size of subrecord area
            val unknownOrFlags = raf.readIntLE() // some doc calls this "header" or "unknown"
            val recordFlags = raf.readIntLE()

            // println("parseMorrowind: filePointer=$filePos, name=$name, dataSize=$dataSize,
            // unknownOrFlags=$unknownOrFlags, recordFlags=$recordFlags")

            val startOfData = raf.filePointer
            // read the entire record data
            val recordData = ByteArray(dataSize)
            if (!raf.tryReadFully(recordData)) {
                // truncated?
                break
            }

            // parse subrecords from that data
            val subrecords = parseMorrowindSubrecords(recordData)
            val mwRec =
                MorrowindRecord(
                    name = name,
                    dataSize = dataSize,
                    headerValue = unknownOrFlags,
                    flags = recordFlags,
                    subrecords = subrecords,
                )

            records.add(mwRec)

            if (name == "TES3") {
                tes3Header = mwRec
            }

            filePos = raf.filePointer
        }

        // Build final plugin object
        return BethesdaPlugin(
            format = PluginFormat.MORROWIND_TES3,
            gameType = guessMorrowindGameType(tes3Header),
            filePath = path,
            morrowindRecords = records,
            tes4Records = emptyList(),
        )
    }

    /**
     * Parse Morrowind subrecords from a chunk of recordData. Each subrecord:
     * - 4 bytes subrecord name
     * - 4 bytes subrecord data size
     * - 'size' bytes of subrecord data
     */
    private fun parseMorrowindSubrecords(recordData: ByteArray): List<MorrowindSubrecord> {
        val subs = mutableListOf<MorrowindSubrecord>()
        var offset = 0
        while (offset + 8 <= recordData.size) {
            val subName = recordData.decodeAscii(offset, 4)
            val subSize = recordData.readIntLE(offset + 4)
            offset += 8
            if (offset + subSize > recordData.size) break

            val subData = recordData.copyOfRange(offset, offset + subSize)
            offset += subSize
            subs.add(MorrowindSubrecord(subName, subData))
        }
        return subs
    }

    /**
     * Guess which "game type" the Morrowind file is for. Possibly "Morrowind", "Tribunal" or
     * "Bloodmoon" but from the standpoint of format, they're all the same. We'll just say MORROWIND
     * base.
     *
     * Some modders parse the HEDR subrecord in 'TES3' record to detect version. We can do so if we
     * want.
     */
    private fun guessMorrowindGameType(tes3Record: MorrowindRecord?): GameType {
        // Morrowind + expansions are identical format. We'll just return MORROWIND.
        return GameType.MORROWIND
    }
}
