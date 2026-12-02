package com.xcloud.tclnative.net

import com.xcloud.tclnative.auth.CloudRegion
import com.xcloud.tclnative.diagnostics.ReportMetric
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.settings.TransmissionPreset
import com.xcloud.tclnative.signaling.CloudProtocol
import com.xcloud.tclnative.webrtc.StreamMetrics
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    val lossPercent: Double? = null,
    val durationSeconds: Double? = null,
    val downloadBytes: Long? = null,
    val liveSamples: Int? = null
)

internal fun summarizeLiveNetwork(samples: List<StreamMetrics>, durationSeconds: Double): NetworkAnalysisResult {
    fun mean(field: (StreamMetrics) -> Double?): Double? = samples.mapNotNull(field)
        .filter { it.isFinite() && it >= 0 }.takeIf { it.isNotEmpty() }?.average()
    val counts = samples.mapNotNull { s ->
        val received = s.receivedPackets ?: return@mapNotNull null
        val lost = s.lostPackets ?: return@mapNotNull null
        if (received < 0 || lost < 0) null else received to lost
    }
    val lost = counts.sumOf { it.second }
    val total = lost + counts.sumOf { it.first }
    val loss = if (total > 0) 100.0 * lost / total else mean(StreamMetrics::packetLossPercent)
    return NetworkAnalysisResult(mean(StreamMetrics::bitrateMbps), mean(StreamMetrics::rttMs), loss,
        durationSeconds = durationSeconds, liveSamples = samples.size)
}

internal data class RegionMeasurement(val region: CloudRegion, val httpsMs: Double?)
internal data class PlayedRegionRtt(val milliseconds: Double, val endedAtMs: Long)

internal data class RegionComparison(val regions: List<RegionMeasurement>, val downloadMbps: Double?) {
    fun playedRtt(history: List<SessionReport>, nowMs: Long): Map<CloudRegion, PlayedRegionRtt> = buildMap {
        for (report in history.sortedByDescending(SessionReport::endedAtMs)) {
            if (nowMs - report.endedAtMs !in 0..TimeUnit.DAYS.toMillis(7)) continue
            val region = regions.firstOrNull { it.region.name.equals(report.cloudRegion, ignoreCase = true) }?.region ?: continue
            val rtt = report.metrics[ReportMetric.RTT]?.percentiles?.takeIf { it.samples >= 3 } ?: continue
            if (region !in this) put(region, PlayedRegionRtt(rtt.p50, report.endedAtMs))
        }
    }

    fun suggestedPreset(playedMs: Double): TransmissionPreset? {
        val speed = downloadMbps ?: return null
        return when {
            speed < 12 -> TransmissionPreset.ECONOMY
            playedMs >= 85 -> TransmissionPreset.LATENCY
            else -> TransmissionPreset.BALANCED
        }
    }
}

internal class NetworkAnalysis(
    private val downloadUrl: HttpUrl = "https://speed.cloudflare.com/__down?bytes=50000000".toHttpUrl(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build(),
    private val downloadClockNanos: () -> Long = System::nanoTime
) {
    private val downloadClient = client.newBuilder().callTimeout(15, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS).build()

    suspend fun measure(baseUri: String, stage: (NetworkAnalysisStage) -> Unit): NetworkAnalysisResult {
        stage(NetworkAnalysisStage.SERVER)
        val latency = representativeHttps(baseUri)
        stage(NetworkAnalysisStage.DOWNLOAD)
        val download = measureDownload()
        return NetworkAnalysisResult(download?.mbps, latency, durationSeconds = download?.seconds, downloadBytes = download?.bytes)
    }

    suspend fun compare(regions: List<CloudRegion>, stage: (NetworkAnalysisStage) -> Unit): RegionComparison {
        stage(NetworkAnalysisStage.SERVER)
        val rows = regions.distinctBy { it.name }.chunked(4).flatMap { batch ->
            coroutineScope {
                batch.map { region -> async {
                    RegionMeasurement(region, representativeHttps(region.baseUri))
                } }.awaitAll()
            }
        }
        stage(NetworkAnalysisStage.DOWNLOAD)
        return RegionComparison(rows, measureDownload()?.mbps)
    }

    private suspend fun representativeHttps(baseUri: String): Double? {
        val first = measureHttps(baseUri) ?: return null
        val attempts = listOfNotNull(first, measureHttps(baseUri), measureHttps(baseUri)).sorted()
        return if (attempts.size == 2) attempts.average() else attempts[attempts.size / 2]
    }

    private suspend fun measureHttps(baseUri: String): Double? {
        val server = runCatching { CloudProtocol.sessionUrl(baseUri, "/") }.getOrNull()?.takeIf { it.isHttps }
            ?: return null
        return sample {
            val request = Request.Builder().url(server).head().build()
            val started = System.nanoTime()
            client.newCall(request).readResponse { response ->
                if (response.code >= 500 || response.code == 429) null else (System.nanoTime() - started) / 1_000_000.0
            }
        }
    }

    private data class Download(val bytes: Long, val seconds: Double) {
        val mbps get() = bytes * 8.0 / seconds / 1_000_000
    }

    private suspend fun measureDownload(): Download? {
        val request = Request.Builder().url(downloadUrl)
            .header("Accept-Encoding", "identity").header("Cache-Control", "no-store").build()
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        var started: Long? = null
        for (chunk in 1..2) {
            val before = total
            val limit = DOWNLOAD_CHUNK_BYTES * chunk
            val completed = sample {
                downloadClient.newCall(request).readResponse { response ->
                    val body = response.body?.takeIf { response.isSuccessful } ?: return@readResponse false
                    val input = body.byteStream()
                    val start = started ?: downloadClockNanos().also { started = it }
                    while (total < limit && downloadClockNanos() - start < DOWNLOAD_NANOS) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
                        if (read <= 0) break
                        total += read
                    }
                    total - before == DOWNLOAD_CHUNK_BYTES && downloadClockNanos() - start < DOWNLOAD_NANOS
                }
            }
            if (completed != true) break
        }
        val start = started ?: return null
        val seconds = (downloadClockNanos() - start) / 1_000_000_000.0
        if (seconds <= 0 || total < 32_768 || (total < DOWNLOAD_CHUNK_BYTES && seconds < 1.0)) return null
        return Download(total, seconds)
    }

    private suspend fun <T> sample(block: suspend () -> T?): T? =
        try { block() } catch (_: IOException) { null }

    private companion object {
        const val DOWNLOAD_CHUNK_BYTES = 50_000_000L
        const val DOWNLOAD_NANOS = 10_000_000_000L
    }
}
