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

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.photosearch.PhotoSearchBackend

/**
 * N3.11: pure search-bar widget. It shows exactly the dark "+ Begriff suchen…" bar of the in-app
 * Instant Media Search screen and nothing else. Tapping anywhere on the bar opens Instant Media
 * Search with the keyboard ready.
 */
class SearchBarWidgetProvider : AppWidgetProvider() {

  override fun onUpdate(
    context: Context,
    appWidgetManager: AppWidgetManager,
    appWidgetIds: IntArray,
  ) {
    for (appWidgetId in appWidgetIds) {
      val views = RemoteViews(context.packageName, R.layout.widget_search_bar)
      val openSearch =
        PendingIntent.getActivity(
          context,
          appWidgetId * 100 + 10,
          PhotoSearchBackend.openSearchIntent(context, ""),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      views.setOnClickPendingIntent(R.id.widget_search_bar_root, openSearch)
      views.setOnClickPendingIntent(R.id.widget_search_pill, openSearch)
      appWidgetManager.updateAppWidget(appWidgetId, views)
    }
  }

  override fun onReceive(context: Context, intent: Intent) {
    super.onReceive(context, intent)
  }
}
