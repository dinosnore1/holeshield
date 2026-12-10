package com.dino.holeshield

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A DNS-only VPN: it owns a tun device, receives every DNS query the TV makes,
 * applies the local blocklist, and forwards the rest to the upstream.
 */
class DnsVpnService : VpnService(), DnsUpstream.Protector {

    companion object {
        const val ACTION_STATE = "com.dino.holeshield.STATE"
        const val ACTION_STOP = "com.dino.holeshield.STOP"
        const val ACTION_RELOAD = "com.dino.holeshield.RELOAD"
        const val ACTION_RESTART = "com.dino.holeshield.RESTART"
        const val ACTION_PAUSE_30 = "com.dino.holeshield.PAUSE30"
        const val ACTION_RESUME = "com.dino.holeshield.RESUME"

        private const val CHANNEL = "protection"
        private const val NOTIFICATION_ID = 1
        private const val TAG = "HoleShield"
        private const val VPN_ADDRESS = "10.111.221.2"
        private const val DNS_ADDRESS = "10.111.221.1"
        private const val VPN_ROUTE = "10.111.221.0"

        // A second, IPv6 DNS endpoint. Android prefers IPv6 DNS when the LAN
        // advertises it, so this keeps DNS inside the filter instead of letting
        // an IPv6 resolver bypass the tun.
        private const val VPN_ADDRESS6 = "fd00:111:221::2"
        private const val DNS_ADDRESS6 = "fd00:111:221::1"
        private const val VPN_ROUTE6 = "fd00:111:221::"

        /** Resolvers shipped by Android vendors or hard-coded by apps. */
        private val FORCED_V4 = arrayOf(
            "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112",
            "208.67.222.222", "208.67.220.220", "64.6.64.6", "64.6.65.6",
            "77.88.8.8", "77.88.8.1", "76.76.2.0", "76.76.10.0",
            "94.140.14.14", "94.140.15.15", "185.228.168.9", "185.228.169.9",
            "156.154.70.1", "156.154.71.1",
        )
        private val FORCED_V6 = arrayOf(
            "2606:4700:4700::1111", "2606:4700:4700::1001",
            "2001:4860:4860::8888", "2001:4860:4860::8844",
            "2620:fe::fe", "2620:fe::9",
            "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff",
            "2620:119:35::35", "2620:119:53::53",
        )

        @Volatile
        @JvmField
        var running = false

        @Volatile
        @JvmField
        var starting = false

        @Volatile
        @JvmField
        var lastError = ""

        @Volatile
        @JvmField
        var lanDnsRunning = false

        @Volatile
        @JvmField
        var webRunning = false

        @Volatile
        @JvmField
        var lanDnsError = ""

        @Volatile
        @JvmField
        var webError = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private var tun: ParcelFileDescriptor? = null
    private var input: FileInputStream? = null
    private var output: FileOutputStream? = null
    private var reader: Thread? = null
    private var workers: ThreadPoolExecutor? = null
    private var engine: DnsEngine? = null
    private var lanDns: LanDnsServer? = null
    private var web: WebServer? = null

    @Volatile
    private var prefs: Prefs? = null

    @Volatile
    private var stopping = false

    @Volatile
    private var generation = 0

    private val webHost: WebServer.Host = object : WebServer.Host {
        override fun flushCache() {
            engine?.flushCache()
        }

        override fun lanIp(): String = NetInfo.lanIpv4(this@DnsVpnService)

        override fun lanRunning(): Boolean = lanDns != null && lanDns!!.running()

        override fun lanError(): String = lanDnsError

        override fun blockingChanged() {
            broadcast()
            updateNotification()
        }

        override fun settingsChanged() {
            Blocklist.applyPrefs(Prefs.load(this@DnsVpnService))
            broadcast()
            updateNotification()
        }
    }

    private val notificationTick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            updateNotification()
            main.postDelayed(this, 30000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        channel()
        Stats.load(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (ACTION_STOP == action) {
            val current = Prefs.load(this)
            prefs = current
            current.protectionWanted = false
            current.save(this)
            stopVpn()
            return START_NOT_STICKY
        }
        if (ACTION_RELOAD == action) {
            val current = Prefs.load(this)
            prefs = current
            Blocklist.applyPrefs(current)
            if (!running) {
                stopSelf()
                return START_NOT_STICKY
            }
            updateNotification()
            broadcast()
            return START_STICKY
        }
        if (ACTION_PAUSE_30 == action || ACTION_RESUME == action) {
            val current = Prefs.load(this)
            prefs = current
            if (ACTION_RESUME == action) current.resumeBlocking() else current.pauseBlocking(1800)
            current.save(this)
            Blocklist.applyPrefs(current)
            broadcast()
            updateNotification()
            return if (running) START_STICKY else START_NOT_STICKY
        }
        if (ACTION_RESTART == action) {
            val current = Prefs.load(this)
            prefs = current
            teardownTunnel()
            startForegroundCompat(notification("Restarting protection…"))
            startVpn()
            return if (running) START_STICKY else START_NOT_STICKY
        }
        if (running || starting) return START_STICKY

        val current = Prefs.load(this)
        prefs = current
        if (intent == null && !current.protectionWanted) {
            // A sticky restart after the user turned protection off.
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(notification("Starting protection…"))
        if (VpnService.prepare(this) != null) {
            fail("VPN permission is missing")
            return START_NOT_STICKY
        }

        // Parse gravity off the main thread. A 500k-domain list can take
        // several seconds on a TV, and blocking here would trigger the
        // startForegroundService ANR watchdog.
        starting = true
        val loadGeneration = generation
        val loader = Thread({
            var failed = false
            try {
                Blocklist.reload(this@DnsVpnService)
            } catch (t: Throwable) {
                failed = true
            }
            if (failed) {
                main.post {
                    if (!stopping && loadGeneration == generation) {
                        fail("Could not load blocklists")
                    }
                }
            } else {
                main.post {
                    if (!stopping && loadGeneration == generation) startVpn()
                }
            }
        }, "gravity-load")
        loader.isDaemon = true
        loader.start()
        return START_STICKY
    }

    private fun startVpn() {
        stopping = false
        starting = true
        lastError = ""
        val gen = ++generation
        try {
            val currentPrefs = prefs ?: Prefs.load(this).also { prefs = it }
            val b = Builder()
            b.setSession(Device.appName(this))
            b.setMtu(1500)
            b.addAddress(VPN_ADDRESS, 32)
            b.addDnsServer(DNS_ADDRESS)
            b.addRoute(VPN_ROUTE, 24)
            b.addAddress(VPN_ADDRESS6, 128)
            b.addDnsServer(DNS_ADDRESS6)
            b.addRoute(VPN_ROUTE6, 64)
            if (currentPrefs.forceDns) {
                for (ip in FORCED_V4) addRoute(b, ip, 32)
                for (ip in FORCED_V6) addRoute(b, ip, 128)
            }
            val tunnel = b.establish()
            if (tunnel == null) {
                fail("Android refused to start the VPN")
                return
            }
            tun = tunnel

            input = FileInputStream(tunnel.fileDescriptor)
            output = FileOutputStream(tunnel.fileDescriptor)
            workers = ThreadPoolExecutor(
                4, 8, 30L, TimeUnit.SECONDS,
                ArrayBlockingQueue(256),
                ThreadPoolExecutor.DiscardPolicy(),
            )
            engine = DnsEngine(this, this, currentPrefs)

            running = true
            starting = false
            startServers()
            updateNotification()
            broadcast()
            Log.i(TAG, "protection started (${engine!!.upstreamStatus()})")

            reader = Thread({ readLoop(gen) }, "dns-reader")
            reader?.isDaemon = true
            reader?.start()
            main.postDelayed(notificationTick, 30000L)
        } catch (e: Exception) {
            fail(e.message ?: "Could not start protection")
        }
    }

    override fun protect(socket: DatagramSocket): Boolean = super.protect(socket)

    override fun protect(socket: Socket): Boolean = super.protect(socket)

    private fun readLoop(gen: Int) {
        val inputStream = input ?: return
        // The tun fd comes back non-blocking on some firmware (VU/Hisense
        // Android 11): read() then returns 0 at once, and a loop that only
        // continues busy-polls it for ever. That was 94 % of a core, always
        // (thread "dns-reader", state R, 2026-10-29). Blocking mode makes
        // read() wait for the next packet.
        try {
            val flags = Os.fcntlInt(inputStream.fd, OsConstants.F_GETFL, 0)
            Os.fcntlInt(
                inputStream.fd, OsConstants.F_SETFL,
                flags and OsConstants.O_NONBLOCK.inv(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "tun stays non-blocking", e)
        }
        val buffer = ByteArray(32768)
        while (!stopping && gen == generation) {
            try {
                val n = inputStream.read(buffer)
                if (n <= 0) {
                    // Stopped or replaced by a restart: let this reader go.
                    // Otherwise the fd was not made blocking after all (or
                    // the tun is momentarily empty): yield instead of spinning.
                    if (stopping || gen != generation) return
                    try {
                        Thread.sleep(2)
                    } catch (ie: InterruptedException) {
                        return
                    }
                    continue
                }
                val packet = buffer.copyOf(n)
                workers?.execute { handle(packet) }
            } catch (e: Exception) {
                if (!stopping && gen == generation) {
                    Log.w(TAG, "tunnel read loop stopped", e)
                    fail("The VPN tunnel closed")
                }
                return
            }
        }
    }

    private fun handle(packet: ByteArray) {
        // The tun device delivers complete IP packets. Strip the IP/UDP
        // headers before handing the DNS message to the parser.
        val payload = IpPacket.udpPayload(packet, packet.size) ?: return

        val client = IpPacket.sourceAddress(packet, packet.size)
        var reply: ByteArray? = null
        val e = engine
        if (e != null) {
            reply = e.resolve(payload, client)
        } else {
            val q: DnsPacket.Query
            try {
                q = DnsPacket.parseQuery(payload, payload.size) ?: return
            } catch (ex: Exception) {
                return
            }
            if (q.name.isEmpty()) return
            reply = DnsPacket.errorReply(q, 2) // SERVFAIL
        }
        val answer = reply ?: return

        val out = IpPacket.udpReply(packet, packet.size, answer)
        if (out != null) write(out)
        Stats.maybeSave(this)
    }

    private fun write(packet: ByteArray) {
        val out = output ?: return
        try {
            synchronized(out) {
                out.write(packet)
            }
        } catch (ignored: Exception) {
        }
    }

    private fun startServers() {
        stopServers()
        lanDnsError = ""
        webError = ""
        val p = prefs ?: Prefs.load(this).also { prefs = it }
        if (p.lanDns) {
            val server = LanDnsServer(p.lanDnsPort) { query, client ->
                engine?.resolve(query, client)
            }
            startLanDns(server)
        }
        if (p.webEnabled) {
            val server = WebServer(this, p.webPort, webHost)
            if (server.start()) {
                web = server
                webRunning = true
                if (server.lastError().isNotEmpty()) webError = server.lastError()
            } else {
                webError = server.lastError()
                webRunning = false
            }
        }
    }

    private fun startLanDns(server: LanDnsServer) {
        if (server.start()) {
            lanDns = server
            lanDnsRunning = true
            if (server.lastError().isNotEmpty()) lanDnsError = server.lastError()
        } else {
            lanDnsError = server.lastError()
            lanDnsRunning = false
        }
    }

    private fun stopServers() {
        lanDns?.let {
            it.stop()
            lanDns = null
        }
        web?.let {
            it.stop()
            web = null
        }
        lanDnsRunning = false
        webRunning = false
    }

    /**
     * Closes the tun and stops the worker threads without asking Android to
     * destroy the service. A restart needs this: the system keeps a VPN service
     * bound, so stopSelf() alone cannot remove it.
     */
    private fun teardownTunnel() {
        generation++
        stopping = true
        running = false
        starting = false
        main.removeCallbacks(notificationTick)
        stopServers()
        Stats.save(this)
        try {
            workers?.shutdownNow()
        } catch (ignored: Exception) {
        }
        workers = null
        try {
            input?.close()
        } catch (ignored: Exception) {
        }
        try {
            output?.close()
        } catch (ignored: Exception) {
        }
        input = null
        output = null
        // The reader above is blocked on the stream just closed, or about to
        // read it: stop it here, before startVpn() clears `stopping` for the
        // next tunnel, so it cannot outlive its own tunnel.
        reader?.let {
            it.interrupt()
            reader = null
        }
        try {
            tun?.close()
        } catch (ignored: Exception) {
        }
        tun = null
        engine = null
        lanDnsError = ""
        webError = ""
    }

    private fun stopVpn() {
        teardownTunnel()
        stopForeground(true)
        stopSelf()
        broadcast()
    }

    private fun fail(message: String) {
        lastError = message
        teardownTunnel()
        stopForeground(true)
        stopSelf()
        broadcast()
    }

    override fun onRevoke() {
        // The user turned the VPN off in system settings (or another VPN took
        // over). Do not fight them: clear the auto-start intent as well.
        val p = Prefs.load(this)
        p.protectionWanted = false
        p.save(this)
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        teardownTunnel()
        stopForeground(true)
        broadcast()
        super.onDestroy()
    }

    private fun broadcast() {
        val i = Intent(ACTION_STATE)
        i.setPackage(packageName)
        sendBroadcast(i)
        ShieldWidget.updateAll(this)
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL, "DNS protection", NotificationManager.IMPORTANCE_LOW,
        )
        ch.description = "Shows whether Hole Shield is filtering this device's DNS."
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun notification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
            .putExtra("screen", "server")
        val pi = PendingIntent.getActivity(
            this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val p = prefs ?: Prefs.load(this).also { prefs = it }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(Device.appName(this))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (running && p.blockingActive()) {
            builder.addAction(
                Notification.Action.Builder(
                    R.drawable.ic_notification, "Pause 30 min",
                    servicePending(ACTION_PAUSE_30, 1),
                ).build(),
            )
        } else if (running) {
            builder.addAction(
                Notification.Action.Builder(
                    R.drawable.ic_notification, "Resume",
                    servicePending(ACTION_RESUME, 2),
                ).build(),
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                R.drawable.ic_notification, "Open dashboard",
                pi,
            ).build(),
        )
        return builder.build()
    }

    private fun servicePending(action: String, request: Int): PendingIntent {
        val i = Intent(this, DnsVpnService::class.java)
        i.setAction(action)
        return PendingIntent.getService(
            this, request, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun updateNotification() {
        if (!running) return
        val p = prefs ?: Prefs.load(this).also { prefs = it }
        val blocked = "${Stats.todayBlocked()} blocked today"
        val text: String
        if (!p.blockingActive()) {
            text = if (p.scheduleEnabled && !p.scheduleActiveNow()) {
                "Outside blocking hours · $blocked"
            } else {
                "Blocking paused · $blocked"
            }
        } else if (p.webEnabled) {
            val ip = NetInfo.lanIpv4(this)
            text = "Hole Shield on · $blocked" +
                (if (ip.isEmpty()) "" else " · $ip:${p.webPort}")
        } else {
            text = "Hole Shield on · $blocked"
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notification(text))
    }

    private fun addRoute(b: VpnService.Builder, address: String, prefix: Int) {
        try {
            b.addRoute(address, prefix)
        } catch (ignored: Exception) {
        }
    }
}
