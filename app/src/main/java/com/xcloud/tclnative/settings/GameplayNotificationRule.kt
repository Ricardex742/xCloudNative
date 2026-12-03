package com.xcloud.tclnative.settings

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.R

@RequiresApi(29)
internal class GameplayNotificationRule(context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val owner = ComponentName(context, GameplayNotificationConditionProvider::class.java)
    private val conditionId = GameplayNotificationConditionProvider.conditionId(context)
    private val name = context.getString(R.string.app_name)

    val hasAccess: Boolean
        get() = manager?.isNotificationPolicyAccessGranted == true

    val enabled: Boolean
        get() = runCatching { ownRule()?.value?.isEnabled == true }.getOrDefault(false)

    fun setEnabled(enabled: Boolean): Boolean = runCatching {
        val notifications = manager ?: return false
        if (!hasAccess) return false
        val existing = ownRule()
        if (!enabled) return existing == null || notifications.removeAutomaticZenRule(existing.key)
        if (existing?.value?.isEnabled == true) return true

        val policy = ZenPolicy.Builder()
            .disallowAllSounds()
            .allowAlarms(true)
            .allowMedia(true)
            .allowSystem(true)
            .allowCalls(ZenPolicy.PEOPLE_TYPE_ANYONE)
            .allowRepeatCallers(true)
            .showAllVisualEffects()
            .showPeeking(false)
            .build()
        val rule = AutomaticZenRule(name, owner, null, conditionId, policy,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
        if (existing == null) notifications.addAutomaticZenRule(rule) != null
        else notifications.updateAutomaticZenRule(existing.key, rule)
    }.getOrDefault(false)

    private fun ownRule() = manager?.takeIf { hasAccess }?.automaticZenRules?.entries
        ?.firstOrNull { it.value.owner == owner && it.value.conditionId == conditionId }
}
