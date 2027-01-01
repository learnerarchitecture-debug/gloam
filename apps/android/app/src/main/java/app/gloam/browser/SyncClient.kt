package app.gloam.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Local-network sync client for Gloam (Android → Windows).
 *
 * Implements the protocol exposed by Gloam for Windows (`sync.rs`):
 *  - `GET  /api/v1/ping`     — liveness + protocol/version/device name.
 *  - `POST /api/v1/pair`     — one-time code → long-lived device token.
 *  - `GET  /api/v1/snapshot` — pull bookmarks + history (device-token auth).
 *  - `POST /api/v1/sync`     — push bookmarks + history, get merged snapshot.
 *
 * Protocol v2 adds two opt-in payloads on top of v1 (v1 peers simply ignore
 * them): `notes` (the quick-note pinboard, merged newer-wins) and `vaultBlob`
 * (an opaque AES-256-GCM envelope Windows stores and echoes but can never
 * read). Private browsing data is never part of either payload.
 *
 * Auth header: `X-Gloam-Device-Token: <32-char token>`. The endpoint is plain
 * HTTP on the local network; only the host:port the user paired with is ever
 * contacted. No account, no cloud, no telemetry.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object SyncClient {

    const val PROTOCOL = 2

    class SyncException(val code: String, message: String) : Exception(message)

    data class PingResult(
        val protocol: Int,
        val version: String,
        val deviceName: String
    )

    data class PairResult(
        val deviceId: String,
        val deviceName: String,
        val serverName: String,
        val deviceToken: String
    )

    data class SnapshotResult(
        val deviceName: String,
        val bookmarks: List<Pair<String, String>>,
        val history: List<Triple<String, String, Long>>,
        val notes: List<NoteItem> = emptyList(),
        val vaultBlob: String = ""
    )

    data class SyncResult(
        val deviceName: String,
        val receivedBookmarks: Int,
        val receivedHistory: Int,
        val addedBookmarks: Int,
        val addedHistory: Int,
        val bookmarks: List<Pair<String, String>>,
        val history: List<Triple<String, String, Long>>,
        val notes: List<NoteItem> = emptyList(),
        val vaultBlob: String = ""
    )

    // ------------------------------------------------------------------- ping

    fun ping(host: String, port: Int): PingResult {
        val json = request("GET", host, port, "/api/v1/ping", null, null)
        return PingResult(
            protocol = json.optInt("protocol", 0),
            version = json.optString("version"),
            deviceName = json.optString("deviceName")
        )
    }

    // ------------------------------------------------------------------- pair

    /**
     * Consume the one-time pairing code shown in Gloam on Windows and return
     * the long-lived device token. The code works once; store the token.
     */
    fun pair(host: String, port: Int, code: String, deviceId: String, deviceName: String): PairResult {
        val body = JSONObject()
            .put("protocol", PROTOCOL)
            .put("code", code)
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
        val json = request("POST", host, port, "/api/v1/pair", body.toString(), null)
        return PairResult(
            deviceId = json.optString("deviceId"),
            deviceName = json.optString("deviceName"),
            serverName = json.optString("serverName"),
            deviceToken = json.optString("deviceToken")
        )
    }

    // --------------------------------------------------------------- snapshot

    fun snapshot(host: String, port: Int, token: String): SnapshotResult {
        val json = request("GET", host, port, "/api/v1/snapshot", null, token)
        return SnapshotResult(
            deviceName = json.optString("deviceName"),
            bookmarks = parseBookmarks(json.optJSONArray("bookmarks")),
            history = parseHistory(json.optJSONArray("history")),
            notes = parseNotes(json.optJSONArray("notes")),
            vaultBlob = json.optString("vaultBlob")
        )
    }

    // ------------------------------------------------------------------- sync

    /**
     * Push local bookmarks + history and receive the merged snapshot from
     * Windows. Returns what Windows received/added plus the merged lists.
     */
    fun sync(
        host: String,
        port: Int,
        token: String,
        deviceId: String,
        deviceName: String,
        bookmarks: List<Pair<String, String>>,
        history: List<Triple<String, String, Long>>,
        notes: List<NoteItem> = emptyList(),
        vaultBlob: String? = null
    ): SyncResult {
        val bmArray = JSONArray()
        for ((title, url) in bookmarks) {
            bmArray.put(JSONObject().put("title", title).put("url", url))
        }
        val hArray = JSONArray()
        for ((url, title, at) in history) {
            hArray.put(JSONObject().put("url", url).put("title", title).put("visitedAt", at))
        }
        val noteArray = JSONArray()
        for (n in notes) noteArray.put(n.toJson())
        val body = JSONObject()
            .put("protocol", PROTOCOL)
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
            .put("sentAt", System.currentTimeMillis() / 1000)
            .put("bookmarks", bmArray)
            .put("history", hArray)
            .put("notes", noteArray)
        if (!vaultBlob.isNullOrBlank()) body.put("vaultBlob", vaultBlob)
        val json = request("POST", host, port, "/api/v1/sync", body.toString(), token)
        val received = json.optJSONObject("received")
        val added = json.optJSONObject("added")
        return SyncResult(
            deviceName = json.optString("deviceName"),
            receivedBookmarks = received?.optInt("bookmarks", 0) ?: 0,
            receivedHistory = received?.optInt("history", 0) ?: 0,
            addedBookmarks = added?.optInt("bookmarks", 0) ?: 0,
            addedHistory = added?.optInt("history", 0) ?: 0,
            bookmarks = parseBookmarks(json.optJSONArray("bookmarks")),
            history = parseHistory(json.optJSONArray("history")),
            notes = parseNotes(json.optJSONArray("notes")),
            vaultBlob = json.optString("vaultBlob")
        )
    }

    // ------------------------------------------------------------------ http

    private fun request(
        method: String,
        host: String,
        port: Int,
        path: String,
        body: String?,
        token: String?
    ): JSONObject {
        val cleanHost = host.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (cleanHost.isBlank()) throw SyncException("bad_host", "Enter the Windows IP or host first.")
        val url = URL("http://$cleanHost:$port$path")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TimeUnit.SECONDS.toMillis(8).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(15).toInt()
            doOutput = body != null
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Gloam-Android/1.4.1")
            if (token != null) setRequestProperty("X-Gloam-Device-Token", token)
            if (body != null) {
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(body.toByteArray(Charsets.UTF_8).size)
            }
        }
        try {
            if (body != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (status !in 200..299) {
                val err = runCatching { JSONObject(text) }.getOrNull()
                throw SyncException(
                    err?.optString("code") ?: "http_$status",
                    err?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "Gloam on Windows returned HTTP $status."
                )
            }
            return runCatching { JSONObject(text) }.getOrNull()
                ?: throw SyncException("bad_response", "Gloam on Windows sent an unreadable response.")
        } catch (e: SyncException) {
            throw e
        } catch (e: Exception) {
            throw SyncException(
                "network",
                "Could not reach Gloam on Windows at $cleanHost:$port. " +
                    "Check that both devices are on the same Wi-Fi and Gloam is open. (${e.javaClass.simpleName})"
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun parseBookmarks(arr: JSONArray?): List<Pair<String, String>> {
        if (arr == null) return emptyList()
        val out = ArrayList<Pair<String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (url.isNotBlank()) out.add(o.optString("title") to url)
        }
        return out
    }

    private fun parseHistory(arr: JSONArray?): List<Triple<String, String, Long>> {
        if (arr == null) return emptyList()
        val out = ArrayList<Triple<String, String, Long>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (url.isNotBlank()) out.add(Triple(url, o.optString("title"), o.optLong("visitedAt")))
        }
        return out
    }

    private fun parseNotes(arr: JSONArray?): List<NoteItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<NoteItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val note = NoteItem.fromJson(o)
            if (note.id.isNotEmpty() && note.text.isNotEmpty()) out.add(note)
        }
        return out
    }
}
