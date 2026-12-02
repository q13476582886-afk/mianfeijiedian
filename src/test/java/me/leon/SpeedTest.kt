package me.leon

import me.leon.domain.LiteSpeed
import me.leon.domain.LiteSpeedConfig
import me.leon.support.*
import org.junit.jupiter.api.Test
import java.nio.charset.Charset

class SpeedTest {
    @Test
    fun exec() {
        if (!NODE_OK.toFile().exists()) {
            println("skip LiteSpeed benchmark: no filtered node list found")
            return
        }

        val executable =
            listOf("litespeed/lite", "litespeed/lite.exe")
                .map { it.toFile().absoluteFile }
                .firstOrNull { it.isFile }
        if (executable == null) {
            println("skip LiteSpeed benchmark: optional executable not found under litespeed/")
            return
        }

        val config = "litespeed/config.json".toFile().absoluteFile
        config.parentFile.mkdirs()
        config.writeBytes(LiteSpeedConfig(NODE_OK).toJson().toByteArray())
        val nodes = mutableMapOf<Int, String>()
        val oks = mutableListOf<Int>()

        val process =
            ProcessBuilder(
                executable.absolutePath,
                "--config",
                config.absolutePath,
                "--test",
                "Leon",
            ).start()

        process.errorStream.bufferedReader(Charset.defaultCharset()).use {
            it.forEachLine {
                if (it.length <=19) {
                    return@forEachLine
                }
                val message = it.substring(19)
                if (message.contains("json options: ")) {
                    return@forEachLine
                }
                runCatching {
                    val liteSpeed = message.fromJson<LiteSpeed>()
                    liteSpeed.servers?.forEach { nodes[it.id] = it.link }
                    liteSpeed.ping()?.run { oks.add(liteSpeed.id) }
                }.getOrElse {
                    println("$message ${it.stackTraceToString()}")
                }
            }
        }

        println("${oks.size} $oks ")
        NODE_OK.writeLine(nodes.filter { oks.contains(it.key) }.values.joinToString("\n"), false)
    }
}

const val INCREMENT = "█"
const val EMPTY = "*"

fun progress(cur: Int, max: Int, length: Int = 60, desc: String = "Progress") {
    require(max > 0)
    val p = cur * length / max
    print("\r$desc: [${INCREMENT.repeat(p)}${EMPTY.repeat(length - p)}]")
}
