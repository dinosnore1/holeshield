package com.dino.holeshield;

import java.util.Locale;

/** Known update hosts protected from third-party blocklists, not custom rules. */
final class SystemUpdateDomains {
    private static final String[] EXACT = {
            "swscan.apple.com", "swdist.apple.com", "swcdn.apple.com",
            "mesu.apple.com", "gdmf.apple.com",
            "windowsupdate.microsoft.com", "download.microsoft.com",
            "definitionupdates.microsoft.com", "adl.windows.com",
            "tsfe.trafficshaping.dsp.mp.microsoft.com",
            "archive.ubuntu.com", "security.ubuntu.com", "ports.ubuntu.com",
            "deb.debian.org", "security.debian.org",
            "mirrors.fedoraproject.org", "download.fedoraproject.org"
    };
    // Microsoft publishes these update-specific wildcard endpoint families.
    private static final String[] SUFFIX = {
            "windowsupdate.com", "update.microsoft.com",
            "windowsupdate.microsoft.com", "delivery.mp.microsoft.com",
            "prod.do.dsp.mp.microsoft.com", "api.cdp.microsoft.com"
    };

    private SystemUpdateDomains() { }

    static boolean contains(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        for (String exact : EXACT) if (h.equals(exact)) return true;
        for (String suffix : SUFFIX) {
            if (h.equals(suffix) || h.endsWith("." + suffix)) return true;
        }
        return false;
    }
}
