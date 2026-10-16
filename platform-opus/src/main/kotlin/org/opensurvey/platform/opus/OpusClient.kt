// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.opus

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.SecureRandom
import java.util.Locale

/** Which OPUS processor to send to. */
public enum class OpusService(public val path: String) {
    /** OPUS-Static, for 2 to 48 hours of data. */
    STATIC("/OPUS-cgi/OPUS/Upload/Opusup.prl"),
    /** OPUS-RS (rapid static), for 15 minutes to 2 hours. */
    RAPID_STATIC("/OPUS-cgi/OPUS/Upload/Opus-rsup.prl"),
}

/** One file for OPUS and the details OPUS asks for on its upload page. */
public data class OpusUpload(
    public val fileName: String,
    public val bytes: ByteArray,
    /** Where OPUS emails the solution. */
    public val email: String,
    /** NGS antenna code with radome, e.g. "TRM115000.00 NONE". */
    public val antenna: String,
    /** Vertical height from the mark to the antenna reference point, metres. */
    public val arpHeightMeters: Double,
    public val service: OpusService,
    /** OPUS Projects identifier, if the data belongs to one. */
    public val projectId: String = "",
) {
    override fun equals(other: Any?): Boolean = other is OpusUpload && fileName == other.fileName && bytes.contentEquals(other.bytes) && email == other.email &&
        antenna == other.antenna && arpHeightMeters == other.arpHeightMeters && service == other.service && projectId == other.projectId
    override fun hashCode(): Int = fileName.hashCode() * 31 + bytes.contentHashCode()
}

/** OPUS's answer to an upload, with its own words so the crew can read exactly what it said. */
public sealed interface OpusReply {
    public val message: String
    /** OPUS took the file; the solution comes by email. */
    public data class Accepted(override val message: String) : OpusReply
    /** OPUS refused the file (bad format, too short, unknown antenna…). */
    public data class Rejected(override val message: String) : OpusReply
    /** OPUS answered, but not in a way the app recognises. Read the message. */
    public data class Unclear(override val message: String) : OpusReply
    /** The upload didn't reach OPUS (no connection, timeout, server error). Nothing was submitted. */
    public data class Failed(override val message: String) : OpusReply
}

/**
 * Sends a file to NGS OPUS through the same public upload form as the OPUS web page.
 *
 * NGS publishes no submission API (its OPUS web services only look up shared solutions), so
 * this posts the form fields the page sends; NGS may change them without notice, which is why
 * every reply is shown word for word. Uploads are spaced at least [minSpacingMillis] apart, as
 * NGS asks automated uploaders to do.
 */
public class OpusClient(
    private val baseUrl: String = "https://www.ngs.noaa.gov",
    private val userAgent: String = "OpenSurvey-Collector",
    private val minSpacingMillis: Long = 31_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMillis: Int = 120_000,
) {
    @Volatile private var lastUpload = Long.MIN_VALUE / 2

    /** Milliseconds until another upload is allowed. */
    public fun waitMillis(): Long = (lastUpload + minSpacingMillis - clock()).coerceAtLeast(0)

    /** Blocking; call on a background thread. */
    public fun submit(u: OpusUpload): OpusReply {
        val wait = waitMillis()
        if (wait > 0) return OpusReply.Failed("Wait ${(wait + 999) / 1000} s before the next upload; OPUS asks for uploads to be spaced out.")
        require(u.bytes.isNotEmpty()) { "The file is empty" }
        val form = formFields(u)
        val boundary = "----OpenSurvey" + java.lang.Long.toHexString(RANDOM.nextLong())
        val body = multipart(boundary, form, u)
        lastUpload = clock()
        var url = baseUrl.trimEnd('/') + u.service.path
        repeat(4) {
            val c = try {
                URI(url).toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return OpusReply.Failed("Bad OPUS address: ${e.message}")
            }
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 20_000
                c.readTimeout = timeoutMillis
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                c.setRequestProperty("User-Agent", userAgent)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: return OpusReply.Failed("OPUS redirected without an address (HTTP $code).")
                    url = URI(url).resolve(next).toString()
                    return@repeat
                }
                val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
                if (code >= 400) return OpusReply.Failed("OPUS answered HTTP $code. ${plain(text).take(400)}".trim())
                return interpret(text)
            } catch (e: IOException) {
                return OpusReply.Failed("Couldn't reach OPUS: ${e.message ?: e.javaClass.simpleName}. Check the internet connection and try again.")
            } finally {
                c.disconnect()
            }
        }
        return OpusReply.Failed("OPUS redirected too many times.")
    }

    internal fun formFields(u: OpusUpload): List<Pair<String, String>> = listOf(
        "email_address" to u.email.trim(),
        "ant_type" to u.antenna.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT),
        "height" to String.format(Locale.US, "%.4f", u.arpHeightMeters),
        "seqnum" to seqnum(),
        "SolutionFormat" to "2",
        "project_name" to u.projectId.trim(),
        "selectList" to " ",
        "excludeList" to " ",
        "theHost1" to URI(baseUrl).host.orEmpty(),
        "share" to "2",
        "sharedOption" to "2",
        "submit_database" to "2",
        "opusOption" to "1",
        "extend_code" to "2",
        "xml_code" to "0",
        "state_plane" to "0",
        "geoid_model" to "",
        "set_profile" to "0",
        "delete_profile" to "0",
        "MyProfile" to "0",
    )

    private fun seqnum(): String = "OS" + String.format(Locale.US, "%013d", (clock() / 10) % 10_000_000_000_000L)

    private fun multipart(boundary: String, fields: List<Pair<String, String>>, u: OpusUpload): ByteArray {
        val out = ByteArrayOutputStream(u.bytes.size + 4096)
        fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        for ((k, v) in fields) {
            w("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
        }
        val name = u.fileName.replace(Regex("[\"\\r\\n\\\\/]"), "_")
        w("--$boundary\r\nContent-Disposition: form-data; name=\"uploadfile\"; filename=\"$name\"\r\nContent-Type: application/octet-stream\r\n\r\n")
        out.write(u.bytes)
        w("\r\n--$boundary--\r\n")
        return out.toByteArray()
    }

    public companion object {
        private val RANDOM = SecureRandom()

        /** Reads an OPUS reply page: accepted, rejected or unclear, with its text. */
        public fun interpret(html: String): OpusReply {
            val text = plain(html)
            val lower = text.lowercase(Locale.ROOT)
            val rejected = listOf("error", "rejected", "unable to process", "not processed", "invalid", "failed", "cannot be processed", "too short", "not supported")
            val accepted = listOf("upload successful", "successfully uploaded", "has been received", "was received", "will be emailed", "will be sent", "solution will be", "thank you for using opus", "received your file")
            val message = text.take(1500)
            return when {
                rejected.any { it in lower } && accepted.none { it in lower } -> OpusReply.Rejected(message)
                accepted.any { it in lower } -> OpusReply.Accepted(message)
                else -> OpusReply.Unclear(message.ifBlank { "OPUS returned an empty page." })
            }
        }

        /** HTML to readable text: scripts and styles dropped, tags removed, entities and spacing tidied. */
        public fun plain(html: String): String = html
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</tr>|</h\\d>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.replace(Regex("[ \\t]+"), " ").trim() }.filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}
