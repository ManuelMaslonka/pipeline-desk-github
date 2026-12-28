package com.maslonka.cirunner

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.util.io.HttpRequests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Instant

/** JSON over the IDE's HTTP stack, which applies its proxy and certificate settings. */
class CiHttp(private val token: suspend () -> String) {
    suspend fun json(url: String, body: JsonElement? = null): JsonElement = try {
        JsonParser.parseString(text(url, body))
    } catch (e: JsonParseException) {
        // Typically the login page of a proxy or a VPN.
        throw CiException("${URI(url).host} did not answer with JSON. Check the proxy or VPN.", e)
    }

    suspend fun text(url: String, body: JsonElement? = null, accept: String = "application/json"): String {
        val authorization = "Bearer ${token()}"
        val host = URI(url).host
        val request = if (body == null) HttpRequests.request(url) else HttpRequests.post(url, "application/json")
        return withContext(Dispatchers.IO) {
            try {
                request.accept(accept)
                    .productNameAsUserAgent()
                    .isReadResponseOnError(true)
                    // The tuner runs again after a redirect, and the token must not leave the server.
                    .tuner { if (it.url.host == host) it.setRequestProperty("Authorization", authorization) }
                    .connect {
                        if (body != null) it.write(body.toString())
                        it.readString()
                    }
            } catch (e: HttpRequests.HttpStatusException) {
                throw CiException(errorMessage(e.statusCode, e.message.orEmpty()), e, e.statusCode)
            } catch (e: IOException) {
                throw CiException("Cannot reach $host: ${e.message}", e)
            }
        }
    }
}

internal fun errorMessage(status: Int, body: String): String {
    val json = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
    val detail = json?.let { it["message"] ?: it["error"] }?.text() ?: body.take(200)
    return if (status == 401) "The server rejected your IDE account. Log in again in Settings. ($detail)" else "$detail (HTTP $status)"
}

fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

fun JsonElement.text(): String = if (isJsonPrimitive) asString else toString()

fun JsonObject.string(name: String): String? = this[name]?.takeUnless { it.isJsonNull }?.text()

fun JsonObject.instant(name: String): Instant? = string(name)?.let(Instant::parse)

fun JsonElement.objects(): List<JsonObject> = asJsonArray.map { it.asJsonObject }
