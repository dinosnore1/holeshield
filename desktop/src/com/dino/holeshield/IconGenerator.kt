package com.dino.holeshield

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO

/** Copies the shared master icon used by the desktop installers. */
class IconGenerator {
    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun main(args: Array<String>) {
            val out = File(if (args.isNotEmpty()) args[0] else "icon.png")
            val input = IconGenerator::class.java.getResourceAsStream("/icon-master.png")
                ?: throw IllegalStateException(
                    "icon-master.png is missing from the build resources",
                )
            input.use { stream ->
                out.parentFile?.mkdirs()
                Files.copy(stream, out.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            val check = ImageIO.read(out)
            if (check == null || check.width != check.height) {
                throw IllegalStateException("icon-master.png is not a square image")
            }
            println("wrote ${out.absolutePath} (${check.width}px)")
        }
    }
}
