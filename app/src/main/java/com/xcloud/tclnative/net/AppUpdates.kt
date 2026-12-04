package com.xcloud.tclnative.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal sealed interface AppUpdate {
    data object Current : AppUpdate
    data object ApkUnavailable : AppUpdate
    data class Available(val version: String, val apk: String) : AppUpdate
}

internal class AppUpdates(
    private val endpoint: HttpUrl = "https://api.github.com/repos/Ricardex742/xCloudNative/releases/latest".toHttpUrl(),
    private val client: OkHttpClient = http
) {
    suspend fun check(installedName: String): AppUpdate {
        val installed = Version.parse(installedName) ?: throw IOException("UPDATE_INSTALLED_VERSION")
        val request = Request.Builder().url(endpoint).header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28").build()
        val release = client.newCall(request).readResponse {
            JSONObject(it.checkedBody("APP_UPDATE", maxBytes = 256L * 1024))
        }
        val tag = release.getString("tag_name")
        val latest = Version.parse(tag.removePrefix("v")) ?: throw IOException("UPDATE_RELEASE_VERSION")
        if (!tag.startsWith("v") || latest.preview || release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw IOException("UPDATE_UNEXPECTED_RELEASE")
        }
        if (latest <= installed) return AppUpdate.Current
        val name = tag.substring(1)
        val filename = "xCLOUD-$name.apk"
        val download = "https://github.com/Ricardex742/xCloudNative/releases/download/$tag/$filename"
        val assets = release.getJSONArray("assets")
        val hasOfficialApk = (0 until assets.length()).any { index ->
            val item = assets.optJSONObject(index) ?: return@any false
            item.optString("name") == filename && item.optString("state") == "uploaded" &&
                item.optLong("size") > 0 && item.optString("browser_download_url") == download
        }
        return if (hasOfficialApk) AppUpdate.Available(name, download) else AppUpdate.ApkUnavailable
    }

    private data class Version(val major: Int, val minor: Int, val patch: Int, val preview: Boolean) : Comparable<Version> {
        override fun compareTo(other: Version) = compareValuesBy(this, other, Version::major, Version::minor,
            Version::patch, { !it.preview })

        companion object {
            private val pattern = Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})(-[a-zA-Z0-9.-]+)?")
            fun parse(value: String): Version? = pattern.matchEntire(value)?.destructured?.let { (a, b, c, suffix) ->
                Version(a.toInt(), b.toInt(), c.toInt(), suffix.isNotEmpty())
            }
        }
    }

    companion object {
        private val http = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).followRedirects(false).build()
    }
}
