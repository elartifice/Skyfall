package dev.skyfall.update

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/** Unauthenticated GitHub API read. Callers treat [FetchOutcome.Offline] and rate limits as quiet failures. */
object ReleaseClient {
    fun fetch(url: String): FetchOutcome {
        val connection = open(url, "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        return try {
            val status = connection.responseCode
            val remaining = connection.getHeaderField("X-RateLimit-Remaining")
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = readLimited(stream, if (status in 200..299) 1_000_000 else 8_192)
            when (val classified = ReleaseHttp.classify(status, remaining, body)) {
                is FetchOutcome.Ok -> FetchOutcome.Ok(body)
                else -> classified
            }
        } catch (_: UnknownHostException) {
            FetchOutcome.Offline
        } catch (_: ConnectException) {
            FetchOutcome.Offline
        } catch (_: SocketTimeoutException) {
            FetchOutcome.Offline
        } catch (_: IOException) {
            FetchOutcome.Offline
        } finally {
            connection.disconnect()
        }
    }

    internal fun open(url: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 30_000
            useCaches = false
            setRequestProperty("User-Agent", "Skyfall")
            setRequestProperty("Accept", accept)
        }

    internal fun readLimited(stream: InputStream?, limit: Int): String {
        if (stream == null || limit <= 0) return ""
        return stream.bufferedReader().use { reader ->
            val buffer = CharArray(limit)
            var total = 0
            while (total < limit) {
                val count = reader.read(buffer, total, limit - total)
                if (count < 0) break
                total += count
            }
            String(buffer, 0, total)
        }
    }
}
