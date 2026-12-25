package dev.omalauncher.system

import dev.omalauncher.MainActivity
import dev.omalauncher.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

private const val LINUX_CHANNEL = "linux"

fun Context.postNotification(
    channel: String,
    channelName: String,
    title: String,
    text: String?,
    replacing: Int? = null,
): Int? {
    val nm = getSystemService(NotificationManager::class.java)
    if (!nm.areNotificationsEnabled()) return null
    nm.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
    if (nm.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return null
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val n =
        Notification
            .Builder(this, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(text?.let { Notification.BigTextStyle().bigText(it) })
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    val id = replacing ?: NotificationIds.next()
    nm.notify(channel, id, n)
    return id
}

fun Context.cancelNotification(
    channel: String,
    id: Int,
) = getSystemService(NotificationManager::class.java).cancel(channel, id)

private object NotificationIds {
    private var last = 0

    @Synchronized
    fun next(): Int {
        last = maxOf(last + 1, (System.currentTimeMillis() / 1000 % Int.MAX_VALUE).toInt())
        return last
    }
}

fun Context.postLinuxNotification(
    title: String,
    text: String?,
) = replaceLinuxNotification(null, title, text) != null

fun Context.replaceLinuxNotification(
    id: Int?,
    title: String,
    text: String?,
) = postNotification(LINUX_CHANNEL, getString(R.string.linux_notify_channel), title, text, replacing = id)

fun Context.cancelLinuxNotification(id: Int) = cancelNotification(LINUX_CHANNEL, id)
