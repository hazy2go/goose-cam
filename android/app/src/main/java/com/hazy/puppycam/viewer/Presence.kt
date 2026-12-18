package com.hazy.puppycam.viewer

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.core.content.edit
import com.hazy.puppycam.App
import com.hazy.puppycam.net.bool
import com.hazy.puppycam.net.obj
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * "Quiet alerts while I'm home". The server compares where this phone connects from with where the camera does:
 * on the home network, noise alerts stay quiet; away, they come again. No location permission, no Wi-Fi names.
 * Checked when the app opens, when Wi-Fi or mobile data connects, and every 15 minutes.
 */
object Presence {
    private const val JOB = 41
    private val prefs get() = App.it.getSharedPreferences("presence", Context.MODE_PRIVATE)

    var auto: Boolean
        get() = prefs.getBoolean("auto", false)
        set(v) = prefs.edit { putBoolean("auto", v) }
    /** What the server said last time: home, away, or not known yet. */
    val home = MutableStateFlow<Boolean?>(null)

    /** Tells the server where this phone is and whether it wants quiet at home. */
    suspend fun check(over: Network? = null) {
        if (App.it.account.token == null || App.it.account.role != "viewer") return
        val client = over?.let { n -> App.it.account.http.newBuilder().socketFactory(n.socketFactory).dns { h -> n.getAllByName(h).toList() }.build() }
        runCatching { App.it.account.call("POST", "/api/presence", obj("auto" to auto), client = client) }
            .onSuccess { home.value = it.bool("home") }.onFailure { Log.w("PuppyCam", "presence", it) }
    }

    /** Starts or stops the background checks to match the setting. Safe to call any number of times. */
    fun setUp(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val on = auto && App.it.account.role == "viewer" && App.it.account.token != null
        for ((code, transport) in listOf(1 to NetworkCapabilities.TRANSPORT_WIFI, 2 to NetworkCapabilities.TRANSPORT_CELLULAR)) {
            // The system adds the network to this intent, so it has to stay mutable; it is explicit, to our own receiver.
            val pi = PendingIntent.getBroadcast(ctx, code, Intent(ctx, NetReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            runCatching {
                if (on) cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(transport).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), pi)
                else cm.unregisterNetworkCallback(pi)
            }
        }
        if (!on) { js.cancel(JOB); return }
        if (js.getPendingJob(JOB) == null) js.schedule(JobInfo.Builder(JOB, ComponentName(ctx, Job::class.java))
            .setPeriodic(15 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    }

    class Job : JobService() {
        override fun onStartJob(p: JobParameters): Boolean {
            CoroutineScope(Dispatchers.IO).launch { check(); jobFinished(p, false) }
            return true
        }
        override fun onStopJob(p: JobParameters) = true
    }

    class NetReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            if (!auto) return
            val net = i.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java)
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val wifi = net?.let { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } == true
            val done = goAsync()
            // Wi-Fi is asked over itself, even before the phone switches to it. Anything else goes the phone's normal way:
            // mobile data stays up beside Wi-Fi, and asking over it at home would say "away".
            CoroutineScope(Dispatchers.IO).launch { check(if (wifi) net else null); done.finish() }
        }
    }
}
