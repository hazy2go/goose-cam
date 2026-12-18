package com.hazy.puppycam.push

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.hazy.puppycam.App
import com.hazy.puppycam.MainActivity
import com.hazy.puppycam.R
import com.hazy.puppycam.net.json
import com.hazy.puppycam.net.num
import com.hazy.puppycam.net.obj
import com.hazy.puppycam.net.str
import com.hazy.puppycam.viewer.Viewer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Alerts arrive as standard Web Push through Google Play services, so the app does not have to stay connected. */
class Push : PushService() {
    private val io = CoroutineScope(Dispatchers.IO)

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val k = endpoint.pubKeySet ?: return
        val sub = obj("endpoint" to endpoint.url, "keys" to obj("p256dh" to k.pubKey, "auth" to k.auth)).toString()
        prefs.edit().putString("sub", sub).apply()
        io.launch { send(sub) }
    }
    override fun onMessage(message: PushMessage, instance: String) {
        if (!message.decrypted) return
        val m = runCatching { json.parseToJsonElement(String(message.content)).jsonObject }.getOrNull() ?: return
        val kind = m.str("kind") ?: ""
        // No need to buzz someone who is already looking.
        if (kind == "noise" && Viewer.isLive) return
        fun go(code: Int, i: Intent) = PendingIntent.getActivity(this, code, i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, if (kind == "noise" || kind == "test") App.CH_ALERT else App.CH_STATUS)
            .setSmallIcon(R.drawable.ic_goose).setColor(getColor(R.color.coral))
            .setContentTitle(m.str("title")).setContentText(m.str("body"))
            .setWhen(m.num("at")?.toLong() ?: System.currentTimeMillis()).setShowWhen(true)
            .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true)
            .setContentIntent(go(10, Intent(this, MainActivity::class.java).putExtra("live", true).putExtra("key", App.it.intentKey)))
        if (kind == "noise") {
            n.addAction(Notification.Action.Builder(null, "Play soft noise", PendingIntent.getBroadcast(this, 12, Intent(this, HushReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
            n.addAction(Notification.Action.Builder(null, "Mute for an hour", PendingIntent.getBroadcast(this, 11, Intent(this, MuteReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
        }
        getSystemService(NotificationManager::class.java).notify(if (kind == "noise") 20 else 21, n.build())
    }
    override fun onRegistrationFailed(reason: FailedReason, instance: String) { Log.w("PuppyCam", "push failed $reason"); status = reason.name }
    override fun onUnregistered(instance: String) {}

    companion object {
        @Volatile var status: String? = null
        @Volatile var renewed = false
        private val prefs get() = App.it.getSharedPreferences("push", Context.MODE_PRIVATE)
        private suspend fun send(sub: String) {
            runCatching { App.it.account.call("POST", "/api/push", json.parseToJsonElement(sub).jsonObject) }
                .onSuccess { status = "ok" }.onFailure { Log.w("PuppyCam", "push endpoint", it); status = it.message }
        }
        /** Whether this phone should get alerts; on unless turned off in settings. */
        var wanted: Boolean
            get() = prefs.getBoolean("on", true)
            set(v) = prefs.edit().putBoolean("on", v).apply()
        suspend fun register(ctx: Context) {
            val key = App.it.account.call("GET", "/api/me").str("vapidKey") ?: return
            if (UnifiedPush.getSavedDistributor(ctx) != ctx.packageName) UnifiedPush.saveDistributor(ctx, ctx.packageName)
            // Hand the server the subscription we already have too, in case the distributor does not announce it again.
            prefs.getString("sub", null)?.let { send(it) }
            UnifiedPush.register(ctx, vapid = key)
        }
        fun unregister(ctx: Context) = UnifiedPush.unregister(ctx)
    }
}

/** Straight from the alert: calming noise at home for ten minutes, without opening the app. */
class HushReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val said = runCatching { App.it.account.call("POST", "/api/cmd", obj("name" to "play", "sound" to "hush")) }
                .fold({ "Playing soft noise at home for 10 minutes." }, { it.message ?: "The camera could not be reached." })
            ctx.getSystemService(NotificationManager::class.java).notify(20, Notification.Builder(ctx, App.CH_CAMERA)
                .setSmallIcon(R.drawable.ic_goose).setColor(ctx.getColor(R.color.coral)).setContentTitle("Goose Cam").setContentText(said)
                .setContentIntent(PendingIntent.getActivity(ctx, 10, Intent(ctx, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("live", true).putExtra("key", App.it.intentKey), PendingIntent.FLAG_IMMUTABLE))
                .setTimeoutAfter(60_000).setAutoCancel(true).build())
            done.finish()
        }
    }
}

class MuteReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        ctx.getSystemService(NotificationManager::class.java).cancel(20)
        val done = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { App.it.account.call("POST", "/api/push/mute", obj("until" to System.currentTimeMillis() + 3_600_000)) }
            done.finish()
        }
    }
}
