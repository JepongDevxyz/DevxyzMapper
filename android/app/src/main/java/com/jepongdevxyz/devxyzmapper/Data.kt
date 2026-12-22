package com.jepongdevxyz.devxyzmapper

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

// Shape verified live 2026-12-22: GET /network/provider-locations
// (83 locations) -> location_id, country, country_code, provider_count,
// stable, strong_privacy. Demo values below; live mode reads the real list.
data class Country(val code: String, val name: String, val providers: Int,
                   val winnerTier: String? = null,
                   val locationId: String = "", val stable: Boolean = true,
                   val strongPrivacy: Boolean = false)

data class Candidate(
    val provider: String, val tier: String, val fraudScore: Int?,
    val exitIp: String, val city: String, val isp: String, val ms: Int,
    val reasons: List<String>, val demo: Boolean
)

data class Winner(
    val country: String, val provider: String?, val tier: String?,
    val city: String?, val isp: String?, val exitIp: String?,
    val fraudScore: Int?, val ms: Int?, val proxyMasked: String?,
    val reason: String?, val demo: Boolean
)

/**
 * Demo data mirrors the service mock catalogue. Honest by construction:
 * documentation-range IPs (203.0.113.0/24), .invalid hosts, and every
 * screen labels it DEMO. It never claims Connected/Available.
 */
object DemoData {
    val countries = listOf(
        Country("SG", "Singapore", 142, "residential"),
        Country("JP", "Japan", 218, "residential"),
        Country("HK", "Hong Kong", 96, "residential"),
        Country("NO", "Norway", 57, null, strongPrivacy = true),
        Country("DE", "Germany", 264, null),
        Country("US", "United States", 431, null),
        Country("AU", "Australia", 88, null),
        Country("KR", "South Korea", 73, null)
    )

    private fun c(p: String, tier: String, fs: Int, ip: String, city: String,
                  isp: String, ms: Int, why: String) =
        Candidate(p, tier, fs, ip, city, isp, ms, listOf(why), demo = true)

    val candidates: Map<String, List<Candidate>> = mapOf(
        "SG" to listOf(
            c("sg-provider-0", "residential", 4, "203.0.113.10", "Singapore",
              "Singtel Fibre", 38, "residential ISP, fraud score 4"),
            c("sg-provider-1", "residential", 9, "203.0.113.11", "Singapore",
              "StarHub", 52, "residential ISP, fraud score 9"),
            c("sg-provider-3", "carrier", 14, "203.0.113.13", "Singapore",
              "M1", 47, "not residential, not hosting (carrier/business)"),
            c("sg-provider-2", "datacenter", 71, "203.0.113.12", "Singapore",
              "Oracle Cloud", 21, "hosting/proxy flag on exit IP")
        ),
        "JP" to listOf(
            c("jp-provider-0", "residential", 3, "203.0.113.10", "Tokyo",
              "NTT East", 74, "residential ISP, fraud score 3"),
            c("jp-provider-1", "residential", 7, "203.0.113.11", "Osaka",
              "SoftBank Hikari", 96, "residential ISP, fraud score 7"),
            c("jp-provider-2", "datacenter", 82, "203.0.113.12", "Tokyo",
              "Amazon AWS", 58, "hosting/proxy flag on exit IP")
        ),
        "HK" to listOf(
            c("hk-provider-0", "residential", 6, "203.0.113.10", "Hong Kong",
              "HKBN", 44, "residential ISP, fraud score 6"),
            c("hk-provider-1", "carrier", 18, "203.0.113.11", "Hong Kong",
              "HGC", 61, "not residential, not hosting (carrier/business)"),
            c("hk-provider-2", "datacenter", 77, "203.0.113.12", "Hong Kong",
              "Alibaba Cloud", 33, "hosting/proxy flag on exit IP")
        )
    )

    fun winner(code: String): Winner {
        val best = candidates[code]?.firstOrNull { it.tier == "residential" }
        return if (best == null) Winner(
            code, null, null, null, null, null, null, null, null,
            "not screened yet (demo)", demo = true
        ) else Winner(
            code, best.provider, best.tier, best.city, best.isp, best.exitIp,
            best.fraudScore, best.ms,
            "https://dem••••••@${code.lowercase()}.proxy.demo.invalid:443",
            null, demo = true
        )
    }
}

/** Thin JSON client for the DevxyzMapper screening service. */
object ApiClient {
    private fun request(base: String, method: String, path: String,
                        token: String, body: String?): JSONObject {
        val conn = URL(base.trimEnd('/') + path).openConnection()
                as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        if (token.isNotEmpty()) conn.setRequestProperty("X-Mapper-Token", token)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream
                     else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        return JSONObject(text)
    }

    fun health(base: String, token: String): JSONObject =
        request(base, "GET", "/health", token, null)

    fun screen(base: String, token: String, country: String, limit: Int): JSONObject =
        request(base, "POST", "/screen", token,
                JSONObject().put("country", country).put("limit", limit).toString())

    fun job(base: String, token: String, id: String): JSONObject =
        request(base, "GET", "/jobs/$id", token, null)

    fun export(base: String, token: String, country: String): JSONObject =
        request(base, "GET", "/export?country=$country", token, null)

    fun diagnostics(base: String, token: String): JSONObject =
        request(base, "GET", "/diagnostics", token, null)
}
