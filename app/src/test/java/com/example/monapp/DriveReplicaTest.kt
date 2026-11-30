package com.example.monapp

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DriveReplicaTest {
    private class Device(base: Context, val name: String) : ContextWrapper(base) {
        override fun getFilesDir() = File(baseContext.cacheDir, name).apply { mkdirs() }
        override fun getSharedPreferences(key: String, mode: Int) = baseContext.getSharedPreferences(name + key, mode)
    }
    private class Drive : Dispatcher() {
        data class Entry(val name: String, var body: String)
        val entries = linkedMapOf<String, Entry>()
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = requireNotNull(request.requestUrl)
            val id = url.encodedPath.substringAfterLast('/')
            fun reply(text: String) = MockResponse().setBody(text)
            if (request.method == "GET" && id == "files") {
                val q = url.queryParameter("q").orEmpty()
                val files = JSONArray()
                entries.forEach { (key, item) ->
                    val match = when {
                        q.startsWith("name =") -> q.substringAfter("'").substringBefore("'") == item.name
                        else -> item.name.startsWith("note_")
                    }
                    if (match) files.put(JSONObject().put("name", item.name).put("id", key))
                }
                return reply(JSONObject().put("files", files).toString())
            }
            if (request.method == "GET") return reply(entries.getValue(id).body)
            val data = request.body.readUtf8()
            if (request.method == "PATCH") {
                entries.getValue(id).body = data
                return reply("{}")
            }
            val lines = data.lines().filter { it.startsWith("{") }
            val key = (entries.size + 1).toString()
            entries[key] = Entry(JSONObject(lines.first()).getString("name"), lines.last())
            return reply(JSONObject().put("id", key).toString())
        }
    }
    @Test fun disconnectedDevicesConvergeAndKeepDeletedInkErased() {
        val server = MockWebServer()
        val drive = Drive()
        server.dispatcher = drive
        server.start()
        try {
            val base = ApplicationProvider.getApplicationContext<Context>()
            val a = Device(base, "pixel")
            val b = Device(base, "boox")
            val ca = CryptoNoteManager(a)
            val cb = CryptoNoteManager(b)
            val dirA = File(a.filesDir, "pages").apply { mkdirs() }
            val dirB = File(b.filesDir, "pages").apply { mkdirs() }
            val host = server.url("/").toString().trimEnd('/')
            var online = true
            val sa = DriveSyncManager(a, dirA, ca, host) { online }
            val sb = DriveSyncManager(b, dirB, cb, host) { true }
            fun payload(id: String) = JSONObject().put("updatedAt", 1)
                .put("strokes", JSONArray().put(JSONObject().put("id", id).put("ts", 1).put("points", JSONArray().put(JSONObject().put("x", 12).put("y", 45))))).toString()
            val name = "ev-" + "a".repeat(64) + "_p2.json"
            val one = File(dirA, name)
            val two = File(dirB, name)
            assertTrue(ca.configurePassphrase("simulated123"))
            ca.getSaltBase64()?.let { assertTrue(cb.configurePassphrase("simulated123", it, ca.getVerifierBlob())) }
            one.writeText(payload("A"))
            two.writeText(payload("B"))
            online = false
            assertFalse(sa.syncNotesBidirectional("test").success)
            online = true
            fun sync(s: DriveSyncManager) {
                val result = s.syncNotesBidirectional("test")
                assertTrue(result.message, result.success)
                assertEquals(1, result.syncedDaysCount)
            }
            sync(sa)
            sync(sb)
            sync(sa)
            assertEquals(one.readText(), two.readText())
            assertEquals(2, JSONObject(one.readText()).getJSONArray("strokes").length())
            val erased = JSONObject(two.readText())
            erased.put("deletedIds", JSONArray().put(JSONObject().put("id", "A").put("ts", 5)))
            two.writeText(erased.toString())
            sync(sb)
            sync(sa)
            assertEquals(1, JSONObject(one.readText()).getJSONArray("strokes").length())
            assertEquals(one.readText(), two.readText())
            assertTrue(drive.entries.values.filter { it.name.startsWith("note_") }.all { JSONObject(it.body).has("ct") })
        } finally { server.shutdown() }
    }
}
