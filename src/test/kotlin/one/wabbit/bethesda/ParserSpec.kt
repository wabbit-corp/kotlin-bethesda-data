package one.wabbit.bethesda

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Ignore
import kotlin.test.Test

fun <R> scoped(block: () -> R): R {
    // We buffer the output to avoid cluttering the console
    val originalOut = System.out
    val originalErr = System.err

    // Redirect output to a buffer
    val buffer = ByteArrayOutputStream()
    System.setOut(PrintStream(buffer))
    System.setErr(PrintStream(buffer))

    try {
        return block()
    } catch (e: Throwable) {
        originalOut.write(buffer.toByteArray())
        throw e
    } finally {
        System.setOut(originalOut)
        System.setErr(originalErr)
    }
}

class ParserSpec {
    @OptIn(ExperimentalStdlibApi::class)
    fun dump(record: MorrowindRecord, out: PrintStream, depth: Int = 0) {
        val indent = "  ".repeat(depth)
        out.println("$indent<${record.name} size=${record.dataSize} flags=${record.flags}>")
        for (subrec in record.subrecords) {
            out.println("$indent  <${subrec.name} size=${subrec.data.size}>")
            // base32 data
            val base32 = subrec.data.toHexString()
            out.println("$indent    $base32")
            out.println("$indent  </${subrec.name}>")
        }
        out.println("$indent</${record.name}>")
    }

    @OptIn(ExperimentalStdlibApi::class)
    fun dump(record: BethesdaPluginParser.Tes4Record, out: PrintStream, depth: Int = 0) {
        val indent = "  ".repeat(depth)
        when (record) {
            is BethesdaPluginParser.Tes4GenericRecord -> {
                out.println("$indent<${record.header.signature}>")
                for (subrec in record.subrecords) {
                    out.println("$indent  <${subrec.signature} size=${subrec.data.size}>")
                    // base32 data
                    val base32 = subrec.data.toHexString()
                    out.println("$indent    $base32")
                    out.println("$indent  </${subrec.signature}>")
                }
                out.println("$indent</${record.header.signature}>")
            }
            is BethesdaPluginParser.Tes4GroupRecord -> {
                out.println("$indent<${record.header.groupType} size=${record.children.size}>")
                for (child in record.children) {
                    dump(child, out, depth + 1)
                }
                out.println("$indent</${record.header.groupType}>")
            }
        }
    }

    fun dump(plugin: BethesdaPluginParser.BethesdaPlugin, out: PrintStream) {
        when (plugin.format) {
            PluginFormat.MORROWIND_TES3 -> {
                out.println(
                    "<TES3 isEsm=${plugin.isEsm} isLight=${plugin.isLight} isLocalized=${plugin.isLocalized}>"
                )
                for (record in plugin.morrowindRecords) {
                    dump(record, out, 1)
                }
                out.println("</TES3>")
            }
            PluginFormat.TES4 -> {
                out.println(
                    "<TES4 isEsm=${plugin.isEsm} isLight=${plugin.isLight} isLocalized=${plugin.isLocalized}>"
                )
                for (record in plugin.tes4Records) {
                    dump(record, out, 1)
                }
                out.println("</TES4>")
            }
        }
    }

    @Ignore
    @Test
    fun loadFiles() {
        val dataDir = File("../data-esp")
        require(dataDir.exists()) { "data-esp directory does not exist" }
        val subdirs =
            listOf(
                File(dataDir, "morrowind")
                // File(dataDir, "oblivion"),
                //            File(dataDir, "fallout3"),
                //            File(dataDir, "fallout-nv"),
                //            File(dataDir, "skyrim"),
                //            File(dataDir, "skyrim-se"),
                //            File(dataDir, "fallout4"),
                //            File(dataDir, "starfield"),
                //            File(dataDir, "oblivion-remastered"),
            )

        for (dir in subdirs) {
            if (dir.exists().not()) continue
            val files =
                dir.listFiles { file ->
                        file.extension.lowercase() == "esp" ||
                            file.extension.lowercase() == "esm" ||
                            file.extension.lowercase() == "esl"
                    }
                    ?.sortedBy { it.length() }

            if (files != null) {
                // files.shuffle()
                for (file in files) {
                    println("Testing $dir/${file.name}")
                    test(file.absolutePath)
                }
            } else {
                println("No .esp files found in ${dir.name}")
            }
        }
    }

    fun test(filePath: String) {
        val plugin = BethesdaPluginParser.parse(filePath)

        println("Parsed plugin: ${plugin.filePath}")
        println("  Format: ${plugin.format}")
        println("  Game:   ${plugin.gameType}")
        println(
            "  ESM?    ${plugin.isEsm}, Light? ${plugin.isLight}, Localized? ${plugin.isLocalized}"
        )

        if (plugin.format == PluginFormat.MORROWIND_TES3) {
            println("  Morrowind record count: ${plugin.morrowindRecords.size}")

            //            for (record in plugin.morrowindRecords) {
            //                println("   -> ${record.name} (${record.dataSize} bytes) with
            // ${record.subrecords.size} subrecords")
            //                for (subrec in record.subrecords) {
            //                    println("     -> ${subrec.name} (${subrec.data.size} bytes)")
            //                }
            //            }

            dump(plugin, System.out)
            throw RuntimeException("Morrowind plugin parsing not yet implemented")
        } else {
            println("  TES4 record count: ${plugin.tes4Records.size}")
            // If you want to explore structure:

            fun go(rec: BethesdaPluginParser.Tes4Record, indent: String = "") {
                when (rec) {
                    is BethesdaPluginParser.Tes4GenericRecord -> {
                        println(
                            "$indent -> Normal record ${rec.header.signature} with ${rec.subrecords.size} subrecords"
                        )
                        for (subrec in rec.subrecords) {
                            println("$indent   -> ${subrec.signature} (${subrec.data.size} bytes)")
                        }
                    }
                    is BethesdaPluginParser.Tes4GroupRecord -> {
                        println(
                            "$indent -> Group type ${rec.header.groupType} with ${rec.children.size} children"
                        )
                        for (child in rec.children) {
                            go(child, "$indent   ")
                        }
                    }
                }
            }

            for (record in plugin.tes4Records) {
                go(record)
            }
        }
    }
}
