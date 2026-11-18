package cn.roadmeter

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RideMessage(val packageName:String,val appName:String,val title:String,val text:String,
    val count:Int,val receivedAt:Long)

/** Only transient display state. No notification content, key or sender is written to disk/logs. */
internal object RideMessages {
    private val mutable=MutableStateFlow<RideMessage?>(null)
    val current=mutable.asStateFlow()
    private val handler=Handler(Looper.getMainLooper())
    private val expiry=Runnable {mutable.value=null}
    private val window=RideMessageWindow()
    fun publish(packageName:String,appName:String,title:String,text:String,fingerprint:String) {
        val now=SystemClock.elapsedRealtime()
        if(!window.accept(fingerprint,now))return
        val previous=mutable.value
        val count=if(previous?.packageName==packageName && now-previous.receivedAt<5000) previous.count+1 else 1
        mutable.value=RideMessage(packageName,appName,title,text,count,now)
        handler.removeCallbacks(expiry);handler.postDelayed(expiry,5000)
    }
    fun clear() {handler.removeCallbacks(expiry);mutable.value=null}
}

internal fun rideNotificationAccess(context:Context):Boolean = runCatching {
    if(Build.VERSION.SDK_INT>=27) context.getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(ComponentName(context,RideNotificationService::class.java))
    else NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
}.getOrDefault(false)

/** Android delivers already-posted notifications. Never cancels, snoozes, opens or marks one read. */
class RideNotificationService:NotificationListenerService() {
    override fun onNotificationPosted(sbn:StatusBarNotification?) {
        sbn ?: return
        val prefs=getSharedPreferences("settings",Context.MODE_PRIVATE)
        if(!prefs.getBoolean("rideMessagesEnabled",false) ||
            sbn.packageName !in prefs.getStringSet("rideMessageApps",emptySet()).orEmpty())return
        if(!RideFocus.get(this).mayShowMessages())return
        val notification=sbn.notification ?: return
        if(notification.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT)!=0)return
        if(notification.category in setOf(Notification.CATEGORY_CALL,Notification.CATEGORY_ALARM,
                Notification.CATEGORY_TRANSPORT,Notification.CATEGORY_PROGRESS,Notification.CATEGORY_SERVICE))return
        // Ignore an old notification delivered on listener reconnect; no backlog replay on the meter.
        val age=System.currentTimeMillis()-sbn.postTime
        if(age !in 0..10_000)return
        val extras=notification.extras
        val title=extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(80).orEmpty()
        val body=(extras?.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras?.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.take(180).orEmpty()
        if(title.isBlank() && body.isBlank())return
        val label=runCatching {packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName,0)).toString()}
            .getOrDefault("新消息")
        val preview=prefs.getBoolean("rideMessagePreview",false)
        val fingerprint="${sbn.key}:${title.hashCode()}:${body.hashCode()}"
        RideMessages.publish(sbn.packageName,label,if(preview) title else "收到新消息",if(preview) body else "",
            fingerprint)
        Diagnostics.get(this).event("ride_message","received",mapOf("preview" to preview))
    }
    override fun onInterruptionFilterChanged(interruptionFilter:Int) {
        // Observe manual exit without polling; an existing DND at entry always suppresses app messages.
        RideFocus.get(this).refresh()
        if(!RideFocus.get(this).mayShowMessages())RideMessages.clear()
    }
    override fun onListenerDisconnected() {RideMessages.clear()}
    override fun onDestroy() {RideMessages.clear();super.onDestroy()}
}
