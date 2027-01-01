package app.gloam.browser

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device download manager with real pause/resume (HTTP Range), cancel and
 * automatic folder sorting. Files are written under the app's external
 * Downloads/Gloam/<Category>/ folder and opened through Gloam's FileProvider.
 *
 * Private-tab downloads deliberately bypass this tracked store (they use the
 * system downloader after an explicit confirmation and leave no list entry).
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class GloamDownloads private constructor(context: Context) {

    enum class Status { QUEUED, RUNNING, PAUSED, DONE, FAILED }

    data class Task(
        val id: Long,
        val url: String,
        val fileName: String,
        val mime: String,
        val relPath: String,
        val status: Status,
        val received: Long,
        val total: Long,
        val createdAt: Long,
        val error: String = ""
    ) {
        val active: Boolean get() = status == Status.QUEUED || status == Status.RUNNING
        val terminal: Boolean get() = status == Status.DONE || status == Status.FAILED
    }

    private val app = context.applicationContext
    private val rootDir: File =
        (app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(app.filesDir, "downloads"))
    private val metaFile = File(File(app.filesDir, "gloam").apply { mkdirs() }, "downloads.json")
    private val lock = Any()
    private val tasks = ArrayList<Task>()
    private val states = HashMap<Long, AtomicBoolean>()
    private var nextId = System.currentTimeMillis()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            runCatching {
                if (!metaFile.exists()) return
                val arr = JSONArray(metaFile.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rawStatus = runCatching {
                        Status.valueOf(o.optString("status", "PAUSED"))
                    }.getOrDefault(Status.PAUSED)
                    val rel = o.optString("relPath")
                    if (rel.isBlank()) continue
                    val stored = File(rootDir, rel)
                    // A process death leaves in-flight items paused, ready to resume.
                    val status = if (rawStatus == Status.RUNNING || rawStatus == Status.QUEUED) {
                        Status.PAUSED
                    } else rawStatus
                    val received = if (stored.exists()) stored.length() else o.optLong("received")
                    val task = Task(
                        id = o.optLong("id"),
                        url = o.optString("url"),
                        fileName = o.optString("fileName"),
                        mime = o.optString("mime"),
                        relPath = rel,
                        status = status,
                        received = received,
                        total = o.optLong("total", -1),
                        createdAt = o.optLong("createdAt"),
                        error = o.optString("error")
                    )
                    if (task.url.isNotBlank() && task.fileName.isNotBlank()) tasks.add(task)
                }
                if (nextId <= (tasks.maxOfOrNull { it.id } ?: 0L)) {
                    nextId = (tasks.maxOfOrNull { it.id } ?: 0L) + 1
                }
            }
        }
    }

    private fun persistLocked() {
        runCatching {
            val arr = JSONArray()
            for (t in tasks) {
                arr.put(
                    JSONObject()
                        .put("id", t.id).put("url", t.url).put("fileName", t.fileName)
                        .put("mime", t.mime).put("relPath", t.relPath).put("status", t.status.name)
                        .put("received", t.received).put("total", t.total)
                        .put("createdAt", t.createdAt).put("error", t.error)
                )
            }
            val tmp = File(metaFile.parentFile, "downloads.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(metaFile)) {
                metaFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun tasks(): List<Task> = synchronized(lock) {
        tasks.sortedByDescending { it.createdAt }.toList()
    }

    fun task(id: Long): Task? = synchronized(lock) { tasks.firstOrNull { it.id == id } }

    fun hasActive(): Boolean = synchronized(lock) { tasks.any { it.active } }

    fun fileFor(task: Task): File = File(rootDir, task.relPath)

    /** Current folder label shown in the UI, e.g. Download/Gloam/Media. */
    fun folderLabel(task: Task): String =
        "Download/" + task.relPath.substringBeforeLast('/', "Gloam")

    private fun uniqueRelPath(autoSort: Boolean, fileName: String): Pair<String, String> {
        val relDir = if (autoSort) "Gloam/" + DownloadNaming.categoryFor(null, fileName) else "Gloam"
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var n = 0
        while (true) {
            val candidateName = if (n == 0) fileName else "$stem ($n)$ext"
            val rel = "$relDir/$candidateName"
            val used = tasks.any { it.relPath == rel }
            val exists = File(rootDir, rel).exists()
            if (!used && !exists) return rel to candidateName
            n++
            if (n > 400) return rel to candidateName
        }
    }

    fun enqueue(
        url: String,
        contentDisposition: String?,
        mime: String?,
        userAgent: String?,
        autoSort: Boolean
    ): Task? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val baseName = DownloadNaming.fileNameFrom(url, contentDisposition)
        val cleanMime = mime.orEmpty().trim()
        synchronized(lock) {
            val (rel, name) = uniqueRelPath(autoSort, baseName)
            val id = ++nextId
            val task = Task(
                id = id,
                url = url,
                fileName = name,
                mime = cleanMime,
                relPath = rel,
                status = Status.QUEUED,
                received = 0,
                total = -1,
                createdAt = System.currentTimeMillis()
            )
            tasks.add(task)
            persistLocked()
            startWorkerLocked(id)
            return task
        }
    }

    fun pause(id: Long) {
        synchronized(lock) {
            states[id]?.set(true)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val t = tasks[idx]
                if (t.active) {
                    tasks[idx] = t.copy(status = Status.PAUSED)
                    persistLocked()
                }
            }
        }
    }

    fun resume(id: Long) {
        synchronized(lock) {
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            if (t.status != Status.PAUSED && t.status != Status.FAILED) return
            tasks[idx] = t.copy(status = Status.QUEUED, error = "")
            persistLocked()
            startWorkerLocked(id)
        }
    }

    fun cancel(id: Long) {
        synchronized(lock) {
            states[id]?.set(true)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val t = tasks.removeAt(idx)
                runCatching { File(rootDir, t.relPath).delete() }
                persistLocked()
            }
        }
    }

    fun remove(id: Long) {
        synchronized(lock) {
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            if (!t.terminal) return
            tasks.removeAt(idx)
            runCatching { File(rootDir, t.relPath).delete() }
            persistLocked()
        }
    }

    private fun startWorkerLocked(id: Long) {
        val existing = states[id]
        if (existing != null && !existing.get()) return
        val stop = AtomicBoolean(false)
        states[id] = stop
        val idx = tasks.indexOfFirst { it.id == id }
        if (idx < 0) return
        tasks[idx] = tasks[idx].copy(status = Status.RUNNING, error = "")
        persistLocked()
        Thread({ runWorker(id, stop) }, "gloam-download-$id").apply {
            isDaemon = true
            start()
        }
    }

    private fun updateTask(id: Long, transform: (Task) -> Task) {
        synchronized(lock) {
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            tasks[idx] = transform(tasks[idx])
            persistLocked()
        }
    }

    private fun runWorker(id: Long, stop: AtomicBoolean) {
        val initial = task(id)
        if (initial == null) {
            synchronized(lock) { states.remove(id) }
            return
        }
        val file = fileFor(initial)
        runCatching { file.parentFile?.mkdirs() }
        var conn: HttpURLConnection? = null
        try {
            var existing = if (file.exists()) file.length() else 0L
            if (existing > 0 && initial.total > 0 && existing >= initial.total) {
                // A previous pass reached the full size; nothing left to fetch.
                updateTask(id) {
                    it.copy(status = Status.DONE, received = existing, total = it.total)
                }
                return
            }
            conn = (URL(initial.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            val code = conn.responseCode
            var append = false
            var start = existing
            if (existing > 0 && code == 206) {
                append = true
            } else if (code in 200..299) {
                append = false
                start = 0
                existing = 0
                runCatching { file.delete() }
            } else {
                throw IOException("Server returned HTTP $code")
            }
            val length = runCatching { conn.contentLengthLong }.getOrDefault(-1L)
            var total = if (length > 0) start + length else initial.total
            if (append && total <= start) total = -1
            updateTask(id) { it.copy(status = Status.RUNNING, received = start, total = total) }

            var received = start
            var lastPersist = 0L
            var paused = false
            conn.inputStream.use { input ->
                RandomAccessFile(file, "rw").use { out ->
                    if (!append) out.setLength(0)
                    out.seek(start)
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (stop.get()) {
                            paused = true
                            break
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        if (stop.get()) {
                            paused = true
                            break
                        }
                        out.write(buf, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastPersist > 550) {
                            lastPersist = now
                            synchronized(lock) {
                                val idx = tasks.indexOfFirst { it.id == id }
                                if (idx >= 0) {
                                    tasks[idx] = tasks[idx].copy(
                                        received = received,
                                        total = if (total > 0) total else tasks[idx].total
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (stop.get() || paused) {
                synchronized(lock) {
                    val idx = tasks.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val t = tasks[idx]
                        tasks[idx] = t.copy(
                            status = Status.PAUSED,
                            received = received,
                            total = if (total > 0) total else t.total
                        )
                        persistLocked()
                    }
                }
                return
            }
            updateTask(id) {
                it.copy(
                    status = Status.DONE,
                    received = received,
                    total = if (it.total > 0) it.total else received,
                    error = ""
                )
            }
        } catch (e: Throwable) {
            if (stop.get()) {
                synchronized(lock) {
                    val idx = tasks.indexOfFirst { it.id == id }
                    if (idx >= 0 && tasks[idx].status == Status.RUNNING) {
                        val stored = if (file.exists()) file.length() else tasks[idx].received
                        tasks[idx] = tasks[idx].copy(status = Status.PAUSED, received = stored)
                        persistLocked()
                    }
                }
            } else {
                val message = (e as? IOException)?.message ?: e.javaClass.simpleName
                updateTask(id) {
                    it.copy(
                        status = Status.FAILED,
                        received = if (file.exists()) file.length() else it.received,
                        error = message.take(160)
                    )
                }
            }
        } finally {
            runCatching { conn?.disconnect() }
            synchronized(lock) {
                if (states[id] === stop) states.remove(id)
            }
        }
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 Gloam/1.4"

        @Volatile
        private var instance: GloamDownloads? = null

        fun get(context: Context): GloamDownloads =
            instance ?: synchronized(this) {
                instance ?: GloamDownloads(context).also { instance = it }
            }
    }
}
