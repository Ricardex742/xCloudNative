package com.xcloud.tclnative.settings

import android.content.Context
import android.net.Uri
import android.service.notification.Condition
import android.service.notification.ConditionProviderService
import androidx.annotation.MainThread
import com.xcloud.tclnative.R

class GameplayNotificationConditionProvider : ConditionProviderService() {
    override fun onConnected() {
        connectedProvider = this
        publish()
    }

    override fun onSubscribe(conditionId: Uri) {
        if (conditionId == conditionId(this)) publish()
    }

    override fun onUnsubscribe(conditionId: Uri) = Unit

    override fun onDestroy() {
        if (connectedProvider === this) connectedProvider = null
        super.onDestroy()
    }

    private fun publish() {
        val state = if (gameplayActive) Condition.STATE_TRUE else Condition.STATE_FALSE
        try {
            notifyCondition(Condition(conditionId(this), getString(R.string.app_name), state))
        } catch (_: SecurityException) {
            // Android can revoke policy access before disconnecting the service.
        }
    }

    companion object {
        private var gameplayActive = false
        private var connectedProvider: GameplayNotificationConditionProvider? = null

        internal fun conditionId(context: Context): Uri =
            Condition.newId(context).appendPath("gameplay").build()

        @MainThread
        internal fun setGameplayActive(active: Boolean) {
            if (gameplayActive == active) return
            gameplayActive = active
            connectedProvider?.publish()
        }
    }
}
