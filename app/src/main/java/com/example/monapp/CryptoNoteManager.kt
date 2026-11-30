package com.example.monapp

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupSnapshot(
    val file: File,
    val label: String,
    val timestampMillis: Long
)

class CryptoNoteManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("leo_agenda_crypto", Context.MODE_PRIVATE)
    private val backupsRoot = File(context.filesDir, "leo_agenda_backups").apply {
        if (!exists()) mkdirs()
    }
    private val secureRandom = SecureRandom()

    fun hasPassphraseConfigured(): Boolean {
        return prefs.contains(KEY_ENC_SECRET) && prefs.contains(KEY_SALT_B64)
    }

    fun getSaltBase64(): String? = prefs.getString(KEY_SALT_B64, null)

    fun setSaltBase64IfMissing(saltB64: String) {
        if (!prefs.contains(KEY_SALT_B64) && saltB64.isNotBlank()) {
            prefs.edit().putString(KEY_SALT_B64, saltB64).apply()
        }
    }

    fun getVerifierBlob(): String? = prefs.getString(KEY_VERIFIER_BLOB, null)

    fun setVerifierBlobIfMissing(verifierBlob: String) {
        if (!prefs.contains(KEY_VERIFIER_BLOB) && verifierBlob.isNotBlank()) {
            prefs.edit().putString(KEY_VERIFIER_BLOB, verifierBlob).apply()
        }
    }

    fun configurePassphrase(passphrase: String, existingSaltB64: String? = null, existingVerifier: String? = null): Boolean {
        val cleanPass = passphrase.trim()
        if (cleanPass.length < 6) return false

        val saltBytes = if (!existingSaltB64.isNullOrBlank()) {
            Base64.decode(existingSaltB64, Base64.NO_WRAP)
        } else {
            ByteArray(16).apply { secureRandom.nextBytes(this) }
        }
        val saltB64 = Base64.encodeToString(saltBytes, Base64.NO_WRAP)
        val derivedKey = deriveAesKey(cleanPass, saltBytes)
        val keyB64 = Base64.encodeToString(derivedKey.encoded, Base64.NO_WRAP)

        val verifierPayload = existingVerifier ?: encryptStringWithKey(derivedKey, VERIFIER_MAGIC)

        prefs.edit()
            .putString(KEY_SALT_B64, saltB64)
            .putString(KEY_ENC_SECRET, keyB64)
            .putString(KEY_VERIFIER_BLOB, verifierPayload)
            .apply()
        return true
    }

    fun verifyPassphraseAgainstVerifier(passphrase: String, verifierBlob: String, saltB64: String): Boolean {
        return try {
            val saltBytes = Base64.decode(saltB64, Base64.NO_WRAP)
            val candidateKey = deriveAesKey(passphrase.trim(), saltBytes)
            val decrypted = decryptStringWithKey(candidateKey, verifierBlob)
            decrypted == VERIFIER_MAGIC
        } catch (_: Exception) {
            false
        }
    }

    fun clearPassphrase() {
        prefs.edit()
            .remove(KEY_ENC_SECRET)
            .remove(KEY_VERIFIER_BLOB)
            .apply()
    }

    private fun getSecretKey(): SecretKey? {
        val keyB64 = prefs.getString(KEY_ENC_SECRET, null) ?: return null
        return try {
            val raw = Base64.decode(keyB64, Base64.NO_WRAP)
            SecretKeySpec(raw, "AES")
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveAesKey(passphrase: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val encoded = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(encoded, "AES")
    }

    fun encryptNotePayload(plainJson: String): String {
        val key = getSecretKey() ?: throw IllegalStateException("Clé de chiffrement non configurée.")
        return encryptStringWithKey(key, plainJson)
    }

    fun decryptNotePayload(encryptedEnvelope: String): String {
        val key = getSecretKey() ?: throw IllegalStateException("Clé de chiffrement non configurée.")
        return decryptStringWithKey(key, encryptedEnvelope)
    }

    private fun encryptStringWithKey(key: SecretKey, plainText: String): String {
        val iv = ByteArray(GCM_IV_LENGTH).apply { secureRandom.nextBytes(this) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        val obj = JSONObject()
        obj.put("v", 1)
        obj.put("alg", "AES-256-GCM")
        obj.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
        obj.put("ct", Base64.encodeToString(cipherText, Base64.NO_WRAP))
        return obj.toString()
    }

    private fun decryptStringWithKey(key: SecretKey, envelopeStr: String): String {
        val obj = JSONObject(envelopeStr)
        val iv = Base64.decode(obj.getString("iv"), Base64.NO_WRAP)
        val ct = Base64.decode(obj.getString("ct"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(ct)
        return String(plainBytes, Charsets.UTF_8)
    }

    /**
     * Normalise le JSON d'une note afin que chaque trait possède un identifiant unique `id`
     * et un horodatage `ts`, tout en conservant `tool`, `color`, `width` et `points` à l'identique.
     */
    fun normalizeNoteJson(rawJson: String?, dateKey: String, deviceTag: String): String {
        var info: JSONObject? = null
        val strokesOut = JSONArray()
        val deletedIdsMap = linkedMapOf<String, Long>()
        var updatedAt = 0L

        if (!rawJson.isNullOrBlank()) {
            try {
                val root = JSONObject(rawJson)
                info = root.optJSONObject("context")
                updatedAt = root.optLong("updatedAt", updatedAt)
                val strokesArr = root.optJSONArray("strokes") ?: JSONArray()
                for (i in 0 until strokesArr.length()) {
                    val item = strokesArr.opt(i) ?: continue
                    val strokeObj = if (item is JSONObject) {
                        JSONObject(item.toString())
                    } else {
                        JSONObject().put("points", item)
                    }
                    val strokeId = strokeObj.optString("id", "").ifBlank {
                        UUID.randomUUID().toString()
                    }
                    val strokeTs = strokeObj.optLong("ts", updatedAt)
                    strokeObj.put("id", strokeId)
                    strokeObj.put("ts", strokeTs)
                    strokeObj.put("device", strokeObj.optString("device", deviceTag))
                    strokesOut.put(strokeObj)
                }

                val delArr = root.optJSONArray("deletedIds")
                if (delArr != null) {
                    for (i in 0 until delArr.length()) {
                        val entry = delArr.opt(i)
                        if (entry is JSONObject) {
                            val id = entry.optString("id", "")
                            val ts = entry.optLong("ts", updatedAt)
                            if (id.isNotBlank()) deletedIdsMap[id] = maxOf(deletedIdsMap[id] ?: 0L, ts)
                        } else if (entry is String && entry.isNotBlank()) {
                            deletedIdsMap[entry] = maxOf(deletedIdsMap[entry] ?: 0L, updatedAt)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val deletedArray = JSONArray()
        for ((id, ts) in deletedIdsMap) {
            deletedArray.put(JSONObject().put("id", id).put("ts", ts))
        }

        return JSONObject().apply {
            put("date", dateKey)
            put("updatedAt", updatedAt)
            put("context", info)
            put("device", deviceTag)
            put("strokes", strokesOut)
            put("deletedIds", deletedArray)
        }.toString()
    }

    /**
     * Fusionne deux versions d'une même journée sans perte :
     * - Conserve tous les traits non supprimés (ou recréés après suppression).
     * - Enregistre les suppressions / effacements.
     */
    fun mergeNotes(localJson: String?, remoteJson: String?, dateKey: String): String {
        val normLocal = normalizeNoteJson(localJson, dateKey, "local")
        val normRemote = normalizeNoteJson(remoteJson, dateKey, "remote")

        val localObj = JSONObject(normLocal)
        val remoteObj = JSONObject(normRemote)

        val tombstones = linkedMapOf<String, Long>()
        fun absorbTombstones(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                if (item is JSONObject) {
                    val id = item.optString("id", "")
                    val ts = item.optLong("ts", 0L)
                    if (id.isNotBlank()) tombstones[id] = maxOf(tombstones[id] ?: 0L, ts)
                } else if (item is String && item.isNotBlank()) {
                    tombstones[item] = maxOf(tombstones[item] ?: 0L, 1L)
                }
            }
        }
        absorbTombstones(localObj.optJSONArray("deletedIds"))
        absorbTombstones(remoteObj.optJSONArray("deletedIds"))

        val mergedStrokesById = linkedMapOf<String, JSONObject>()
        fun absorbStrokes(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val id = s.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                val ts = s.optLong("ts", 0L)
                val deletedAt = tombstones[id]
                if (deletedAt != null && deletedAt >= ts) {
                    continue
                }
                val existing = mergedStrokesById[id]
                if (existing == null || ts >= existing.optLong("ts", 0L)) {
                    mergedStrokesById[id] = JSONObject(s.toString()).put("id", id)
                }
            }
        }
        absorbStrokes(localObj.optJSONArray("strokes"))
        absorbStrokes(remoteObj.optJSONArray("strokes"))

        val sortedStrokes = mergedStrokesById.values.sortedWith(compareBy<JSONObject> { it.optLong("ts", 0L) }.thenBy { it.optString("id") })
        val finalStrokes = JSONArray()
        for (s in sortedStrokes) {
            finalStrokes.put(s)
        }

        val finalDeleted = JSONArray()
        for ((id, ts) in tombstones.toSortedMap()) {
            finalDeleted.put(JSONObject().put("id", id).put("ts", ts))
        }

        val maxUpdated = maxOf(
            localObj.optLong("updatedAt", 0L),
            remoteObj.optLong("updatedAt", 0L),
            sortedStrokes.maxOfOrNull { it.optLong("ts", 0L) } ?: 0L,
            tombstones.values.maxOrNull() ?: 0L
        )

        return JSONObject().apply {
            put("date", dateKey)
            put("updatedAt", maxUpdated)
            put("context", listOfNotNull(localObj.optJSONObject("context"), remoteObj.optJSONObject("context")).maxByOrNull { it.optLong("ts") })
            put("strokes", finalStrokes)
            put("deletedIds", finalDeleted)
        }.toString()
    }

    fun isNoteEmpty(jsonStr: String?): Boolean {
        if (jsonStr.isNullOrBlank()) return true
        return try {
            val obj = JSONObject(jsonStr)
            val strokes = obj.optJSONArray("strokes")
            val deleted = obj.optJSONArray("deletedIds")
            obj.optJSONObject("context") == null && (strokes == null || strokes.length() == 0) && (deleted == null || deleted.length() == 0)
        } catch (_: Exception) {
            true
        }
    }

    fun saveBackupSnapshot(dateKey: String, jsonContent: String, sourceTag: String) {
        if (jsonContent.isBlank() || isNoteEmpty(jsonContent)) return
        val dir = File(backupsRoot, dateKey).apply { if (!exists()) mkdirs() }
        val now = System.currentTimeMillis()
        val snapFile = File(dir, "${now}_${sourceTag}.json")
        try {
            snapFile.writeText(jsonContent)
            val allFiles = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            allFiles.drop(MAX_BACKUPS_PER_DAY).forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    fun listBackupsForDate(dateKey: String): List<BackupSnapshot> {
        val dir = File(backupsRoot, dateKey)
        if (!dir.exists()) return emptyList()
        val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRENCH)
        return dir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                val ts = f.name.substringBefore("_").toLongOrNull() ?: f.lastModified()
                val tag = f.name.substringAfter("_", "").removeSuffix(".json")
                val label = "${fmt.format(Date(ts))}" + if (tag.isNotBlank()) " ($tag)" else ""
                BackupSnapshot(f, label, ts)
            }
            ?: emptyList()
    }

    companion object {
        private const val KEY_ENC_SECRET = "aes_key_b64"
        private const val KEY_SALT_B64 = "pbkdf2_salt_b64"
        private const val KEY_VERIFIER_BLOB = "verifier_blob"
        private const val VERIFIER_MAGIC = "AGENDA_BAB_V03_OK"
        private const val PBKDF2_ITERATIONS = 120_000
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private const val MAX_BACKUPS_PER_DAY = 10
    }
}
