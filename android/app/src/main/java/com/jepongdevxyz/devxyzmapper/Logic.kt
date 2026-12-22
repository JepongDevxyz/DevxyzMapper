package com.jepongdevxyz.devxyzmapper

/**
 * Pure DevxyzMapper logic — no Android imports, JVM-testable.
 * Mirrored by tests/logic_mirror_test.py (no JDK in the build VM).
 * Honest by construction: unmeasured is Unknown, winner is
 * fail-closed Residential only, speed ranks inside the tier.
 */
object MapperLogic {

    data class Grade(val tier: String, val reasons: List<String>)

    /** ip-api measured fields only. No fraud score is invented. */
    fun grade(countryCode: String?, targetCode: String, city: String?,
              isp: String?, hosting: Boolean?, proxy: Boolean?,
              mobile: Boolean?): Grade {
        if (countryCode == null) {
            return Grade("unknown", listOf("exit IP not measured"))
        }
        if (!countryCode.equals(targetCode, ignoreCase = true)) {
            return Grade("unknown",
                listOf("exit country $countryCode, target $targetCode"))
        }
        if (hosting == true || proxy == true) {
            return Grade("datacenter",
                listOf("hosting/proxy flag on exit IP (ip-api measured)"))
        }
        if (mobile == true) {
            return Grade("carrier",
                listOf("mobile/carrier exit (ip-api measured)"))
        }
        if (hosting == false && proxy == false && mobile == false) {
            return Grade("residential", listOf(
                "hosting=false proxy=false mobile=false (ip-api measured)",
                "ISP ${isp ?: "unknown"}, ${city ?: "unknown city"}",
                "no fraud score measured"))
        }
        return Grade("unknown", listOf("purity fields unmeasured"))
    }

    /** Fail-closed: only a stable Residential candidate can win. */
    fun <T> pickWinner(candidates: List<T>, tier: (T) -> String,
                       stable: (T) -> Boolean, ms: (T) -> Int): T? {
        val clean = candidates.filter {
            tier(it) == "residential" && stable(it)
        }
        if (clean.isEmpty()) return null
        return clean.minByOrNull { ms(it) }
    }

    /** https://token@host:port -> https://tok••••••@host:port */
    fun maskProxy(url: String?): String {
        if (url.isNullOrEmpty() || !url.contains("@")) return url ?: ""
        val scheme = if (url.contains("://")) url.substringBefore("://")
                     else "https"
        val rest = url.substringAfter("://", url)
        val cred = rest.substringBeforeLast("@")
        val host = rest.substringAfterLast("@")
        val shown = if (cred.length > 3) cred.substring(0, 3) else ""
        return "$scheme://$shown••••••@$host"
    }

    /** Separate-account key shape only; never logs the value. */
    fun validKey(key: String): Boolean {
        val k = key.trim()
        return k.startsWith("urn_") && k.length >= 20 &&
            k.none { it.isWhitespace() }
    }

    fun maskKey(key: String): String {
        val k = key.trim()
        if (k.length < 8) return "••••"
        return k.substring(0, 4) + "••••••" + k.takeLast(4)
    }

    fun formatBalance(bytes: Long): String {
        if (bytes < 0) return "unknown"
        val gib = bytes.toDouble() / 1073741824.0
        return String.format("%.2f GiB", gib)
    }

    /** Only proxies this app created may ever be removed. */
    fun mayRemove(clientId: String, createdIds: Set<String>): Boolean =
        clientId.isNotEmpty() && createdIds.contains(clientId)

    // ------------------------------------------------ browser (v1.2.0)

    /** Address bar: URL if it looks like one, else a search query. */
    fun normalizeAddress(input: String): String {
        val s = input.trim()
        if (s.isEmpty()) return "about:blank"
        if (s.startsWith("http://") || s.startsWith("https://") ||
            s.startsWith("about:")) return s
        val looksLikeHost = !s.contains(" ") &&
            (s.contains(".") || s.startsWith("localhost"))
        if (looksLikeHost) {
            val local = s.startsWith("localhost") ||
                s.substringBefore(":").matches(
                    Regex("""\d{1,3}(\.\d{1,3}){3}"""))
            return (if (local) "http://" else "https://") + s
        }
        val q = java.net.URLEncoder.encode(s, "UTF-8")
        return "https://www.google.com/search?q=$q"
    }

    /**
     * Honest browser route label. Never "Protected": the pill names
     * the measured route only — Demo, Direct, or the applied winner.
     */
    fun routeLabel(demo: Boolean, winnerCountry: String?,
                   winnerTier: String?, proxyApplied: Boolean,
                   routeMode: String): String = when {
        demo -> "Demo • Direct"
        routeMode == "direct" -> "Direct"
        winnerCountry != null && proxyApplied ->
            "Winner $winnerCountry • ${winnerTier ?: "unknown"}"
        winnerCountry != null -> "Direct • winner hindi naka-apply"
        else -> "Direct • walang winner"
    }

    /** Incognito tabs never write history or bookmarks. */
    fun mayRecordHistory(incognito: Boolean, url: String): Boolean =
        !incognito && (url.startsWith("http://") ||
            url.startsWith("https://"))

    /** Parse https://token@host:port winner URL; null if malformed. */
    fun parseWinnerProxy(url: String?): Triple<String, Int, String>? {
        if (url.isNullOrEmpty()) return null
        return try {
            val uri = java.net.URI(url)
            val token = uri.userInfo?.substringBefore(":") ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 443
            if (token.isEmpty() || host.isEmpty()) null
            else Triple(host, port, token)
        } catch (e: Exception) {
            null
        }
    }
}
