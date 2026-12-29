package com.xcloud.tclnative.home

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.R
import com.xcloud.tclnative.catalog.PlayRecord
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.DevicePlatform
import com.xcloud.tclnative.signaling.GameTitle
import java.util.Locale

internal enum class HomeChannel(private val baseId: String, val preferenceKey: String) {
    FAVORITES("xcloud-favorites-v1", "favorites_enabled"),
    RECENT("xcloud-recent-v1", "recent_enabled");

    val providerId: String get() = if (GameLaunchLink.experimental) "$baseId-beta" else baseId
    val title: String get() = when (this) {
        FAVORITES -> "Favoritos xCLOUD"
        RECENT -> UiText.text("Jogados recentemente · xCLOUD")
    }
}

/** Uses the launcher's pinned shortcuts and Android TV preview channels. */
internal class HomeShortcuts(private val context: Context, private val channel: HomeChannel = HomeChannel.FAVORITES) {
    private val prefs = context.getSharedPreferences("home_shortcuts", Context.MODE_PRIVATE)
    val enabled: Boolean get() = prefs.getBoolean(channel.preferenceKey, false)
    val supportsChannel: Boolean get() = Build.VERSION.SDK_INT >= 26 &&
        DevicePlatform.read(context).leanback
    val supportsPin: Boolean get() = Build.VERSION.SDK_INT >= 26 &&
        runCatching { context.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true }.getOrDefault(false)

    fun enable(value: Boolean) { check(prefs.edit().putBoolean(channel.preferenceKey, value).commit()) }

    fun pin(game: GameTitle, bitmap: Bitmap?): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !supportsPin) return false
        val shortcut = ShortcutInfo.Builder(context, "game-" + game.titleId)
            .setShortLabel(if (GameLaunchLink.experimental) "β " + game.name.take(78) else game.name.take(80)).setLongLabel("Jogar ${game.name}")
            .setIcon(bitmap?.let(Icon::createWithBitmap) ?: Icon.createWithResource(context, R.drawable.brand_logo))
            .setIntent(GameLaunchLink.intent(context, game.titleId)).build()
        return context.getSystemService(ShortcutManager::class.java).requestPinShortcut(shortcut, null)
    }

    /** Call on IO. The TV provider exposes only rows owned by this application. */
    fun sync(games: List<GameTitle>): Long? {
        if (Build.VERSION.SDK_INT < 26 || !supportsChannel) return null
        val id = syncChannel(if (enabled) games.filter { GameLaunchLink.valid(it.titleId) } else emptyList())
        prefs.edit().apply {
            if (id != null) putLong(channel.providerId, System.currentTimeMillis())
            else remove(channel.providerId)
        }.apply()
        return id
    }

    fun requestVisible(channel: Long) {
        if (Build.VERSION.SDK_INT >= 26) TvContract.requestChannelBrowsable(context, channel)
    }

    /** A lone preview channel can use Android's default-channel request. Call on IO. */
    fun isOnlyPublishedChannel(id: Long): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        return context.contentResolver.query(TvContract.Channels.CONTENT_URI,
            arrayOf(TvContract.Channels._ID), null, null, null)?.use { rows ->
            rows.moveToFirst() && rows.getLong(0) == id && !rows.moveToNext()
        } == true
    }

    fun browsableRequest(channel: Long): Intent? {
        if(Build.VERSION.SDK_INT<26) return null
        return Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE).putExtra(TvContract.EXTRA_CHANNEL_ID,channel)
    }
    fun isBrowsable(channel: Long): Boolean {
        if(Build.VERSION.SDK_INT<26) return false
        return context.contentResolver.query(TvContract.buildChannelUri(channel),arrayOf(TvContract.Channels.COLUMN_BROWSABLE),null,null,null)
            ?.use { it.moveToFirst() && it.getInt(0)==1 } == true
    }

    @RequiresApi(26)
    fun programCount(id: Long): Int? = context.contentResolver.query(
        TvContract.buildPreviewProgramsUriForChannel(id), arrayOf(TvContract.PreviewPrograms._ID),
        null, null, null
    )?.use { it.count }

    fun status(): String {
        if (Build.VERSION.SDK_INT < 26 || !supportsChannel) return UiText.text("Indisponível")
        val id = publishedChannel() ?: return UiText.text("Canal ainda não criado")
        val visible = if (isBrowsable(id)) UiText.text("sim") else UiText.text("não")
        val updated = prefs.getLong(channel.providerId, 0).takeIf { it > 0 }?.let {
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))
        } ?: "—"
        val summary = UiText.text("Canal criado · Visível: {0} · Atualizado: {1}", UiText.nested(visible), UiText.nested(updated))
        val count = runCatching { programCount(id) }.getOrNull() ?: return summary
        return UiText.join(summary, " · ", UiText.text("Jogos: {0}", count))
    }

    @RequiresApi(26)
    private fun publishedChannel(): Long? {
        val rows = checkNotNull(context.contentResolver.query(TvContract.Channels.CONTENT_URI,
            arrayOf("_id", "internal_provider_id"), null, null, null))
        rows.use {
            while (it.moveToNext()) if (it.getString(1) == channel.providerId) return it.getLong(0)
        }
        return null
    }

    @RequiresApi(26)
    private fun syncChannel(games: List<GameTitle>): Long? {
        val resolver = context.contentResolver
        val publishedId = publishedChannel()
        if (!enabled) {
            publishedId?.let { resolver.delete(TvContract.buildChannelUri(it), null, null) }
            return null
        }
        val channelId = publishedId ?: run {
            val values = ContentValues().apply {
                put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
                put(TvContract.Channels.COLUMN_DISPLAY_NAME, if (GameLaunchLink.experimental) channel.title + " Beta" else channel.title)
                put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, channel.providerId)
                put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI,
                    (context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
                        ?: context.packageManager.getLaunchIntentForPackage(context.packageName))?.toUri(Intent.URI_INTENT_SCHEME))
            }
            val created = resolver.insert(TvContract.Channels.CONTENT_URI, values)?.let(ContentUris::parseId)
                ?: throw java.io.IOException("TV provider did not create ${channel.providerId}")
            try {
                writeChannelLogo(created)
            } catch (error: Exception) {
                runCatching { resolver.delete(TvContract.buildChannelUri(created), null, null) }
                    .exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
            created
        }
        val existing = mutableMapOf<String, Long>()
        resolver.query(TvContract.buildPreviewProgramsUriForChannel(channelId), arrayOf("_id", "internal_provider_id"), null, null, null)?.use { rows ->
            while (rows.moveToNext()) existing[rows.getString(1)] = rows.getLong(0)
        }
        games.forEachIndexed { index, game ->
            val values = programValues(channelId, game, games.size - index)
            val row = existing.remove(game.titleId)
            if (row == null) {
                checkNotNull(resolver.insert(TvContract.PreviewPrograms.CONTENT_URI, values)) { UiText.text("A TV não criou o atalho do jogo.") }
            } else resolver.update(TvContract.buildPreviewProgramUri(row), values, null, null)
        }
        existing.values.forEach { resolver.delete(TvContract.buildPreviewProgramUri(it), null, null) }
        return channelId
    }

    @RequiresApi(26)
    private fun writeChannelLogo(channel: Long) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, R.drawable.brand_logo, bounds)
        val sample = BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 256).coerceAtLeast(1))
        }
        val logo = BitmapFactory.decodeResource(context.resources, R.drawable.brand_logo, sample)
            ?: throw java.io.IOException("TV channel logo unavailable")
        try {
            val stream = context.contentResolver.openOutputStream(TvContract.buildChannelLogoUri(channel))
                ?: throw java.io.IOException("TV channel logo stream unavailable")
            stream.use { output ->
                if (!logo.compress(Bitmap.CompressFormat.PNG, 100, output)) throw java.io.IOException("TV channel logo write failed")
            }
        } finally {
            logo.recycle()
        }
    }

    @RequiresApi(26)
    private fun programValues(channelId: Long, game: GameTitle, weight: Int): ContentValues = ContentValues().apply {
        put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, channelId)
        put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, game.titleId)
        put(TvContract.PreviewPrograms.COLUMN_CONTENT_ID, game.titleId)
        put(TvContract.PreviewPrograms.COLUMN_TYPE,
            if (channel == HomeChannel.RECENT) TYPE_GAME else TvContract.PreviewPrograms.TYPE_CLIP)
        put(TvContract.PreviewPrograms.COLUMN_TITLE, game.name)
        put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, UiText.text("Jogar na nuvem com xCLOUD"))
        put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, GameLaunchLink.intent(context, game.titleId).toUri(Intent.URI_INTENT_SCHEME))
        put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, game.posterUrl ?: game.tileUrl
            ?: Uri.parse("android.resource://${context.packageName}/${R.drawable.brand_logo}").toString())
        put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            if (channel == HomeChannel.RECENT && game.posterUrl == null) TvContract.PreviewPrograms.ASPECT_RATIO_1_1
            else TvContract.PreviewPrograms.ASPECT_RATIO_2_3)
        put(TvContract.PreviewPrograms.COLUMN_WEIGHT, weight)
        put(TvContract.PreviewPrograms.COLUMN_LIVE, 0)
    }

    companion object {
        // TvContractCompat.PreviewPrograms.TYPE_GAME is absent from the framework TvContract.
        private const val TYPE_GAME = 12
        private const val RECENT_LIMIT = 10

        fun recentGames(catalog: List<GameTitle>, records: Map<String, PlayRecord>): List<GameTitle> {
            fun key(id: String) = id.uppercase(Locale.ROOT)
            val available = catalog.filter { GameLaunchLink.valid(it.titleId) }.associateBy { key(it.titleId) }
            return records.entries.asSequence()
                .filter { (_, record) -> record.lastPlayed > 0 && record.launches > 0 }
                .sortedByDescending { it.value.lastPlayed }
                .mapNotNull { available[key(it.key)] }
                .distinctBy { key(it.titleId) }
                .take(RECENT_LIMIT)
                .toList()
        }
    }
}
