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

package com.google.ai.edge.gallery.customtasks.smartalbum

/**
 * Coordinates indexing throughput with user interaction state.
 *
 * Pauses embedding inference when the user is actively scrolling the gallery or search results grid
 * to prevent GPU and thread contention from dropping UI frames.
 */
object SmartAlbumIndexingCoordinator {
  /** Indicates whether the gallery or search results grid is actively scrolling. */
  @Volatile
  var isScrollInProgress: Boolean = false
    set(value) {
      if (!value && field) {
        lastScrollEndMs = System.currentTimeMillis()
      }
      field = value
    }

  /** When the last scroll ended; indexing stays paused briefly after it (N3.2). */
  @Volatile var lastScrollEndMs: Long = 0L

  /**
   * True while scrolling and for a short grace period afterwards, so fling decay and
   * thumbnail decoding finish before GPU indexing resumes and competes with the UI.
   */
  val shouldPauseIndexing: Boolean
    get() =
      isScrollInProgress || System.currentTimeMillis() - lastScrollEndMs < SCROLL_GRACE_MS

  private const val SCROLL_GRACE_MS = 700L
}
