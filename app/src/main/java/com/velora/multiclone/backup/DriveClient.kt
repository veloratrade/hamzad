package com.velora.multiclone.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal Drive v3 REST client limited to the appDataFolder space (scope drive.appdata):
 * list, resumable upload, download, update a small file, delete. Plain HttpURLConnection, so no
 * Google API client library is added to the APK.
 */
class DriveClient(private var token: String, private val refreshToken: ((String) -> String?)? = null) {
    data class DriveFile(
        val id: String,
        val name: String,
        val size: Long,
        val createdTime: String,
        val appProperties: Map<String, String>,
    )

    class HttpError(val code: Int, message: String) : IOException("Drive HTTP $code: $message")

    private companion object {
        const val API = "https://www.googleapis.com/drive/v3/files"
        const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        const val CHUNK = 8 * 1024 * 1024 // multiple of 256 KiB, as Drive requires
        const val FIELDS = "id,name,size,createdTime,appProperties"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Runs [block]; on 401 asks [refreshToken] for a new token once and runs it again. */
    private fun <T> authed(block: () -> T): T = try {
        block()
    } catch (e: HttpError) {
        if (e.code != 401 || refreshToken == null) throw e
        token = refreshToken.invoke(token) ?: throw e
        block()
    }

    private fun open(url: String, method: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        if (method == "PATCH") {
            // HttpURLConnection has no PATCH; Google APIs accept the override header.
            c.requestMethod = "POST"
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else c.requestMethod = method
        c.connectTimeout = 30_000
        c.readTimeout = 120_000
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun HttpURLConnection.body(): String {
        val s: InputStream? = if (responseCode < 400) inputStream else errorStream
        return s?.bufferedReader()?.use { it.readText() } ?: ""
    }

    private fun HttpURLConnection.check(vararg ok: Int): HttpURLConnection {
        val code = responseCode
        if (code !in ok) {
            val msg = runCatching { body() }.getOrDefault("").take(300)
            disconnect()
            throw HttpError(code, msg)
        }
        return this
    }

    private fun parseFile(o: JSONObject): DriveFile {
        val props = HashMap<String, String>()
        o.optJSONObject("appProperties")?.let { p -> p.keys().forEach { k -> props[k] = p.optString(k) } }
        return DriveFile(o.getString("id"), o.optString("name"), o.optString("size", "0").toLongOrNull() ?: 0,
            o.optString("createdTime"), props)
    }

    /** Files in appDataFolder whose name starts with [prefix], oldest first. */
    fun list(prefix: String): List<DriveFile> = authed {
        val out = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val q = "name contains '${prefix.replace("'", "\\'")}' and trashed = false"
            var url = "$API?spaces=appDataFolder&pageSize=200&orderBy=createdTime" +
                "&fields=${enc("nextPageToken,files($FIELDS)")}&q=${enc(q)}"
            if (page != null) url += "&pageToken=${enc(page)}"
            val c = open(url, "GET").check(200)
            val o = JSONObject(c.body())
            c.disconnect()
            val files = o.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val f = parseFile(files.getJSONObject(i))
                if (f.name.startsWith(prefix)) out += f
            }
            page = o.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        out
    }

    /** Starts a resumable upload session in appDataFolder; returns the session URL. */
    private fun startUpload(name: String, size: Long, props: Map<String, String>): String {
        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put("appDataFolder"))
            .put("appProperties", JSONObject(props as Map<*, *>))
        val c = open("$UPLOAD?uploadType=resumable&fields=${enc(FIELDS)}", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        c.setRequestProperty("X-Upload-Content-Type", "application/octet-stream")
        c.setRequestProperty("X-Upload-Content-Length", size.toString())
        c.outputStream.use { it.write(meta.toString().toByteArray()) }
        c.check(200)
        val loc = c.getHeaderField("Location") ?: throw IOException("Drive gave no upload URL")
        c.disconnect()
        return loc
    }

    /** Asks the session how much it has (resume after a dropped connection). */
    private fun uploadedBytes(session: String, size: Long): Long {
        val c = open(session, "PUT")
        c.doOutput = true
        c.setFixedLengthStreamingMode(0)
        c.setRequestProperty("Content-Range", "bytes */$size")
        c.outputStream.close()
        val code = c.responseCode
        val range = c.getHeaderField("Range")
        c.disconnect()
        if (code == 200 || code == 201) return size
        if (code != 308) throw HttpError(code, "upload status")
        return range?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0
    }

    /** Uploads [file] to appDataFolder as [name]; resumes up to 5 times after network errors. */
    fun upload(file: File, name: String, props: Map<String, String>, onProgress: (Long, Long) -> Unit = { _, _ -> }): DriveFile =
        authed {
            val size = file.length()
            val session = startUpload(name, size, props)
            var offset = 0L
            var failures = 0
            val buf = ByteArray(64 * 1024)
            while (true) {
                try {
                    val end = minOf(offset + CHUNK, size)
                    val c = open(session, "PUT")
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(end - offset)
                    if (size > 0) c.setRequestProperty("Content-Range", "bytes $offset-${end - 1}/$size")
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(offset)
                        c.outputStream.use { out ->
                            var left = end - offset
                            while (left > 0) {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) throw IOException("file shrank during upload")
                                out.write(buf, 0, n)
                                left -= n
                            }
                        }
                    }
                    when (val code = c.responseCode) {
                        200, 201 -> {
                            val f = parseFile(JSONObject(c.body()))
                            c.disconnect()
                            onProgress(size, size)
                            return@authed f
                        }
                        308 -> {
                            val range = c.getHeaderField("Range")
                            c.disconnect()
                            offset = range?.substringAfter('-')?.toLongOrNull()?.plus(1) ?: 0
                            onProgress(offset, size)
                        }
                        in 500..599 -> {
                            c.disconnect()
                            throw IOException("Drive HTTP $code")
                        }
                        else -> {
                            val msg = runCatching { c.body() }.getOrDefault("").take(300)
                            c.disconnect()
                            throw HttpError(code, msg)
                        }
                    }
                } catch (e: HttpError) {
                    throw e
                } catch (e: IOException) {
                    if (++failures > 5) throw e
                    Thread.sleep(2_000L * failures)
                    offset = runCatching { uploadedBytes(session, size) }.getOrElse { throw e }
                    if (offset >= size) {
                        // Completed but the answer was lost: find the file by name.
                        return@authed list(name).lastOrNull() ?: throw e
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException()
        }

    /** Small file upload (the key envelope). */
    fun uploadBytes(bytes: ByteArray, name: String, props: Map<String, String> = emptyMap()): DriveFile {
        val tmp = File.createTempFile("drive", ".tmp")
        try {
            tmp.writeBytes(bytes)
            return upload(tmp, name, props)
        } finally {
            tmp.delete()
        }
    }

    fun updateBytes(id: String, bytes: ByteArray): Unit = authed {
        val c = open("$UPLOAD/$id?uploadType=media", "PATCH")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
        c.check(200)
        c.disconnect()
    }

    fun download(id: String, out: OutputStream, onProgress: (Long) -> Unit = {}): Unit = authed {
        val c = open("$API/$id?alt=media", "GET").check(200)
        c.inputStream.use { input ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
                onProgress(total)
            }
        }
        c.disconnect()
    }

    fun downloadBytes(id: String): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        download(id, bos)
        return bos.toByteArray()
    }

    fun delete(id: String): Unit = authed {
        open("$API/$id", "DELETE").check(204, 200).disconnect()
    }
}
