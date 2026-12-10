package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.net.CloudHttpException
import com.xcloud.tclnative.net.CloudRequestException
import com.xcloud.tclnative.settings.CloudOffering

internal enum class CloudConnectionStep { AUTHORIZATION, CONSOLE_TOKEN, CATALOG }

private val connectionStages = setOf("AUTH_REFRESH", "AUTH_XBL", "AUTH_XSTS", "AUTH_GSSV", "CONSOLE_TOKEN", "CONSOLE_CONNECT", "CATALOG")
private val serviceCode = Regex("[A-Za-z0-9_.-]{1,80}")
private val versionName = Regex("[A-Za-z0-9_.-]{1,48}")

/** Only technical fields are copied. Response bodies, error messages and request IDs stay out of the report. */
internal fun cloudConnectionDiagnostic(error: Throwable, step: CloudConnectionStep, version: String): String =
    "xCLOUD ${safeVersion(version)}\nOFFERING=CLOUDGAMING\n${cloudConnectionFailure(error, step)}"

internal fun cloudOfferingDiagnostic(version: String, country: String?, outcomes: Map<CloudOffering, Result<Unit>>): String =
    buildString {
        appendLine("xCLOUD ${safeVersion(version)}")
        appendLine("CONNECTION_COUNTRY=${country?.let(::validCountryCode) ?: "UNKNOWN"} (Cloudflare)")
        CloudOffering.entries.forEachIndexed { index, offering ->
            if (index > 0) appendLine()
            val outcome = outcomes.getValue(offering)
            val status = outcome.exceptionOrNull()?.let { cloudConnectionFailure(it, CloudConnectionStep.AUTHORIZATION) }
                ?: "AUTH_GSSV / OK"
            append("${offering.name} / $status")
        }
    }

private fun safeVersion(version: String) = version.takeIf(versionName::matches) ?: "?"

private fun cloudConnectionFailure(error: Throwable, step: CloudConnectionStep): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val http = causes.filterIsInstance<CloudHttpException>().firstOrNull()
    val request = causes.filterIsInstance<CloudRequestException>().firstOrNull()
    val failure = SessionFailure.from(error)
    val status = http?.status?.takeIf { it in 100..599 }
    val stage = sequenceOf(http?.stage, request?.stage, error.message?.substringBefore(':'))
        .filterNotNull().firstOrNull { it in connectionStages } ?: step.name
    return buildString {
        append(stage)
        if (failure.kind != FailureKind.HTTP || status == null) append(" / ").append(failure.kind.name)
        status?.let { append(" / HTTP ").append(it) }
        http?.serviceCode?.takeIf(serviceCode::matches)?.let { append(" / ").append(it) }
        failure.exceptionType?.takeIf { http == null }?.let { append(" / ").append(it) }
    }
}
