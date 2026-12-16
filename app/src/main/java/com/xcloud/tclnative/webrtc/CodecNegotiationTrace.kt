package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.i18n.UiText

import com.xcloud.tclnative.settings.VideoCodecMode
import java.io.IOException

/** Records only codec names/validated profile IDs, never SDP, ICE, addresses or server bodies. */
class CodecNegotiationTrace(private val mode: VideoCodecMode) {
    private var baselineOnly=false
    private var intention=UiText.text("aguardando capacidades")
    private var offer: List<VideoCodecAnswer>?=null
    private var answer: List<VideoCodecAnswer>?=null
    private var posted=false
    private var applied=false
    private var issue: String?=null

    @Synchronized fun selected(selection: CodecPreference.Offer) {
        baselineOnly=selection.baselineOnly;intention=selection.description
    }
    private fun summary(formats: List<VideoCodecAnswer>?): String {
        if(formats==null) return UiText.text("não obtida")
        return formats.map { format ->
            when {
                format.name.equals("H264",true) -> format.label
                format.name.equals("H265",true) -> format.label+(format.parameters["level-id"]
                    ?.takeIf { it.matches(Regex("[0-9]{1,3}")) }?.let { " (level-id=$it)" } ?: "")
                else -> if(format.name.uppercase(java.util.Locale.ROOT) in setOf("VP9","AV1")) format.name else UiText.text("outro formato de vídeo")
            }
        }.distinct().take(8).joinToString(", ").ifBlank { UiText.text("sem vídeo ativo") }
    }
    private fun supported(format: VideoCodecAnswer): Boolean {
        if(format.name.equals("H264",true)) return !baselineOnly || CodecPreference.isBaseline(format.parameters)
        return !baselineOnly && format.name.equals(CodecPreference.experimentFamily(mode),true) &&
            CodecPreference.basicProfile(format.name,format.parameters)
    }

    @Synchronized fun localOffer(sdp: String) {
        val formats=CodecPreference.videoFormats(sdp)
        offer=formats
        if(formats.isEmpty() || formats.any { !supported(it) }) {
            issue=UiText.text("o SDK não gerou uma oferta compatível com o codec escolhido")
            throw IOException("VIDEO_CODEC: $issue")
        }
    }
    @Synchronized fun offerPosted() { posted=true }
    @Synchronized fun hevcRejected() {
        intention = UiText.text("O WebRTC recusou H.265. Usando H.264 nesta partida.")
    }
    @Synchronized fun preferencesRejected() { issue=UiText.text("o SDK recusou as preferências RTP") }
    @Synchronized fun remoteAnswer(sdp: String): VideoCodecAnswer {
        val formats=CodecPreference.videoFormats(sdp)
        answer=formats
        if(formats.isEmpty()) {
            issue=UiText.text("o serviço respondeu sem vídeo ativo")
            throw IOException("VIDEO_CODEC: $issue")
        }
        if(formats.any { !supported(it) || (!it.name.equals("H264",true) && offer?.none { offered -> offered.name.equals(it.name,true) }!=false) }) {
            issue=UiText.text("o serviço respondeu um formato fora dos codecs oferecidos")
            throw IOException("VIDEO_CODEC: $issue")
        }
        if (mode == VideoCodecMode.H265 && offer?.any { it.name.equals("H265", true) } == true &&
            formats.all { it.name.equals("H264", true) }) {
            intention = UiText.text("O Xbox respondeu apenas com H.264 à oferta de H.265.")
        }
        return formats.first()
    }
    @Synchronized fun answerApplied() { applied=true }
    @Synchronized fun diagnostics(): String = UiText.join(UiText.text("Codec solicitado: {0} | {1}\n",UiText.nested(mode.label),UiText.nested(intention)),UiText.text("Oferta SDP preparada: {0} | POST confirmado: {1}\n",UiText.nested(summary(offer)),UiText.nested(if(posted) UiText.text("sim") else UiText.text("não confirmado"))),UiText.text("Resposta SDP: {0} | aplicada: {1}",UiText.nested(summary(answer)),UiText.nested(if(applied) UiText.text("sim") else UiText.text("não"))),(issue?.let { " | $it" } ?: ""))

}
