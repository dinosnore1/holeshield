package com.dino.holeshield

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * In-app updater for the desktop app. It reads the release manifest, downloads
 * the installer for this platform and checks its SHA-256 before anything is
 * installed. The installer then runs from a small helper that waits for this
 * process to exit, installs the update and starts the app again.
 */
class Updater(dataDir: File) {

    enum class Phase {
        IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, READY,
        INSTALLING, FAILED, UNSUPPORTED
    }

    class Release(
        version: String?,
        notes: String?,
        key: String?,
        name: String?,
        url: String?,
        sha256: String?,
        size: Long,
    ) {
        @JvmField val version: String = version ?: ""
        @JvmField val notes: String = notes ?: ""
        @JvmField val key: String = key ?: ""
        @JvmField val name: String = name ?: ""
        @JvmField val url: String = url ?: ""
        @JvmField val sha256: String = sha256 ?: ""
        @JvmField val size: Long = size
    }

    private val dir: File = File(dataDir, "updates")
    private val work: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        val thread = Thread(runnable, "hs-updater")
        thread.isDaemon = true
        thread
    }

    @Volatile
    private var listener: Runnable? = null

    @Volatile
    private var phaseValue: Phase = Phase.IDLE

    @Volatile
    private var messageValue: String = "Compares this version with the latest release."

    @Volatile
    private var releaseValue: Release? = null

    @Volatile
    private var doneValue: Long = 0

    @Volatile
    private var totalValue: Long = 0

    @Volatile
    private var checkedAtValue: Long = 0

    @Volatile
    private var installer: File? = null

    fun setListener(value: Runnable?) {
        listener = value
    }

    fun phase(): Phase = phaseValue

    fun message(): String = messageValue

    fun version(): String = releaseValue?.version ?: ""

    fun notes(): String = releaseValue?.notes ?: ""

    fun assetName(): String = releaseValue?.name ?: ""

    fun size(): Long = releaseValue?.size ?: 0L

    fun hasRelease(): Boolean = releaseValue != null

    fun done(): Long = doneValue

    fun total(): Long = totalValue

    /** When the last manifest check settled, or 0 before the first one. */
    fun checkedAt(): Long = checkedAtValue

    /** Reads the manifest and reports whether a newer installer is published for this platform. */
    fun check() {
        if (busy()) return
        set(Phase.CHECKING, "Checking the release manifest…")
        work.execute {
            try {
                val key = assetKey(
                    System.getProperty("os.name"),
                    File("/usr/bin/dpkg").isFile, File("/usr/bin/rpm").isFile,
                )
                val found = parse(fetchText(MANIFEST_URL), key)
                releaseValue = found
                if (compareVersions(found.version, DesktopApp.VERSION) <= 0) {
                    finish(
                        Phase.CURRENT,
                        "Hole Shield ${DesktopApp.VERSION} is the latest release.",
                    )
                } else if (key.isEmpty()) {
                    finish(
                        Phase.UNSUPPORTED,
                        "No supported installer for this system. " +
                            "Its package manager is not recognised.",
                    )
                } else if (found.url.isEmpty() || found.sha256.isEmpty()) {
                    finish(
                        Phase.UNSUPPORTED,
                        "Version ${found.version} has no published installer " +
                            "for this system yet.",
                    )
                } else {
                    finish(Phase.AVAILABLE, "Version ${found.version} can be installed here.")
                }
            } catch (e: Exception) {
                finish(Phase.FAILED, failure(e, "Could not check for updates"))
            }
        }
    }

    /** Downloads the installer found by [check] and verifies it. */
    fun prepare() {
        val wanted = releaseValue
        if (busy() || wanted == null || wanted.url.isEmpty()) return
        work.execute {
            try {
                download(wanted)
            } catch (e: Exception) {
                installer = null
                set(Phase.FAILED, failure(e, "The update could not be downloaded"))
            }
        }
    }

    /**
     * Starts the platform helper. The caller quits the app afterwards so the
     * helper can install the update while nothing holds the installed files.
     */
    fun startInstaller(): Boolean {
        val file = installer
        if (phaseValue != Phase.READY || file == null || !file.isFile) return false
        return try {
            val pid = ProcessHandle.current().pid()
            val command = ProcessHandle.current().info().command().orElse("")
            val log = File(dir, "update.log")
            val builder: ProcessBuilder = if (AppDirs.isMac()) {
                val script = write("install-update.sh", macScript(pid, file, bundleOf(command), log))
                ProcessBuilder("/bin/sh", script.absolutePath)
            } else if (AppDirs.isWindows()) {
                val script = write("install-update.ps1", windowsScript(pid, file, command, log))
                ProcessBuilder(
                    "powershell.exe", "-NoProfile",
                    "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden",
                    "-File", script.absolutePath,
                )
            } else {
                val kind = if (file.name.endsWith(".rpm")) "rpm" else "deb"
                val script = write(
                    "install-update.sh",
                    linuxScript(pid, file, kind, SystemIntegration.launchCommand(), log),
                )
                ProcessBuilder("/bin/sh", script.absolutePath)
            }
            builder.redirectErrorStream(true)
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
            builder.start()
            set(Phase.INSTALLING, "Installing version ${version()}…")
            true
        } catch (e: Exception) {
            set(Phase.FAILED, failure(e, "The installer could not be started"))
            false
        }
    }

    // ------------------------------------------------------------ internals

    @Throws(Exception::class)
    private fun download(wanted: Release) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No storage for the download")
        val target = File(dir, wanted.name)
        val part = File(dir, wanted.name + ".part")
        if (target.isFile && matches(wanted.sha256, sha256Hex(target))) {
            installer = target
            set(Phase.READY, "Version ${wanted.version} is verified and ready to install.")
            return
        }
        val old = dir.listFiles()
        if (old != null) {
            for (file in old) {
                if (file != target && file != File(dir, "update.log")) {
                    file.delete()
                }
            }
        }
        val connection = open(wanted.url)
        try {
            val code = connection.responseCode
            if (code != 200) throw IOException("Download server returned HTTP $code")
            totalValue = if (wanted.size > 0) wanted.size else connection.contentLengthLong
            doneValue = 0
            set(Phase.DOWNLOADING, "Downloading version ${wanted.version}…")
            connection.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastPost = 0L
                    var n = input.read(buf)
                    while (n > 0) {
                        out.write(buf, 0, n)
                        doneValue += n
                        val now = System.currentTimeMillis()
                        if (now - lastPost > 100) {
                            lastPost = now
                            notifyListener()
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (wanted.size > 0 && doneValue != wanted.size) {
            part.delete()
            throw IOException("The download was incomplete")
        }
        set(Phase.VERIFYING, "Checking the download…")
        if (!matches(wanted.sha256, sha256Hex(part))) {
            part.delete()
            throw IOException(
                "The download did not match the published checksum. Nothing was installed.",
            )
        }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        installer = target
        set(Phase.READY, "Version ${wanted.version} is verified and ready to install.")
    }

    @Throws(IOException::class)
    private fun write(name: String, text: String): File {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No storage for the installer")
        val file = File(dir, name)
        Files.write(file.toPath(), text.toByteArray(StandardCharsets.UTF_8))
        file.setExecutable(true)
        return file
    }

    private fun busy(): Boolean = when (phaseValue) {
        Phase.CHECKING,
        Phase.DOWNLOADING,
        Phase.VERIFYING,
        Phase.INSTALLING,
        -> true
        else -> false
    }

    /** Settles a check, stamping the time the manifest was last read. */
    private fun finish(next: Phase, text: String) {
        checkedAtValue = System.currentTimeMillis()
        set(next, text)
    }

    private fun set(next: Phase, text: String) {
        phaseValue = next
        messageValue = text
        notifyListener()
    }

    private fun notifyListener() {
        listener?.run()
    }

    companion object {
        const val MANIFEST_URL = "https://dinosnore1.github.io/holeshield/latest.json"

        /** Picks the installer key for this platform, or an empty string when none applies. */
        @JvmStatic
        fun assetKey(osName: String?, hasDpkg: Boolean, hasRpm: Boolean): String {
            val os = (osName ?: "").lowercase(Locale.ROOT)
            if (os.contains("mac")) return "macos-pkg"
            if (os.contains("win")) return "windows-msi"
            if (os.contains("linux")) return if (hasDpkg) "linux-deb" else if (hasRpm) "linux-rpm" else ""
            return ""
        }

        @JvmStatic
        fun parse(manifest: String?, key: String?): Release {
            val root = Json.parseObject(manifest)
            if (root.isEmpty()) {
                throw IllegalStateException("The update manifest could not be read")
            }
            val desktop = map(root["desktop"])
            val version = text(desktop["version"])
            if (version.isEmpty()) {
                throw IllegalStateException("The update manifest has no desktop release")
            }
            val asset = map(map(desktop["assets"])[key])
            return Release(
                version, text(desktop["notes"]), key,
                safeName(text(asset["name"])), text(asset["url"]),
                text(asset["sha256"]), number(asset["size"]),
            )
        }

        /** Compares dotted numeric versions such as 2.3.5 and 2.10.0. */
        @JvmStatic
        fun compareVersions(a: String?, b: String?): Int {
            val left = (a ?: "").split('.')
            val right = (b ?: "").split('.')
            val count = maxOf(left.size, right.size)
            for (i in 0 until count) {
                val x = if (i < left.size) numberAt(left[i]) else 0L
                val y = if (i < right.size) numberAt(right[i]) else 0L
                if (x != y) return if (x < y) -1 else 1
            }
            return 0
        }

        /**
         * Keeps a manifest file name to a plain basename so it can never escape
         * the download folder or break the quoting of an install script.
         */
        @JvmStatic
        fun safeName(name: String?): String {
            if (name == null) return ""
            val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
            val base = if (slash >= 0) name.substring(slash + 1) else name
            val out = StringBuilder(base.length)
            for (i in base.indices) {
                val c = base[i]
                val plain = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                    c == '.' || c == '-' || c == '_' || c == '+'
                out.append(if (plain) c else '-')
            }
            val clean = out.toString()
            return if (clean == "." || clean == "..") "" else clean
        }

        @JvmStatic
        fun matches(expected: String?, actual: String?): Boolean =
            !expected.isNullOrEmpty() && actual != null &&
                expected.trim().equals(actual.trim(), ignoreCase = true)

        @JvmStatic
        @Throws(IOException::class)
        fun sha256Hex(file: File): String {
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(file).use { input ->
                    val buf = ByteArray(64 * 1024)
                    var n = input.read(buf)
                    while (n > 0) {
                        digest.update(buf, 0, n)
                        n = input.read(buf)
                    }
                    val hex = StringBuilder(64)
                    for (b in digest.digest()) {
                        hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                        hex.append(Character.forDigit(b.toInt() and 0xF, 16))
                    }
                    return hex.toString()
                }
            } catch (e: java.security.NoSuchAlgorithmException) {
                throw IOException(e)
            }
        }

        // ------------------------------------------------------------ helper scripts

        @JvmStatic
        fun macScript(pid: Long, pkg: File, bundle: String?, log: File): String {
            val dollar = '$'
            return "#!/bin/sh\n" +
                "PKG=" + shQuote(pkg.absolutePath) + "\n" +
                "APP=" + shQuote(bundle ?: "") + "\n" +
                "LOG=" + shQuote(log.absolutePath) + "\n" +
                "while kill -0 $pid 2>/dev/null; do sleep 0.5; done\n" +
                "echo \"installing ${dollar}PKG\" >> \"${dollar}LOG\"\n" +
                "/usr/bin/osascript -e \"do shell script \\\"/usr/sbin/installer -pkg '${dollar}PKG' -target /\\\"\"" +
                " with administrator privileges\" >> \"${dollar}LOG\" 2>&1\n" +
                "echo \"installer exit ${dollar}?\" >> \"${dollar}LOG\"\n" +
                "/usr/bin/open \"${dollar}APP\"\n" +
                "rm -f \"${dollar}0\"\n"
        }

        @JvmStatic
        fun windowsScript(pid: Long, msi: File, exe: String?, log: File): String {
            val dollar = '$'
            return "${dollar}appPid = $pid\n" +
                "${dollar}msi = " + psQuote(msi.absolutePath) + "\n" +
                "${dollar}exe = " + psQuote(exe ?: "") + "\n" +
                "${dollar}log = " + psQuote(log.absolutePath) + "\n" +
                "while (Get-Process -Id ${dollar}appPid -ErrorAction SilentlyContinue) {" +
                " Start-Sleep -Milliseconds 500 }\n" +
                "Add-Content -Path ${dollar}log -Value ('installing ' + ${dollar}msi)\n" +
                "${dollar}p = Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/i', ('\"' + ${dollar}msi + '\"'), '/passive')" +
                " -Verb RunAs -PassThru -Wait\n" +
                "Add-Content -Path ${dollar}log -Value ('msiexec exit ' + ${dollar}p.ExitCode)\n" +
                "if (${dollar}exe -and (Test-Path -LiteralPath ${dollar}exe)) { Start-Process -FilePath ${dollar}exe }\n" +
                "Remove-Item -LiteralPath ${dollar}MyInvocation.MyCommand.Path -Force\n"
        }

        @JvmStatic
        fun linuxScript(pid: Long, pkg: File, kind: String?, relaunch: String?, log: File): String {
            val dollar = '$'
            val install = if (kind == "rpm") {
                "pkexec rpm -U --replacepkgs \"${dollar}PKG\""
            } else {
                "pkexec apt-get install -y \"${dollar}PKG\""
            }
            return "#!/bin/sh\n" +
                "PKG=" + shQuote(pkg.absolutePath) + "\n" +
                "LOG=" + shQuote(log.absolutePath) + "\n" +
                "while kill -0 $pid 2>/dev/null; do sleep 0.5; done\n" +
                "echo \"installing ${dollar}PKG\" >> \"${dollar}LOG\"\n" +
                install + " >> \"${dollar}LOG\" 2>&1\n" +
                "echo \"installer exit ${dollar}?\" >> \"${dollar}LOG\"\n" +
                "nohup ${relaunch ?: ""} >/dev/null 2>&1 &\n" +
                "rm -f \"${dollar}0\"\n"
        }

        @Throws(IOException::class)
        private fun fetchText(address: String): String {
            val connection = open(address)
            try {
                val code = connection.responseCode
                if (code != 200) throw IOException("Update server returned HTTP $code")
                connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var n = input.read(buf)
                    while (n > 0) {
                        out.write(buf, 0, n)
                        if (out.size() > 128 * 1024) {
                            throw IOException("Update manifest is too large")
                        }
                        n = input.read(buf)
                    }
                    return String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            } finally {
                connection.disconnect()
            }
        }

        @Throws(IOException::class)
        private fun open(address: String): HttpURLConnection {
            val connection = URL(address).openConnection() as HttpURLConnection
            connection.connectTimeout = 10000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty(
                "Accept", "application/json, application/octet-stream",
            )
            connection.setRequestProperty(
                "User-Agent", "Hole-Shield-Desktop/" + DesktopApp.VERSION,
            )
            return connection
        }

        private fun bundleOf(command: String?): String {
            val text = command ?: ""
            val at = text.indexOf(".app/Contents/MacOS/")
            return if (at > 0) text.substring(0, at + 4) else "/Applications/Hole Shield.app"
        }

        private fun shQuote(value: String?): String =
            "'" + (value ?: "").replace("'", "'\\''") + "'"

        private fun psQuote(value: String?): String =
            "'" + (value ?: "").replace("'", "''") + "'"

        private fun failure(e: Exception, fallback: String): String {
            val text = e.message
            return if (text.isNullOrEmpty()) fallback else text
        }

        @Suppress("UNCHECKED_CAST")
        private fun map(value: Any?): MutableMap<String, Any?> {
            return value as? MutableMap<String, Any?> ?: Collections.emptyMap()
        }

        private fun text(value: Any?): String = value?.toString() ?: ""

        private fun number(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

        private fun numberAt(part: String): Long {
            var end = 0
            while (end < part.length && part[end].isDigit()) end++
            if (end == 0) return 0
            return try {
                part.substring(0, end).toLong()
            } catch (e: NumberFormatException) {
                0
            }
        }
    }
}
