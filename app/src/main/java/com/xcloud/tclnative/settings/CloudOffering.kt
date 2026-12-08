package com.xcloud.tclnative.settings

import android.content.Context
import com.xcloud.tclnative.i18n.UiText

enum class CloudOffering(val id: String, val platformContext: String) {
    XGPUWEB("xgpuweb", "Cloud:XGPUWEB"),
    CLOUDGAMING("cloudgaming", "Cloud:CLOUDGAMING");

    val label: String get() = when (this) {
        XGPUWEB -> UiText.text("Padrão (XGPUWEB)")
        CLOUDGAMING -> UiText.text("CLOUDGAMING — experimental")
    }
}

/** Device preference available before sign-in. Account credentials are stored separately. */
class CloudOfferingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("network_access", Context.MODE_PRIVATE)

    fun read(): CloudOffering = CloudOffering.entries.firstOrNull { it.id == prefs.getString("cloud_offering", null) }
        ?: CloudOffering.XGPUWEB

    fun save(value: CloudOffering) {
        prefs.edit().putString("cloud_offering", value.id).apply()
    }
}
