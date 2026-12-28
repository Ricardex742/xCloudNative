package com.xcloud.tclnative.webrtc

import org.json.JSONException
import org.json.JSONObject

/** V2 is a pair of SCTP channels with protocol 2.0. Its report versions are 9 and 10. */
internal object InputNegotiation {
    const val LEGACY = "input"
    const val RELIABLE = "reliableinput"
    const val REPORTS = "unreliableinput"

    fun eligible(localCoOp: Boolean, nativeTouch: Boolean, nativeDesktop: Boolean) =
        !localCoOp && !nativeTouch && !nativeDesktop

    fun advertisedVersion(configuration: String): Int {
        try {
            val overrides = when (val value = JSONObject(configuration).opt("clientStreamingConfigOverrides")) {
                is JSONObject -> value
                is String -> JSONObject(value)
                else -> return 0
            }
            val input = overrides.optJSONObject("inputConfiguration") ?: return 0
            if (input.opt("useUnreliableInput") != true) return 0
            if (!input.has("inputChannelMaxVersion")) return 10
            return (input.opt("inputChannelMaxVersion") as? Int)?.takeIf { it in 9..10 } ?: 0
        } catch (_: JSONException) {
            return 0
        }
    }

    fun offer(configuration: JSONObject, maximum: Int) {
        val modern = maximum in 9..10
        fun range(min: Int, max: Int) = JSONObject().put("minVersion", min).put("maxVersion", max)
        configuration.put(LEGACY, range(1, if (modern) maximum else 8))
        if (modern) {
            configuration.put("useUnreliableInput", true)
                .put(RELIABLE, range(9, maximum)).put(REPORTS, range(9, maximum))
        }
    }

    fun select(peer: StreamingPeer, maximum: Int, answer: JSONObject?) {
        val reports = answer?.opt(REPORTS) as? Int ?: 0
        val metadata = answer?.opt(RELIABLE) as? Int ?: 0
        if (maximum in 9..10 && reports in 9..maximum && metadata in 9..maximum) {
            peer.configureInput(reports, metadata)
        } else {
            peer.configureInput(answer?.optInt(LEGACY, 0) ?: 0, 0)
        }
    }

    fun channels(offered: Boolean) = if (offered) listOf(
        REPORTS to "2.0", RELIABLE to "2.0", LEGACY to "1.0",
        "chat" to "chatV1", "control" to "controlV1", "message" to "messageV1"
    ) else listOf("control" to "controlV1", LEGACY to "1.0", "message" to "messageV1", "chat" to "chatV1")

    fun active(name: String, modern: Boolean) = when (name) {
        LEGACY -> !modern
        RELIABLE, REPORTS -> modern
        else -> true
    }
}
