package io.github.romanvht.byedpi.utility

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.coroutines.coroutineContext

data class SiteProbe(
    val site: String,
    val successCount: Int,
    val totalCount: Int,
    val avgLatencyMs: Long?,
    val httpCode: Int?
)

/** How much of a page a test reads: blocking cuts a page off long before this. */
private const val MAX_BODY_BYTES = 1024L * 1024

/** A whole request may take this many times its timeout, which by itself only limits each read. */
private const val BODY_TIMEOUTS = 4

/**
 * Reads a response's body, at most [maxBytes] of it, and says whether it arrived: a page that ends
 * early, breaks off or is still coming at [deadlineNanos] did not.
 */
internal suspend fun bodyArrived(
    body: InputStream?,
    declaredLength: Long,
    maxBytes: Long,
    deadlineNanos: Long,
    nanoTime: () -> Long = System::nanoTime
): Boolean {
    val expected = if (declaredLength > 0) minOf(declaredLength, maxBytes) else maxBytes
    var read = 0L
    try {
        val buffer = ByteArray(8192)
        while (body != null && read < expected) {
            coroutineContext.ensureActive()
            if (nanoTime() - deadlineNanos > 0) return false
            val count = body.read(buffer, 0, minOf(expected - read, buffer.size.toLong()).toInt())
            if (count == -1) break
            read += count
        }
    } catch (_: IOException) {
        return false
    }
    return declaredLength <= 0L || read >= expected
}

class SiteCheckUtils(
    private val proxyIp: String,
    private val proxyPort: Int
) {

    suspend fun checkSitesAsync(
        sites: List<String>,
        requestsCount: Int,
        requestTimeout: Long,
        concurrentRequests: Int,
        maxBytes: Long = MAX_BODY_BYTES,
        onSiteProbed: suspend (SiteProbe) -> Unit
    ) {
        val semaphore = Semaphore(concurrentRequests)
        withContext(Dispatchers.IO) {
            sites.map { site ->
                async {
                    semaphore.withPermit {
                        val probe = checkSiteAccess(site, requestsCount, requestTimeout, maxBytes)
                        coroutineContext.ensureActive()
                        onSiteProbed(probe)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun checkSiteAccess(
        site: String,
        requestsCount: Int,
        timeout: Long,
        maxBytes: Long
    ): SiteProbe = withContext(Dispatchers.IO) {
        var responseCount = 0
        var latencySum = 0L
        var lastCode: Int? = null

        val formattedUrl = if (site.startsWith("http://") || site.startsWith("https://")) site
        else "https://$site"

        val url = try {
            URL(formattedUrl)
        } catch (_: Exception) {
            Log.e("SiteChecker", "Invalid URL: $formattedUrl")
            return@withContext SiteProbe(site, 0, requestsCount, null, null)
        }

        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(proxyIp, proxyPort))

        repeat(requestsCount) { attempt ->
            coroutineContext.ensureActive()
            Log.i("SiteChecker", "Attempt ${attempt + 1}/$requestsCount for $site")

            var connection: HttpURLConnection? = null
            try {
                connection = url.openConnection(proxy) as HttpURLConnection
                connection.connectTimeout = (timeout * 1000).toInt()
                connection.readTimeout = (timeout * 1000).toInt()
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("Connection", "close")

                val startedAt = System.nanoTime()
                val responseCode = connection.responseCode
                val latencyMs = (System.nanoTime() - startedAt) / 1_000_000
                val declaredLength = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    connection.contentLengthLong
                } else {
                    connection.contentLength.toLong()
                }

                val body = if (responseCode in 200..299) connection.inputStream else connection.errorStream

                if (bodyArrived(body, declaredLength, maxBytes, startedAt + BODY_TIMEOUTS * timeout * 1_000_000_000)) {
                    Log.i("SiteChecker", "Response for $site: $responseCode, Declared: $declaredLength")
                    responseCount++
                    latencySum += latencyMs
                    lastCode = responseCode
                } else {
                    Log.w("SiteChecker", "Block detected for $site, Declared: $declaredLength")
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SiteChecker", "Error accessing $site: ${e.message}")
            } finally {
                connection?.disconnect()
            }
        }

        SiteProbe(
            site = site,
            successCount = responseCount,
            totalCount = requestsCount,
            avgLatencyMs = if (responseCount > 0) latencySum / responseCount else null,
            httpCode = lastCode
        )
    }
}
