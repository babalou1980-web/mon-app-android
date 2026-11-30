package com.example.monapp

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
    private val cryptoManager: CryptoNoteManager
) {

    private val prefs = context.getSharedPreferences("leo_agenda_sync", Context.MODE_PRIVATE)
    private val dateKeyRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun isNetworkAvailable(): Boolean {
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

    fun markDatePending(dateKey: String) {
        if (!dateKey.matches(dateKeyRegex)) return
        val current = prefs.getStringSet(KEY_PENDING_DATES, emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(dateKey)
        prefs.edit().putStringSet(KEY_PENDING_DATES, current).apply()
    }

    fun clearPendingDate(dateKey: String) {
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
                val localFile = localFiles[dateKey]
                val localRaw = if (localFile != null && localFile.exists()) {
                    try {
                        localFile.readText()
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }

                val remoteFileId = remoteFiles[dateKey]
                val remoteRaw = if (remoteFileId != null) {
                    val encryptedEnvelope = downloadFileContent(accessToken, remoteFileId)
                    cryptoManager.decryptNotePayload(encryptedEnvelope)
                } else {
                    null
                }

                val mergedJson = cryptoManager.mergeNotes(localRaw, remoteRaw, dateKey)
                val isEmpty = cryptoManager.isNoteEmpty(mergedJson)

                // Sauvegarde locale avant mise à jour si différent
                if (!localRaw.isNullOrBlank() && localRaw != mergedJson) {
                    cryptoManager.saveBackupSnapshot(dateKey, localRaw, "avant_sync")
                }

                val targetLocal = File(notesDir, "$dateKey.json")
                if (isEmpty) {
                    if (targetLocal.exists()) {
                        targetLocal.delete()
                    }
                } else {
                    targetLocal.writeText(mergedJson)
                }

                if (mergedJson != remoteRaw) {
                    val encryptedToUpload = cryptoManager.encryptNotePayload(mergedJson)
                    val remoteFileName = "note_$dateKey.enc.json"
                    upsertFileInFolder(
                        accessToken = accessToken,
                        folderId = folderId,
                        fileName = remoteFileName,
                        existingFileId = remoteFileId,
                        content = encryptedToUpload
                    )
                }

                clearPendingDate(dateKey)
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

        val conn = openJsonConnection("https://www.googleapis.com/drive/v3/files", "POST", accessToken)
        writeBody(conn, body)
        val resp = readResponse(conn)
        return JSONObject(resp).getString("id")
    }

    private fun findFolderId(accessToken: String, folderName: String): String? {
        val escapedName = folderName.replace("'", "\\'")
        val q = "name = '$escapedName' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val url = "https://www.googleapis.com/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&spaces=drive&fields=files(id,name)"
        val conn = openJsonConnection(url, "GET", accessToken)
        val arr = JSONObject(readResponse(conn)).optJSONArray("files") ?: JSONArray()
        return if (arr.length() > 0) arr.getJSONObject(0).getString("id") else null
    }

    private fun findFileIdInFolder(accessToken: String, folderId: String, fileName: String): String? {
        val escapedName = fileName.replace("'", "\\'")
        val q = "name = '$escapedName' and '$folderId' in parents and trashed = false"
        val url = "https://www.googleapis.com/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&spaces=drive&fields=files(id,name)"
        val conn = openJsonConnection(url, "GET", accessToken)
        val arr = JSONObject(readResponse(conn)).optJSONArray("files") ?: JSONArray()
        return if (arr.length() > 0) arr.getJSONObject(0).getString("id") else null
    }

    private fun listNoteFilesInFolder(accessToken: String, folderId: String): Map<String, String> {
        val q = "'$folderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
        val url = "https://www.googleapis.com/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&spaces=drive&pageSize=200&fields=files(id,name)"
        val conn = openJsonConnection(url, "GET", accessToken)
        val arr = JSONObject(readResponse(conn)).optJSONArray("files") ?: JSONArray()
        val result = mutableMapOf<String, String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            val id = item.optString("id", "")
            if (name.startsWith("note_") && name.endsWith(".enc.json") && id.isNotBlank()) {
                val dateKey = name.removePrefix("note_").removeSuffix(".enc.json")
                if (dateKey.matches(dateKeyRegex)) {
                    result[dateKey] = id
                }
            }
        }
        return result
    }

    private fun downloadFileContent(accessToken: String, fileId: String): String {
        val url = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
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
            val url = "https://www.googleapis.com/upload/drive/v3/files/$existingFileId?uploadType=media"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            writeBody(conn, content)
            readResponse(conn)
            existingFileId
        }
    }

    private fun createMultipartFile(accessToken: String, metadataJson: String, mediaContent: String): String {
        val boundary = "BoundaryAgendaBab${System.currentTimeMillis()}"
        val url = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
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
