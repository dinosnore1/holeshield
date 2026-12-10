package com.dino.holeshield

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.file.Files

/** Resolves the per-user data directory and enforces a single running copy. */
object AppDirs {

    private var dataDirState: File? = null
    private var lock: FileLock? = null
    private var lockFile: RandomAccessFile? = null

    @JvmStatic
    @Synchronized
    fun dataDir(): File {
        dataDirState?.let { return it }
        val override = System.getenv("HOLESH_DESKTOP_HOME")
        if (!override.isNullOrBlank()) {
            val dir = File(override.trim())
            dir.mkdirs()
            dataDirState = dir
            return dir
        }
        val os = System.getProperty("os.name", "").lowercase()
        val home = userHome()
        val base: File = when {
            os.contains("mac") ->
                File(home, "Library/Application Support/Hole Shield")
            os.contains("win") -> {
                val appData = System.getenv("APPDATA")
                if (appData.isNullOrEmpty()) {
                    File(home, "AppData/Roaming/Hole Shield")
                } else {
                    File(appData, "Hole Shield")
                }
            }
            else -> {
                val xdg = System.getenv("XDG_CONFIG_HOME")
                if (xdg.isNullOrEmpty()) File(home, ".config/holeshield") else File(xdg, "holeshield")
            }
        }
        base.mkdirs()
        dataDirState = base
        return base
    }

    @JvmStatic
    @Synchronized
    fun setDataDir(dir: File?) {
        if (dir == null) return
        dir.mkdirs()
        dataDirState = dir
    }

    private fun userHome(): String {
        val home = System.getProperty("user.home", ".")
        val sudoUser = System.getenv("SUDO_USER")
        if (!sudoUser.isNullOrEmpty() && sudoUser != "root") {
            val os = System.getProperty("os.name", "").lowercase()
            val candidate = if (os.contains("mac")) {
                File("/Users", sudoUser)
            } else {
                File("/home", sudoUser)
            }
            if (candidate.isDirectory) return candidate.absolutePath
        }
        return home
    }

    @JvmStatic
    fun file(name: String): File = File(dataDir(), name)

    /**
     * Returns true when this process owns the instance lock. When another copy
     * is already running the caller can open the dashboard and exit.
     */
    @JvmStatic
    @Synchronized
    fun acquireLock(): Boolean {
        if (lock != null) return true
        return try {
            val path = file(".instance.lock").toPath()
            val opened = RandomAccessFile(path.toFile(), "rw")
            lockFile = opened
            val channel = opened.channel
            val acquired = channel.tryLock()
            lock = acquired
            acquired != null
        } catch (e: Exception) {
            true
        }
    }

    @JvmStatic
    @Synchronized
    fun releaseLock() {
        try {
            lock?.release()
        } catch (ignored: Exception) {
        }
        try {
            lockFile?.close()
        } catch (ignored: Exception) {
        }
        lock = null
        lockFile = null
    }

    @JvmStatic
    fun open(file: File) {
        try {
            val os = System.getProperty("os.name", "").lowercase()
            if (os.contains("mac")) {
                ProcessBuilder("open", file.absolutePath).start()
            } else if (os.contains("win")) {
                ProcessBuilder("explorer", file.absolutePath).start()
            } else {
                ProcessBuilder("xdg-open", file.absolutePath).start()
            }
        } catch (ignored: Exception) {
        }
    }

    @JvmStatic
    fun browse(url: String) {
        try {
            val os = System.getProperty("os.name", "").lowercase()
            if (os.contains("mac")) {
                ProcessBuilder("open", url).start()
            } else if (os.contains("win")) {
                ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
            } else {
                ProcessBuilder("xdg-open", url).start()
            }
        } catch (ignored: Exception) {
        }
    }

    @JvmStatic
    fun lanAddress(): String {
        try {
            val all = java.net.NetworkInterface.getNetworkInterfaces()
            while (all.hasMoreElements()) {
                val nic = all.nextElement()
                if (!nic.isUp || nic.isLoopback || nic.isVirtual) continue
                val addresses = nic.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is java.net.Inet4Address &&
                        !address.isLoopbackAddress && !address.isLinkLocalAddress
                    ) {
                        return address.hostAddress ?: continue
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return "127.0.0.1"
    }

    @JvmStatic
    fun hostName(): String {
        var name = System.getenv("HOSTNAME")
        if (name.isNullOrEmpty()) {
            name = System.getProperty("user.name", "computer")
        }
        return name ?: "computer"
    }

    @JvmStatic
    fun isMac(): Boolean = System.getProperty("os.name", "").lowercase().contains("mac")

    @JvmStatic
    fun isWindows(): Boolean = System.getProperty("os.name", "").lowercase().contains("win")

    @JvmStatic
    fun isLinux(): Boolean = System.getProperty("os.name", "").lowercase().contains("linux")

    @JvmStatic
    fun ensureDir(dir: File) {
        try {
            Files.createDirectories(dir.toPath())
        } catch (ignored: Exception) {
        }
    }
}
