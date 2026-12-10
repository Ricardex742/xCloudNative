package com.xcloud.tclnative.auth

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.xcloud.tclnative.net.CloudHttpException
import com.xcloud.tclnative.net.CloudRequestException
import com.xcloud.tclnative.net.readResponse
import com.xcloud.tclnative.net.checkedBody
import com.xcloud.tclnative.catalog.XboxProfile
import com.xcloud.tclnative.settings.CloudOffering
import com.xcloud.tclnative.settings.CloudOfferingStore
import com.xcloud.tclnative.settings.RegionBypass
import com.xcloud.tclnative.settings.RegionBypassStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import com.xcloud.tclnative.net.PlaybackNetwork
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class CloudRegion(val name: String,val baseUri: String,val isDefault: Boolean=false)

sealed interface StreamingAuthorization {
    val gssvToken: String
    val baseUri: String
}

class RemotePlaySession internal constructor(
    override val gssvToken: String,
    override val baseUri: String,
    internal val credentialGeneration: Long,
    internal val accountId: String = ""
) : StreamingAuthorization

data class XCloudSession(
    override val gssvToken: String, override val baseUri: String, val userHash: String,
    val expiresAtMs: Long = System.currentTimeMillis() + 3600_000L, val transferToken: String = "",
    val xuid: String? = null,val regions: List<CloudRegion> = emptyList(),
    val regionBypass: RegionBypass = RegionBypass.OFF, val credentialGeneration: Long? = null,
    val offering: CloudOffering = CloudOffering.XGPUWEB
) : StreamingAuthorization {
    val libraryAccountId: String get() = xuid?.let { "xuid:$it" } ?: userHash
}
data class AuthEndpoints(
    val deviceCodeUrl: String = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode",
    val tokenUrl: String = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token",
    val userAuthUrl: String = "https://user.auth.xboxlive.com/user/authenticate",
    val xstsAuthorizeUrl: String = "https://xsts.auth.xboxlive.com/xsts/authorize",
    val xcloudLoginUrl: String = "https://xgpuweb.gssv-play-prod.xboxlive.com/v2/login/user",
    val transferTokenUrl: String = "https://login.live.com/oauth20_token.srf",
    val profileUrl: String = "https://profile.xboxlive.com/users/me/profile/settings?settings=GameDisplayName,GameDisplayPicRaw,Gamertag",
    val remotePlayLoginUrl: String = "https://xhome.gssv-play-prod.xboxlive.com/v2/login/user",
    val cloudGamingLoginUrl: String = "https://cloudgaming.gssv-play-prod.xboxlive.com/v2/login/user"
)
data class DeviceCodeInfo(
    val userCode: String, val deviceCode: String, val verificationUri: String,
    val verificationUriComplete: String?, val intervalSeconds: Long, val expiresAtMs: Long,
    val qrBitmap: Bitmap? = null, val credentialGeneration: Long? = null
)
class AuthenticationRequiredException(message: String = UiText.text("Autenticação necessária. Entre novamente na sua conta."),
                                      cause: Throwable? = null) : Exception(message, cause)

class XalAuthenticator(
    store: OAuthTokenStore,
    private val httpClient: OkHttpClient,
    private val endpoints: AuthEndpoints = AuthEndpoints(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val regionBypass: () -> RegionBypass = { RegionBypass.OFF },
    private val cloudOffering: () -> CloudOffering = { CloudOffering.XGPUWEB }
) {
    private val directLoginClient = httpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private data class ProfileGrant(val token: String, val hash: String, val generation: Long)

    private val credentials = AccountCredentials(store)
    @Volatile private var profileGrant: ProfileGrant? = null

    private fun currentProfile(): ProfileGrant {
        val profile = profileGrant ?: throw AuthenticationRequiredException()
        credentials.requireCurrent(profile.generation)
        return profile
    }

    private fun requireCurrent(profile: ProfileGrant) {
        credentials.requireCurrent(profile.generation)
        if (profileGrant !== profile) throw AuthenticationRequiredException()
    }
    constructor(context: Context) : this(PreferencesTokenStore(context),
        OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build(), regionBypass = RegionBypassStore(context)::read,
        cloudOffering = CloudOfferingStore(context)::read)

    companion object {
        const val BROWSER_CLIENT_ID = "000000004c12ae6f"
        const val DEVICE_CLIENT_ID = "0000000048183522"
        const val XCLOUD_CLIENT_ID = "1f907974-e22b-4810-a9de-d9647380c97e"
        const val LIVE_SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
        const val MSAL_SCOPE = "xboxlive.signin openid profile offline_access"
        const val TRANSFER_TOKEN_SCOPE = "service::http://Passport.NET/purpose::PURPOSE_XBOX_CLOUD_CONSOLE_TRANSFER_TOKEN"
        fun normalizeRpsTicket(raw: String): String = raw.trim().let {
            if (it.startsWith("t=") || it.startsWith("d=")) it else "t=$it"
        }
    }
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private fun json(value: JSONObject) = value.toString().toRequestBody(jsonType)
    private suspend fun post(url: String, stage: String, body: RequestBody, forwardedFor: String? = null,
                             direct: Boolean = false, network: PlaybackNetwork? = null, useFrontDoor: Boolean = false): String {
        val base = if (forwardedFor == null && !direct) httpClient else directLoginClient
        val client = network?.client(base) ?: base
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("x-xbl-contract-version", "1").header("X-Gssv-Client", "XboxComBrowser")
            .apply {
                forwardedFor?.let { header("X-Forwarded-For", it) }
                if (useFrontDoor) header("X-GSSV-Routing", "AFD")
            }
            .post(body).build()
        return try {
            client.newCall(request).readResponse { it.checkedBody(stage) }
        } catch (error: CloudHttpException) {
            throw error
        } catch (error: IOException) {
            throw CloudRequestException(stage, error)
        }
    }

    private suspend fun <T> result(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try { Result.success(block()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }

    fun saveTokens(accessToken: String, refreshToken: String? = null, expiresInSeconds: Long? = null,
                   clientId: String? = null) {
        saveCredentials(accessToken, refreshToken, expiresInSeconds, clientId)
    }

    private fun saveCredentials(accessToken: String, refreshToken: String? = null, expiresInSeconds: Long? = null,
                                clientId: String? = null, expectedGeneration: Long? = null): AccountCredentials.Snapshot {
        val ticket = normalizeRpsTicket(accessToken)
        return credentials.replace(expectedGeneration) { previous ->
            val old = previous?.takeIf { normalizeRpsTicket(it.ticket) == ticket }
            OAuthToken(ticket, refreshToken ?: old?.refreshToken,
                expiresInSeconds?.let { clockMs() + it * 1000 } ?: old?.expiresAtMs,
                clientId ?: old?.clientId ?: BROWSER_CLIENT_ID)
        }
    }

    fun saveRpsTicket(ticket: String) = saveTokens(ticket)
    fun getSavedRpsTicket(): String? = credentials.snapshot().token?.ticket
    fun clearSession() { clearSession(expectedGeneration = null) }

    internal fun clearSession(expectedGeneration: Long?): Boolean {
        if (!credentials.clear(expectedGeneration)) return false
        profileGrant = null
        return true
    }

    internal fun credentialGeneration() = credentials.generation()
    internal fun savedAccounts() = credentials.accounts()
    internal suspend fun activateAccount(id: String): Boolean = credentials.activateAccount(id).also {
        if (it) profileGrant = null
    }
    internal fun rememberAccountName(session: XCloudSession, profile: XboxProfile) {
        if (session.xuid != null && profile.xuid != null && session.xuid != profile.xuid) return
        credentials.bindAccount(session.credentialGeneration, session.userHash, profile.xuid ?: session.xuid, profile.gamertag)
    }
    fun supportsConsoleTransfer(): Boolean = credentials.snapshot().token?.let {
        it.clientId == XCLOUD_CLIENT_ID && !it.refreshToken.isNullOrBlank()
    } == true

    private fun microsoftApprovalUrl(value: String): String? {
        val url = value.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val host = url.host
        return url.takeIf {
            host == "login.live.com" || host == "microsoft.com" ||
                host.endsWith(".microsoft.com") || host == "login.microsoftonline.com"
        }?.toString()
    }

    suspend fun requestDeviceCodeQr(): Result<DeviceCodeInfo> = result {
        val generation = credentials.snapshot().generation
        val data = JSONObject(post(endpoints.deviceCodeUrl, "AUTH_DEVICE_CODE", FormBody.Builder()
            .add("client_id", XCLOUD_CLIENT_ID).add("scope", MSAL_SCOPE).build()))
        val uri = microsoftApprovalUrl(data.getString("verification_uri"))
            ?: throw AuthenticationRequiredException("AUTH_DEVICE_CODE: endereço de aprovação inválido")
        val complete = microsoftApprovalUrl(data.optString("verification_uri_complete"))
        // The provider's URI is authoritative; display the separate user code when no complete URI exists.
        val bitmap = runCatching { generateQrCodeBitmap(complete ?: uri) }.getOrNull()
        DeviceCodeInfo(data.getString("user_code"), data.getString("device_code"), uri, complete,
            data.optLong("interval", 5).coerceAtLeast(1), clockMs() + data.getLong("expires_in") * 1000, bitmap, generation)
    }

    suspend fun pollForDeviceCodeLogin(
        info: DeviceCodeInfo,
        onConnectionInterrupted: suspend (Boolean) -> Unit = {}
    ): Result<String> = result {
        val generation = info.credentialGeneration ?: credentials.snapshot().generation
        var interval = info.intervalSeconds.coerceAtLeast(1) * 1000
        var nextDelay = interval
        var backoff = 0L
        while (true) {
            val remaining = info.expiresAtMs - clockMs()
            if (remaining <= 0) break
            pause(minOf(nextDelay, remaining))
            if (clockMs() >= info.expiresAtMs) break
            credentials.requireCurrent(generation)
            val retryAfter = try {
                val data = JSONObject(post(endpoints.tokenUrl, "AUTH_TOKEN", FormBody.Builder()
                    .add("client_id", XCLOUD_CLIENT_ID).add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                    .add("device_code", info.deviceCode).build()))
                val refresh = data.optString("refresh_token").takeIf { it.isNotBlank() }
                    ?: throw AuthenticationRequiredException("AUTH_TOKEN: login sem renovação. Solicite outro QR Code.")
                val token = OAuthToken(normalizeRpsTicket(data.getString("access_token")), refresh,
                    clockMs() + data.getLong("expires_in") * 1000, XCLOUD_CLIENT_ID)
                credentials.addAccount(generation, token)
                return@result token.ticket
            } catch (error: CloudHttpException) {
                when {
                    error.serviceCode == "authorization_pending" -> null
                    error.serviceCode == "slow_down" -> { interval += 5000; null }
                    error.serviceCode == "expired_token" ->
                        throw AuthenticationRequiredException(UiText.text("O código expirou. Gere um novo código para continuar."))
                    error.serviceCode in setOf("authorization_declined", "access_denied") ->
                        throw AuthenticationRequiredException("AUTH_TOKEN: aprovação negada.")
                    error.status in setOf(408, 429, 500, 502, 503, 504) -> error.retryAfterMs ?: 0L
                    else -> throw error
                }
            } catch (error: CloudRequestException) {
                val cause = error.cause
                if (cause !is UnknownHostException && cause !is SocketException && cause !is InterruptedIOException) throw error
                0L
            }
            if (retryAfter != null) {
                if (backoff == 0L) onConnectionInterrupted(true)
                backoff = maxOf(interval, backoff).coerceAtMost(15_000L) * 2
                nextDelay = maxOf(interval, backoff, retryAfter)
            } else {
                if (backoff != 0L) onConnectionInterrupted(false)
                backoff = 0L
                nextDelay = interval
            }
        }
        throw AuthenticationRequiredException(UiText.text("O código expirou. Gere um novo código para continuar."))
    }

    private suspend fun refresh(generation: Long, previous: OAuthToken, network: PlaybackNetwork?): OAuthToken =
        credentials.rotate(generation) { snapshot ->
            val token = snapshot.token ?: throw AuthenticationRequiredException()
            if (token.ticket != previous.ticket || token.expiresAtMs != previous.expiresAtMs) return@rotate token
            val refreshToken = token.refreshToken ?: throw AuthenticationRequiredException()
            val data = try {
                val msal = token.clientId == XCLOUD_CLIENT_ID
                JSONObject(post(if (msal) endpoints.tokenUrl else endpoints.transferTokenUrl, "AUTH_REFRESH",
                    FormBody.Builder().add("grant_type", "refresh_token").add("client_id", token.clientId)
                        .add("refresh_token", refreshToken).add("scope", if (msal) MSAL_SCOPE else LIVE_SCOPE).build(), network = network))
            } catch (error: CloudHttpException) {
                if (error.serviceCode == "invalid_grant") throw AuthenticationRequiredException(
                    UiText.text("Sua sessão precisa ser renovada. Entre novamente na sua conta."), error)
                throw error
            }
            OAuthToken(normalizeRpsTicket(data.getString("access_token")),
                data.optString("refresh_token").takeIf { it.isNotBlank() } ?: refreshToken,
                clockMs() + data.getLong("expires_in") * 1000, token.clientId).also { credentials.saveRotation(snapshot, it) }
        }

    suspend fun authenticateToXCloud(rpsTicketInput: String? = null, onProgress: (String) -> Unit = {}): Result<XCloudSession> = result {
        profileGrant = null
        var snapshot = credentials.snapshot()
        if (!rpsTicketInput.isNullOrBlank() && snapshot.token?.let { normalizeRpsTicket(it.ticket) } != normalizeRpsTicket(rpsTicketInput)) {
            snapshot = saveCredentials(rpsTicketInput, expectedGeneration = snapshot.generation)
        }
        cloudAuthorization(snapshot, cloudOffering(), regionBypass(), onProgress, forDashboard = true)
    }

    internal suspend fun renewCloudAuthorization(previous: XCloudSession, network: PlaybackNetwork? = null): XCloudSession {
        val snapshot = credentials.snapshot()
        if (snapshot.generation != previous.credentialGeneration) throw AuthenticationRequiredException()
        return cloudAuthorization(snapshot, previous.offering, previous.regionBypass, {}, forDashboard = false, network = network)
    }

    private suspend fun cloudAuthorization(snapshot: AccountCredentials.Snapshot, offering: CloudOffering, requestedBypass: RegionBypass,
                                           onProgress: (String) -> Unit, forDashboard: Boolean,
                                           network: PlaybackNetwork? = null): XCloudSession =
        authorizeCloudOffering(streamingGrant(snapshot, onProgress, network), offering, requestedBypass, onProgress,
            forDashboard, network)

    /** Compare authorization responses for the current account without replacing its dashboard grant. */
    internal suspend fun probeCloudOfferings(): Map<CloudOffering, Result<Unit>> {
        val probes = result {
            val grant = streamingGrant(credentials.snapshot())
            val outcomes = CloudOffering.entries.associateWith { offering ->
                result {
                    credentials.requireCurrent(grant.generation)
                    authorizeCloudOffering(grant, offering, RegionBypass.OFF, {}, false, null)
                    Unit
                }
            }
            credentials.requireCurrent(grant.generation)
            outcomes
        }
        return probes.getOrElse { error -> CloudOffering.entries.associateWith { Result.failure(error) } }
    }

    private suspend fun authorizeCloudOffering(grant: StreamingGrant, offering: CloudOffering, requestedBypass: RegionBypass,
                                               onProgress: (String) -> Unit, forDashboard: Boolean,
                                               network: PlaybackNetwork?): XCloudSession {
        val generation = grant.generation
        val user = grant.user
        val xsts = grant.xsts
        val hash = user.getJSONObject("DisplayClaims").getJSONArray("xui").getJSONObject(0).getString("uhs")
        val xuid = listOf(xsts, user).firstNotNullOfOrNull { response ->
            response.optJSONObject("DisplayClaims")?.optJSONArray("xui")?.optJSONObject(0)
                ?.optString("xid")?.takeIf { it.matches(Regex("[0-9]{1,20}")) }
        }
        onProgress("AUTH_GSSV: Conectando ao xCloud...")
        val experimental = offering == CloudOffering.CLOUDGAMING
        val bypass = if (experimental) RegionBypass.OFF else requestedBypass
        val endpoint = if (experimental) endpoints.cloudGamingLoginUrl else endpoints.xcloudLoginUrl
        val cloudResponse = post(endpoint, "AUTH_GSSV", json(JSONObject()
            .put("token", xsts.getString("Token")).put("offeringId", offering.id)), forwardedFor = bypass.forwardedFor,
            direct = experimental, network = network, useFrontDoor = experimental)
        val cloud: JSONObject
        val regions: JSONArray
        val baseUri: String
        val gsToken: String
        try {
            cloud = JSONObject(cloudResponse)
            regions = cloud.getJSONObject("offeringSettings").getJSONArray("regions")
            val region = (0 until regions.length()).map(regions::getJSONObject).firstOrNull { it.optBoolean("isDefault") }
                ?: throw CloudRequestException("AUTH_GSSV", IOException("DEFAULT_REGION_MISSING"))
            baseUri = region.getString("baseUri").trimEnd('/')
            gsToken = cloud.getString("gsToken")
        } catch (error: org.json.JSONException) {
            throw CloudRequestException("AUTH_GSSV", error)
        }
        credentials.requireCurrent(generation)
        if (forDashboard) {
            credentials.bindAccount(generation, hash, xuid)
            profileGrant = ProfileGrant(user.getString("Token"), hash, generation)
        }
        return XCloudSession(gsToken, baseUri, hash,
            clockMs() + cloud.optLong("durationInSeconds", 3600) * 1000, xuid = xuid, regionBypass = bypass,
            credentialGeneration = generation, offering = offering,
            regions=(0 until regions.length()).mapNotNull { index ->
                val item=regions.getJSONObject(index)
                val uri=item.optString("baseUri").trimEnd('/')
                val parsed=runCatching { java.net.URI(uri) }.getOrNull()
                if(parsed==null || parsed.host.isNullOrBlank() || parsed.userInfo!=null || parsed.query!=null || parsed.fragment!=null ||
                    (parsed.scheme!="https" && !(parsed.scheme=="http" && parsed.host in listOf("localhost","127.0.0.1","::1")))) null
                else CloudRegion(item.optString("name").ifBlank { parsed.host }.take(100),uri,item.optBoolean("isDefault"))
            }.distinctBy { it.name })
    }

    suspend fun authenticateToRemotePlay(): Result<RemotePlaySession> = result {
        remotePlayAuthorization(credentials.snapshot())
    }

    internal suspend fun renewRemotePlayAuthorization(previous: RemotePlaySession, network: PlaybackNetwork? = null): RemotePlaySession {
        val snapshot = credentials.snapshot()
        if (snapshot.generation != previous.credentialGeneration) throw AuthenticationRequiredException()
        return remotePlayAuthorization(snapshot, network)
    }

    private suspend fun remotePlayAuthorization(snapshot: AccountCredentials.Snapshot, network: PlaybackNetwork? = null): RemotePlaySession {
        val grant = streamingGrant(snapshot, network = network)
        val home = JSONObject(post(endpoints.remotePlayLoginUrl, "REMOTE_PLAY_AUTH", json(JSONObject()
            .put("token", grant.xsts.getString("Token")).put("offeringId", "xhome")), direct = true, network = network))
        val regions = home.getJSONObject("offeringSettings").getJSONArray("regions")
        val region = (0 until regions.length()).map { regions.getJSONObject(it) }.firstOrNull { it.optBoolean("isDefault") }
            ?: throw java.io.IOException("REMOTE_PLAY_AUTH: região padrão ausente")
        val uri = java.net.URI(region.getString("baseUri"))
        val host = uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
        val localTest = java.net.URI(endpoints.remotePlayLoginUrl).let {
            it.scheme == "http" && it.host in listOf("localhost", "127.0.0.1", "[::1]") &&
                uri.scheme == it.scheme && uri.host == it.host && uri.port == it.port
        }
        require((localTest || uri.scheme == "https" && uri.port in listOf(-1, 443) &&
            host.endsWith(".gssv-play-prodxhome.xboxlive.com")) && uri.userInfo == null &&
            uri.query == null && uri.fragment == null && uri.path in listOf("", "/")) {
            "REMOTE_PLAY_AUTH: região inválida"
        }
        val token = home.optString("gsToken").takeIf { it.isNotBlank() && it != "null" }
            ?: throw java.io.IOException("REMOTE_PLAY_AUTH: credencial ausente")
        credentials.requireCurrent(grant.generation)
        val hash = grant.user.getJSONObject("DisplayClaims").getJSONArray("xui").getJSONObject(0).getString("uhs")
        return RemotePlaySession(token, uri.toString().trimEnd('/'), grant.generation, hash)
    }

    private class StreamingGrant(val user: JSONObject, val xsts: JSONObject, val generation: Long)

    private suspend fun streamingGrant(snapshot: AccountCredentials.Snapshot,
                                       onProgress: (String) -> Unit = {}, network: PlaybackNetwork? = null): StreamingGrant {
        val generation = snapshot.generation
        var current = snapshot.token ?: throw AuthenticationRequiredException()
        if (current.expiresAtMs?.let { it <= clockMs() } == true) current = refresh(generation, current, network)
        onProgress("AUTH_XBL: Autenticando na Xbox Live...")
        suspend fun userTicket(token: OAuthToken): JSONObject {
            val ticket = if (token.clientId == DEVICE_CLIENT_ID || token.clientId == XCLOUD_CLIENT_ID)
                "d=" + token.ticket.removePrefix("t=").removePrefix("d=")
                else normalizeRpsTicket(token.ticket)
            return JSONObject(post(endpoints.userAuthUrl, "AUTH_XBL", json(JSONObject()
                .put("RelyingParty", "http://auth.xboxlive.com").put("TokenType", "JWT").put("Properties", JSONObject()
                    .put("AuthMethod", "RPS").put("SiteName", "user.auth.xboxlive.com").put("RpsTicket", ticket))), network = network))
        }
        val user = try { userTicket(current) } catch (error: CloudHttpException) {
            if (error.status != 401) throw error
            current = refresh(generation, current, network)
            userTicket(current)
        }
        onProgress("AUTH_XSTS: Autorizando o acesso à nuvem...")
        val xsts = JSONObject(post(endpoints.xstsAuthorizeUrl, "AUTH_XSTS", json(JSONObject()
            .put("RelyingParty", "http://gssv.xboxlive.com/").put("TokenType", "JWT").put("Properties", JSONObject()
                .put("SandboxId", "RETAIL").put("UserTokens", JSONArray().put(user.getString("Token"))))), network = network))
        credentials.requireCurrent(generation)
        return StreamingGrant(user, xsts, generation)
    }

    /** Store rights use the Microsoft commerce audience, never the cloud bearer. Optional and read-only. */
    suspend fun loadStoreAuthorization(): Result<String> = result {
        val profile = currentProfile()
        val (token, hash) = profile
        val response=JSONObject(post(endpoints.xstsAuthorizeUrl,"STORE_XSTS",json(JSONObject()
            .put("RelyingParty","http://mp.microsoft.com/").put("TokenType","JWT").put("Properties",JSONObject()
                .put("SandboxId","RETAIL").put("UserTokens",JSONArray().put(token))))))
        requireCurrent(profile)
        val user=response.optJSONObject("DisplayClaims")?.optJSONArray("xui")?.optJSONObject(0)
            ?.optString("uhs")?.takeIf { it.isNotBlank() } ?: hash
        "XBL3.0 x=$user;${response.getString("Token")}"
    }

    /** Read-only social services require the Xbox Live audience, never the streaming bearer. */
    suspend fun loadXboxSocialAuthorization(): Result<String> = result {
        val profile = currentProfile()
        val (token, hash) = profile
        val response=JSONObject(post(endpoints.xstsAuthorizeUrl,"SOCIAL_XSTS",json(JSONObject()
            .put("RelyingParty","http://xboxlive.com").put("TokenType","JWT").put("Properties",JSONObject()
                .put("SandboxId","RETAIL").put("UserTokens",JSONArray().put(token))))))
        requireCurrent(profile)
        val user=response.optJSONObject("DisplayClaims")?.optJSONArray("xui")?.optJSONObject(0)
            ?.optString("uhs")?.takeIf { it.isNotBlank() } ?: hash
        "XBL3.0 x=$user;${response.getString("Token")}"
    }

    /** Optional Xbox profile grant is separate from GSSV/console transfer and never blocks playing. */
    suspend fun loadXboxProfile(): Result<XboxProfile> = result {
        val profile = currentProfile()
        val (token, hash) = profile
        val web = JSONObject(post(endpoints.xstsAuthorizeUrl, "PROFILE_XSTS", json(JSONObject()
            .put("RelyingParty", "http://xboxlive.com").put("TokenType", "JWT").put("Properties", JSONObject()
                .put("SandboxId", "RETAIL").put("UserTokens", JSONArray().put(token))))))
        val webHash = web.optJSONObject("DisplayClaims")?.optJSONArray("xui")?.optJSONObject(0)
            ?.optString("uhs")?.takeIf { it.isNotBlank() } ?: hash
        val request = Request.Builder().url(endpoints.profileUrl)
            .header("Authorization", "XBL3.0 x=$webHash;${web.getString("Token")}")
            .header("x-xbl-contract-version", "2").header("Accept-Language", "pt-BR")
            .header("Accept", "application/json").build()
        httpClient.newCall(request).readResponse { XboxProfile.parse(JSONObject(it.checkedBody("PROFILE"))) }
            .also { requireCurrent(profile) }
    }

    /** Requested only when a ReadyToConnect session needs /connect; never use the GSSV token here. */
    suspend fun getConsoleTransferToken(generation: Long? = null, network: PlaybackNetwork? = null): String = withContext(Dispatchers.IO) {
        credentials.rotate(generation) { snapshot ->
            val token = snapshot.token ?: throw AuthenticationRequiredException()
            if (token.clientId != XCLOUD_CLIENT_ID) throw AuthenticationRequiredException(
                "CONSOLE_TOKEN: atualize o login pelo QR Code desta versão para autorizar a conexão Xbox.")
            val refresh = token.refreshToken ?: throw AuthenticationRequiredException(
                "CONSOLE_CONNECT: este login não possui refresh token. Entre novamente pelo QR Code.")
            val data = try {
                JSONObject(post(endpoints.transferTokenUrl, "CONSOLE_TOKEN", FormBody.Builder()
                    .add("grant_type", "refresh_token").add("client_id", token.clientId)
                    .add("refresh_token", refresh).add("scope", TRANSFER_TOKEN_SCOPE).build(), network = network))
            } catch (error: CloudHttpException) {
                if (error.serviceCode in setOf("invalid_grant", "invalid_scope", "consent_required")) throw AuthenticationRequiredException(
                    "CONSOLE_TOKEN: login sem permissão de conexão (${error.serviceCode}). Entre novamente pelo QR Code desta versão.", error)
                throw error
            }
            val rotatedRefresh = data.optString("refresh_token").takeIf { it.isNotBlank() } ?: refresh
            credentials.saveRotation(snapshot, token.copy(refreshToken = rotatedRefresh))
            data.getString("access_token").takeIf { it.isNotBlank() }
                ?: throw AuthenticationRequiredException("CONSOLE_TOKEN: o serviço não retornou credencial de transferência.")
        }
    }

    fun generateQrCodeBitmap(content: String, size: Int = 420): Bitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        return Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bitmap ->
            for (x in 0 until size) for (y in 0 until size) bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
    }
}
