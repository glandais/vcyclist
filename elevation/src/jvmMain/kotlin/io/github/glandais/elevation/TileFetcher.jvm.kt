package io.github.glandais.elevation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.imageio.ImageIO

private val httpClient: HttpClient by lazy {
    HttpClient
        .newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
}

actual suspend fun fetchTileBytes(url: String): ByteArray = withContext(Dispatchers.IO) { httpGetBytes(url) }

actual suspend fun decodeTileBytes(
    bytes: ByteArray,
    sourceUrl: String,
): RawTile = withContext(Dispatchers.IO) { decodeBytes(bytes, sourceUrl) }

actual suspend fun fetchAndDecodeTile(url: String): RawTile =
    withContext(Dispatchers.IO) {
        // One IO hop for both halves rather than the two the naive composition would take.
        decodeBytes(httpGetBytes(url), url)
    }

/**
 * The whole exchange, body included, may take this long. The JDK's own request timeout stops
 * counting once the headers are in, so a body that stalls would otherwise be waited for for ever.
 */
private const val TILE_DEADLINE_MS = 60_000L

/** Suspends rather than blocks, so that cancelling the caller aborts the exchange. */
internal suspend fun httpGetBytes(
    url: String,
    deadlineMs: Long = TILE_DEADLINE_MS,
): ByteArray {
    val request =
        HttpRequest
            .newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build()
    val response =
        withTimeoutOrNull(deadlineMs) {
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        } ?: error("Tile fetch timed out for $url: no complete answer within $deadlineMs ms")
    if (response.statusCode() !in 200..299) {
        val retryAfter =
            response
                .headers()
                .firstValue("Retry-After")
                .orElse(null)
                ?.trim()
                ?.toLongOrNull()
        throw TileFetchException(url, response.statusCode(), retryAfter)
    }
    return response.body()
}

private fun decodeBytes(
    bytes: ByteArray,
    sourceUrl: String,
): RawTile {
    val img =
        ImageIO.read(ByteArrayInputStream(bytes))
            ?: error("No ImageIO decoder for tile at ${sourceUrl.ifEmpty { "<unnamed bytes>" }}")
    val w = img.width
    val h = img.height
    val argb = IntArray(w * h).also { img.getRGB(0, 0, w, h, it, 0, w) }
    val rgba = ByteArray(w * h * 4)
    for (i in argb.indices) {
        val p = argb[i]
        rgba[i * 4] = (p shr 16).toByte()
        rgba[i * 4 + 1] = (p shr 8).toByte()
        rgba[i * 4 + 2] = p.toByte()
        rgba[i * 4 + 3] = (p shr 24).toByte()
    }
    return RawTile(w, h, rgba)
}
