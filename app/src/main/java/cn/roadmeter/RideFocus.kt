package cn.roadmeter

import android.app.Application
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import androidx.annotation.RequiresApi

internal data class FocusSnapshot(
    val enabled: Boolean,
    val accessGranted: Boolean,
    /** Our rule only; another rule or manual DND can remain active after this becomes false. */
    val active: Boolean,
    val error: String?
)

/** Own automatic rule, scoped to a visible meter. While active its effects are still device-wide. */
internal class RideFocus private constructor(private val app: Application) {
    companion object {
        @Volatile private var instance: RideFocus? = null
        fun get(context: Context): RideFocus = instance ?: synchronized(this) {
            instance ?: RideFocus(context.applicationContext as Application).also { instance = it }
        }
    }

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val legacyOwner = ComponentName(app, RideFocusConditionService::class.java)
    private val settingsActivity = ComponentName(app, MainActivity::class.java)
    internal val conditionId: Uri = Uri.Builder().scheme(Condition.SCHEME)
        .authority(app.packageName).appendPath("ride-focus").build()
    private val session = RideFocusSession()
    val supported: Boolean = Build.VERSION.SDK_INT >= 29
    private var enabled = prefs.getBoolean("rideFocusEnabled", false)
    private var access = false
    private var active = false
    private var lastPublished: Boolean? = null
    private var activatedAt=0L
    private var observedPriority=false
    private var messagesAllowedAtEntry=false
    private var ruleId: String? = prefs.getString("rideFocusRuleId", null)
    private var error: String? = if (supported) null else "骑行免打扰需要 Android 10 或更新版本"

    /** Called by Compose freely: no system services, preference reads, polling or state changes. */
    @Synchronized fun snapshot(): FocusSnapshot = FocusSnapshot(enabled, access, active, error)

    /** UI owns visibility, recorder owns riding. Neither alone may activate focus. */
    @Synchronized fun setMeterVisible(visible:Boolean) {
        val safeVisible=visible && unlockedScreen()
        if(session.meterVisible==safeVisible)return
        reconcile()
        if(!safeVisible && session.meterVisible && supported) refresh()
        if(!session.setMeterVisible(safeVisible))return
        if(safeVisible) messagesAllowedAtEntry=runCatching {
            manager.currentInterruptionFilter==NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)
        else {messagesAllowedAtEntry=false;RideMessages.clear()}
        log("meter_visibility",mapOf("visible" to safeVisible))
        if(supported && readAccess())applyDesired(allowEnable=safeVisible)
    }

    /** No message body reaches diagnostics. An existing system DND takes precedence over app banners. */
    @Synchronized fun mayShowMessages():Boolean {
        if(!session.riding || !session.meterVisible || !unlockedScreen() || !messagesAllowedAtEntry)return false
        val filter=runCatching {manager.currentInterruptionFilter}.getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
        if(filter==NotificationManager.INTERRUPTION_FILTER_ALL)return !session.overridden
        if(!active || filter!=NotificationManager.INTERRUPTION_FILTER_PRIORITY || session.overridden)return false
        if(Build.VERSION.SDK_INT>=35) {
            val otherActive=runCatching {manager.automaticZenRules.any { (id,rule) ->
                !isOurRule(rule) && rule.isEnabled && manager.getAutomaticZenRuleState(id)==Condition.STATE_TRUE
            }}.getOrDefault(true)
            if(otherActive)return false
        }
        return true
    }

    private fun unlockedScreen():Boolean = runCatching {
        val power=app.getSystemService(PowerManager::class.java)
        val keyguard=app.getSystemService(KeyguardManager::class.java)
        power.isInteractive && !keyguard.isKeyguardLocked
    }.getOrDefault(false)

    @Synchronized fun setAllowCalls(value:Boolean) {
        prefs.edit().putBoolean("rideFocusAllowCalls",value).apply()
        if(!supported || !readAccess())return
        attempt("calls_policy") {
            findRule()?.let { (id,rule) ->
                rule.zenPolicy=buildPolicy()
                if(!manager.updateAutomaticZenRule(id,rule))throw IllegalStateException("Rule unavailable")
            }
        }
    }

    /** One cleanup per process. Activity recreation must not stop an already running ride. */
    @Synchronized fun reconcile() {
        if (Build.VERSION.SDK_INT < 29 || session.reconciled) return
        if (!readAccess()) return
        if (!session.beginReconcile()) return
        var cleaned = false
        attempt("reconcile") {
            // Recover an ID even if a previous process died between rule creation and preference I/O.
            val owned = manager.automaticZenRules.filterValues(::isOurRule)
            if (ruleId !in owned.keys) rememberRule(owned.keys.firstOrNull())
            owned.forEach { (id, rule) -> deactivateRule(id, rule) }
            active = false
            lastPublished = false
            error = null
            cleaned = true
            log("reconciled", mapOf("rules" to owned.size))
        }
        if (!cleaned) session.retryReconcile()
    }

    @Synchronized fun setEnabled(value: Boolean) {
        reconcile()
        enabled = value && supported
        prefs.edit().putBoolean("rideFocusEnabled", enabled).apply()
        session.resetOverride()
        log("preference", mapOf("enabled" to enabled))
        if (!supported) return
        if (!readAccess()) return
        if (enabled && !createRule()) return
        applyDesired(allowEnable = true)
    }

    /** RideService may call at 1 Hz: unchanged recording/pause state exits before any Binder call. */
    @Synchronized fun syncRide(active: Boolean) {
        if (session.riding == active) return
        reconcile()
        if (!session.setRiding(active)) return
        if(!active) {messagesAllowedAtEntry=false;RideMessages.clear()}
        else if(session.meterVisible) messagesAllowedAtEntry=runCatching {
            manager.currentInterruptionFilter==NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)
        log("ride", mapOf("riding" to active))
        if (!supported || !readAccess()) return
        applyDesired(allowEnable = active)
    }

    /** Refresh only on explicit UI resume / system callbacks, never on a UI frame or recorder tick. */
    @Synchronized fun refresh(observeGlobal: Boolean = true): FocusSnapshot {
        reconcile()
        if (Build.VERSION.SDK_INT < 29 || !readAccess()) return snapshot()
        attempt("refresh") {
            val existing = findRule()
            val filter=manager.currentInterruptionFilter
            if(lastPublished==true && filter==NotificationManager.INTERRUPTION_FILTER_PRIORITY)observedPriority=true
            val settled=observedPriority || SystemClock.elapsedRealtime()-activatedAt>1500
            if (session.riding && lastPublished == true && (existing == null || !existing.second.isEnabled ||
                    observeGlobal && settled && filter == NotificationManager.INTERRUPTION_FILTER_ALL)) {
                session.respectSystemOverride()
                active = false
                error = "骑行免打扰已在系统中关闭，本次骑行不再自动开启"
            } else if (existing != null && Build.VERSION.SDK_INT >= 35 && lastPublished == true && settled) {
                val actual = manager.getAutomaticZenRuleState(existing.first)
                active = existing.second.isEnabled && actual == Condition.STATE_TRUE
                if (!active && session.riding && actual == Condition.STATE_FALSE) {
                    session.respectSystemOverride()
                    error = "骑行免打扰已在系统中关闭，本次骑行不再自动开启"
                }
            }
            if (session.wantsFocus(enabled, supported, access) && lastPublished != true) {
                applyDesired(allowEnable = true)
            } else if ((!session.riding || !session.meterVisible) && (active || lastPublished == true || existing?.second?.isEnabled == true)) {
                applyDesired(allowEnable = false)
            }
        }
        return snapshot()
    }

    /** Creates an inactive rule. Merely granting permission or enabling the preference cannot start DND. */
    @Synchronized fun createRule(): Boolean {
        reconcile()
        if (Build.VERSION.SDK_INT < 29 || !readAccess()) return false
        var success = false
        attempt("create") {
            findRule()?.let { (id,rule) ->
                rule.zenPolicy=buildPolicy()
                if(!manager.updateAutomaticZenRule(id,rule))throw IllegalStateException("Rule unavailable")
                success=true;return@attempt
            }
            val rule = AutomaticZenRule("踏风 · 骑行免打扰", null, settingsActivity, conditionId,
                buildPolicy(), NotificationManager.INTERRUPTION_FILTER_PRIORITY, false)
            val id = manager.addAutomaticZenRule(rule)
            if (id.isNullOrBlank()) throw IllegalStateException("System returned no rule ID")
            rememberRule(id)
            lastPublished = false
            active = false
            error = null
            success = true
            log("created")
        }
        return success
    }

    /** A fresh provider process has no recorder owner and therefore clears a leftover true condition. */
    @Synchronized internal fun providerReady(uri: Uri? = null) {
        if (uri != null && uri != conditionId) return
        reconcile()
        if (Build.VERSION.SDK_INT < 29 || !readAccess()) return
        if (!session.riding || !session.meterVisible) {
            attempt("provider_idle") {
                findRule()?.let { (id, rule) -> deactivateRule(id, rule) }
                active = false
                lastPublished = false
            }
        } else {
            // Does not reassert TRUE after the user manually exits DND during a ride.
            refresh(observeGlobal = false)
        }
    }

    @Synchronized internal fun providerUnsubscribed(uri: Uri?) {
        if (uri == conditionId && session.riding) refresh(observeGlobal = false)
    }

    @RequiresApi(29)
    private fun buildPolicy(): ZenPolicy {
        val policy = ZenPolicy.Builder().disallowAllSounds()
            .allowAlarms(true).allowMedia(true)
            .allowCalls(if(prefs.getBoolean("rideFocusAllowCalls",true)) ZenPolicy.PEOPLE_TYPE_ANYONE else ZenPolicy.PEOPLE_TYPE_NONE)
            .allowMessages(ZenPolicy.PEOPLE_TYPE_NONE)
            .allowRepeatCallers(false).allowEvents(false).allowReminders(false).allowSystem(false)
            .showPeeking(false).showFullScreenIntent(false).showLights(false).showInAmbientDisplay(false)
            .showInNotificationList(true).showStatusBarIcons(true).showBadges(true)
        if (Build.VERSION.SDK_INT >= 30) policy.allowConversations(ZenPolicy.CONVERSATION_SENDERS_NONE)
        if (Build.VERSION.SDK_INT >= 35) policy.allowPriorityChannels(true)
        return policy.build()
    }

    private fun readAccess(): Boolean {
        if (!supported) return false
        return try {
            access = manager.isNotificationPolicyAccessGranted
            if (!access) {
                active = false
                lastPublished = null
                error = if (enabled) "请在系统设置中允许踏风使用免打扰" else null
            } else if (error == "请在系统设置中允许踏风使用免打扰") error = null
            access
        } catch (failure: RuntimeException) {
            fail("access", failure)
            false
        }
    }

    private fun isOurRule(rule: AutomaticZenRule): Boolean =
        rule.conditionId == conditionId && (rule.owner == legacyOwner ||
            (Build.VERSION.SDK_INT >= 29 && rule.owner == null && rule.configurationActivity == settingsActivity))
    private fun rememberRule(id: String?) {
        ruleId = id
        prefs.edit().apply { if (id == null) remove("rideFocusRuleId") else putString("rideFocusRuleId", id) }.apply()
    }

    private fun findRule(): Pair<String, AutomaticZenRule>? {
        val id = ruleId ?: return null
        val rule = manager.getAutomaticZenRule(id)
        if (rule == null || !isOurRule(rule)) { rememberRule(null); return null }
        return id to rule
    }

    private fun applyDesired(allowEnable: Boolean) {
        if (Build.VERSION.SDK_INT < 29 || !access) return
        val want = session.wantsFocus(enabled, supported, access)
        attempt(if (want) "activate" else "deactivate") {
            if (want) {
                if (lastPublished == true && active) return@attempt
                if (!allowEnable || !createRule()) return@attempt
                val (id, rule) = findRule() ?: return@attempt
                if (!rule.isEnabled) {
                    rule.isEnabled = true
                    if (!manager.updateAutomaticZenRule(id, rule)) throw IllegalStateException("Rule unavailable")
                }
                manager.setAutomaticZenRuleState(id, condition(true))
                activatedAt=SystemClock.elapsedRealtime()
                observedPriority=false
                lastPublished = true
                active = true
                error = null
                log("active")
            } else {
                findRule()?.let { (id, rule) -> deactivateRule(id, rule) }
                active = false
                lastPublished = false
                if (!session.overridden) error = null
                log("inactive")
            }
        }
    }

    @RequiresApi(29)
    private fun deactivateRule(id: String, rule: AutomaticZenRule) {
        // First clear the condition so the following activation is a new automatic cycle.
        try {
            manager.setAutomaticZenRuleState(id, condition(false))
        } finally {
            // Still disable our own rule if the platform rejected the condition update.
            if (rule.isEnabled) {
                rule.isEnabled = false
                if (!manager.updateAutomaticZenRule(id, rule)) throw IllegalStateException("Rule unavailable")
            }
        }
    }

    private fun condition(value: Boolean) = Condition(conditionId, "骑行免打扰", "", "", 0,
        if (value) Condition.STATE_TRUE else Condition.STATE_FALSE, Condition.FLAG_RELEVANT_ALWAYS)

    private inline fun attempt(action: String, block: () -> Unit) {
        try { block() } catch (failure: RuntimeException) { fail(action, failure) }
    }

    private fun fail(action: String, failure: RuntimeException) {
        if (failure is SecurityException) { access = false; active = false }
        error = if (failure is SecurityException) "免打扰授权已失效，请检查系统设置"
            else "系统暂时无法使用骑行免打扰，请检查系统设置"
        log("error", mapOf("action" to action, "error" to failure.toString()))
    }

    private fun log(action: String, fields: Map<String, Any?> = emptyMap()) =
        Diagnostics.get(app).event("ride_focus", action, fields + mapOf("supported" to supported,
            "enabled" to enabled, "access" to access, "active" to active))
}
