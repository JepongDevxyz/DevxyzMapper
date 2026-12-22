package com.jepongdevxyz.devxyzmapper

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Phone-only screening engine (v1.1.0). The Honor phone itself calls
 * the URnetwork API with Jepong's SEPARATE account key and probes
 * exits through the created HTTPS proxies over the phone network.
 * No Sydney VPS, no Spidey computer in the path.
 *
 * Safety locks:
 * - Only proxies created by this run (tracked ids) are ever removed.
 * - Main account is never used; key comes from SecureStore only.
 * - Winner is fail-closed Residential + stable; kept alive, others
 *   removed. No winner = everything created here is removed.
 * - Key/token never logged; winner config shown on-device only, never logged.
 */
data class LiveCandidate(
    val providerId: String,
    var proxyClientId: String = "",
    var tier: String = "unknown",
    var exitIp: String = "",
    var city: String = "",
    var isp: String = "",
    var countryCode: String = "",
    var ms: Int = 0,
    var stable: Boolean = false,
    var reasons: List<String> = listOf("not probed yet"),
    var proxyUrl: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("provider", providerId)
        .put("proxy_client_id", proxyClientId)
        .put("tier", tier)
        .put("exit_ip", exitIp)
        .put("city", city)
        .put("isp", isp)
        .put("country_code", countryCode)
        .put("ms", ms)
        .put("stable", stable)
        .put("reasons", JSONArray(reasons))
        .put("proxy_masked", MapperLogic.maskProxy(proxyUrl))
}

data class ScreeningResult(
    val countryCode: String,
    val candidates: List<LiveCandidate>,
    val winner: LiveCandidate?,
    val diagnostics: List<String>,
    val balanceBefore: Long,
    val balanceAfter: Long,
    val cancelled: Boolean,
    val createdCount: Int,
    val removedCount: Int
)

class UrnApi(private val apiKey: String) {

    private fun request(method: String, path: String,
                        body: JSONObject?): JSONObject {
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10000
        conn.readTimeout = 20000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Authorization", "Bearer " + apiKey)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream
                     else conn.errorStream
        val text = if (stream == null) ""
            else BufferedReader(InputStreamReader(stream)).use { it.readText() }
        val json = if (text.isBlank()) JSONObject() else JSONObject(text)
        if (code !in 200..299) {
            val msg = json.optJSONObject("error")?.optString("message")
                ?: "HTTP $code"
            throw IllegalStateException("URnetwork $path: $msg")
        }
        return json
    }

    fun balanceBytes(): Long =
        request("GET", "/subscription/balance", null)
            .optLong("balance_byte_count", -1)

    fun locations(): JSONArray =
        request("GET", "/network/provider-locations", null)
            .optJSONArray("locations") ?: JSONArray()

    fun findProviders(locationId: String, count: Int,
                      exclude: List<String>): JSONArray {
        val body = JSONObject()
            .put("specs", JSONArray().put(
                JSONObject().put("location_id", locationId)))
            .put("count", count)
            .put("rank_mode", "quality")
        if (exclude.isNotEmpty()) {
            body.put("exclude_client_ids", JSONArray(exclude))
        }
        return request("POST", "/network/find-providers2", body)
            .optJSONArray("providers") ?: JSONArray()
    }

    /** Returns (proxyClientId, proxyConfigResult). */
    fun createProxy(providerId: String): Pair<String, JSONObject> {
        val body = JSONObject().put("proxy_config", JSONObject()
            .put("initial_device_state", JSONObject()
                .put("location", JSONObject()
                    .put("connect_location_id", JSONObject()
                        .put("client_id", providerId)))))
        val r = request("POST", "/network/auth-client", body)
        val clientId = r.optString("client_id")
        val pcr = r.optJSONObject("proxy_config_result")
        if (clientId.isEmpty() || pcr == null) {
            throw IllegalStateException(
                "auth-client: no client_id/proxy_config_result")
        }
        return clientId to pcr
    }

    fun removeProxy(clientId: String) {
        request("POST", "/network/remove-client",
            JSONObject().put("client_id", clientId))
    }

    companion object {
        private const val BASE = "https://api.bringyour.com"
    }
}

/** Exit probe through the created HTTPS proxy: TLS to proxy, CONNECT,
 *  TLS to api.ipify.org, read exit IP. Auth token = proxy username. */
object ProxyProbe {

    fun exitIp(proxyHost: String, httpsPort: Int,
               authToken: String): Pair<String, Int> {
        val started = System.currentTimeMillis()
        val plain = Socket()
        plain.connect(InetSocketAddress(proxyHost, httpsPort), 12000)
        plain.soTimeout = 20000
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val proxyTls = factory.createSocket(plain, proxyHost,
            httpsPort, true) as SSLSocket
        proxyTls.sslParameters = SSLParameters().apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = listOf(
                javax.net.ssl.SNIHostName(proxyHost))
        }
        proxyTls.startHandshake()
        val auth = Base64.encodeToString(
            "$authToken:".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val out = proxyTls.outputStream
        out.write(("CONNECT api.ipify.org:443 HTTP/1.1\r\n" +
            "Host: api.ipify.org:443\r\n" +
            "Proxy-Authorization: Basic $auth\r\n" +
            "Proxy-Connection: keep-alive\r\n\r\n").toByteArray())
        out.flush()
        val head = readHeaders(proxyTls)
        if (!head.contains(" 200")) {
            val first = head.lineSequence().firstOrNull() ?: "no response"
            proxyTls.close()
            throw IllegalStateException("proxy CONNECT refused: $first")
        }
        val targetTls = factory.createSocket(proxyTls, "api.ipify.org",
            443, true) as SSLSocket
        targetTls.sslParameters = SSLParameters().apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = listOf(
                javax.net.ssl.SNIHostName("api.ipify.org"))
        }
        targetTls.startHandshake()
        targetTls.outputStream.write(
            ("GET /?format=json HTTP/1.1\r\nHost: api.ipify.org\r\n" +
                "Connection: close\r\n\r\n").toByteArray())
        targetTls.outputStream.flush()
        val body = BufferedReader(InputStreamReader(
            targetTls.inputStream)).use { it.readText() }
        targetTls.close()
        val jsonText = body.substringAfter("\r\n\r\n", body)
        val ip = JSONObject(jsonText).optString("ip")
        if (ip.isEmpty()) throw IllegalStateException(
            "ipify: no ip in response")
        return ip to (System.currentTimeMillis() - started).toInt()
    }

    private fun readHeaders(socket: Socket): String {
        val input = socket.inputStream
        val buf = StringBuilder()
        var matched = 0
        val end = "\r\n\r\n"
        while (matched < 4) {
            val b = input.read()
            if (b < 0) break
            buf.append(b.toChar())
            matched = if (b.toChar() == end[matched]) matched + 1
                      else if (b.toChar() == '\r') 1 else 0
            if (buf.length > 8192) break
        }
        return buf.toString()
    }

    fun ipInfo(ip: String): JSONObject {
        val url = "https://ip-api.com/json/$ip?fields=" +
            "status,message,countryCode,city,isp,org,hosting,proxy,mobile"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        val text = BufferedReader(InputStreamReader(conn.inputStream))
            .use { it.readText() }
        return JSONObject(text)
    }
}

class ScreeningEngine(private val apiKey: String) {

    @Volatile var cancelled = false
    private val createdIds = mutableSetOf<String>()
    private var removedCount = 0
    private var lastCreateMs = 0L

    fun cancel() { cancelled = true }

    private fun removeOwn(api: UrnApi, clientId: String,
                          diag: MutableList<String>) {
        if (!MapperLogic.mayRemove(clientId, createdIds)) {
            diag.add("refused to remove non-owned proxy id")
            return
        }
        try {
            api.removeProxy(clientId)
            createdIds.remove(clientId)
            removedCount++
        } catch (e: Exception) {
            diag.add("remove failed for own proxy: ${e.message}")
        }
    }

    private fun sleepInterruptible(ms: Long) {
        var left = ms
        while (left > 0 && !cancelled) {
            val chunk = minOf(left, 250L)
            Thread.sleep(chunk)
            left -= chunk
        }
    }

    /**
     * Stages: 0 enumerating, 1 creating, 2 probing, 3 grading,
     * 4 binding, 5 done. Runs on a background thread.
     */
    fun run(countryCode: String, limit: Int,
            previousWinnerProxyId: String,
            onStage: (Int, String) -> Unit,
            onCandidate: (LiveCandidate) -> Unit): ScreeningResult {
        val api = UrnApi(apiKey)
        val diag = mutableListOf<String>()
        val candidates = mutableListOf<LiveCandidate>()
        val capped = limit.coerceIn(1, 8)
        var balanceBefore = -1L
        var balanceAfter = -1L
        var winner: LiveCandidate? = null

        try {
            onStage(0, "Enumerating providers — $countryCode")
            balanceBefore = try { api.balanceBytes() } catch (e: Exception) {
                diag.add("balance read failed: ${e.message}"); -1L
            }
            val locations = api.locations()
            var locationId = ""
            var providerCount = 0
            for (i in 0 until locations.length()) {
                val loc = locations.optJSONObject(i) ?: continue
                if (loc.optString("country_code")
                        .equals(countryCode, ignoreCase = true)) {
                    locationId = loc.optString("location_id")
                    providerCount = loc.optInt("provider_count")
                    break
                }
            }
            if (locationId.isEmpty()) {
                throw IllegalStateException(
                    "country $countryCode not in provider-locations")
            }
            diag.add("$countryCode providers: $providerCount")
            val providers = api.findProviders(locationId, 20, emptyList())
            val providerIds = mutableListOf<String>()
            for (i in 0 until providers.length()) {
                val id = providers.optJSONObject(i)
                    ?.optString("client_id") ?: ""
                if (id.isNotEmpty() && id !in providerIds) providerIds.add(id)
            }
            if (providerIds.isEmpty()) {
                throw IllegalStateException(
                    "find-providers2 returned no providers for $countryCode")
            }
            diag.add("candidates available: ${providerIds.size}, " +
                "screening up to $capped")

            for (providerId in providerIds.take(capped)) {
                if (cancelled) break
                val cand = LiveCandidate(providerId)
                candidates.add(cand)
                try {
                    val wait = 13000 - (System.currentTimeMillis() -
                        lastCreateMs)
                    if (lastCreateMs > 0 && wait > 0) {
                        onStage(1, "Waiting ${wait / 1000}s " +
                            "(create spacing, iwas rate-limit)")
                        sleepInterruptible(wait)
                    }
                    if (cancelled) break
                    onStage(1, "Creating screening proxy " +
                        "${candidates.size}/$capped")
                    lastCreateMs = System.currentTimeMillis()
                    val (clientId, pcr) = api.createProxy(providerId)
                    createdIds.add(clientId)
                    cand.proxyClientId = clientId
                    cand.proxyUrl = pcr.optString("https_proxy_url")
                    val host = pcr.optString("proxy_host")
                    val port = pcr.optInt("https_proxy_port")
                    val token = pcr.optString("auth_token")
                    if (host.isEmpty() || port <= 0 || token.isEmpty()) {
                        throw IllegalStateException(
                            "proxy_config_result incomplete")
                    }

                    onStage(2, "Probing exit ${candidates.size}/$capped " +
                        "(3 reads)")
                    val reads = mutableListOf<String>()
                    var lastMs = 0
                    var probeError = ""
                    for (attempt in 1..3) {
                        if (cancelled) break
                        try {
                            val (ip, ms) = ProxyProbe.exitIp(host, port,
                                token)
                            reads.add(ip); lastMs = ms
                        } catch (e: Exception) {
                            probeError = e.message ?: "probe failed"
                        }
                        if (attempt < 3) sleepInterruptible(1500)
                    }
                    cand.ms = lastMs
                    cand.stable = reads.size == 3 &&
                        reads.toSet().size == 1
                    cand.exitIp = reads.firstOrNull() ?: ""
                    if (cand.exitIp.isEmpty()) {
                        cand.tier = "unknown"
                        cand.reasons = listOf(
                            "no exit read: $probeError")
                    } else {
                        onStage(3, "Grading purity " +
                            "${candidates.size}/$capped")
                        val info = ProxyProbe.ipInfo(cand.exitIp)
                        if (info.optString("status") != "success") {
                            cand.tier = "unknown"
                            cand.reasons = listOf("ip-api: " +
                                info.optString("message", "lookup failed"))
                        } else {
                            cand.countryCode =
                                info.optString("countryCode")
                            cand.city = info.optString("city")
                            cand.isp = info.optString("isp")
                                .ifEmpty { info.optString("org") }
                            fun flag(name: String): Boolean? =
                                if (info.has(name)) info.optBoolean(name)
                                else null
                            val g = MapperLogic.grade(
                                cand.countryCode, countryCode,
                                cand.city, cand.isp,
                                flag("hosting"), flag("proxy"),
                                flag("mobile"))
                            cand.tier = g.tier
                            cand.reasons = g.reasons + listOf(
                                if (cand.stable)
                                    "stable exit, 3/3 reads agree"
                                else "unstable exit, reads=" +
                                    reads.joinToString(","))
                        }
                    }
                } catch (e: Exception) {
                    cand.tier = "unknown"
                    cand.reasons = listOf(e.message ?: "candidate failed")
                }
                diag.add("${cand.providerId.take(8)}… [${cand.tier}] " +
                    cand.reasons.joinToString("; "))
                onCandidate(cand)
            }

            onStage(4, "Binding winner (fail-closed)")
            if (!cancelled) {
                winner = MapperLogic.pickWinner(candidates,
                    { it.tier }, { it.stable }, { it.ms })
            }
            // Remove every proxy this run created except the winner.
            for (cand in candidates) {
                if (cand.proxyClientId.isNotEmpty() &&
                    cand.proxyClientId != winner?.proxyClientId) {
                    removeOwn(api, cand.proxyClientId, diag)
                }
            }
            if (winner != null && previousWinnerProxyId.isNotEmpty() &&
                previousWinnerProxyId != winner.proxyClientId) {
                // Previous winner was also created by this app and its
                // id was tracked on-device; replace it only now that a
                // new winner is bound.
                createdIds.add(previousWinnerProxyId)
                removeOwn(api, previousWinnerProxyId, diag)
                diag.add("previous winner replaced by new winner")
            }
            if (winner == null && !cancelled) {
                diag.add("no residential stable candidate — fail-closed, " +
                    "walang fallback")
            }
            if (cancelled) diag.add("cancelled by user; own proxies removed")
            balanceAfter = try { api.balanceBytes() } catch (e: Exception) {
                diag.add("balance re-read failed: ${e.message}"); -1L
            }
            onStage(5, "Done")
        } catch (e: Exception) {
            diag.add("screening failed: ${e.message}")
            // Cleanup: remove everything this run created.
            for (id in createdIds.toList()) removeOwn(api, id, diag)
            winner = null
            onStage(5, "Failed: ${e.message}")
        }

        return ScreeningResult(
            countryCode, candidates, winner, diag,
            balanceBefore, balanceAfter, cancelled,
            createdCount = candidates.count { it.proxyClientId.isNotEmpty() },
            removedCount = removedCount)
    }
}
