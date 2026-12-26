package app.bevon.vattar.core.net

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray

/**
 * Reads an HTTP response body into UTF-8 text while enforcing a strict byte cap
 * both via `Content-Length` (before reading) and on the streaming channel (protecting
 * against chunked/gzipped `OutOfMemoryError` payloads).
 */
internal suspend fun HttpResponse.readBoundedUtf8(
    maxBytes: Long,
    errorLabel: String
): String {
    val contentLength = headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (contentLength != null && contentLength > maxBytes) {
        throw IllegalStateException("$errorLabel response exceeded maximum allowed size")
    }
    val packet = bodyAsChannel().readRemaining(maxBytes + 1L)
    val bytes = packet.readByteArray()
    if (bytes.size.toLong() > maxBytes) {
        throw IllegalStateException("$errorLabel response exceeded maximum allowed size")
    }
    return bytes.decodeToString()
}

/**
 * Strips ISO control characters and Unicode BiDi override/isolate/mark characters
 * from untrusted device or API strings.
 */
internal fun sanitizeDisplayName(raw: String, maxLen: Int = 120): String =
    raw.filterNot { ch ->
        ch.isISOControl() ||
            ch == '\u200E' || ch == '\u200F' || ch == '\u061C' ||
            ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
    }.trim().take(maxLen)
