package com.dino.holeshield

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Checks for, downloads, verifies and installs app updates inside the app.
 * Installation goes through PackageInstaller, so nothing opens a browser; the
 * system only asks the user to confirm the install on screen.
 */
object UpdateEngine {

    enum class Phase {
        IDLE, OFF, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, READY,
        NEEDS_PERMISSION, INSTALLING, INSTALLED, FAILED
    }

    fun interface Listener {
        fun onUpdateState()
    }

    const val ACTION_STATUS = "com.dino.holeshield.UPDATE_STATUS"

    private val MUTABLE: Int =
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    private const val PROMPT_TIMEOUT_MS = 120000L
    private val work: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val promptTimeout = Runnable {
        if (phase() == Phase.INSTALLING) {
            set(
                Phase.FAILED,
                "No install prompt or result arrived. Try again, and check that " +
                    "this device allows Hole Shield to install apps.",
            )
        }
    }

    @Volatile
    private var listener: Listener? = null

    @Volatile
    private var phaseValue: Phase = Phase.IDLE

    @Volatile
    private var messageValue: String = ""

    @Volatile
    private var releaseValue: UpdateChecker.Release? = null

    @Volatile
    private var doneValue: Long = 0

    @Volatile
    private var totalValue: Long = 0

    @JvmStatic
    fun setListener(value: Listener?) {
        listener = value
    }

    @JvmStatic
    fun phase(): Phase = phaseValue

    @JvmStatic
    fun message(): String = messageValue

    @JvmStatic
    fun release(): UpdateChecker.Release? = releaseValue

    @JvmStatic
    fun done(): Long = doneValue

    @JvmStatic
    fun total(): Long = totalValue

    @JvmStatic
    fun permissionGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 ||
            context.packageManager.canRequestPackageInstalls()

    @JvmStatic
    fun permissionIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName),
        )

    /** Reads the manifest and reports whether a newer release is published. */
    @JvmStatic
    fun check(context: Context) {
        val app = context.applicationContext
        val channel = Prefs.load(app).updateChannel
        if (channel == "off") {
            set(Phase.OFF, "Updates are turned off for this device.")
            return
        }
        set(Phase.CHECKING, "Checking for updates…")
        work.execute {
            try {
                val found = UpdateChecker.check(app, channel)
                releaseValue = found
                recordCheck(app)
                val installed = Device.versionCode(app)
                if (!UpdateChecker.isNewer(found, installed)) {
                    set(
                        Phase.CURRENT,
                        "Hole Shield ${Device.versionName(app)} is the latest " +
                            "${found.channel} release.",
                    )
                } else if (found.sha256.isEmpty() || found.apk.isEmpty()) {
                    set(
                        Phase.FAILED,
                        "Version ${found.version} has no published checksum, so it " +
                            "cannot be installed safely.",
                    )
                } else {
                    set(Phase.AVAILABLE, "Version ${found.version} is ready to install.")
                }
            } catch (e: Exception) {
                set(Phase.FAILED, failure(e, "Could not check for updates"))
            }
        }
    }

    /** Downloads, verifies and installs the release found by [check]. */
    @JvmStatic
    fun install(context: Context) {
        val app = context.applicationContext
        val wanted = releaseValue
        if (wanted == null || !UpdateChecker.isNewer(wanted, Device.versionCode(app))) {
            check(app)
            return
        }
        work.execute {
            try {
                var apk = cachedUpdate(app, wanted)
                if (apk == null) {
                    apk = download(app, wanted)
                    set(Phase.VERIFYING, "Checking the download…")
                    if (!UpdateVerifier.matches(wanted.sha256, UpdateVerifier.sha256Hex(apk))) {
                        apk.delete()
                        set(
                            Phase.FAILED,
                            "The download did not match the published checksum. " +
                                "Nothing was installed.",
                        )
                        return@execute
                    }
                    if (!isHoleShieldBuild(app, apk, wanted)) {
                        apk.delete()
                        set(
                            Phase.FAILED,
                            "The download is not a newer Hole Shield build. " +
                                "Nothing was installed.",
                        )
                        return@execute
                    }
                }
                val readyApk = apk
                set(Phase.READY, "Version ${wanted.version} verified.")
                startInstall(app, readyApk)
            } catch (e: Exception) {
                set(Phase.FAILED, failure(e, "The update could not be installed"))
            }
        }
    }

    /** Called by UpdateReceiver with the result of a PackageInstaller commit. */
    @JvmStatic
    fun onInstallStatus(context: Context?, intent: Intent?) {
        val status = intent!!.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val text = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        main.removeCallbacks(promptTimeout)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm: Intent? = intent.getParcelableExtra(Intent.EXTRA_INTENT)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context!!.startActivity(confirm)
                } catch (e: Exception) {
                    set(Phase.FAILED, "Could not show the install prompt.")
                    return
                }
            }
            set(Phase.INSTALLING, "Confirm the install on screen to finish.")
            main.postDelayed(promptTimeout, PROMPT_TIMEOUT_MS)
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            set(Phase.INSTALLED, "Hole Shield was updated.")
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            set(Phase.FAILED, "The install was cancelled. Nothing was changed.")
        } else {
            set(
                Phase.FAILED,
                if (text.isNullOrEmpty()) {
                    "The install did not finish (code $status)."
                } else {
                    "The install did not finish: $text"
                },
            )
        }
    }

    @Throws(IOException::class)
    private fun startInstall(app: Context, apk: File) {
        if (!permissionGranted(app)) {
            set(
                Phase.NEEDS_PERMISSION,
                "Allow Hole Shield to install apps, then return here.",
            )
            return
        }
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        )
        params.setAppPackageName(app.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                FileInputStream(apk).use { input ->
                    copy(input, out)
                    session.fsync(out)
                }
            }
            val status = Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS)
            val pending = PendingIntent.getBroadcast(
                app, id, status,
                PendingIntent.FLAG_UPDATE_CURRENT or MUTABLE,
            )
            session.commit(pending.intentSender)
        }
        set(Phase.INSTALLING, "Installing…")
    }

    @Throws(IOException::class)
    private fun download(app: Context, r: UpdateChecker.Release): File {
        val dir = File(app.cacheDir, "updates")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No storage for the download")
        val target = File(dir, "holeshield-${r.version}.apk")
        val part = File(dir, target.name + ".part")
        val old = dir.listFiles()
        if (old != null) {
            for (file in old) {
                if (file != target) file.delete()
            }
        }
        val c = URL(r.apk).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Hole-Shield-Updater")
        try {
            val code = c.responseCode
            if (code != 200) throw IOException("Download server returned HTTP $code")
            totalValue = if (r.size > 0) r.size else c.contentLengthLong
            doneValue = 0
            set(Phase.DOWNLOADING, "Downloading version ${r.version}…")
            c.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var lastPost = 0L
                    var n = input.read(buf)
                    while (n > 0) {
                        output.write(buf, 0, n)
                        doneValue += n
                        val now = System.currentTimeMillis()
                        if (now - lastPost > 100) {
                            lastPost = now
                            notifyListener()
                        }
                    }
                }
            }
            if (r.size > 0 && doneValue != r.size) {
                part.delete()
                throw IOException("The download was incomplete")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace the old download")
            }
            if (!part.renameTo(target)) throw IOException("Could not save the download")
            return target
        } finally {
            c.disconnect()
        }
    }

    /** A previously downloaded build, returned only if it still matches the manifest. */
    private fun cachedUpdate(app: Context, r: UpdateChecker.Release): File? {
        val apk = File(File(app.cacheDir, "updates"), "holeshield-${r.version}.apk")
        if (!apk.isFile) return null
        try {
            if (UpdateVerifier.matches(r.sha256, UpdateVerifier.sha256Hex(apk)) &&
                isHoleShieldBuild(app, apk, r)
            ) {
                return apk
            }
        } catch (ignored: Exception) {
            return null
        }
        return null
    }

    private fun isHoleShieldBuild(app: Context, apk: File, r: UpdateChecker.Release): Boolean {
        val info: PackageInfo? =
            app.packageManager.getPackageArchiveInfo(apk.path, 0)
        if (info == null || app.packageName != info.packageName) return false
        return info.versionCode > Device.versionCode(app) &&
            (r.versionCode == 0 || info.versionCode == r.versionCode)
    }

    private fun recordCheck(app: Context) {
        val prefs = Prefs.load(app)
        prefs.lastUpdateCheck = System.currentTimeMillis()
        prefs.save(app)
    }

    private fun failure(e: Exception, fallback: String): String {
        val text = e.message
        return if (text.isNullOrEmpty()) fallback else text
    }

    @Throws(IOException::class)
    private fun copy(input: InputStream, output: OutputStream) {
        val buf = ByteArray(64 * 1024)
        var n = input.read(buf)
        while (n > 0) {
            output.write(buf, 0, n)
            n = input.read(buf)
        }
    }

    private fun set(next: Phase, text: String) {
        phaseValue = next
        messageValue = text
        notifyListener()
    }

    private fun notifyListener() {
        val current = listener
        if (current != null) main.post { current.onUpdateState() }
    }
}
