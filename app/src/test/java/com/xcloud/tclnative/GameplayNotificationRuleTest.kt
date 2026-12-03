package com.xcloud.tclnative

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import androidx.test.core.app.ApplicationProvider
import com.xcloud.tclnative.settings.GameplayNotificationConditionProvider
import com.xcloud.tclnative.settings.GameplayNotificationRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34])
class GameplayNotificationRuleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(NotificationManager::class.java)!!
    private val setting = GameplayNotificationRule(context)

    @Test
    fun permissionIsRequiredBeforeCreatingARule() {
        assertFalse(setting.hasAccess)
        assertFalse(setting.enabled)
        assertFalse(setting.setEnabled(true))
    }

    @Test
    fun ruleHidesPeekingAndRetainsTheNotificationListAndGameAudio() {
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        assertTrue(setting.setEnabled(true))
        assertTrue(setting.setEnabled(true))
        assertTrue(setting.enabled)
        val rule = manager.automaticZenRules.values.single()
        assertEquals(GameplayNotificationConditionProvider.conditionId(context), rule.conditionId)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, rule.interruptionFilter)
        val policy = requireNotNull(rule.zenPolicy)
        assertEquals(ZenPolicy.STATE_DISALLOW, policy.visualEffectPeek)
        assertEquals(ZenPolicy.STATE_ALLOW, policy.visualEffectNotificationList)
        assertEquals(ZenPolicy.STATE_DISALLOW, policy.priorityCategoryMessages)
        assertEquals(ZenPolicy.STATE_ALLOW, policy.priorityCategoryAlarms)
        assertEquals(ZenPolicy.STATE_ALLOW, policy.priorityCategoryMedia)
        assertEquals(ZenPolicy.PEOPLE_TYPE_ANYONE, policy.priorityCallSenders)
    }

    @Test
    fun disablingRemovesOnlyTheGameplayRule() {
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        val separateRule = AutomaticZenRule("Other schedule",
            ComponentName(context, GameplayNotificationConditionProvider::class.java), null,
            Condition.newId(context).appendPath("separate").build(), ZenPolicy.Builder().build(),
            NotificationManager.INTERRUPTION_FILTER_NONE, true)
        val separateRuleId = manager.addAutomaticZenRule(separateRule)

        assertTrue(setting.setEnabled(true))
        assertTrue(setting.setEnabled(false))
        assertFalse(setting.enabled)
        assertEquals(setOf(separateRuleId), manager.automaticZenRules.keys)
    }
}
