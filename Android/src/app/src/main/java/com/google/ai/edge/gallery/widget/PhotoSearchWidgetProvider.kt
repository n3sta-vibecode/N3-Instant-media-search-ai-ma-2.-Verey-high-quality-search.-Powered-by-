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

package com.google.ai.edge.gallery.widget

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.photosearch.PhotoSearchBackend
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.random.Random

/**
 * N3.8 home-screen widget, matching Noah's screenshot of the in-app search screen: a grid of a
 * few random photos on top and the dark "+ Begriff suchen…" search pill with a magnifier below.
 * App widgets cannot host a real text field, so tapping the pill opens the search screen with
 * the keyboard ready; tapping a photo opens it in the detail view. The refresh button and the
 * periodic update pick new random photos.
 */
class PhotoSearchWidgetProvider : AppWidgetProvider() {

  override fun onUpdate(
    context: Context,
    appWidgetManager: AppWidgetManager,
    appWidgetIds: IntArray,
  ) {
    // Loading thumbnails touches MediaStore, so do it off the main thread.
    val pendingResult = goAsync()
    thread {
      try {
        val photos = loadRandomPhotos(context, PHOTO_COUNT)
        for (appWidgetId in appWidgetIds) {
          appWidgetManager.updateAppWidget(appWidgetId, buildViews(context, appWidgetId, photos))
        }
      } catch (e: Exception) {
        Log.w(TAG, "Widget update failed", e)
      } finally {
        pendingResult.finish()
      }
    }
  }

  override fun onReceive(context: Context, intent: Intent) {
    super.onReceive(context, intent)
    if (intent.action == ACTION_REFRESH) {
      val manager = AppWidgetManager.getInstance(context)
      val ids =
        manager.getAppWidgetIds(ComponentName(context, PhotoSearchWidgetProvider::class.java))
      if (ids.isNotEmpty()) {
        onUpdate(context, manager, ids)
      }
    }
  }

  private fun buildViews(
    context: Context,
    appWidgetId: Int,
    photos: List<Pair<Long, Bitmap>>,
  ): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_photo_search)

    // Search pill: opens the in-app search input.
    views.setOnClickPendingIntent(
      R.id.widget_search_pill,
      activityPendingIntent(
        context,
        appWidgetId * 100,
        PhotoSearchBackend.openSearchIntent(context, ""),
      ),
    )

    // Refresh: pick new random photos.
    val refreshIntent =
      Intent(context, PhotoSearchWidgetProvider::class.java).setAction(ACTION_REFRESH)
    views.setOnClickPendingIntent(
      R.id.widget_refresh,
      PendingIntent.getBroadcast(
        context,
        appWidgetId * 100 + 1,
        refreshIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      ),
    )

    if (photos.isEmpty()) {
      // No photo permission or no photos: honest fallback text, pill still works.
      views.setViewVisibility(R.id.widget_photo_grid, View.GONE)
      views.setViewVisibility(R.id.widget_no_photos, View.VISIBLE)
      views.setOnClickPendingIntent(
        R.id.widget_no_photos,
        activityPendingIntent(
          context,
          appWidgetId * 100 + 2,
          PhotoSearchBackend.openSearchIntent(context, ""),
        ),
      )
    } else {
      views.setViewVisibility(R.id.widget_photo_grid, View.VISIBLE)
      views.setViewVisibility(R.id.widget_no_photos, View.GONE)
      for ((index, slotId) in PHOTO_SLOT_IDS.withIndex()) {
        val photo = photos.getOrNull(index)
        if (photo == null) {
          views.setViewVisibility(slotId, View.INVISIBLE)
        } else {
          views.setViewVisibility(slotId, View.VISIBLE)
          views.setImageViewBitmap(slotId, photo.second)
          views.setOnClickPendingIntent(
            slotId,
            activityPendingIntent(
              context,
              appWidgetId * 100 + 10 + index,
              PhotoSearchBackend.openPhotoIntent(context, photo.first.toString()),
            ),
          )
        }
      }
    }
    return views
  }

  private fun activityPendingIntent(
    context: Context,
    requestCode: Int,
    intent: Intent,
  ): PendingIntent =
    PendingIntent.getActivity(
      context,
      requestCode,
      // Unique data per target so PendingIntents for different photos never merge.
      Intent(intent).setData(intent.data),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  /** Random photo ids + rounded square thumbnails; empty without permission or photos. */
  private fun loadRandomPhotos(context: Context, count: Int): List<Pair<Long, Bitmap>> {
    val permission =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
      } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
      }
    if (
      ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
    ) {
      return emptyList()
    }
    val resolver = context.contentResolver
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val total =
      try {
        resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), null, null)?.use {
          it.count
        } ?: 0
      } catch (e: Exception) {
        Log.w(TAG, "Widget photo count failed", e)
        0
      }
    if (total <= 0) return emptyList()

    val wanted = min(count, total)
    val offsets = mutableSetOf<Int>()
    while (offsets.size < wanted) {
      offsets.add(Random.nextInt(total))
    }
    val result = mutableListOf<Pair<Long, Bitmap>>()
    for (offset in offsets) {
      try {
        val queryArgs =
          Bundle().apply {
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 1)
            putInt(android.content.ContentResolver.QUERY_ARG_OFFSET, offset)
            putStringArray(
              android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS,
              arrayOf(MediaStore.Images.Media.DATE_TAKEN),
            )
            putInt(
              android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION,
              android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
            )
          }
        val id =
          resolver
            .query(collection, arrayOf(MediaStore.Images.Media._ID), queryArgs, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
            ?: continue
        val uri: Uri = ContentUris.withAppendedId(collection, id)
        val thumb =
          resolver.loadThumbnail(uri, Size(THUMB_PX, THUMB_PX), null)
        result.add(id to roundedSquare(thumb))
      } catch (e: Exception) {
        Log.w(TAG, "Widget thumbnail failed at offset $offset", e)
      }
    }
    return result
  }

  /** Center-crop to a square and round the corners like the in-app grid tiles. */
  private fun roundedSquare(source: Bitmap): Bitmap {
    val side = min(source.width, source.height)
    val cropped =
      Bitmap.createBitmap(
        source,
        (source.width - side) / 2,
        (source.height - side) / 2,
        side,
        side,
      )
    val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    val path =
      Path().apply {
        addRoundRect(
          RectF(0f, 0f, side.toFloat(), side.toFloat()),
          side * CORNER_FRACTION,
          side * CORNER_FRACTION,
          Path.Direction.CW,
        )
      }
    canvas.clipPath(path)
    canvas.drawBitmap(cropped, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return output
  }

  companion object {
    private const val TAG = "PhotoSearchWidget"
    private const val ACTION_REFRESH =
      "com.google.aiedge.gallery.n3.action.WIDGET_REFRESH_PHOTOS"
    private const val PHOTO_COUNT = 6
    private const val THUMB_PX = 320
    private const val CORNER_FRACTION = 0.08f
    private val PHOTO_SLOT_IDS =
      intArrayOf(
        R.id.widget_photo_0,
        R.id.widget_photo_1,
        R.id.widget_photo_2,
        R.id.widget_photo_3,
        R.id.widget_photo_4,
        R.id.widget_photo_5,
      )
  }
}
