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

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.ai.edge.gallery.services.photolibrary.PhotoAsset
import com.google.ai.edge.gallery.services.photolibrary.PhotoLibraryService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// N3 photo editor: draw, text, rotate, crop, save as a new image; notes per
// photo; open GPS coordinates in a maps app. Own implementation, German UI.

private val EditorColors =
  listOf(
    Color(0xFFFF3B30),
    Color(0xFFFF9500),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF007AFF),
    Color(0xFFAF52DE),
    Color.White,
    Color.Black,
  )

private data class EditorStroke(
  val points: List<Offset>, // normalized 0..1 relative to image
  val color: Color,
  val widthFraction: Float, // relative to image width
)

private data class EditorTextItem(
  val text: String,
  var position: Offset, // normalized, baseline start
  val color: Color,
  val sizeFraction: Float, // relative to image width
)

private enum class EditorTool {
  DRAW,
  TEXT,
  CROP,
}

/** Notes stored per photo (MediaStore id) in app-private preferences. */
object PhotoNotesStore {
  private const val PREFS = "n3_photo_notes"

  fun get(context: Context, assetId: String): String =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(assetId, "") ?: ""

  fun set(context: Context, assetId: String, note: String) {
    val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
    if (note.isBlank()) editor.remove(assetId) else editor.putString(assetId, note)
    editor.apply()
  }
}

@Composable
fun PhotoNoteDialog(asset: PhotoAsset, onDismiss: () -> Unit, onSaved: () -> Unit) {
  val context = LocalContext.current
  var note by remember(asset.id) { mutableStateOf(PhotoNotesStore.get(context, asset.id)) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Notiz zum Bild") },
    text = {
      OutlinedTextField(
        value = note,
        onValueChange = { note = it },
        label = { Text("Notiz") },
        placeholder = { Text("z. B. Chemie-Protokoll, Siedetemperatur Ethanol") },
        modifier = Modifier.fillMaxWidth().height(140.dp),
      )
    },
    confirmButton = {
      TextButton(
        onClick = {
          PhotoNotesStore.set(context, asset.id, note.trim())
          Toast.makeText(context, "Notiz gespeichert", Toast.LENGTH_SHORT).show()
          onSaved()
          onDismiss()
        }
      ) {
        Text("Speichern")
      }
    },
    dismissButton = {
      Row {
        if (PhotoNotesStore.get(context, asset.id).isNotBlank()) {
          TextButton(
            onClick = {
              PhotoNotesStore.set(context, asset.id, "")
              Toast.makeText(context, "Notiz gelöscht", Toast.LENGTH_SHORT).show()
              onSaved()
              onDismiss()
            }
          ) {
            Icon(Icons.Default.Delete, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Löschen")
          }
        }
        TextButton(onClick = onDismiss) { Text("Abbrechen") }
      }
    },
  )
}

/** Opens the photo coordinates in a maps app; honest toast when there are none. */
fun openPhotoLocationInMap(context: Context, asset: PhotoAsset) {
  val lat = asset.latitude
  val lng = asset.longitude
  if (lat == null || lng == null) {
    Toast.makeText(context, "Keine Standortdaten in diesem Bild", Toast.LENGTH_LONG).show()
    return
  }
  val label = Uri.encode(asset.displayName.ifBlank { "Foto" })
  val uri = Uri.parse("geo:$lat,$lng?q=$lat,$lng($label)")
  try {
    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
  } catch (e: Exception) {
    Toast.makeText(context, "Keine Karten-App gefunden", Toast.LENGTH_LONG).show()
  }
}

@Composable
fun PhotoEditorDialog(
  asset: PhotoAsset,
  photoLibraryService: PhotoLibraryService,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var baseBitmap by remember(asset.id) { mutableStateOf<Bitmap?>(null) }
  var loadFailed by remember(asset.id) { mutableStateOf(false) }
  var saving by remember { mutableStateOf(false) }
  var tool by remember { mutableStateOf(EditorTool.DRAW) }
  var selectedColor by remember { mutableStateOf(EditorColors[0]) }
  var strokeWidth by remember { mutableFloatStateOf(0.012f) }
  var textSize by remember { mutableFloatStateOf(0.06f) }
  var pendingText by remember { mutableStateOf("") }
  val strokes = remember { mutableStateListOf<EditorStroke>() }
  val texts = remember { mutableStateListOf<EditorTextItem>() }
  val actionOrder = remember { mutableStateListOf<String>() } // "stroke" / "text"
  var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
  var cropRect by remember { mutableStateOf(Rect(0.1f, 0.1f, 0.9f, 0.9f)) }
  var cropDragHandle by remember { mutableIntStateOf(-2) }
  var redrawTick by remember { mutableIntStateOf(0) }

  LaunchedEffect(asset.id) {
    val bitmap = photoLibraryService.loadBitmap(asset, targetDimension = 4096)
    if (bitmap == null) loadFailed = true else baseBitmap = bitmap
  }

  fun transformPoints(map: (Offset) -> Offset) {
    val newStrokes =
      strokes.map { stroke -> stroke.copy(points = stroke.points.map(map)) }
    strokes.clear()
    strokes.addAll(newStrokes)
    texts.forEach { it.position = map(it.position) }
    redrawTick++
  }

  fun rotate(clockwise: Boolean) {
    val bitmap = baseBitmap ?: return
    val matrix = Matrix().apply { postRotate(if (clockwise) 90f else -90f) }
    baseBitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    transformPoints { p ->
      if (clockwise) Offset(1f - p.y, p.x) else Offset(p.y, 1f - p.x)
    }
  }

  fun setCropAspect(ratio: Float?) {
    val bitmap = baseBitmap ?: return
    if (ratio == null) {
      cropRect = Rect(0.0f, 0.0f, 1.0f, 1.0f)
      return
    }
    val imageAspect = bitmap.width.toFloat() / bitmap.height
    val normalizedWidthPerHeight = ratio / imageAspect
    var width = 0.82f
    var height = width / normalizedWidthPerHeight
    if (height > 0.82f) {
      height = 0.82f
      width = height * normalizedWidthPerHeight
    }
    val left = (1f - width) / 2f
    val top = (1f - height) / 2f
    cropRect = Rect(left, top, left + width, top + height)
  }

  fun applyCrop() {
    val bitmap = baseBitmap ?: return
    val left = (cropRect.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val top = (cropRect.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    val width =
      ((cropRect.right - cropRect.left) * bitmap.width).toInt().coerceIn(1, bitmap.width - left)
    val height =
      ((cropRect.bottom - cropRect.top) * bitmap.height).toInt().coerceIn(1, bitmap.height - top)
    baseBitmap = Bitmap.createBitmap(bitmap, left, top, width, height)
    val l = cropRect.left
    val t = cropRect.top
    val w = cropRect.right - cropRect.left
    val h = cropRect.bottom - cropRect.top
    transformPoints { p -> Offset((p.x - l) / w, (p.y - t) / h) }
    cropRect = Rect(0.1f, 0.1f, 0.9f, 0.9f)
    tool = EditorTool.DRAW
  }

  fun undo() {
    when (actionOrder.lastOrNull()) {
      "stroke" -> if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
      "text" -> if (texts.isNotEmpty()) texts.removeAt(texts.lastIndex)
      else -> return
    }
    actionOrder.removeAt(actionOrder.lastIndex)
    redrawTick++
  }

  fun save() {
    val bitmap = baseBitmap ?: return
    saving = true
    val strokesSnapshot = strokes.toList()
    val textsSnapshot = texts.toList()
    scope.launch {
      val result =
        withContext(Dispatchers.IO) {
          try {
            val output = renderEditedBitmap(bitmap, strokesSnapshot, textsSnapshot)
            saveBitmapToGallery(context, output, asset.displayName)
          } catch (e: OutOfMemoryError) {
            // N3.7: huge bitmaps can OOM while rendering; retry once downscaled
            // instead of failing silently.
            Log.e("AGPhotoEditor", "Render OOM, retrying downscaled", e)
            try {
              val scale = 2048f / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
              val small =
                Bitmap.createScaledBitmap(
                  bitmap,
                  (bitmap.width * scale).toInt().coerceAtLeast(1),
                  (bitmap.height * scale).toInt().coerceAtLeast(1),
                  true,
                )
              val output = renderEditedBitmap(small, strokesSnapshot, textsSnapshot)
              saveBitmapToGallery(context, output, asset.displayName)
            } catch (e2: Exception) {
              SaveResult.Failure("Speichern fehlgeschlagen (Speicher voll): ${e2.message}")
            }
          } catch (e: Exception) {
            Log.e("AGPhotoEditor", "Save failed", e)
            SaveResult.Failure(
              "Speichern fehlgeschlagen: ${e.javaClass.simpleName}: ${e.message}"
            )
          }
        }
      saving = false
      when (result) {
        is SaveResult.Success -> {
          Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
          onDismiss()
        }
        is SaveResult.Failure -> {
          // N3.7: show the real reason, never a bare "fehlgeschlagen".
          Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
        }
      }
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
      Column(modifier = Modifier.fillMaxSize()) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(onClick = onDismiss) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück")
          }
          IconButton(onClick = { undo() }, enabled = actionOrder.isNotEmpty()) {
            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Rückgängig")
          }
          IconButton(onClick = { rotate(clockwise = false) }, enabled = baseBitmap != null) {
            Icon(Icons.Default.RotateLeft, contentDescription = "Links drehen")
          }
          IconButton(onClick = { rotate(clockwise = true) }, enabled = baseBitmap != null) {
            Icon(Icons.Default.RotateRight, contentDescription = "Rechts drehen")
          }
          Button(
            onClick = { save() },
            modifier = Modifier.weight(1f),
            enabled = baseBitmap != null && !saving,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
          ) {
            if (saving) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp))
            } else {
              Icon(Icons.Default.Check, contentDescription = null)
              Spacer(Modifier.width(4.dp))
              Text("Speichern", maxLines = 1, softWrap = false)
            }
          }
        }

        val bitmap = baseBitmap
        if (bitmap == null) {
          Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (loadFailed) {
              Text("Bild konnte nicht geladen werden")
            } else {
              CircularProgressIndicator()
            }
          }
        } else {
          BoxWithConstraints(
            modifier =
              Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.scrim)
                .padding(12.dp),
            contentAlignment = Alignment.Center,
          ) {
            val imageAspect = bitmap.width.toFloat() / bitmap.height.toFloat()
            val boxAspect = maxWidth / maxHeight
            val displayWidth = if (imageAspect > boxAspect) maxWidth else maxHeight * imageAspect
            val displayHeight = if (imageAspect > boxAspect) maxWidth / imageAspect else maxHeight
            // N3.9: deliberately no zoom in the editor - draw/text/crop map
            // drag coordinates directly onto the bitmap; zooming would need
            // an inverse transform for every tool and the save renderer.
            Box(
              modifier =
                Modifier.width(displayWidth).height(displayHeight).clip(RoundedCornerShape(4.dp))
                  .pointerInput(tool, bitmap) {
                    when (tool) {
                      EditorTool.DRAW ->
                        detectDragGestures(
                          onDragStart = { offset ->
                            currentStroke =
                              listOf(Offset(offset.x / size.width, offset.y / size.height))
                          },
                          onDrag = { change, _ ->
                            change.consume()
                            currentStroke =
                              currentStroke +
                                Offset(
                                  (change.position.x / size.width).coerceIn(0f, 1f),
                                  (change.position.y / size.height).coerceIn(0f, 1f),
                                )
                          },
                          onDragEnd = {
                            if (currentStroke.size > 1) {
                              strokes.add(
                                EditorStroke(currentStroke, selectedColor, strokeWidth)
                              )
                              actionOrder.add("stroke")
                            }
                            currentStroke = emptyList()
                            redrawTick++
                          },
                          onDragCancel = { currentStroke = emptyList() },
                        )
                      EditorTool.TEXT ->
                        detectDragGestures(
                          onDragStart = { offset ->
                            val normalized =
                              Offset(offset.x / size.width, offset.y / size.height)
                            val nearIndex =
                              texts.indexOfFirst {
                                abs(it.position.x - normalized.x) < 0.12f &&
                                  abs(it.position.y - normalized.y) < 0.08f
                              }
                            if (nearIndex < 0 && pendingText.isNotBlank()) {
                              texts.add(
                                EditorTextItem(
                                  pendingText.trim(),
                                  normalized,
                                  selectedColor,
                                  textSize,
                                )
                              )
                              actionOrder.add("text")
                              redrawTick++
                            }
                          },
                          onDrag = { change, dragAmount ->
                            change.consume()
                            val normalized =
                              Offset(change.position.x / size.width, change.position.y / size.height)
                            val near =
                              texts.minByOrNull {
                                abs(it.position.x - normalized.x) +
                                  abs(it.position.y - normalized.y)
                              }
                            if (near != null) {
                              near.position =
                                Offset(
                                  (near.position.x + dragAmount.x / size.width).coerceIn(0f, 1f),
                                  (near.position.y + dragAmount.y / size.height).coerceIn(0f, 1f),
                                )
                              redrawTick++
                            }
                          },
                        )
                      EditorTool.CROP ->
                        detectDragGestures(
                          onDragStart = { offset ->
                            val point = Offset(offset.x / size.width, offset.y / size.height)
                            val corners =
                              listOf(
                                Offset(cropRect.left, cropRect.top),
                                Offset(cropRect.right, cropRect.top),
                                Offset(cropRect.left, cropRect.bottom),
                                Offset(cropRect.right, cropRect.bottom),
                              )
                            val nearest = corners.indices.minByOrNull {
                              abs(corners[it].x - point.x) + abs(corners[it].y - point.y)
                            } ?: 0
                            cropDragHandle =
                              if (abs(corners[nearest].x - point.x) < 0.11f &&
                                abs(corners[nearest].y - point.y) < 0.11f
                              ) nearest else if (cropRect.contains(point)) -1 else -2
                          },
                          onDrag = { change, dragAmount ->
                            change.consume()
                            if (cropDragHandle == -2) return@detectDragGestures
                            val dx = dragAmount.x / size.width
                            val dy = dragAmount.y / size.height
                            var l = cropRect.left
                            var t = cropRect.top
                            var r = cropRect.right
                            var b = cropRect.bottom
                            when (cropDragHandle) {
                              -1 -> {
                                val width = r - l
                                val height = b - t
                                l = (l + dx).coerceIn(0f, 1f - width)
                                t = (t + dy).coerceIn(0f, 1f - height)
                                r = l + width
                                b = t + height
                              }
                              0 -> { l += dx; t += dy }
                              1 -> { r += dx; t += dy }
                              2 -> { l += dx; b += dy }
                              3 -> { r += dx; b += dy }
                            }
                            l = l.coerceIn(0f, 0.95f)
                            t = t.coerceIn(0f, 0.95f)
                            r = r.coerceIn(l + 0.05f, 1f)
                            b = b.coerceIn(t + 0.05f, 1f)
                            cropRect = Rect(l, t, r, b)
                          },
                          onDragEnd = { cropDragHandle = -2 },
                          onDragCancel = { cropDragHandle = -2 },
                        )
                    }
                  }
            ) {
              Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Zu bearbeitendes Bild",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
              )
              // Redraw tick read so Compose recomposes the overlay on edits.
              val tick = redrawTick
              val cropAccentColor = MaterialTheme.colorScheme.primary
              Canvas(modifier = Modifier.fillMaxSize()) {
                if (tick < 0) return@Canvas
                val allStrokes =
                  if (currentStroke.size > 1) {
                    strokes + EditorStroke(currentStroke, selectedColor, strokeWidth)
                  } else {
                    strokes.toList()
                  }
                allStrokes.forEach { stroke ->
                  if (stroke.points.size > 1) {
                    val path = Path()
                    stroke.points.forEachIndexed { index, point ->
                      val x = point.x * size.width
                      val y = point.y * size.height
                      if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                      path = path,
                      color = stroke.color,
                      style =
                        Stroke(
                          width = (stroke.widthFraction * size.width).coerceAtLeast(2f),
                          cap = StrokeCap.Round,
                        ),
                    )
                  }
                }
                if (tool == EditorTool.CROP) {
                  val rect =
                    Rect(
                      cropRect.left * size.width,
                      cropRect.top * size.height,
                      cropRect.right * size.width,
                      cropRect.bottom * size.height,
                    )
                  drawRect(Color.Black.copy(alpha = 0.45f), size = Size(size.width, rect.top))
                  drawRect(
                    Color.Black.copy(alpha = 0.45f),
                    topLeft = Offset(0f, rect.bottom),
                    size = Size(size.width, size.height - rect.bottom),
                  )
                  drawRect(
                    Color.Black.copy(alpha = 0.45f),
                    topLeft = Offset(0f, rect.top),
                    size = Size(rect.left, rect.height),
                  )
                  drawRect(
                    Color.Black.copy(alpha = 0.45f),
                    topLeft = Offset(rect.right, rect.top),
                    size = Size(size.width - rect.right, rect.height),
                  )
                  val accent = cropAccentColor
                  // Rule-of-thirds guides inside the retained area, with a high-contrast
                  // Material-blue frame and touch-friendly corner handles.
                  for (step in 1..2) {
                    val x = rect.left + rect.width * step / 3f
                    val y = rect.top + rect.height * step / 3f
                    drawLine(Color.White.copy(alpha = 0.72f), Offset(x, rect.top), Offset(x, rect.bottom), 1.5f)
                    drawLine(Color.White.copy(alpha = 0.72f), Offset(rect.left, y), Offset(rect.right, y), 1.5f)
                  }
                  val handleLength = min(28.dp.toPx(), min(rect.width, rect.height) / 4f)
                  val handleStroke = 4.dp.toPx()
                  // Gallery-style L-shaped corner grips: clearer than small draggable dots.
                  drawLine(accent, rect.topLeft, Offset(rect.left + handleLength, rect.top), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.topLeft, Offset(rect.left, rect.top + handleLength), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.topRight, Offset(rect.right - handleLength, rect.top), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.topRight, Offset(rect.right, rect.top + handleLength), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.bottomLeft, Offset(rect.left + handleLength, rect.bottom), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.bottomLeft, Offset(rect.left, rect.bottom - handleLength), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.bottomRight, Offset(rect.right - handleLength, rect.bottom), handleStroke, cap = StrokeCap.Round)
                  drawLine(accent, rect.bottomRight, Offset(rect.right, rect.bottom - handleLength), handleStroke, cap = StrokeCap.Round)
                }
              }
              // Text overlays as Compose text (scaled roughly to display).
              texts.forEach { item ->
                val fontScale = displayWidth.value * item.sizeFraction
                Text(
                  text = item.text,
                  color = item.color,
                  fontWeight = FontWeight.Bold,
                  fontSize = MaterialTheme.typography.bodyLarge.fontSize * (fontScale / 18f),
                  modifier =
                    Modifier.align(Alignment.TopStart)
                      .padding(
                        start = displayWidth * item.position.x,
                        top = displayHeight * item.position.y,
                      ),
                )
              }
            }
          }
        }

        // Tool bar
        Column(
          modifier =
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
              .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = tool == EditorTool.DRAW,
              onClick = { tool = EditorTool.DRAW },
              label = { Text("Zeichnen") },
              leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
            )
            FilterChip(
              selected = tool == EditorTool.TEXT,
              onClick = { tool = EditorTool.TEXT },
              label = { Text("Text") },
              leadingIcon = { Icon(Icons.Default.TextFields, contentDescription = null) },
            )
            FilterChip(
              selected = tool == EditorTool.CROP,
              onClick = { tool = EditorTool.CROP },
              label = { Text("Zuschneiden") },
              leadingIcon = { Icon(Icons.Default.Crop, contentDescription = null) },
            )
          }
          Spacer(Modifier.height(8.dp))
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            EditorColors.forEach { color ->
              Box(
                modifier =
                  Modifier.size(34.dp).clip(CircleShape).background(color)
                    .border(
                      width = if (color == selectedColor) 3.dp else 1.dp,
                      color =
                        if (color == selectedColor) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline,
                      shape = CircleShape,
                    )
                    .clickable { selectedColor = color }
              )
            }
          }
          when (tool) {
            EditorTool.DRAW -> {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Strichstärke", style = MaterialTheme.typography.bodySmall)
                Slider(
                  value = strokeWidth,
                  onValueChange = { strokeWidth = it },
                  valueRange = 0.004f..0.04f,
                  modifier = Modifier.weight(1f),
                )
              }
              Text(
                "Mit dem Finger auf dem Bild zeichnen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            EditorTool.TEXT -> {
              OutlinedTextField(
                value = pendingText,
                onValueChange = { pendingText = it },
                label = { Text("Text") },
                placeholder = { Text("Text eingeben, dann aufs Bild tippen") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
              )
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Textgrösse", style = MaterialTheme.typography.bodySmall)
                Slider(
                  value = textSize,
                  onValueChange = { textSize = it },
                  valueRange = 0.03f..0.14f,
                  modifier = Modifier.weight(1f),
                )
              }
              Text(
                "Aufs Bild tippen setzt den Text, Ziehen verschiebt ihn.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            EditorTool.CROP -> {
              Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
              ) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(16.dp),
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                      Icons.Default.AspectRatio,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                      Text("Zuschneiden", style = MaterialTheme.typography.titleSmall)
                      Text(
                        "Ziehe Ecken zum Anpassen oder die Fläche zum Verschieben.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                    TextButton(onClick = { setCropAspect(null) }) { Text("Original") }
                  }
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("1:1" to 1f, "4:3" to (4f / 3f), "16:9" to (16f / 9f)).forEach { (label, ratio) ->
                      FilterChip(
                        selected = false,
                        onClick = { setCropAspect(ratio) },
                        label = { Text(label) },
                        leadingIcon = { Icon(Icons.Default.AspectRatio, contentDescription = null) },
                      )
                    }
                  }
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    TextButton(onClick = { cropRect = Rect(0.1f, 0.1f, 0.9f, 0.9f) }) {
                      Icon(Icons.Default.Clear, contentDescription = null)
                      Spacer(Modifier.width(6.dp))
                      Text("Zurücksetzen")
                    }
                    Button(onClick = { applyCrop() }, modifier = Modifier.weight(1f)) {
                      Icon(Icons.Default.Check, contentDescription = null)
                      Spacer(Modifier.width(8.dp))
                      Text("Zuschnitt übernehmen")
                    }
                  }
                }
              }
            }
          }
          Spacer(Modifier.height(4.dp))
          Text(
            "Speichern legt ein neues Bild in Pictures/N3-Gallery ab, das Original bleibt unverändert.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

private fun renderEditedBitmap(
  base: Bitmap,
  strokes: List<EditorStroke>,
  texts: List<EditorTextItem>,
): Bitmap {
  val output =
    Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
  val canvas = AndroidCanvas(output)
  canvas.drawBitmap(base, 0f, 0f, null)
  strokes.forEach { stroke ->
    if (stroke.points.size > 1) {
      val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = stroke.color.toArgb()
          style = Paint.Style.STROKE
          strokeWidth = (stroke.widthFraction * base.width).coerceAtLeast(2f)
          strokeCap = Paint.Cap.ROUND
          strokeJoin = Paint.Join.ROUND
        }
      val path = android.graphics.Path()
      stroke.points.forEachIndexed { index, point ->
        val x = point.x * base.width
        val y = point.y * base.height
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
      }
      canvas.drawPath(path, paint)
    }
  }
  texts.forEach { item ->
    val paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = item.color.toArgb()
        textSize = item.sizeFraction * base.width
        typeface = Typeface.DEFAULT_BOLD
      }
    canvas.drawText(
      item.text,
      item.position.x * base.width,
      item.position.y * base.height + paint.textSize,
      paint,
    )
  }
  return output
}

/** N3.7 save outcome with a user-visible message (success path or real error). */
private sealed interface SaveResult {
  data class Success(val uri: Uri, val message: String) : SaveResult
  data class Failure(val message: String) : SaveResult
}

/**
 * Saves [bitmap] as a new gallery image. Tries several MediaStore locations and finally the
 * app-specific external Pictures folder + media scan, collecting every real error so the user
 * sees why saving failed instead of a swallowed null (n3.6 bug).
 */
private fun saveBitmapToGallery(
  context: Context,
  bitmap: Bitmap,
  originalName: String,
): SaveResult {
  val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
  val baseName =
    originalName
      .substringBeforeLast('.')
      .ifBlank { "Bild" }
      .replace(Regex("[^A-Za-z0-9_-]"), "_")
      .take(60)
  val displayName = "${baseName}_bearbeitet_$timestamp.jpg"

  // Normalize to a software ARGB_8888 bitmap: hardware/F16 bitmaps can make
  // Canvas drawing or JPEG compress fail on some devices.
  val softwareBitmap =
    try {
      if (bitmap.config == Bitmap.Config.ARGB_8888) {
        bitmap
      } else {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
      }
    } catch (e: Exception) {
      Log.w("AGPhotoEditor", "Bitmap copy failed, using original: ${e.message}")
      bitmap
    }

  val errors = mutableListOf<String>()
  val relativePaths = listOf("Pictures/N3-Gallery", "Pictures", "DCIM/N3-Gallery")
  for (relativePath in relativePaths) {
    try {
      val uri = insertBitmapMediaStore(context, softwareBitmap, displayName, relativePath)
      return SaveResult.Success(
        uri,
        "Als neues Bild gespeichert ($relativePath/$displayName)",
      )
    } catch (e: Exception) {
      Log.e("AGPhotoEditor", "Save to $relativePath failed", e)
      errors.add("$relativePath: ${e.javaClass.simpleName}: ${e.message}")
    }
  }

  // Last fallback: app-specific external Pictures folder (no permission needed),
  // then ask the media scanner to index it so gallery apps see it.
  try {
    val dir =
      context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        ?: throw IllegalStateException("Kein externer App-Ordner verfügbar")
    val file = File(dir, displayName)
    FileOutputStream(file).use { stream ->
      if (!softwareBitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
        throw IllegalStateException("JPEG-Komprimierung fehlgeschlagen")
      }
    }
    MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
    return SaveResult.Success(
      Uri.fromFile(file),
      "Als neues Bild gespeichert (App-Ordner Pictures/$displayName, Galerie-Scan läuft)",
    )
  } catch (e: Exception) {
    Log.e("AGPhotoEditor", "Fallback save failed", e)
    errors.add("App-Ordner: ${e.javaClass.simpleName}: ${e.message}")
  }

  return SaveResult.Failure("Speichern fehlgeschlagen. Gründe: " + errors.joinToString(" | "))
}

private fun insertBitmapMediaStore(
  context: Context,
  bitmap: Bitmap,
  displayName: String,
  relativePath: String,
): Uri {
  val values =
    ContentValues().apply {
      put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
      put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
        put(MediaStore.Images.Media.IS_PENDING, 1)
      }
    }
  val resolver = context.contentResolver
  val uri =
    resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
      ?: throw IllegalStateException("MediaStore insert lieferte keine Uri")
  try {
    val stream =
      resolver.openOutputStream(uri)
        ?: throw IllegalStateException("Kein Output-Stream von MediaStore")
    stream.use {
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) {
        throw IllegalStateException("JPEG-Komprimierung fehlgeschlagen")
      }
      it.flush()
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
      val updated = resolver.update(uri, done, null, null)
      if (updated <= 0) {
        throw IllegalStateException("MediaStore IS_PENDING konnte nicht aufgehoben werden")
      }
    }
    return uri
  } catch (e: Exception) {
    try {
      resolver.delete(uri, null, null)
    } catch (_: Exception) {}
    throw e
  }
}
