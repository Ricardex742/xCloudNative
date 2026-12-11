package com.xcloud.tclnative.settings

import com.xcloud.tclnative.i18n.UiText

enum class CloudOffering(val id: String, val platformContext: String) {
    XGPUWEB("xgpuweb", "Cloud:XGPUWEB");

    val label: String get() = UiText.text("Padrão (XGPUWEB)")
}
