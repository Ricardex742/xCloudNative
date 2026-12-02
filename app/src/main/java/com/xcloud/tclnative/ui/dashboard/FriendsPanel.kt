package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.xcloud.tclnative.catalog.*
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.CloudHttpException
import com.xcloud.tclnative.signaling.GameTitle
import kotlinx.coroutines.*

/** A foreground-only snapshot. Closing a panel cancels its request and late account results are ignored. */
class FriendsPanel(private val context: Context,private val scope: CoroutineScope,
                   private val load: suspend () -> List<XboxFriend>,private val games: () -> List<GameTitle>,
                   private val valid: () -> Boolean,private val play: (GameTitle) -> Unit,private val back: () -> Unit) {
    private var dialog: ConsoleDialog?=null
    private var request: Job?=null
    private val avatars by lazy { PosterLoader(context, scope, maxConcurrent = 3) }
    fun close() { request?.cancel();request=null;dialog?.dismiss();dialog=null }
    fun show() {
        close()
        if(!valid()) return
        val panel=ConsoleDialog(context,UiText.text("Amigos"))
        dialog=panel
        panel.addPersistentAction(UiText.text("Atualizar")) { refresh(panel) }
        panel.addAction(UiText.text("Voltar"),back)
        panel.setOnCancelListener { back() }
        panel.addCleanup { request?.cancel(); avatars.close() }
        panel.show();refresh(panel)
    }
    private fun refresh(panel: ConsoleDialog) {
        request?.cancel()
        avatars.close()
        panel.body.removeAllViews()
        panel.body.addView(panel.text(UiText.text("Consultando amigos…")))
        request=scope.launch {
            try {
                val friends=load()
                if(dialog!==panel || !panel.isShowing || !valid()) return@launch
                render(panel,friends,0)
            } catch(cancelled: CancellationException) { throw cancelled }
            catch(error: Exception) {
                if(dialog!==panel || !panel.isShowing || !valid()) return@launch
                panel.body.removeAllViews()
                panel.body.addView(panel.text(UiText.text("Não foi possível consultar os amigos. Verifique a conexão e as permissões de privacidade da conta.")))
                (error as? CloudHttpException)?.let { panel.body.addView(panel.text("FRIENDS/HTTP_${it.status}",18,color=DashboardTheme.muted)) }
            }
        }
    }
    private fun render(panel: ConsoleDialog,friends: List<XboxFriend>,page: Int) {
        avatars.close()
        panel.clearSettingsRows()
        panel.body.addView(panel.text(UiText.text("Presença informada pelo Xbox. Atualize para consultar novamente."),18,color=DashboardTheme.muted))
        if(friends.isEmpty()) panel.body.addView(panel.text(UiText.text("Nenhum amigo disponível nesta consulta.")))
        friends.drop(page*50).take(50).forEachIndexed { index,friend ->
            val row=panel.addMenuItem("${friend.gamertag} • ${status(friend.presence)}"+
                friend.activity?.let { "\n$it" }.orEmpty()) { detail(friend) }
            bindAvatar(panel, row, friend)
            if(index==0) { panel.focusFirst(row);row.requestFocus() }
        }
        if(page>0) panel.body.addView(panel.keyButton(UiText.text("Página anterior")) { render(panel,friends,page-1) })
        if((page+1)*50<friends.size) panel.body.addView(panel.keyButton(UiText.text("Próxima página")) { render(panel,friends,page+1) })
    }
    private fun bindAvatar(panel: ConsoleDialog, row: TextView, friend: XboxFriend) {
        val size = panel.px(48).coerceAtLeast(28)
        val tone = ConsolePanelSkin().accent
        val letter = friend.gamertag.trim().take(1).uppercase(UiText.locale).ifBlank { "?" }
        val fallback = InitialAvatar(letter, tone)
        fun show(drawable: Drawable) {
            drawable.setBounds(0, 0, size, size)
            if (row.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                row.setCompoundDrawables(null, null, drawable, null)
            else row.setCompoundDrawables(drawable, null, null, null)
        }
        row.minHeight = maxOf(row.minHeight, size + panel.px(12))
        row.compoundDrawablePadding = panel.px(12)
        show(fallback)
        val url = friend.avatarUrl ?: return
        val target = ImageView(panel.context)
        avatars.load(target, url, 128, 128) { ready ->
            if (ready && dialog === panel && panel.isShowing && valid()) {
                val bitmap = (target.drawable as? BitmapDrawable)?.bitmap
                if (bitmap != null) show(RoundedBitmapDrawableFactory.create(panel.context.resources, bitmap).apply { isCircular = true })
            }
        }
    }

    private class InitialAvatar(private val letter: String, private val tone: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val ink = if (ColorUtils.calculateLuminance(tone) > .35) Color.BLACK else Color.WHITE

        override fun draw(canvas: Canvas) {
            val radius = minOf(bounds.width(), bounds.height()) / 2f
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            paint.color = tone
            canvas.drawCircle(x, y, radius, paint)
            paint.color = ink
            paint.textSize = radius
            canvas.drawText(letter, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Legacy drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun detail(friend: XboxFriend) {
        if(!valid()) return
        val panel=ConsoleDialog(context,friend.gamertag)
        dialog=panel
        panel.body.addView(panel.text(status(friend.presence)))
        friend.activity?.let { panel.body.addView(panel.text(it,20,color=DashboardTheme.muted)) }
        val game=friend.cloudGame(games())
        if(game!=null) {
            panel.body.addView(panel.text(game.name,25,true))
            panel.body.addView(panel.text(UiText.text("Abre sua própria sessão na nuvem. O ingresso na mesma partida do amigo ainda não está disponível."),18,color=DashboardTheme.muted))
            panel.addMenuItem(UiText.text("Abrir jogo na nuvem")) { if(valid()) play(game) }
        }
        panel.addAction(UiText.text("Voltar")) { show() }
        panel.setOnCancelListener { show() };panel.show()
    }
    companion object {
        fun status(presence: FriendPresence)=when(presence) {
            FriendPresence.ONLINE -> UiText.text("Online")
            FriendPresence.AWAY -> UiText.text("Ausente")
            FriendPresence.OFFLINE -> UiText.text("Offline")
            FriendPresence.UNKNOWN -> UiText.text("Presença indisponível")
        }
    }
}
