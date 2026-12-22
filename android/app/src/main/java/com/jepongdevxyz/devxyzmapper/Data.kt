package com.jepongdevxyz.devxyzmapper

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

// Real data only (v1.3.0): countries come from the user's own
// separate URnetwork account. Shape verified live 2026-12-22:
// GET /network/provider-locations (83 locations) -> location_id,
// country, country_code, provider_count, stable, strong_privacy.
// Nothing is shown until it is measured on this phone.
data class Country(val code: String, val name: String, val providers: Int,
                   val locationId: String = "", val stable: Boolean = true,
                   val strongPrivacy: Boolean = false)

/** Thin JSON client for the optional DevxyzMapper screening service. */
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


    fun diagnostics(base: String, token: String): JSONObject =
        request(base, "GET", "/diagnostics", token, null)
}
