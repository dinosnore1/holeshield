package com.dino.holeshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale

/** Finds the TV's LAN address without relying on a third-party library. */
internal object NetInfo {

    @JvmStatic
    fun lanIpv4(c: Context): String {
        var wifi = ""
        var ethernet = ""
        var fallback = ""
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        continue
                    }
                    val lp = cm.getLinkProperties(network) ?: continue
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    for (la in lp.linkAddresses) {
                        val a = la.address
                        if (a is Inet4Address && !a.isLoopbackAddress &&
                            !a.isLinkLocalAddress
                        ) {
                            val ip = a.hostAddress ?: continue
                            if (a.isSiteLocalAddress) {
                                if (isWifi && wifi.isEmpty()) wifi = ip
                                else if (isEthernet && ethernet.isEmpty()) ethernet = ip
                                else if (fallback.isEmpty()) fallback = ip
                            } else if (fallback.isEmpty()) {
                                fallback = ip
                            }
                        }
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        if (wifi.isNotEmpty()) return wifi
        if (ethernet.isNotEmpty()) return ethernet
        if (fallback.isNotEmpty()) return fallback

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            for (ni in Collections.list(ifaces)) {
                if (!ni.isUp || ni.isLoopback || isVpnInterface(ni.name)) continue
                for (a in Collections.list(ni.inetAddresses)) {
                    if (a is Inet4Address && !a.isLoopbackAddress &&
                        !a.isLinkLocalAddress && a.isSiteLocalAddress
                    ) {
                        return a.hostAddress ?: continue
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return ""
    }

    private fun isVpnInterface(name: String?): Boolean {
        val n = (name ?: "").lowercase(Locale.US)
        return n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") ||
            n.startsWith("rmnet") || n.startsWith("ip6tnl") ||
            n.startsWith("v4-") || n.startsWith("dummy")
    }

    @JvmStatic
    fun dashboardUrl(c: Context, p: Prefs): String {
        if (!p.webEnabled) return ""
        var ip = lanIpv4(c)
        if (ip.isEmpty()) ip = "DEVICE-IP"
        return "http://$ip:${p.webPort}/admin/"
    }

    @JvmStatic
    fun lanDnsUrl(c: Context, p: Prefs): String {
        if (!p.lanDns) return ""
        var ip = lanIpv4(c)
        if (ip.isEmpty()) ip = "DEVICE-IP"
        return "$ip:${p.lanDnsPort}"
    }
}
