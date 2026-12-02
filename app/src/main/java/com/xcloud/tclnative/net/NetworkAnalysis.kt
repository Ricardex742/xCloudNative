package com.xcloud.tclnative.net

import com.xcloud.tclnative.signaling.CloudProtocol
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class NetworkAnalysisStage { SERVER, DOWNLOAD, SESSION }

internal data class NetworkAnalysisResult(
    val bitrateMbps: Double?,
    val latencyMs: Double?,
    val lossPercent: Double? = null
)

internal class NetworkAnalysis(
    private val downloadUrl: HttpUrl = "https://speed.cloudflare.com/__down?bytes=2097152".toHttpUrl(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()
) {
    suspend fun measure(baseUri: String, stage: (NetworkAnalysisStage) -> Unit): NetworkAnalysisResult {
        stage(NetworkAnalysisStage.SERVER)
        val server = runCatching { CloudProtocol.sessionUrl(baseUri, "/") }.getOrNull()?.takeIf { it.isHttps }
        val latency = server?.let { url ->
            sample {
                val request = Request.Builder().url(url).head().build()
                val started = System.nanoTime()
                client.newCall(request).readResponse { (System.nanoTime() - started) / 1_000_000.0 }
            }
        }
        stage(NetworkAnalysisStage.DOWNLOAD)
        val speed = sample {
            val request = Request.Builder().url(downloadUrl)
                .header("Accept-Encoding", "identity").header("Cache-Control", "no-store").build()
            client.newCall(request).readResponse { response ->
                val body = response.body?.takeIf { response.isSuccessful } ?: return@readResponse null
                val buffer = ByteArray(8192)
                val input = body.byteStream()
                var total = 0
                val started = System.nanoTime()
                while (total < DOWNLOAD_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, DOWNLOAD_BYTES - total))
                    if (read <= 0) break
                    total += read
                }
                val elapsed = System.nanoTime() - started
                if (total < DOWNLOAD_BYTES || elapsed <= 0) null else total * 8000.0 / elapsed
            }
        }
        return NetworkAnalysisResult(speed, latency)
    }

    private suspend fun sample(block: suspend () -> Double?): Double? =
        try { block() } catch (_: IOException) { null }

    private companion object {
        const val DOWNLOAD_BYTES = 2 * 1024 * 1024
    }
}
