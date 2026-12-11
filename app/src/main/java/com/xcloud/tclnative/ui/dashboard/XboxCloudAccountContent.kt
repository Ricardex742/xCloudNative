package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.xcloud.tclnative.catalog.XboxCloudContent
import com.xcloud.tclnative.catalog.XboxFriend
import com.xcloud.tclnative.catalog.XboxInboxItem
import com.xcloud.tclnative.catalog.XboxRedemption
import com.xcloud.tclnative.catalog.XboxRewardItem
import com.xcloud.tclnative.catalog.XboxRewardsOverview
import com.xcloud.tclnative.i18n.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** Modal UI for account data. A dismissed window cancels its pending read. */
internal class XboxCloudAccountContent(
    private val context: Context,
    private val scope: CoroutineScope,
    private val service: XboxCloudContent,
    private val restore: () -> Unit,
    private val openNotification: (XboxInboxItem) -> Boolean,
    private val refreshBadge: () -> Unit
) {
    private var window: ConsoleDialog? = null
    private var work: Job? = null
    private val redeemAttempts = mutableSetOf<String>()
    private val language get() = UiText.locale.toLanguageTag()
    private fun points(value: Long) = NumberFormat.getIntegerInstance(UiText.locale).format(value)

    fun close() {
        work?.cancel()
        work = null
        window?.dismiss()
        window = null
    }

    private fun panel(title: String): ConsoleDialog {
        close()
        val dialog = ConsoleDialog(context, title, ConsolePanelPurpose.PROFILE)
        dialog.setOnDismissListener {
            if (window === dialog) {
                work?.cancel()
                window = null
                restore()
            }
        }
        window = dialog
        dialog.show()
        return dialog
    }

    private fun ConsoleDialog.label(text: String, heading: Boolean = false) {
        body.addView(this.text(text, if (heading) 22 else 16, heading).apply {
            setPadding(px(12), px(if (heading) 14 else 8), px(12), px(8))
            maxLines = if (heading) 3 else 6
        })
    }

    private fun <T> load(
        dialog: ConsoleDialog, action: suspend () -> T, onFailure: (() -> Unit)? = null,
        result: ConsoleDialog.(T) -> Unit
    ) {
        work?.cancel()
        dialog.body.removeAllViews()
        dialog.label(UiText.text("Carregando…"))
        work = scope.launch {
            try {
                val data = action()
                if (window !== dialog || !dialog.isShowing) return@launch
                dialog.body.removeAllViews()
                dialog.result(data)
                dialog.body.getChildAt(0)?.takeIf { it.isFocusable }?.requestFocus()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (window !== dialog || !dialog.isShowing) return@launch
                dialog.body.removeAllViews()
                dialog.label(UiText.text("Não foi possível carregar agora."))
                if (onFailure == null) dialog.actionInBody(UiText.text("Tentar novamente")) { load(dialog, action, result = result) }
                else dialog.actionInBody(UiText.text("Atualizar")) { onFailure() }
            }
        }
    }

    fun showRewards() {
        val dialog = panel(UiText.text("Rewards"))
        load(dialog, { service.rewards(language) }) { overview ->
            if (!overview.access) {
                label(UiText.text("Rewards indisponível para esta conta."))
                return@load
            }
            label(UiText.text("{0} pontos disponíveis", points(requireNotNull(overview.balance))), heading = true)
            if (overview.unclaimed > 0) {
                actionInBody(UiText.text("Coletar {0} pontos ganhos", points(overview.unclaimed))) {
                    claim(this)
                }
            }
            if (overview.activities.isNotEmpty()) label(UiText.text("Atividades"), heading = true)
            overview.activities.forEach { activity ->
                val value = activity.points?.let { UiText.text("{0} pontos", points(it)) }
                label(listOfNotNull(activity.title, value, UiText.text("Concluída").takeIf { activity.completed })
                    .joinToString(" · "), heading = true)
                activity.description?.let { label(it) }
            }
            if (overview.catalog.isNotEmpty()) actionInBody(UiText.text("Catálogo de recompensas")) {
                showRewardCatalog(overview)
            }
        }
    }

    private fun claim(dialog: ConsoleDialog) {
        load(dialog, { service.claimRewards(language) }, onFailure = ::showRewards) {
            label(UiText.text("Pontos coletados."))
            actionInBody(UiText.text("Voltar"), ::showRewards)
            refreshBadge()
        }
    }

    private fun showRewardCatalog(overview: XboxRewardsOverview) {
        val dialog = panel(UiText.text("Catálogo de recompensas"))
        val balance = requireNotNull(overview.balance)
        dialog.label(UiText.text("{0} pontos disponíveis", points(balance)), heading = true)
        overview.catalog.forEach {
            val itemLabel = UiText.text("{0} · {1} pontos", it.title, points(it.points))
            if (it.points <= balance && it.id !in redeemAttempts) {
                dialog.actionInBody(itemLabel) { confirmRedemption(it) }
            } else dialog.label(itemLabel, heading = true)
            it.description?.let { description -> dialog.label(description) }
        }
        dialog.addAction(UiText.text("Voltar"), ::showRewards)
    }

    private fun confirmRedemption(item: XboxRewardItem) {
        val dialog = panel(item.title)
        dialog.label(UiText.text("Usar {0} pontos para resgatar esta recompensa?", points(item.points)))
        dialog.actionInBody(UiText.text("Confirmar resgate")) {
            if (!redeemAttempts.add(item.id)) return@actionInBody
            load(dialog, { service.redeem(item, language) }, onFailure = ::showRewards) { result ->
                label(UiText.text(when (result) {
                    XboxRedemption.CONFIRMED -> "Resgate confirmado."
                    XboxRedemption.VERIFICATION_REQUIRED -> "A Microsoft exige verificação para este resgate."
                }))
                actionInBody(UiText.text("Voltar"), ::showRewards)
            }
        }
        dialog.addAction(UiText.text("Voltar"), ::showRewards)
    }

    fun loadBalance(dialog: ConsoleDialog, render: (String) -> Unit): Job = scope.launch {
        try {
            val overview = service.rewards(language, summaryOnly = true)
            if (dialog.isShowing) overview.balance?.let { render(points(it)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The entry remains usable if the profile summary is temporarily unavailable.
        }
    }

    fun showInbox() {
        val dialog = panel(UiText.text("Notificações"))
        load(dialog, { service.inbox(language) }) { items ->
            renderInbox(this, items)
            markInboxSeen(dialog, items)
        }
    }

    private fun markInboxSeen(dialog: ConsoleDialog, items: List<XboxInboxItem>) {
        if (items.none { !it.seen }) return
        work = scope.launch {
            try {
                service.markInboxSeen(items, language)
                if (dialog.isShowing) refreshBadge()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Seen state is independent of whether the user can browse or mark notifications as read.
            }
        }
    }

    private fun renderInbox(dialog: ConsoleDialog, items: List<XboxInboxItem>) {
        if (items.isEmpty()) dialog.label(UiText.text("Você não tem notificações."))
        if (items.any { !it.read }) dialog.actionInBody(UiText.text("Marcar todas como lidas")) {
            load(dialog, {
                service.markInboxRead(items, language)
                service.inbox(language)
            }, onFailure = ::showInbox) { updated ->
                renderInbox(this, updated)
                refreshBadge()
            }
        }
        items.forEach { notification ->
            val name = notification.title ?: notificationType(notification)
            val subtitle = notification.body ?: listOfNotNull(notification.actor, notification.location)
                .joinToString(" · ").takeIf(String::isNotBlank)
            val text = listOfNotNull((if (notification.read) "" else "●  ") + name, subtitle?.take(150)).joinToString("\n")
            dialog.actionInBody(text) { showNotification(notification) }
        }
    }

    private fun showNotification(item: XboxInboxItem) {
        val dialog = panel(item.title ?: notificationType(item))
        item.body?.let { dialog.label(it) }
        val contextLine = listOfNotNull(item.actor, item.location).joinToString(" · ")
        if (contextLine.isNotBlank()) dialog.label(contextLine)
        item.date?.let { date ->
            val localized = runCatching {
                val iso = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
                val day = iso.parse(date.take(10)) ?: return@runCatching date.take(10)
                android.text.format.DateFormat.getDateFormat(context).format(day)
            }.getOrDefault(date.take(10))
            dialog.label(localized)
        }
        dialog.actionInBody(UiText.text("Abrir")) {
            if (item.category == "Microsoft.Xbox.Rewards") showRewards()
            else if (openNotification(item)) dialog.dismiss()
            else android.widget.Toast.makeText(context, UiText.text("Não foi possível carregar agora."),
                android.widget.Toast.LENGTH_SHORT).show()
        }.visibility = if (item.productId != null || item.xboxTitleId != null || item.actor != null ||
            item.category == "Microsoft.Xbox.Rewards")
            View.VISIBLE else View.GONE
        dialog.addAction(UiText.text("Voltar"), ::showInbox)
        if (!item.read) work = scope.launch {
            try {
                service.markInboxRead(listOf(item), language)
                refreshBadge()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (dialog.isShowing) dialog.label(UiText.text("Não foi possível marcar como lida."))
            }
        }
    }

    fun showPerson(person: XboxFriend, openCurrentGame: (() -> Unit)?) {
        val dialog = panel(person.gamertag)
        dialog.label(presenceLabel(person))
        person.activity?.takeIf(String::isNotBlank)?.let { dialog.label(it) }
        openCurrentGame?.let { dialog.addAction(UiText.text("Ver jogo"), it) }
    }

    private fun notificationType(item: XboxInboxItem): String = UiText.text(when (item.type) {
        "Follower", "Followers" -> "Novo seguidor"
        "IncomingFriendRequests" -> "Pedido de amizade"
        "AcceptedFriendRequests" -> "Pedido de amizade aceito"
        "AchievementUnlock", "AchievementGroupCompletion" -> "Conquistas"
        "GameInvites", "GamePartyInvites", "MultiplayerActivityGameInvites", "PartyInvites" -> "Convite do Xbox"
        else -> if (item.category == "Microsoft.Xbox.Rewards") "Rewards" else "Notificação do Xbox"
    })

    private fun ConsoleDialog.actionInBody(label: String, action: () -> Unit) =
        xboxCloudButton(context, label, prominent = false, action = action).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = context.cloudDp(46)
            maxLines = 3
            body.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
}

@SuppressLint("ViewConstructor")
internal class XboxPeopleResults(
    context: Context,
    private val posters: PosterLoader,
    private val onSelect: (XboxFriend) -> Unit
) : ScrollView(context) {
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val avatars = mutableListOf<FixedArtworkView>()

    init {
        isFocusable = false
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(rows)
    }

    fun showMessage(message: String, retry: (() -> Unit)? = null) {
        clear()
        rows.addView(xboxCloudLabel(context, message, 16f).apply {
            setPadding(context.cloudDp(10), context.cloudDp(12), context.cloudDp(10), context.cloudDp(12))
        })
        retry?.let { rows.addView(xboxCloudButton(context, UiText.text("Tentar novamente"), prominent = false, action = it)) }
    }

    fun showResults(people: List<XboxFriend>) {
        clear()
        if (people.isEmpty()) {
            showMessage(UiText.text("Nenhuma pessoa encontrada."))
            return
        }
        for (person in people) {
            val avatar = avatar()
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(xboxCloudLabel(context, person.gamertag, 17f, true))
                addView(xboxCloudLabel(context, presenceLabel(person), 13f).apply {
                    setTextColor(0xffaeb0b5.toInt())
                })
            }
            val row = LinearLayout(context).apply {
                id = View.generateViewId()
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = listOf(person.gamertag, presenceLabel(person)).joinToString(" · ")
                background = xboxCloudFocus(context, Color.TRANSPARENT, 9)
                setPadding(context.cloudDp(12), context.cloudDp(8), context.cloudDp(12), context.cloudDp(8))
                val avatarDp = context.cloudDp(44)
                addView(avatar, LinearLayout.LayoutParams(avatarDp, avatarDp).apply { marginEnd = context.cloudDp(12) })
                addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { onSelect(person) }
            }
            rows.addView(row, LinearLayout.LayoutParams(-1, -2))
            posters.load(avatar, person.avatarUrl, 96, 96)
        }
    }

    private fun avatar() = FixedArtworkView(context).apply {
        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        background = xboxCloudPlate(context, 0xff263832.toInt(), 99)
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        avatars.add(this)
    }

    fun focusFirst() { rows.focusablesOrNull()?.requestFocus() }

    private fun LinearLayout.focusablesOrNull() = (0 until childCount).asSequence().map(::getChildAt).firstOrNull(View::isFocusable)

    fun clear() {
        avatars.forEach(posters::cancel)
        avatars.clear()
        rows.removeAllViews()
        scrollTo(0, 0)
    }
}

private fun presenceLabel(person: XboxFriend) = UiText.text(when (person.presence) {
    com.xcloud.tclnative.catalog.FriendPresence.ONLINE -> "Online"
    com.xcloud.tclnative.catalog.FriendPresence.AWAY -> "Ausente"
    com.xcloud.tclnative.catalog.FriendPresence.OFFLINE -> "Offline"
    com.xcloud.tclnative.catalog.FriendPresence.UNKNOWN -> "Status indisponível"
})
