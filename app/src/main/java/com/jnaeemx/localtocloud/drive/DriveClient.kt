package com.jnaeemx.localtocloud.drive

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** An error answer from the Drive API, with its HTTP code. */
class DriveException(val code: Int, message: String) : IOException(message)

data class DriveItem(val id: String, val name: String, val isFolder: Boolean, val size: Long)

/**
 * Minimal Google Drive v3 client using plain HTTPS.
 * All calls block, so run them off the main thread.
 */
class DriveClient(private val token: String) {

    fun userEmail(): String? {
        val json = get("$API/about?fields=user(emailAddress)")
        return json.optJSONObject("user")?.optString("emailAddress")?.takeIf { it.isNotBlank() }
    }

    /** Finds a folder this app created earlier, so a reinstall reuses it. */
    fun findFolder(name: String, parentId: String?): String? {
        val parent = parentId ?: "root"
        val q = "name = '${escape(name)}' and mimeType = '$FOLDER_MIME' " +
            "and '$parent' in parents and trashed = false"
        val url = "$API/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id)")
            .addQueryParameter("spaces", "drive")
            .build()
        val files = call(Request.Builder().url(url).auth().get().build()).optJSONArray("files")
        return if (files != null && files.length() > 0) files.getJSONObject(0).getString("id") else null
    }

    fun createFolder(name: String, parentId: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parentId != null) meta.put("parents", JSONArray().put(parentId))
        val request = Request.Builder()
            .url("$API/files?fields=id")
            .auth()
            .post(meta.toString().toRequestBody(JSON))
            .build()
        return call(request).getString("id")
    }

    /** True if the item exists and is not in the trash. */
    fun isAlive(id: String): Boolean = try {
        !get("$API/files/$id?fields=id,trashed").optBoolean("trashed", false)
    } catch (e: DriveException) {
        if (e.code == 404) false else throw e
    }

    /** Lists what this app can see inside a folder (its own uploads). */
    fun listChildren(folderId: String): List<DriveItem> {
        val items = mutableListOf<DriveItem>()
        var pageToken: String? = null
        do {
            val builder = "$API/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "'$folderId' in parents and trashed = false")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size)")
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("spaces", "drive")
            if (pageToken != null) builder.addQueryParameter("pageToken", pageToken)
            val json = call(Request.Builder().url(builder.build()).auth().get().build())
            val files = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                items += DriveItem(
                    id = f.getString("id"),
                    name = f.optString("name"),
                    isFolder = f.optString("mimeType") == FOLDER_MIME,
                    size = f.optString("size").toLongOrNull() ?: -1L,
                )
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return items
    }

    /** Uploads a new file and returns its Drive id. */
    fun uploadNew(
        parentId: String,
        name: String,
        mime: String,
        size: Long,
        modified: Long,
        open: () -> InputStream,
    ): String {
        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put(parentId))
        if (modified > 0) meta.put("modifiedTime", rfc3339(modified))
        val session = startSession("$UPLOAD/files?uploadType=resumable&fields=id", "POST", meta, mime, size)
        return sendContent(session, mime, size, open)
    }

    /** Replaces the content of a file uploaded earlier and returns its Drive id. */
    fun uploadUpdate(
        fileId: String,
        mime: String,
        size: Long,
        modified: Long,
        open: () -> InputStream,
    ): String {
        val meta = JSONObject()
        if (modified > 0) meta.put("modifiedTime", rfc3339(modified))
        val session = startSession(
            "$UPLOAD/files/$fileId?uploadType=resumable&fields=id", "PATCH", meta, mime, size,
        )
        return sendContent(session, mime, size, open)
    }

    // ---- Internals ----

    private fun startSession(url: String, method: String, meta: JSONObject, mime: String, size: Long): String {
        val request = Request.Builder()
            .url(url)
            .auth()
            .header("X-Upload-Content-Type", mime)
            .header("X-Upload-Content-Length", size.toString())
            .method(method, meta.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw DriveException(response.code, errorMessage(response.body?.string().orEmpty(), response.code))
            }
            return response.header("Location")
                ?: throw IOException("Google Drive did not return an upload address")
        }
    }

    private fun sendContent(sessionUrl: String, mime: String, size: Long, open: () -> InputStream): String {
        val body = object : RequestBody() {
            override fun contentType(): MediaType? = mime.toMediaTypeOrNull()
            override fun contentLength(): Long = size
            override fun writeTo(sink: BufferedSink) {
                open().use { input -> sink.writeAll(input.source()) }
            }
        }
        val request = Request.Builder().url(sessionUrl).auth().put(body).build()
        return call(request).getString("id")
    }

    private fun get(url: String): JSONObject =
        call(Request.Builder().url(url).auth().get().build())

    private fun call(request: Request): JSONObject {
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw DriveException(response.code, errorMessage(text, response.code))
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    private fun Request.Builder.auth(): Request.Builder = header("Authorization", "Bearer $token")

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private val JSON = "application/json; charset=UTF-8".toMediaType()

        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.MINUTES)
            .writeTimeout(5, TimeUnit.MINUTES)
            .build()

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

        private fun rfc3339(millis: Long): String {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date(millis))
        }

        private fun errorMessage(body: String, code: Int): String = try {
            JSONObject(body).getJSONObject("error").getString("message")
        } catch (e: Exception) {
            "HTTP $code"
        }
    }
}
