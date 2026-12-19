/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.google.ai.edge.gallery.MainActivity
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "AGInferenceFgs"
private const val CHANNEL_ID = "inference_background"
private const val NOTIFICATION_ID = 4711

/**
 * Keeps agent/inference work running while the app is in the background or the screen is off.
 *
 * Started (reference counted) whenever a chat/agent turn is in progress and stopped as soon as
 * the last turn finishes, errors out, or is cancelled. The notification opens the app, where the
 * running turn can be stopped with the usual stop button.
 */
class InferenceForegroundService : Service() {
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val notification = buildNotification()
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
      } else {
        startForeground(NOTIFICATION_ID, notification)
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to enter foreground state", e)
      stopSelf()
      return START_NOT_STICKY
    }
    if (wakeLock?.isHeld != true) {
      val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
      wakeLock =
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AIEdgeGalleryN3:inference")
          .apply {
            setReferenceCounted(false)
            // Safety cap so a stuck turn cannot drain the battery forever.
            acquire(2 * 60 * 60 * 1000L)
          }
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (e: Exception) {
      Log.w(TAG, "Failed to release wake lock", e)
    }
    wakeLock = null
    super.onDestroy()
  }

  private fun buildNotification(): Notification {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) == null) {
      manager.createNotificationChannel(
        NotificationChannel(
          CHANNEL_ID,
          "Agent / inference running",
          NotificationManager.IMPORTANCE_LOW,
        )
          .apply { description = "Shown while an agent task or inference runs in the background" }
      )
    }
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val pendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    return Notification.Builder(this, CHANNEL_ID)
      .setContentTitle("AI Edge Gallery N3")
      .setContentText("Agent task running in the background. Tap to open / stop.")
      .setSmallIcon(android.R.drawable.stat_sys_download_done)
      .setContentIntent(pendingIntent)
      .setOngoing(true)
      .build()
  }
}

/** Reference-counted starter/stopper for [InferenceForegroundService]. */
object InferenceForegroundController {
  private val refCount = AtomicInteger(0)

  @Volatile private var appContext: Context? = null

  fun init(context: Context) {
    appContext = context.applicationContext
  }

  fun acquire() {
    if (refCount.incrementAndGet() != 1) return
    val context = appContext ?: return
    try {
      context.startForegroundService(Intent(context, InferenceForegroundService::class.java))
    } catch (e: Exception) {
      // E.g. started from background on restricted Android versions: inference still runs,
      // it just is not protected by a foreground service.
      Log.w(TAG, "Could not start inference foreground service", e)
    }
  }

  fun release() {
    if (refCount.decrementAndGet() > 0) return
    refCount.set(0)
    val context = appContext ?: return
    try {
      context.stopService(Intent(context, InferenceForegroundService::class.java))
    } catch (e: Exception) {
      Log.w(TAG, "Could not stop inference foreground service", e)
    }
  }
}
