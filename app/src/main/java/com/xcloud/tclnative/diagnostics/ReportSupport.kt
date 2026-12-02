package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.io.IOException

object NetworkSnapshot {
    fun read(context: Context): String = runCatching {
        val manager=context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps=manager?.getNetworkCapabilities(manager.activeNetwork) ?: return@runCatching UiText.text("Rede não informada")
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> UiText.text("Rede móvel")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val wifi=runCatching { (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo }.getOrNull()
                val band=when(wifi?.frequency ?: 0) { in 2400..2500 -> " • 2,4 GHz"; in 4900..5900 -> " • 5 GHz"; in 5925..7125 -> " • 6 GHz"; else -> "" }
                val speed=wifi?.linkSpeed?.takeIf { it>0 }?.let { " • enlace $it Mbps" } ?: ""
                "Wi-Fi$band$speed"
            }
            else -> UiText.text("Outra rede")
        }
    }.getOrDefault(UiText.text("Rede não informada"))
}

/** Retains a short local history and accepts the previous single-report format. */
class SessionReportStore(context: Context) {
    private val prefs=context.applicationContext.getSharedPreferences("session_diagnostic",Context.MODE_PRIVATE)
    @Synchronized fun save(r: SessionReport) {
        val data=JSONObject().put("schema",1).put("game",r.game).put("device",r.device).put("network",r.network)
            .put("profile",r.requestedProfile).put("presentationFps",r.presentationFps).put("duration",r.durationMs)
            .put("observed",r.observedMs).put("samples",r.samples).put("endedAt",r.endedAtMs).put("end",r.end.name)
            .put("resolution",r.resolution).put("codec",r.codec).put("decoder",r.decoder).put("efficient",r.efficient)
            .put("videoBytes",r.videoBytes).put("receivedBytes",r.receivedBytes).put("uploadedBytes",r.uploadedBytes)
            .put("inputBytes",r.inputBytes).put("inputDetails",r.inputDetails?.take(SessionReport.MAX_INPUT_DETAILS)).put("dropped",r.droppedFrames).put("pointers",r.pointerEvents)
            .put("waits",r.inputWaits).put("coalesced",r.inputCoalesced).put("stallMs",r.stalledMs)
            .put("stalls",r.stalledEvents).put("noData",r.stalledWithoutDataMs).put("withData",r.stalledWithDataMs).put("score",r.score)
        data.put("health", r.health.json()).put("cloudRegion", r.cloudRegion?.take(100))
        r.mediaDetails?.let { data.put("mediaDetails", SessionReport.boundMediaDetails(it)) }
        r.videoDelivery?.let { data.put("videoDelivery", it.json()) }
        r.timeline?.let { data.put("timeline", it.json()) }
        r.failure?.let { data.put("failure",it.json()) }
        r.interruption?.let { data.put("interruption",it.json()) }
        r.interruptionDetails?.let { data.put("interruptionDetails",it.take(SessionReportTracker.MAX_INTERRUPTION_DETAILS)) }
        val metrics=JSONObject()
        r.metrics.forEach { (key,m) -> metrics.put(key.name,JSONObject().put("avg",m.average).put("min",m.minimum)
            .put("peak",m.peak).put("samples",m.samples).put("percentiles",m.percentiles?.json())) }
        data.put("metrics",metrics)
        data.put("recovery",JSONObject().apply { r.recovery.forEach { (k,v) -> put(k.name,v) } })
        val archived = archivedRows()
        val entries = org.json.JSONArray()
        latestRow()?.let { entries.put(it) }
        for (i in 0 until minOf(archived.length(), 9 - entries.length())) {
            archived.optJSONObject(i)?.let { entries.put(it) }
        }
        if (!prefs.edit().putString("last", data.toString()).putString("history", entries.toString()).commit())
            throw IOException(UiText.text("Não foi possível salvar o diagnóstico neste aparelho."))
    }

    fun read(): SessionReport? = latestRow()?.let(::decode)

    fun history(): List<SessionReport> = buildList {
        read()?.let(::add)
        val rows = archivedRows()
        for (i in 0 until minOf(rows.length(), 9)) rows.optJSONObject(i)?.let(::decode)?.let(::add)
    }

    private fun latestRow(): JSONObject? = prefs.getString("last", null)?.takeIf { it.length <= 100_000 }?.let {
        runCatching { JSONObject(it) }.getOrNull()
    }

    private fun archivedRows(): org.json.JSONArray = prefs.getString("history", null)
        ?.takeIf { it.length <= 1_048_576 }
        ?.let { runCatching { org.json.JSONArray(it) }.getOrNull() }
        ?: org.json.JSONArray()

    private fun decode(d: JSONObject): SessionReport? { return try {
            if(d.optInt("schema")!=1) null else {
                fun s(k: String,n: Int=180)=d.optString(k).takeIf { it.isNotBlank() && it!="null" }?.take(n)
                fun l(k: String): Long?=if(d.has(k) && !d.isNull(k)) d.optLong(k).takeIf { it>=0 } else null
                fun n(k: String)=l(k) ?: 0
                val metrics=ReportMetric.entries.mapNotNull { key ->
                    val m=d.optJSONObject("metrics")?.optJSONObject(key.name) ?: return@mapNotNull null
                    val avg=m.optDouble("avg",Double.NaN); val low=m.optDouble("min",Double.NaN); val high=m.optDouble("peak",Double.NaN)
                    if(!avg.isFinite() || !low.isFinite() || !high.isFinite() || low<0 || avg<0 || high<low) null
                    else key to MetricSummary(avg,low,high,m.optLong("samples").coerceAtLeast(0),
                        SamplePercentiles.read(m.optJSONObject("percentiles")))
                }.toMap()
                val recovery=VideoRecoveryValues.read(d.optJSONObject("recovery"))
                SessionReport(s("game",256) ?: UiText.text("Jogo"),s("device") ?: UiText.text("Dispositivo não informado"),s("network") ?: UiText.text("Rede não informada"),
                    s("profile") ?: UiText.text("Perfil não informado"),d.optInt("presentationFps",60).coerceIn(1,250),n("duration"),n("observed"),n("samples"),n("endedAt"),
                    SessionEnd.entries.firstOrNull { it.name==d.optString("end") } ?: return null,metrics,s("resolution",48),s("codec",80),s("decoder",160),
                    if(d.has("efficient")) d.optBoolean("efficient") else null,l("videoBytes"),l("receivedBytes"),l("uploadedBytes"),n("inputBytes"),
                    l("dropped"),n("pointers"),n("waits"),n("coalesced"),n("stallMs"),n("stalls"),n("noData"),n("withData"),recovery,
                    if(d.has("score")) d.optInt("score").takeIf { it in 0..100 } else null,s("inputDetails",SessionReport.MAX_INPUT_DETAILS),SessionFailure.read(d.optJSONObject("failure")),SessionFailure.read(d.optJSONObject("interruption")),s("interruptionDetails",SessionReportTracker.MAX_INTERRUPTION_DETAILS),PlaybackTimeline.read(d.optJSONObject("timeline")),
                    s("mediaDetails",SessionReport.MAX_MEDIA_DETAILS),VideoDelivery.read(d.optJSONObject("videoDelivery")),
                    SessionHealth.read(d.optJSONObject("health")), s("cloudRegion",100))
            }
    } catch(_: Exception) { null } }
    private object VideoRecoveryValues {
        fun read(json: JSONObject?)=com.xcloud.tclnative.webrtc.VideoRecoveryAction.entries.mapNotNull { key ->
            json?.optInt(key.name)?.takeIf { it>0 }?.let { key to it }
        }.toMap()
    }
}
