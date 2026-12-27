package com.zerobuffer.cast.data

import android.util.Log
import com.zerobuffer.cast.protocol.FilmNumbers
import com.zerobuffer.cast.protocol.Protocol
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Asks Wikidata which film or series a public number in an address stands for ([FilmNumbers]). It is sent that number
 * and nothing else: not the site, not the page, not who is asking.
 */
class NameLookup(private val http: HttpClient) {
    /** Asked before without an answer, or being asked now. */
    private val asked = HashSet<FilmNumbers.Number>()

    /** Main thread. Null when the address has no such number, nobody knows it, or there is no connection. */
    suspend fun find(url: String): String? {
        val number = FilmNumbers.of(url) ?: return null
        if (!asked.add(number)) return null
        return try {
            val hit = ask("query", "list" to "search", "srsearch" to "haswbstatement:${number.property}=${number.value}", "srlimit" to "1", "srprop" to "")
                ?.get("query")?.jsonObject?.get("search")?.jsonArray?.firstOrNull()?.jsonObject
            val id = hit?.get("title")?.jsonPrimitive?.content ?: return null
            val labels = ask("wbgetentities", "ids" to id, "props" to "labels", "languages" to "en|mul", "languagefallback" to "1")
                ?.get("entities")?.jsonObject?.get(id)?.jsonObject?.get("labels")?.jsonObject
            val name = (labels?.get("en") ?: labels?.get("mul"))?.jsonObject?.get("value")?.jsonPrimitive?.content?.trim()
            name?.takeIf { it.length in 1..120 }?.also { asked -= number }
        } catch (e: CancellationException) {
            asked -= number
            throw e
        } catch (t: Throwable) {
            asked -= number // no connection: worth another try later
            Log.d("NameLookup", "No name: ${t.message}")
            null
        }
    }

    private suspend fun ask(action: String, vararg parameters: Pair<String, String>): JsonObject? {
        val response = http.get("https://www.wikidata.org/w/api.php") {
            header(HttpHeaders.UserAgent, "Rouge/2.0 (Android)")
            parameter("action", action)
            parameter("format", "json")
            parameters.forEach { (name, value) -> parameter(name, value) }
            timeout { requestTimeoutMillis = 6_000 }
        }
        return if (response.status.isSuccess()) Protocol.json.parseToJsonElement(response.bodyAsText()).jsonObject else null
    }
}
