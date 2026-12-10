package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.net.checkedBody
import com.xcloud.tclnative.net.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

private val countryCodes by lazy { Locale.getISOCountries().toSet() }

internal fun validCountryCode(value: String): String? = value.takeIf { it in countryCodes }

internal fun parseConnectionCountry(trace: String): String? = trace.lineSequence()
    .filter { it.startsWith("loc=") }
    .singleOrNull()?.removePrefix("loc=")?.let(::validCountryCode)

/** The probe keeps only Cloudflare's country code and uses no Xbox session data. */
internal object ConnectionCountry {
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val request = Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace").build()

    suspend fun lookup(): String? = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).readResponse { parseConnectionCountry(it.checkedBody("COUNTRY", maxBytes = 4096)) }
        } catch (_: IOException) {
            null
        }
    }
}
