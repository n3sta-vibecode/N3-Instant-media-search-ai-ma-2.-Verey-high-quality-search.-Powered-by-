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

package com.google.ai.edge.gallery.photosearch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.google.ai.edge.gallery.common.getModelStorageDir
import com.google.ai.edge.gallery.customtasks.smartalbum.DefaultSemanticRetrievalServiceProvider
import com.google.ai.edge.gallery.customtasks.smartalbum.SmartAlbumViewModel
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.services.photolibrary.DefaultPhotoLibraryService
import com.google.ai.edge.gallery.services.semanticretrieval.GemmaEmbeddingModelStore
import com.google.ai.edge.gallery.services.semanticretrieval.SemanticRetrievalService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGPhotoSearchBackend"

/** One photo-search hit, shared by the agent tool and the AppFunctions. */
data class PhotoSearchHit(
  val id: String,
  val displayName: String,
  val dateTakenMs: Long,
  val locationName: String,
  val isVideo: Boolean,
  val score: Float?,
) {
  fun dateText(): String =
    if (dateTakenMs > 0) {
      SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(dateTakenMs))
    } else {
      "unbekannt"
    }
}

/**
 * N3.7: standalone access to the local Smart Album (Instant Media Search) index for callers that
 * have no Smart Album UI/ViewModel: the agent `search_photos` tool and the Android AppFunctions.
 *
 * It discovers the already-downloaded EmbeddingGemma model folder that also holds the user vector
 * database (`smart_album_vectors.db`), preferring the NPU variant, and reuses the shared embedder
 * cache. It never downloads anything and never creates a new index: if no indexed model folder is
 * found, callers get a visible German error instead of an empty result.
 */
object PhotoSearchBackend {

  private val mutex = Mutex()
  @Volatile private var cachedService: SemanticRetrievalService? = null
  @Volatile private var cachedDbPath: String? = null
  @Volatile private var cachedModelPath: String? = null
  @Volatile private var cachedAccelerator: Accelerator? = null

  /**
   * N3.8: deep link that opens one photo (MediaStore id) in the detail view, used by the
   * home-screen widget. Encoded in the query parameter with a prefix the Smart Album screen
   * recognizes and never treats as a search term.
   */
  fun openPhotoIntent(context: Context, photoId: String): Intent =
    openSearchIntent(context, PHOTO_QUERY_PREFIX + photoId)

  const val PHOTO_QUERY_PREFIX = "n3photo:"

  /** Deep link that opens Instant Media Search with [query] already searched. */
  fun openSearchIntent(context: Context, query: String): Intent {
    val flags =
      Intent.FLAG_ACTIVITY_NEW_TASK or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or
        Intent.FLAG_ACTIVITY_SINGLE_TOP

    // Match the dedicated Instant Media Search launcher for widget taps. This explicit alias
    // guarantees that Android enters the search route instead of resolving the app's generic
    // launcher activity first. MainActivity turns the alias launch into its supported deep link.
    if (query.isBlank()) {
      val searchUri =
        Uri.Builder()
          .scheme("com.google.ai.edge.gallery")
          .authority("smart_album")
          .appendQueryParameter("query", " ")
          .build()
      return Intent(Intent.ACTION_VIEW, searchUri)
        .setClassName(context.packageName, "com.google.ai.edge.gallery.InstantMediaSearchLauncher")
        .addFlags(flags)
    }

    val uri =
      Uri.Builder()
        .scheme("com.google.ai.edge.gallery")
        .authority("smart_album")
        .appendQueryParameter("query", query)
        .build()
    return Intent(context, com.google.ai.edge.gallery.MainActivity::class.java)
      .setAction(Intent.ACTION_VIEW)
      .setData(uri)
      .addFlags(flags)
  }

  private data class ModelCandidate(
    val modelFile: File,
    val dbFile: File,
    val accelerator: Accelerator,
    val score: Int,
  )

  private fun findCandidate(context: Context): ModelCandidate? {
    val root = getModelStorageDir(context)
    if (!root.exists()) return null
    val candidates = mutableListOf<ModelCandidate>()
    // Model layout: <storage>/<normalizedName>/<version>/<file>.litertlm with the vector DB
    // next to the model file. Walk a bounded depth so a huge model folder stays cheap.
    fun walk(dir: File, depth: Int) {
      if (depth > 4) return
      val children = dir.listFiles() ?: return
      val db =
        children.firstOrNull {
          it.isFile && it.name == DefaultSemanticRetrievalServiceProvider.USER_DATABASE_NAME
        }
      if (db != null && db.length() > 0) {
        for (file in children) {
          if (!file.isFile) continue
          val name = file.name.lowercase(Locale.ROOT)
          if (!name.endsWith(".litertlm") || !name.contains("embedding")) continue
          val pathLower = file.absolutePath.lowercase(Locale.ROOT)
          val isNpu =
            name.contains("qualcomm") || name.contains("_sm") || pathLower.contains("npu")
          var score = 0
          if (isNpu) score += 100
          if (pathLower.contains("embeddinggemma")) score += 10
          // Prefer the folder whose index is largest (most photos analyzed).
          score += (db.length() / (1024 * 1024)).toInt().coerceAtMost(50)
          candidates.add(
            ModelCandidate(
              modelFile = file,
              dbFile = db,
              accelerator = if (isNpu) Accelerator.NPU else Accelerator.GPU,
              score = score,
            )
          )
        }
      }
      for (child in children) {
        if (child.isDirectory) walk(child, depth + 1)
      }
    }
    walk(root, 0)
    return candidates.maxByOrNull { it.score }
  }

  private suspend fun service(context: Context): SemanticRetrievalService =
    mutex.withLock {
      val candidate =
        findCandidate(context)
          ?: throw IllegalStateException(
            "Kein analysierter Foto-Index gefunden. Öffne einmal die Bildsuche " +
              "(Instant Media Search), lade EmbeddingGemma-2 und lasse die Analyse laufen."
          )
      val existing = cachedService
      if (existing != null && cachedDbPath == candidate.dbFile.absolutePath) {
        return@withLock existing
      }
      val embedder =
        GemmaEmbeddingModelStore.getOrCreateEmbedder(
          modelPath = candidate.modelFile.absolutePath,
          accelerator = candidate.accelerator,
          context = context.applicationContext,
          maxInputSequenceLength = SmartAlbumViewModel.DEFAULT_MAX_INPUT_SEQUENCE_LENGTH,
          visionTokenBudget = SmartAlbumViewModel.DEFAULT_VISION_TOKEN_BUDGET,
          visionAccelerator = candidate.accelerator,
          audioAccelerator = candidate.accelerator,
        )
      if (!embedder.isAvailable()) {
        // NPU file present but engine cannot start (e.g. QNN issue): one visible GPU retry is
        // not possible with an NPU-compiled file, so report honestly instead of faking results.
        throw IllegalStateException(
          "Embedding-Modell konnte nicht gestartet werden (${candidate.modelFile.name}, " +
            "${candidate.accelerator.label}). Öffne die Bildsuche und prüfe die Modellvariante."
        )
      }
      embedder.initialize()
      val service =
        SemanticRetrievalService(
          context = context.applicationContext,
          customEmbedder = embedder,
          databaseName = candidate.dbFile.absolutePath,
          ioDispatcher = Dispatchers.IO,
        )
      cachedService = service
      cachedDbPath = candidate.dbFile.absolutePath
      cachedModelPath = candidate.modelFile.absolutePath
      cachedAccelerator = candidate.accelerator
      Log.i(
        TAG,
        "Photo search backend ready: ${candidate.modelFile.name} (${candidate.accelerator.label})",
      )
      service
    }

  /** Searches the local photo index. Throws with a German, user-visible reason on failure. */
  suspend fun search(context: Context, query: String, limit: Int = 10): List<PhotoSearchHit> {
    val trimmed = query.trim()
    require(trimmed.isNotEmpty()) { "Suchbegriff ist leer." }
    val service = service(context)
    val results = service.retrieveEntities(trimmed, limit = limit.coerceIn(1, 50))
    val photoService = DefaultPhotoLibraryService(context.applicationContext)
    return withContext(Dispatchers.IO) {
      results.map { result ->
        val asset =
          try {
            photoService.fetchAsset(result.id)
          } catch (e: Exception) {
            Log.w(TAG, "fetchAsset failed for ${result.id}: ${e.message}")
            null
          }
        PhotoSearchHit(
          id = result.id,
          displayName =
            asset?.displayName?.ifBlank { null }
              ?: result.metadata["displayName"]?.ifBlank { null }
              ?: result.id,
          dateTakenMs = asset?.dateTaken ?: 0L,
          locationName =
            asset?.locationName ?: result.metadata["locationName"]?.ifBlank { null } ?: "",
          isVideo = asset?.isVideo ?: (result.metadata["isVideo"] == "true"),
          score = result.similarityScore,
        )
      }
    }
  }

  /** Human-readable index status for the agent tool and AppFunctions. */
  suspend fun status(context: Context): String {
    val candidate = findCandidate(context)
      ?: return "Foto-Index: nicht gefunden. Bildsuche (Instant Media Search) einmal öffnen, " +
        "EmbeddingGemma-2 laden und Analyse laufen lassen."
    val service = service(context)
    val count = service.getIndexedRecordCount().takeIf { it > 0 }
      ?: service.fetchRecordIdentifiers().size
    return "Foto-Index bereit: $count analysierte Einträge, Modell ${candidate.modelFile.name} " +
      "(${candidate.accelerator.label})."
  }

  /** Formats hits as compact German text for a model / assistant. */
  fun formatHits(query: String, hits: List<PhotoSearchHit>): String {
    if (hits.isEmpty()) {
      return "Keine Treffer für \"$query\" im lokalen Foto-Index. " +
        "Vielleicht ist die Analyse noch nicht fertig oder der Begriff passt nicht."
    }
    val lines = mutableListOf("Treffer für \"$query\" (${hits.size}):")
    hits.forEachIndexed { index, hit ->
      val scoreText = hit.score?.let { ", Score %.3f".format(Locale.US, it) } ?: ""
      val locationText = if (hit.locationName.isNotBlank()) ", Ort: ${hit.locationName}" else ""
      val kind = if (hit.isVideo) "Video" else "Foto"
      lines.add(
        "${index + 1}. [$kind] ${hit.displayName}, Datum: ${hit.dateText()}$locationText" +
          "$scoreText, ID: ${hit.id}"
      )
    }
    return lines.joinToString("\n")
  }
}
