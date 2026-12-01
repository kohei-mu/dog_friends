package com.example.dogfriendlog.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import com.example.dogfriendlog.DogApplication
import com.example.dogfriendlog.MainActivity
import com.example.dogfriendlog.R
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.util.concurrent.TimeUnit

internal const val BIRTHDAY_ROUTE = "show-birthdays"
internal const val BIRTHDAY_CHANNEL = "dog-birthdays"
private const val PERIODIC_WORK = "daily-birthday-check"
private const val IMMEDIATE_WORK = "enable-birthday-check"
internal const val BIRTHDAY_NOTIFICATION = 1

internal fun notificationPermission(context: Context) = Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

internal fun scheduleBirthdays(context: Context, enabled: Boolean) {
    val work = WorkManager.getInstance(context)
    if (enabled) {
        work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BirthdayWorker>(1, TimeUnit.DAYS).build())
        work.enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<BirthdayWorker>().build())
    } else {
        work.cancelUniqueWork(PERIODIC_WORK)
        work.cancelUniqueWork(IMMEDIATE_WORK)
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }
}

class BirthdayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as DogApplication
        val settings = app.settings.values.first()
        if (!settings.notifications || !notificationPermission(app)) return Result.success()
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return Result.success()
        manager.createNotificationChannel(NotificationChannel(BIRTHDAY_CHANNEL, "犬友の誕生日", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(BIRTHDAY_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return Result.success()
        val launch = PendingIntent.getActivity(app, 0,
            Intent(app, MainActivity::class.java).setAction(BIRTHDAY_ROUTE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        app.repository.deliverBirthdays(LocalDate.now()) { dog ->
            // Recheck runtime permission before each notification in case it was revoked.
            if (app.settings.values.first().notifications && notificationPermission(app)) {
                val title = if (settings.showNames) "${dog.displayName}の誕生日です" else "犬友の誕生日です"
                val notice = NotificationCompat.Builder(app, BIRTHDAY_CHANNEL)
                    .setSmallIcon(R.drawable.ic_dog).setContentTitle(title)
                    .setContentIntent(launch).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
                manager.notify(dog.id, BIRTHDAY_NOTIFICATION, notice)
            }
        }
        return Result.success()
    }
}
