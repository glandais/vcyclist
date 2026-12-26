package io.github.glandais.map

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Fetches a single map tile.
 *
 * An interface rather than a hard-wired HTTP call so the renderer can be tested without a
 * network — a test that reaches the internet is a test that will eventually fail in CI for an
 * unrelated reason, and hammering a public tile server from a test suite is exactly the abuse
 * the usage policies forbid.
 */
fun interface TileFetcher {
    /**
     * @return the encoded image bytes, or `null` when the tile is unavailable. Returning `null`
     *   rather than throwing is deliberate: a map with one missing tile is more useful than an
     *   exception, and a tile server dropping a request should not fail a whole render.
     *   Whether a missing tile *does* fail the render is the caller's decision, not the
     *   fetcher's: `TileMapProducer` makes it through its [MissingTilePolicy]. A fetcher that
     *   throws to force the issue is no longer needed — and would bypass the cache's handling.
     */
    fun fetch(url: String): ByteArray?
}

/**
 * [TileFetcher] over HTTP.
 *
 * ## Tile usage policy — read before choosing a URL
 *
 * Every public tile server imposes a usage policy, and OpenStreetMap's in particular requires a
 * **valid identifying User-Agent** and forbids bulk downloading. A generic or absent User-Agent
 * gets the source IP banned. That is why [userAgent] has no permissive default and why
 * `TileMapProducer` takes the URL pattern as a mandatory argument: choosing the source is the
 * caller's decision, and so is complying with its terms.
 *
 * @param userAgent sent on every request. Must identify the application.
 * @param timeout for the whole exchange, body included; a slow tile should not stall a whole render.
 * @param httpClient follows redirects by default, except from HTTPS to HTTP.
 */
class HttpTileFetcher(
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val timeout: Duration = Duration.ofSeconds(15),
    private val httpClient: HttpClient = defaultHttpClient(),
) : TileFetcher {
    init {
        require(userAgent.isNotBlank()) { "A tile server requires an identifying User-Agent" }
    }

    override fun fetch(url: String): ByteArray? {
        val request =
            HttpRequest
                .newBuilder(URI.create(url))
                .setHeader("User-Agent", userAgent)
                .timeout(timeout)
                .GET()
                .build()
        // Not `send`: the request's own timeout stops counting once the headers are in, and a body
        // that stalls would then hold the render for ever.
        val exchange = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
        return try {
            val response = exchange.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
            // The status is checked before the body is used: streaming it straight to the cache
            // file would cache a 404 or a rate-limit page AS the tile, and render it as garbage.
            // An error response is simply no tile.
            if (response.statusCode() in 200..299) response.body().takeIf { it.isNotEmpty() } else null
        } catch (e: TimeoutException) {
            exchange.cancel(true)
            null
        } catch (e: ExecutionException) {
            if (e.cause is java.io.IOException) null else throw e.cause ?: e
        } catch (e: InterruptedException) {
            exchange.cancel(true)
            Thread.currentThread().interrupt()
            null
        }
    }

    companion object {
        /**
         * Identifies vcyclist to tile servers. Keep it specific: this string is what a server
         * operator sees and what they block if the traffic misbehaves.
         */
        const val DEFAULT_USER_AGENT: String = "vcyclist (https://github.com/glandais/vcyclist)"
    }
}

/** The client of both `HttpTileFetcher(…)` and its Java factory. The JDK's own default follows no redirect. */
internal fun defaultHttpClient(): HttpClient =
    HttpClient
        .newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
