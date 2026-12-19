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

import android.content.Context
import android.system.Os
import android.util.Log
import java.io.File

private const val TAG = "AGQnnVendorLibs"

/**
 * N3 license cleanup (n3.5): the proprietary Qualcomm QAIRT/QNN libraries (libQnn*.so) are no
 * longer bundled in the APK, because redistributing them is not cleanly licensed. The LiteRT
 * dispatch/compiler-plugin libraries stay (Apache-2.0, from Google Maven
 * litert-npu-runtime-qualcomm; see assets/NOTICE-N3.txt).
 *
 * Instead, at runtime we try to use the QNN libraries already present on the device (vendor
 * partition): copy the readable ones into an app-private directory together with the dispatch
 * libraries, and point LiteRT's dispatch/compiler-plugin directories there. Android/Samsung may
 * block this (SELinux, public-library allowlist, W^X exec restrictions on app data); if so the
 * NPU engine start fails visibly and the embedder falls back to GPU, then CPU. Nothing is
 * downloaded and nothing proprietary is redistributed by the APK.
 */
object QnnVendorLibs {
  /** Human-readable (German) status for the UI; empty until first attempt. */
  @Volatile var status: String = ""
    private set

  private val qnnLibNames =
    listOf(
      "libQnnHtp.so",
      "libQnnSystem.so",
      "libQnnIr.so",
      "libQnnHtpV73Stub.so",
      "libQnnHtpV75Stub.so",
      "libQnnHtpV79Stub.so",
      "libQnnHtpV81Stub.so",
      "libQnnHtpV73Skel.so",
      "libQnnHtpV75Skel.so",
      "libQnnHtpV79Skel.so",
      "libQnnHtpV81Skel.so",
      "libQnnHtpPrepare.so",
    )

  private val vendorDirs =
    listOf(
      "/vendor/lib64",
      "/odm/lib64",
      "/system/vendor/lib64",
      "/vendor/lib64/egl",
      "/vendor/lib/rfsa/adsp",
      "/odm/lib/rfsa/adsp",
    )

  /**
   * Prepares a directory containing dispatch + (copied) vendor QNN libraries.
   * Returns the directory path if at least libQnnHtp.so could be copied from the device,
   * otherwise null (caller falls back to the native library dir, where the missing QNN libs
   * will make the NPU start fail visibly).
   */
  @Synchronized
  fun prepareDispatchDir(context: Context): String? {
    return try {
      val targetDir = File(context.filesDir, "qnn_vendor").apply { mkdirs() }
      // Dispatch/compiler plugin (Apache-2.0) ship in the APK; copy next to the QNN libs so a
      // single dispatch directory contains everything LiteRT scans for.
      val nativeDir = context.applicationInfo.nativeLibraryDir
      for (name in listOf("libLiteRtDispatch_Qualcomm.so", "libLiteRtCompilerPlugin_Qualcomm.so")) {
        val src = File(nativeDir, name)
        if (src.exists()) copyIfChanged(src, File(targetDir, name))
      }
      val copied = mutableListOf<String>()
      val missing = mutableListOf<String>()
      for (name in qnnLibNames) {
        val src = vendorDirs.map { File(it, name) }.firstOrNull { it.exists() && it.canRead() }
        if (src == null) {
          missing.add(name)
          continue
        }
        try {
          copyIfChanged(src, File(targetDir, name))
          copied.add(name)
        } catch (e: Exception) {
          Log.w(TAG, "Could not copy vendor $name from ${src.absolutePath}", e)
          missing.add(name)
        }
      }
      // The Hexagon skel library is loaded by the DSP side via ADSP_LIBRARY_PATH.
      try {
        Os.setenv("ADSP_LIBRARY_PATH", targetDir.absolutePath, true)
      } catch (e: Exception) {
        Log.w(TAG, "Could not set ADSP_LIBRARY_PATH", e)
      }
      if ("libQnnHtp.so" in copied) {
        status =
          "NPU: QNN-Bibliotheken vom Gerät übernommen (${copied.size} Dateien aus der " +
            "Vendor-Partition, nicht in der APK enthalten)."
        Log.i(TAG, "Vendor QNN libs copied: $copied, missing: $missing")
        targetDir.absolutePath
      } else {
        status =
          "NPU: Keine lesbaren QNN-Bibliotheken auf dem Gerät gefunden (Vendor-Partition " +
            "blockiert/nicht vorhanden). NPU-Start wird fehlschlagen, Rückfall auf GPU/CPU."
        Log.w(TAG, "No readable vendor libQnnHtp.so; copied=$copied missing=$missing")
        null
      }
    } catch (e: Exception) {
      status = "NPU: QNN-Vendor-Kopie fehlgeschlagen (${e.message}). Rückfall auf GPU/CPU."
      Log.e(TAG, "prepareDispatchDir failed", e)
      null
    }
  }

  private fun copyIfChanged(src: File, dst: File) {
    if (dst.exists() && dst.length() == src.length()) return
    src.inputStream().use { input -> dst.outputStream().use { output -> input.copyTo(output) } }
    dst.setReadable(true, false)
    dst.setExecutable(true, false)
  }
}
