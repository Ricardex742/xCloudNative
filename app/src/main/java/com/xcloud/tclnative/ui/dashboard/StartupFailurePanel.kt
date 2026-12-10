package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.diagnostics.PlaybackOrigin
import com.xcloud.tclnative.diagnostics.PlaybackStage
import com.xcloud.tclnative.diagnostics.PlaybackTimeline
import com.xcloud.tclnative.diagnostics.SessionFailure
import com.xcloud.tclnative.diagnostics.lastCompletedStage
import com.xcloud.tclnative.i18n.UiText

internal object StartupFailurePanel {
    fun show(context: Context, game: String, failure: SessionFailure, timeline: PlaybackTimeline.Snapshot,
             copy: () -> Unit, export: () -> Unit, compatibility: (() -> Unit)? = null,
             back: () -> Unit = {}): ConsoleDialog = settingsPanel(context, UiText.text("Falha ao abrir o jogo"),
        ConsoleGlyph.DIAGNOSTICS, ConsolePanelPurpose.SETTINGS_LIST).apply {
        val origin = when (timeline.origin) {
            PlaybackOrigin.CATALOG -> UiText.text("Catálogo")
            PlaybackOrigin.SHORTCUT -> UiText.text("Atalho")
            PlaybackOrigin.REMOTE_PLAY -> "Remote Play"
        }
        body.addView(text("$game  ·  $origin", 22, true))
        val stage = timeline.transports.firstOrNull()?.stages?.lastCompletedStage()
        addSection(UiText.text("Última etapa concluída"))
        body.addView(text(stage?.let(::stageLabel) ?: UiText.text("Nenhuma etapa concluída"), 23, true))
        if (failure.serviceCode.equals("CloudHoursExhausted", ignoreCase = true)) {
            body.addView(text(UiText.text("O Xbox informou que as horas de jogo na nuvem acabaram."), 18))
        }
        if (failure.rejectedByService) body.addView(text(failure.rejectionLabel, 19, true))
        if (failure.deviceTypeNotAllowed) {
            body.addView(text(UiText.text("O Xbox recusou a abertura deste jogo neste tipo de dispositivo."), 18))
        }
        body.addView(text(failure.description, 18, color = DashboardTheme.muted))
        if (compatibility != null) addMenuItem(UiText.text("Usar compatibilidade na próxima abertura"), compatibility)
        addPersistentAction(UiText.text("Copiar diagnóstico"), copy)
        addPersistentAction(UiText.text("Exportar diagnóstico"), export)
        addAction(UiText.text("Fechar"), back)
        closeCancels = true
        setOnCancelListener { back() }
        show()
    }

    private fun stageLabel(stage: PlaybackStage): String? = when (stage) {
        PlaybackStage.RENDERER_READY -> UiText.text("Superfície de vídeo preparada")
        PlaybackStage.ALLOCATION_CREATED -> UiText.text("Sessão criada pelo Xbox")
        PlaybackStage.QUEUE_CONFIRMED -> UiText.text("Fila confirmada pelo Xbox")
        PlaybackStage.CONNECT_CONFIRMED -> UiText.text("Autenticação da sessão aceita pelo Xbox")
        PlaybackStage.PROVISIONED -> UiText.text("Sessão provisionada pelo Xbox")
        PlaybackStage.OFFER_POSTED -> UiText.text("Oferta de mídia enviada ao Xbox")
        PlaybackStage.ANSWER_APPLIED -> UiText.text("Resposta de mídia do Xbox aplicada")
        PlaybackStage.TRANSPORT_READY -> UiText.text("Conexão de mídia pronta")
        PlaybackStage.FIRST_TRACK_FRAME -> UiText.text("Primeiro quadro recebido pelo app")
        PlaybackStage.FIRST_EGL_SUBMISSION, PlaybackStage.FIRST_DIRECT_SUBMISSION -> UiText.text("Primeiro quadro enviado à superfície")
        PlaybackStage.PLAY_REQUEST, PlaybackStage.SESSION_STATE_DNS_RETRY, PlaybackStage.SESSION_STATE_DNS_RECOVERED -> null
    }
}
