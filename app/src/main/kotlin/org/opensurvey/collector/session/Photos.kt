// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Point photos. Each job has its own folder (Android/data/<app>/files/media/<job>), so photos
 * travel with the job when it is copied off the device over USB. A photo is linked to its
 * point by file name in an attribute, and geotagged in its EXIF.
 */
object Photos {
    fun dir(context: Context, jobName: String): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "media/" + safe(jobName)).apply { mkdirs() }

    /** A new, empty file for the camera app and the content URI to hand it. */
    fun newFile(context: Context, jobName: String, pointName: String): Pair<File, Uri> {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val f = File(dir(context, jobName), "${safe(pointName)}_$stamp.jpg")
        return f to FileProvider.getUriForFile(context, context.packageName + ".files", f)
    }

    /** Writes the position into the photo. Never throws: a photo without a tag is still a photo. */
    fun geotag(file: File, latitude: Double?, longitude: Double?, ellipsoidHeight: Double?) {
        if (latitude == null || longitude == null) return
        runCatching {
            val exif = ExifInterface(file)
            exif.setLatLong(latitude, longitude)
            ellipsoidHeight?.let { exif.setAltitude(it) }
            exif.saveAttributes()
        }
    }

    /** First free attribute name: Photo, Photo2, Photo3… */
    fun nextAttribute(existing: Map<String, String>, base: String = "Photo"): String {
        if (existing[base].isNullOrBlank()) return base
        var i = 2
        while (!existing["$base$i"].isNullOrBlank()) i++
        return "$base$i"
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60).ifBlank { "job" }
}
