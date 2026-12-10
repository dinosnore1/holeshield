package com.dino.holeshield

import java.util.Locale

/** Known update hosts protected from third-party blocklists, not custom rules. */
object SystemUpdateDomains {
    private val EXACT = arrayOf(
        "swscan.apple.com", "swdist.apple.com", "swcdn.apple.com",
        "mesu.apple.com", "gdmf.apple.com",
        "windowsupdate.microsoft.com", "download.microsoft.com",
        "definitionupdates.microsoft.com", "adl.windows.com",
        "tsfe.trafficshaping.dsp.mp.microsoft.com",
        "archive.ubuntu.com", "security.ubuntu.com", "ports.ubuntu.com",
        "deb.debian.org", "security.debian.org",
        "mirrors.fedoraproject.org", "download.fedoraproject.org"
    )

    // Microsoft publishes these update-specific wildcard endpoint families.
    private val SUFFIX = arrayOf(
        "windowsupdate.com", "update.microsoft.com",
        "windowsupdate.microsoft.com", "delivery.mp.microsoft.com",
        "prod.do.dsp.mp.microsoft.com", "api.cdp.microsoft.com"
    )

    @JvmStatic
    fun contains(host: String?): Boolean {
        if (host == null) return false
        var h = host.lowercase(Locale.ROOT)
        if (h.endsWith(".")) h = h.substring(0, h.length - 1)
        for (exact in EXACT) if (h == exact) return true
        for (suffix in SUFFIX) {
            if (h == suffix || h.endsWith(".$suffix")) return true
        }
        return false
    }
}
