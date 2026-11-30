package com.example.monapp

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VaultRemoteMeta(
    val saltB64: String?,
    val verifierBlob: String?
)

data class SyncReport(
    val success: Boolean,
    val message: String,
    val syncedDaysCount: Int = 0
)

class DriveSyncManager(
    private val context: Context,
    private val notesDir: File,
    private val cryptoManager: CryptoNoteManager,
    private val apiHost: String = "https://www.googleapis.com",
    private val networkCheck: (() -> Boolean)? = null
) {

    private data class RemotePage(val name: String, val id: String, val checksum: String)
    private val remoteCache = java.util.LinkedHashMap<String, Pair<String, String>>(32, 0.75f, true)
    private fun remotePage(token: String, page: RemotePage): String {
        val cached = remoteCache[page.id]
        if (page.checksum.isNotEmpty() && cached != null && cached.first == page.checksum) return cached.second
        val raw = cryptoManager.decryptNotePayload(downloadFileContent(token, page.id))
        if (page.checksum.isNotEmpty()) {
            remoteCache[page.id] = page.checksum to raw
            if (remoteCache.size > 50) remoteCache.remove(remoteCache.keys.first())
        }
        return raw
    }
    private val http = okhttp3.OkHttpClient()
    private val prefs = context.getSharedPreferences("leo_agenda_sync", Context.MODE_PRIVATE)
    private val dateKeyRegex = Regex("""(?:\d{4}-\d{2}-\d{2}|ev-[a-f0-9]{64})(?:_p[1-9]\d*)?""")
    private val replica: String by lazy {
        prefs.getString("replica", null) ?: java.util.UUID.randomUUID().toString().also {
            check(prefs.edit().putString("replica", it).commit())
        }
    }

    fun isNetworkAvailable(): Boolean {
        networkCheck?.let { return it() }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun getLastSyncFormatted(): String {
        val lastMillis = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        if (lastMillis <= 0L) return "Jamais synchronisé"
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.FRENCH)
        return fmt.format(Date(lastMillis))
    }

    fun getLastError(): String? = prefs.getString(KEY_LAST_ERROR, null)

    fun hasPendingLocalChanges(): Boolean {
        val pending = prefs.getStringSet(KEY_PENDING_DATES, emptySet()) ?: emptySet()
        return pending.isNotEmpty()
    }

    @Synchronized fun markDatePending(dateKey: String) {
        if (!dateKey.matches(dateKeyRegex)) return
        val current = prefs.getStringSet(KEY_PENDING_DATES, emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(dateKey)
        prefs.edit().putStringSet(KEY_PENDING_DATES, current).apply()
    }

    @Synchronized fun clearPendingDate(dateKey: String) {
        val current = prefs.getStringSet(KEY_PENDING_DATES, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (current.remove(dateKey)) {
            prefs.edit().putStringSet(KEY_PENDING_DATES, current).apply()
        }
    }

    private fun recordSuccess(syncedCount: Int, msg: String) {
        prefs.edit()
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .remove(KEY_LAST_ERROR)
            .apply()
    }

    fun recordError(errMsg: String) {
        prefs.edit().putString(KEY_LAST_ERROR, errMsg).apply()
    }

    fun fetchVaultMeta(accessToken: String): VaultRemoteMeta {
        val folderId = getOrCreateFolderId(accessToken, FOLDER_NAME)
        val metaFileId = findFileIdInFolder(accessToken, folderId, META_FILE_NAME) ?: return VaultRemoteMeta(null, null)
        val raw = downloadFileContent(accessToken, metaFileId)
        val obj = JSONObject(raw)
        return VaultRemoteMeta(
            saltB64 = obj.optString("saltB64", "").ifBlank { null },
            verifierBlob = obj.optString("verifierBlob", "").ifBlank { null }
        )
    }

    fun pushVaultMetaIfNeeded(accessToken: String): VaultRemoteMeta {
        val folderId = getOrCreateFolderId(accessToken, FOLDER_NAME)
        val existingId = findFileIdInFolder(accessToken, folderId, META_FILE_NAME)
        val salt = cryptoManager.getSaltBase64()
        val verifier = cryptoManager.getVerifierBlob()

        if (existingId != null) {
            val raw = downloadFileContent(accessToken, existingId)
            val obj = JSONObject(raw)
            val remoteSalt = obj.optString("saltB64", "").ifBlank { null }
            val remoteVerifier = obj.optString("verifierBlob", "").ifBlank { null }
            if (remoteSalt != null && remoteVerifier != null) {
                check(cryptoManager.getSaltBase64() == remoteSalt && cryptoManager.decryptNotePayload(remoteVerifier) == "AGENDA_BAB_V03_OK") { "Reconnectez le compte et saisissez la phrase secrète du coffre Drive." }
                cryptoManager.setSaltBase64IfMissing(remoteSalt)
                cryptoManager.setVerifierBlobIfMissing(remoteVerifier)
                return VaultRemoteMeta(remoteSalt, remoteVerifier)
            }
        }

        if (salt != null && verifier != null) {
            val payload = JSONObject().apply {
                put("v", 1)
                put("saltB64", salt)
                put("verifierBlob", verifier)
            }.toString()
            upsertFileInFolder(accessToken, folderId, META_FILE_NAME, existingId, payload)
        }

        return VaultRemoteMeta(salt, verifier)
    }

    fun syncNotesBidirectional(accessToken: String): SyncReport {
        if (!isNetworkAvailable()) {
            val msg = "Hors ligne : les modifications locales sont conservées et seront synchronisées dès le retour réseau."
            recordError(msg)
            return SyncReport(false, msg)
        }

        if (!cryptoManager.hasPassphraseConfigured()) {
            val msg = "Phrase secrète de chiffrement non configurée."
            recordError(msg)
            return SyncReport(false, msg)
        }

        return try {
            val folderId = getOrCreateFolderId(accessToken, FOLDER_NAME)
            val meta = pushVaultMetaIfNeeded(accessToken)
            if (meta.saltB64 != null && meta.verifierBlob != null) {
                cryptoManager.setSaltBase64IfMissing(meta.saltB64)
                cryptoManager.setVerifierBlobIfMissing(meta.verifierBlob)
            }

            val remoteFiles = listNoteFilesInFolder(accessToken, folderId)
            val localFiles = notesDir.listFiles { f ->
                f.isFile && f.name.endsWith(".json") && f.name.removeSuffix(".json").matches(dateKeyRegex)
            }?.associateBy { it.name.removeSuffix(".json") } ?: emptyMap()

            val allDateKeys = (remoteFiles.keys + localFiles.keys).sorted()
            var processed = 0

            for (dateKey in allDateKeys) {
                val target = File(notesDir, "$dateKey.json")
                val remotes = remoteFiles[dateKey].orEmpty()
                var remoteUnion: String? = null
                var own: Pair<String, String>? = null
                for (remote in remotes) {
                    val (name, id) = remote
                    val raw = remotePage(accessToken, remote)
                    remoteUnion = cryptoManager.mergeNotes(remoteUnion, raw, dateKey)
                    if (name == "note_${dateKey}~$replica.enc.json") own = id to raw
                }
                val merged = synchronized(notesDir) {
                    val before = target.takeIf { it.exists() }?.readText()
                    val result = cryptoManager.mergeNotes(before, remoteUnion, dateKey)
                    if (result != before && !cryptoManager.isNoteEmpty(result)) {
                        if (before != null) cryptoManager.saveBackupSnapshot(dateKey, before, "avant_sync")
                        writePage(target, result)
                    }
                    result
                }
                if (!cryptoManager.isNoteEmpty(merged) && merged != remoteUnion && merged != own?.second) {
                    upsertFileInFolder(accessToken, folderId, "note_${dateKey}~$replica.enc.json",
                        own?.first, cryptoManager.encryptNotePayload(merged))
                }
                synchronized(notesDir) {
                    if (target.exists() && target.readText() == merged) clearPendingDate(dateKey)
                }
                processed++
            }

            val okMsg = "Synchronisé ($processed jour(s))"
            recordSuccess(processed, okMsg)
            SyncReport(true, okMsg, processed)
        } catch (e: Exception) {
            val errMsg = "Erreur sync Drive : ${e.message ?: "échec de communication"}"
            recordError(errMsg)
            SyncReport(false, errMsg)
        }
    }

    private fun getOrCreateFolderId(accessToken: String, folderName: String): String {
        val existing = findFolderId(accessToken, folderName)
        if (existing != null) return existing

        val body = JSONObject().apply {
            put("name", folderName)
            put("mimeType", "application/vnd.google-apps.folder")
        }.toString()

        val conn = openJsonConnection("$apiHost/drive/v3/files", "POST", accessToken)
        writeBody(conn, body)
        val resp = readResponse(conn)
        return JSONObject(resp).getString("id")
    }

    private fun findFolderId(accessToken: String, folderName: String): String? {
        val escapedName = folderName.replace("'", "\\'")
        val q = "name = '$escapedName' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val url = "$apiHost/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&spaces=drive&fields=files(id,name)"
        val conn = openJsonConnection(url, "GET", accessToken)
        val arr = JSONObject(readResponse(conn)).optJSONArray("files") ?: JSONArray()
        return if (arr.length() > 0) arr.getJSONObject(0).getString("id") else null
    }

    private fun findFileIdInFolder(accessToken: String, folderId: String, fileName: String): String? {
        val escapedName = fileName.replace("'", "\\'")
        val q = "name = '$escapedName' and '$folderId' in parents and trashed = false"
        val url = "$apiHost/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&spaces=drive&fields=files(id,name)"
        val conn = openJsonConnection(url, "GET", accessToken)
        val arr = JSONObject(readResponse(conn)).optJSONArray("files") ?: JSONArray()
        return if (arr.length() > 0) arr.getJSONObject(0).getString("id") else null
    }

    private fun listNoteFilesInFolder(accessToken: String, folderId: String): Map<String, List<RemotePage>> {
        val q = "'$folderId' in parents and trashed = false"
        val base = "$apiHost/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&pageSize=200&fields=nextPageToken,files(id,name,md5Checksum)"
        val result = mutableMapOf<String, MutableList<RemotePage>>()
        var token = ""
        do {
            val url = if (token.isEmpty()) base else "$base&pageToken=${URLEncoder.encode(token, "UTF-8")}"
            val response = JSONObject(readResponse(openJsonConnection(url, "GET", accessToken)))
            val items = response.getJSONArray("files")
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val name = item.getString("name")
                if (!name.startsWith("note_") || !name.endsWith(".enc.json")) continue
                val key = name.removePrefix("note_").removeSuffix(".enc.json").substringBefore('~')
                if (key.matches(dateKeyRegex)) result.getOrPut(key) { mutableListOf() }.add(RemotePage(name, item.getString("id"), item.optString("md5Checksum")))
            }
            token = response.optString("nextPageToken")
        } while (token.isNotEmpty())
        return result
    }

    private fun downloadFileContent(accessToken: String, fileId: String): String {
        val url = "$apiHost/drive/v3/files/$fileId?alt=media"
        val conn = openJsonConnection(url, "GET", accessToken)
        return readResponse(conn)
    }

    private fun upsertFileInFolder(
        accessToken: String,
        folderId: String,
        fileName: String,
        existingFileId: String?,
        content: String
    ): String {
        return if (existingFileId == null) {
            val metaJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(folderId))
            }.toString()
            createMultipartFile(accessToken, metaJson, content)
        } else {
            val url = "$apiHost/upload/drive/v3/files/$existingFileId?uploadType=media"
            val request = okhttp3.Request.Builder().url(url)
                .header("Authorization", "Bearer $accessToken")
                .patch(content.toRequestBody("application/json; charset=UTF-8".toMediaType())).build()
            http.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code} lors de la mise à jour Drive." }
            }
            existingFileId
        }
    }

    private fun createMultipartFile(accessToken: String, metadataJson: String, mediaContent: String): String {
        val boundary = "BoundaryAgendaBab${System.currentTimeMillis()}"
        val url = "$apiHost/upload/drive/v3/files?uploadType=multipart"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }

        val body = buildString {
            append("--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadataJson)
            append("\r\n--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(mediaContent)
            append("\r\n--$boundary--\r\n")
        }

        writeBody(conn, body)
        val resp = readResponse(conn)
        return JSONObject(resp).getString("id")
    }

    private fun openJsonConnection(urlStr: String, method: String, accessToken: String): HttpURLConnection {
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (method == "POST" || method == "PATCH") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun writeBody(conn: HttpURLConnection, text: String) {
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
            writer.write(text)
            writer.flush()
        }
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val operation = "${conn.requestMethod} ${conn.url.path}"
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = if (stream != null) {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        } else {
            ""
        }
        conn.disconnect()
        if (code !in 200..299) {
            val detail = try { JSONObject(text).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
            throw IllegalStateException("HTTP $code ($operation) : ${detail ?: "Réponse inattendue de Google Drive"}")
        }
        return text
    }

    companion object {
        private const val FOLDER_NAME = "Léo Agenda"
        private const val META_FILE_NAME = "leo_vault_meta.json"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_PENDING_DATES = "pending_dates"
    }
}

internal fun writePage(file: File, contents: String) {
    val temp = File(file.parentFile, file.name + ".tmp")
    temp.writeText(contents)
    if (!temp.renameTo(file)) throw java.io.IOException("Impossible de remplacer la page " + file.name)
}
