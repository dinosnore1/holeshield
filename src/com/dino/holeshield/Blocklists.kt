package com.dino.holeshield

/**
 * Curated blocklist presets, grouped so the UI can add or remove tracker and
 * malware/phishing coverage independently.
 *
 * The maximum preset combines ad, tracker, malware/phishing and dedicated
 * TV/streaming telemetry lists. Adult, piracy, gambling, dating and social
 * categories are separate opt-in lists. If a service breaks, add an exact
 * allow rule instead of disabling all filtering.
 */
object Blocklists {

    /** Bump when the preset changes so existing installs can be migrated. */
    const val PRESET_VERSION = 1

    @JvmField
    val LEGACY_DEFAULT: String =
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

    private val CORE = arrayOf(
        // Curated ad lists first so the level cap keeps useful coverage.
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Ads",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Wild_Ads",
        "https://raw.githubusercontent.com/PolishFiltersTeam/KADhosts/master/KADhosts.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/ads.txt",
        "https://raw.githubusercontent.com/AdguardTeam/cname-trackers/master/data/combined_disguised_ads_justdomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/popupads-onlydomains.txt",
        "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/basic.txt",
        "https://big.oisd.nl/",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/ultimate-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro-onlydomains.txt",
        "https://raw.githubusercontent.com/lightswitch05/hosts/master/docs/lists/ads-and-tracking-extended.txt",
        "https://o0.pages.dev/Xtra/hosts.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/light-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/multi-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/blocklist-referral-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/urlshortener-onlydomains.txt",
        "https://raw.githubusercontent.com/AdguardTeam/AdguardFilters/master/BaseFilter/sections/adservers.txt"
    )

    /** Smart-TV, streaming-box and Android telemetry/tracker lists. */
    @JvmField
    val TRACKERS = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.amazon-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.apple-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.huawei-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.lgwebos-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.oppo-realme-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.roku-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.samsung-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.tiktok-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.tiktok.extended-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.vivo-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.winoffice-onlydomains.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/native.xiaomi-onlydomains.txt",
        "https://raw.githubusercontent.com/AdguardTeam/cname-trackers/master/data/combined_disguised_trackers_justdomains.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/tracking.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/smart-tv.txt",
        "https://raw.githubusercontent.com/lightswitch05/hosts/master/docs/lists/tracking-aggressive-extended.txt",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Tracking",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Apple",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Microsoft",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Marketing",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/redirect.txt",
        "https://raw.githubusercontent.com/AdguardTeam/AdguardFilters/master/SpywareFilter/sections/tracking_servers.txt",
        "https://raw.githubusercontent.com/AdguardTeam/AdguardFilters/master/SpywareFilter/sections/tracking_servers_firstparty.txt"
    )

    /** Malware, phishing and malicious-download lists. */
    @JvmField
    val MALWARE = arrayOf(
        "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-hosts.txt",
        "https://phishing.army/download/phishing_army_blocklist_extended.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/tif.mini-onlydomains.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/malware.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/phishing.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/ransomware.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/tif.medium-onlydomains.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/malware/domains",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/phishing/domains",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/stalkerware/domains",
        "https://raw.githubusercontent.com/Spam404/lists/master/main-blacklist.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/fraud.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/scam.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/abuse.txt",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Malware",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Scam",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Risk",
        "https://raw.githubusercontent.com/AssoEchap/stalkerware-indicators/master/generated/hosts",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/tif-onlydomains.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/cryptojacking/domains",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/ddos/domains",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/crypto.txt"
    )

    /** Adult content. */
    @JvmField
    val ADULT = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/nsfw-onlydomains.txt",
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/mixed_adult/domains",
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Adult",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/porn.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/adult/domains.0",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/adult/domains.1",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/adult/domains.2"
    )

    /** Copyright-infringing content and piracy services. */
    @JvmField
    val PIRACY = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/anti.piracy-onlydomains.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/piracy.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/warez/domains",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/torrent.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/download/domains"
    )

    /** Gambling and betting sites, smallest curated lists first. */
    @JvmField
    val GAMBLING = arrayOf(
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Gambling",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/gambling/domains",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/arjel/domains",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/gambling.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/gambling-onlydomains.txt"
    )

    /** Dating sites and apps. */
    @JvmField
    val DATING = arrayOf(
        "https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/master/Lists/Dating",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/dating/domains",
        "https://raw.githubusercontent.com/lightswitch05/hosts/master/docs/lists/dating-services-extended.txt"
    )

    /** Classic social networks. Messaging and streaming apps are not included. */
    @JvmField
    val SOCIAL = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/social-onlydomains.txt",
        "https://raw.githubusercontent.com/olbat/ut1-blacklists/master/blacklists/social_networks/domains",
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/social-only/hosts",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/facebook.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/twitter.txt",
        "https://raw.githubusercontent.com/blocklistproject/Lists/master/tiktok.txt",
        "https://raw.githubusercontent.com/lightswitch05/hosts/master/docs/lists/facebook-extended.txt"
    )

    private val CLASSIC = arrayOf(
        // Classic hosts lists, kept for additional unique coverage.
        "https://adaway.org/hosts.txt",
        "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
        "https://someonewhocares.org/hosts/zero/hosts",
        LEGACY_DEFAULT
    )

    private val GAMBLING_MEDIUM = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/gambling.medium-onlydomains.txt"
    )

    private val GAMBLING_LITE = arrayOf(
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/gambling.mini-onlydomains.txt"
    )

    @JvmField
    val ADS_MAX: Array<String> = concat(CORE, CLASSIC)

    @JvmField
    val ADS_MEDIUM: Array<String> = arrayOf(CORE[0], CORE[1], CORE[4], CORE[5], CORE[8], CORE[9])

    @JvmField
    val ADS_LITE: Array<String> = arrayOf(LEGACY_DEFAULT)

    @JvmField
    val TRACKERS_MAX: Array<String> = TRACKERS

    @JvmField
    val TRACKERS_MEDIUM: Array<String> = arrayOf(
        TRACKERS[0], TRACKERS[1], TRACKERS[2], TRACKERS[12], TRACKERS[13],
        TRACKERS[14], TRACKERS[15], TRACKERS[16], TRACKERS[17]
    )

    @JvmField
    val TRACKERS_LITE: Array<String> = take(TRACKERS, 3)

    @JvmField
    val MALWARE_MAX: Array<String> = MALWARE

    @JvmField
    val MALWARE_MEDIUM: Array<String> = arrayOf(
        MALWARE[0], MALWARE[1], MALWARE[2], MALWARE[3], MALWARE[6], MALWARE[7]
    )

    @JvmField
    val MALWARE_LITE: Array<String> = take(MALWARE, 2)

    @JvmField
    val ADULT_MAX: Array<String> = ADULT

    @JvmField
    val ADULT_MEDIUM: Array<String> = take(ADULT, 2)

    @JvmField
    val ADULT_LITE: Array<String> = take(ADULT, 1)

    @JvmField
    val PIRACY_MAX: Array<String> = PIRACY

    @JvmField
    val PIRACY_MEDIUM: Array<String> = take(PIRACY, 2)

    @JvmField
    val PIRACY_LITE: Array<String> = take(PIRACY, 1)

    @JvmField
    val GAMBLING_MAX: Array<String> = GAMBLING

    @JvmField
    val GAMBLING_MEDIUM_TIER: Array<String> = GAMBLING_MEDIUM

    @JvmField
    val GAMBLING_LITE_TIER: Array<String> = GAMBLING_LITE

    @JvmField
    val DATING_MAX: Array<String> = DATING

    @JvmField
    val DATING_MEDIUM: Array<String> = take(DATING, 2)

    @JvmField
    val DATING_LITE: Array<String> = take(DATING, 1)

    @JvmField
    val SOCIAL_MAX: Array<String> = SOCIAL

    @JvmField
    val SOCIAL_MEDIUM: Array<String> = take(SOCIAL, 3)

    @JvmField
    val SOCIAL_LITE: Array<String> = take(SOCIAL, 1)

    /**
     * The Lite, Medium and Maximum levels choose how many of these lists are
     * active. A high memory guard bounds the merged gravity index.
     */
    @JvmField
    val MAXIMUM: Array<String> = concat(CORE, TRACKERS, MALWARE, CLASSIC)

    /** Service endpoints that must stay reachable for app functionality. */
    @JvmField
    val SERVICE_ALLOW = arrayOf(
        "bifrost-api.hotstar.com"
    )

    /** Category keys that support Lite / Medium / Maximum levels. */
    @JvmField
    val CATEGORY_KEYS = arrayOf(
        "ads", "trackers", "malware", "adult",
        "piracy", "gambling", "dating", "social"
    )

    const val CATEGORY_ADS = 0
    const val CATEGORY_TRACKERS = 1
    const val CATEGORY_MALWARE = 2
    const val CATEGORY_ADULT = 3
    const val CATEGORY_PIRACY = 4
    const val CATEGORY_GAMBLING = 5
    const val CATEGORY_DATING = 6
    const val CATEGORY_SOCIAL = 7
    const val CATEGORY_OTHER = 8

    /** Category array for a dashboard/runtime switch key. */
    @JvmStatic
    fun byKey(key: String?): Array<String> = when (key) {
        "ads" -> CORE
        "trackers" -> TRACKERS
        "malware" -> MALWARE
        "adult" -> ADULT
        "piracy" -> PIRACY
        "gambling" -> GAMBLING
        "dating" -> DATING
        "social" -> SOCIAL
        else -> emptyArray()
    }

    @JvmStatic
    fun urlsFor(key: String?, level: String?): Array<String> {
        val value = level ?: "max"
        return when (key) {
            "ads" -> if (value == "lite") ADS_LITE else if (value == "medium") ADS_MEDIUM else ADS_MAX
            "trackers" -> if (value == "lite") TRACKERS_LITE else if (value == "medium") TRACKERS_MEDIUM else TRACKERS_MAX
            "malware" -> if (value == "lite") MALWARE_LITE else if (value == "medium") MALWARE_MEDIUM else MALWARE_MAX
            "adult" -> if (value == "lite") ADULT_LITE else if (value == "medium") ADULT_MEDIUM else ADULT_MAX
            "piracy" -> if (value == "lite") PIRACY_LITE else if (value == "medium") PIRACY_MEDIUM else PIRACY_MAX
            "gambling" -> if (value == "lite") GAMBLING_LITE_TIER else if (value == "medium") GAMBLING_MEDIUM_TIER else GAMBLING_MAX
            "dating" -> if (value == "lite") DATING_LITE else if (value == "medium") DATING_MEDIUM else DATING_MAX
            "social" -> if (value == "lite") SOCIAL_LITE else if (value == "medium") SOCIAL_MEDIUM else SOCIAL_MAX
            else -> emptyArray()
        }
    }

    @JvmStatic
    fun allUrls(key: String?): Array<String> {
        val max = urlsFor(key, "max")
        if (key == "gambling") return concat(max, GAMBLING_MEDIUM, GAMBLING_LITE)
        return concat(max, urlsFor(key, "medium"), urlsFor(key, "lite"))
    }

    @JvmStatic
    fun detectLevel(text: String?, key: String?): String {
        if (hasAll(text, urlsFor(key, "max"))) return "max"
        if (hasAll(text, urlsFor(key, "medium"))) return "medium"
        if (hasAll(text, urlsFor(key, "lite"))) return "lite"
        return "max"
    }

    @JvmStatic
    fun applyLevel(text: String?, key: String?, level: String?): String {
        val base = removeAll(text, allUrls(key))
        if (level == null || level == "off") return base
        val have = LinkedHashSet(urls(base))
        val out = StringBuilder(base)
        for (url in urlsFor(key, level)) {
            if (!have.add(url)) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(url)
        }
        return out.toString()
    }

    private fun take(values: Array<String>, count: Int): Array<String> {
        val n = maxOf(0, minOf(count, values.size))
        val out = arrayOfNulls<String>(n)
        System.arraycopy(values, 0, out, 0, n)
        @Suppress("UNCHECKED_CAST")
        return out as Array<String>
    }

    @JvmStatic
    fun categoryOf(url: String?): Int {
        if (contains(TRACKERS, url)) return CATEGORY_TRACKERS
        if (contains(MALWARE, url)) return CATEGORY_MALWARE
        if (contains(ADULT, url)) return CATEGORY_ADULT
        if (contains(PIRACY, url)) return CATEGORY_PIRACY
        if (contains(GAMBLING, url)) return CATEGORY_GAMBLING
        if (contains(DATING, url)) return CATEGORY_DATING
        if (contains(SOCIAL, url)) return CATEGORY_SOCIAL
        if (contains(GAMBLING_LITE, url)) return CATEGORY_GAMBLING
        if (contains(GAMBLING_MEDIUM, url)) return CATEGORY_GAMBLING
        if (contains(CORE, url) || contains(CLASSIC, url)) return CATEGORY_ADS
        return CATEGORY_OTHER
    }

    private fun contains(values: Array<String>, value: String?): Boolean {
        if (value == null) return false
        for (item in values) {
            if (item == value) return true
        }
        return false
    }

    @JvmStatic
    fun count(): Int = MAXIMUM.size

    /** Default source text for new installs and the "add all" action. */
    @JvmStatic
    fun presetText(): String {
        val out = StringBuilder()
        out.append("# Hole Shield maximum blocklist preset\n")
        out.append("# Ads, trackers, malware/phishing and TV-telemetry lists.\n")
        out.append("# Adult, piracy, gambling, dating and social lists are opt-in.\n")
        out.append("# Tap \"Update now\" after changing this list.\n")
        for (url in MAXIMUM) out.append(url).append('\n')
        return out.toString().trim()
    }

    /** Appends every preset URL that is not already configured. */
    @JvmStatic
    fun mergeMissing(text: String?): String =
        mergeMissing(text, MAXIMUM, "Maximum ads, trackers, malware and telemetry preset")

    /** Appends every URL from one category that is not already configured. */
    @JvmStatic
    fun mergeMissing(text: String?, category: Array<String>): String =
        mergeMissing(text, category, "Security list")

    private fun mergeMissing(text: String?, category: Array<String>, label: String): String {
        val current = text?.trim() ?: ""
        val have = LinkedHashSet(urls(current))
        val out = StringBuilder(current)
        var added = false
        for (url in category) {
            if (have.contains(url)) continue
            if (!added) {
                if (out.isNotEmpty()) out.append('\n')
                out.append("# ").append(label).append(" (added by Hole Shield)")
                added = true
            }
            out.append('\n').append(url)
        }
        return out.toString()
    }

    @JvmStatic
    fun hasAll(text: String?): Boolean = hasAll(text, MAXIMUM)

    @JvmStatic
    fun hasAll(text: String?, category: Array<String>): Boolean {
        val have = LinkedHashSet(urls(text))
        for (url in category) {
            if (!have.contains(url)) return false
        }
        return true
    }

    @JvmStatic
    fun hasAny(text: String?, category: Array<String>): Boolean {
        val have = LinkedHashSet(urls(text))
        for (url in category) {
            if (have.contains(url)) return true
        }
        return false
    }

    /** Removes every URL from one category, preserving custom sources. */
    @JvmStatic
    fun removeAll(text: String?, category: Array<String>): String {
        if (text.isNullOrEmpty()) return ""
        val drop = LinkedHashSet<String>()
        for (url in category) drop.add(url)
        val out = StringBuilder()
        for (line in text.split("\n")) {
            val value = line.trim()
            if (value.isNotEmpty() && drop.contains(value)) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        return out.toString().trim()
    }

    /** True when the old single StevenBlack default is still in use. */
    @JvmStatic
    fun isLegacyDefault(text: String?): Boolean {
        val urls = urls(text)
        return urls.size == 1 && urls[0] == LEGACY_DEFAULT
    }

    /** Non-comment source URLs in their original order. */
    @JvmStatic
    fun urls(text: String?): MutableList<String> {
        val out = ArrayList<String>()
        if (text == null) return out
        for (line in text.split("\n")) {
            val value = line.trim()
            if (value.isNotEmpty() && !value.startsWith("#")) out.add(value)
        }
        return out
    }

    private fun concat(vararg arrays: Array<String>): Array<String> {
        var total = 0
        for (array in arrays) total += array.size
        val out = arrayOfNulls<String>(total)
        var index = 0
        for (array in arrays) {
            for (value in array) out[index++] = value
        }
        @Suppress("UNCHECKED_CAST")
        return out as Array<String>
    }
}
