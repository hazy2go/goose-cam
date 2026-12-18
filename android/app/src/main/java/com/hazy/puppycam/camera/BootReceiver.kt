package com.hazy.puppycam.camera

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.hazy.puppycam.App
import com.hazy.puppycam.MainActivity
import com.hazy.puppycam.R

/** Brings the camera back after a restart or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (App.it.account.role == "camera" && CameraService.wanted) resume(ctx)
        // Network watches do not survive a restart or an update.
        com.hazy.puppycam.viewer.Presence.setUp(ctx)
    }
    companion object {
        /** A camera may only start while the app is visible, so open the app; without that permission, ask with a notification. */
        fun resume(ctx: Context) {
            val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("resume", true).putExtra("key", App.it.intentKey)
            if (Settings.canDrawOverlays(ctx)) { ctx.startActivity(open); return }
            ctx.getSystemService(NotificationManager::class.java).notify(3, Notification.Builder(ctx, App.CH_STATUS)
                .setSmallIcon(R.drawable.ic_goose).setContentTitle("Goose Cam is off").setContentText("The tablet restarted. Tap to turn the camera back on.")
                .setContentIntent(PendingIntent.getActivity(ctx, 3, open, PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build())
        }
    }
}
