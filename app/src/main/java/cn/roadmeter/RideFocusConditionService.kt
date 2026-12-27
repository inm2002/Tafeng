package cn.roadmeter

import android.net.Uri

/** Old rules retain this component as their immutable owner across app updates.
 * New rules use the settings activity and publish through NotificationManager. */
@Suppress("DEPRECATION")
class RideFocusConditionService : android.service.notification.ConditionProviderService() {
    override fun onConnected() { RideFocus.get(this).providerReady() }
    override fun onSubscribe(conditionId: Uri?) { RideFocus.get(this).providerReady(conditionId) }
    override fun onUnsubscribe(conditionId: Uri?) { RideFocus.get(this).providerUnsubscribed(conditionId) }
}
