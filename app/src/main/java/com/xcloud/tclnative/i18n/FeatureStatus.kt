package com.xcloud.tclnative.i18n

/** Display-only labels. Keep identifiers, persisted values and negotiation independent of status. */
internal enum class FeatureStatus {
    REVIEW, EXPERIMENTAL, FUTURE;

    fun label(name: String): String {
        val status = when (this) {
            REVIEW -> UiText.text("Em avaliação")
            EXPERIMENTAL -> UiText.text("Experimental")
            FUTURE -> UiText.text("Suporte futuro")
        }
        return UiText.join(name, " · ", status)
    }
}
