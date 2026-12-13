package com.xcloud.tclnative.signaling

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class ConsoleActions(private val authorize: suspend () -> String) {
    data class Game(val name: String, val productId: String)
    enum class Action(val category: String, val command: String) {
        ON("Power", "WakeUp"), OFF("Power", "TurnOff"),
        OPEN("Shell", "ActivateApplicationWithOneStoreProductId")
    }

    private val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(12,TimeUnit.SECONDS).build()

    private suspend fun request(path: String, body: JSONObject? = null) = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("https://xccs.xboxlive.com/$path")
            .header("Authorization", authorize()).header("x-xbl-contract-version","4")
            .header("skillplatform","RemoteManagement")
        if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
        ensureActive()
        client.newCall(builder.build()).execute().use { response ->
            check(response.isSuccessful)
            val result = JSONObject(checkNotNull(response.body).string())
            check(result.getJSONObject("status").getString("errorCode") == "OK")
            result
        }
    }

    suspend fun installed(console: RemoteConsole): List<Game> {
        val response = request("lists/installedApps?deviceId=${console.serverId}")
        return games(response.getJSONArray("result"))
    }

    suspend fun send(console: RemoteConsole, action: Action, game: Game? = null) {
        request("commands", command(console.serverId, action, game))
    }

    companion object {
        private val product = Regex("[a-zA-Z0-9]{12}")
        fun games(rows: JSONArray) = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optString("oneStoreProductId")
            if (!row.optBoolean("isGame") || !product.matches(id)) return@mapNotNull null
            Game(row.optString("name").take(120).ifBlank { id }, id)
        }.distinctBy { it.productId }.sortedBy { it.name.lowercase() }

        fun command(id: String, action: Action, game: Game?): JSONObject {
            require((action == Action.OPEN) == (game != null))
            val args = JSONObject()
            if (game != null) {
                require(product.matches(game.productId))
                args.put("oneStoreProductId", game.productId)
            }
            return JSONObject().put("destination","Xbox").put("type", action.category)
                .put("command", action.command).put("linkedXboxId", id).put("parameters", JSONArray().put(args))
                .put("sessionId", UUID.randomUUID().toString()).put("sourceId", "com.microsoft.smartglass")
        }
    }
}
