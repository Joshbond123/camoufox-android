package com.camoufox.browser.vpn.warp

import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Real [WarpTransport] over OkHttp + org.json.
 *
 * Timeouts follow the Proton integration's discipline (short connect, longer
 * read); non-2xx responses become [WarpException] with the status code and a
 * short body snippet (never the full body — it could contain tokens).
 */
class WarpHttp(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build(),
) : WarpTransport {

    override fun post(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject =
        execute(request(url, body, headers, "POST"))

    override fun patch(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject =
        execute(request(url, body, headers, "PATCH"))

    override fun get(url: String, headers: Map<String, String>): JsonObject {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }.get().build()
        return execute(req)
    }

    private fun request(
        url: String,
        body: Map<String, Any?>,
        headers: Map<String, String>,
        method: String,
    ): Request {
        val json = JSONObject(body as Map<*, *>).toString()
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }.method(method, json.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        return req
    }

    private fun execute(request: Request): JsonObject {
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                val snippet = text.take(200).replace(Regex("\\s+"), " ")
                throw WarpException("WARP API HTTP ${resp.code}: $snippet")
            }
            return try {
                Jso(JSONObject(text))
            } catch (e: Exception) {
                throw WarpException("WARP API response is not JSON", e)
            }
        }
    }
}

/** Synchronous convenience for tests/callers that already block. */
fun WarpTransport.postBlocking(url: String, body: Map<String, Any?>, headers: Map<String, String>): JsonObject =
    post(url, body, headers)

internal class Jso(private val delegate: JSONObject) : JsonObject {
    override fun string(key: String): String =
        delegate.getString(key)

    override fun optionalString(key: String): String? =
        if (delegate.has(key) && !delegate.isNull(key)) delegate.getString(key) else null

    override fun obj(key: String): JsonObject = Jso(delegate.getJSONObject(key))

    override fun list(key: String): List<JsonObject> {
        val arr: JSONArray = delegate.getJSONArray(key)
        return (0 until arr.length()).map { Jso(arr.getJSONObject(it)) }
    }
}
