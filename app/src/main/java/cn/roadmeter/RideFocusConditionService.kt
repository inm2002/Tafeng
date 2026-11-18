package cn.roadmeter

import android.net.Uri
import android.service.notification.ConditionProviderService

/** Bound by Android only for this application's automatic rule; never reads other notifications. */
class RideFocusConditionService : ConditionProviderService() {
    override fun onConnected() { RideFocus.get(this).providerReady() }
    override fun onSubscribe(conditionId: Uri?) { RideFocus.get(this).providerReady(conditionId) }
    override fun onUnsubscribe(conditionId: Uri?) { RideFocus.get(this).providerUnsubscribed(conditionId) }
}
