package app.gloam.browser

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device download manager with real pause/resume (HTTP Range), cancel,
 * automatic folder sorting, source metadata and parallel segment downloads.
 *
 * Large files that the server allows range requests for are split across up to
 * six connections so a download can use more of the available connection, then
 * merged into the final file. Small files and servers that ignore Range use a
 * single resumable stream. Each task keeps the page it came from so the
 * Downloads panel can show where the file is coming from, live bytes/speed/ETA
 * and progress.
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
        val error: String = "",
        /** Page the download was started from (empty for old records). */
        val pageUrl: String = "",
        /** Connections used (or planned) by the current transfer. */
        val connections: Int = 1,
        /** Transient live speed in bytes/second while running. */
        val speed: Long = 0,
        /** Download Guard verdict: safe | caution | dangerous (local, offline). */
        val risk: String = "safe",
        /** True for the double-extension disguise (e.g. invoice.pdf.exe). */
        val doubleExtension: Boolean = false
    ) {
        val active: Boolean get() = status == Status.QUEUED || status == Status.RUNNING
        val terminal: Boolean get() = status == Status.DONE || status == Status.FAILED
    }

    private val app = context.applicationContext
    private val rootDir: File =
        (app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(app.filesDir, "downloads"))
    private val internalDir = File(app.filesDir, "gloam").apply { mkdirs() }
    private val partsRoot = File(internalDir, "download-parts")
    private val metaFile = File(internalDir, "downloads.json")
    private val lock = Any()
    private val tasks = ArrayList<Task>()
    private val states = HashMap<Long, AtomicBoolean>()
    private val samples = HashMap<Long, Pair<Long, Long>>()
    private var lastPersistAt = 0L
    private var nextId = System.currentTimeMillis()

    init {
        load()
    }

    private fun partDirFor(id: Long): File = File(partsRoot, id.toString())

    private fun partFiles(dir: File): List<File> =
        dir.listFiles()?.filter { it.name.startsWith("part") } ?: emptyList()

    private fun partBytes(dir: File): Long =
        partFiles(dir).sumOf { it.length() }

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
                    val id = o.optLong("id")
                    val stored = File(rootDir, rel)
                    // A process death leaves in-flight items paused, ready to resume.
                    val status = if (rawStatus == Status.RUNNING || rawStatus == Status.QUEUED) {
                        Status.PAUSED
                    } else rawStatus
                    val parts = partBytes(partDirFor(id))
                    val received = when {
                        parts > 0 -> parts
                        stored.exists() -> stored.length()
                        else -> o.optLong("received")
                    }
                    val task = Task(
                        id = id,
                        url = o.optString("url"),
                        fileName = o.optString("fileName"),
                        mime = o.optString("mime"),
                        relPath = rel,
                        status = status,
                        received = received,
                        total = o.optLong("total", -1),
                        createdAt = o.optLong("createdAt"),
                        error = o.optString("error"),
                        pageUrl = o.optString("pageUrl"),
                        connections = o.optInt("connections", 1).coerceIn(1, 8),
                        speed = 0,
                        risk = o.optString("risk", "safe").ifBlank { "safe" },
                        doubleExtension = o.optBoolean("doubleExtension", false)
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
                        .put("pageUrl", t.pageUrl).put("connections", t.connections)
                        .put("risk", t.risk).put("doubleExtension", t.doubleExtension)
                )
            }
            val tmp = File(metaFile.parentFile, "downloads.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(metaFile)) {
                metaFile.writeText(tmp.readText())
                tmp.delete()
            }
            lastPersistAt = System.currentTimeMillis()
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
        autoSort: Boolean,
        pageUrl: String = ""
    ): Task? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val baseName = DownloadNaming.fileNameFrom(url, contentDisposition)
        val cleanMime = mime.orEmpty().trim()
        val source = if (isHttpUrl(pageUrl)) pageUrl else ""
        // Download Guard: classify locally by file name; nothing is sent out.
        val guardName = DownloadNaming.sanitize(baseName)
        val risk = DownloadNaming.riskFor(guardName)
        val doubleExtension = DownloadNaming.isDoubleExtension(guardName)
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
                createdAt = System.currentTimeMillis(),
                pageUrl = source,
                risk = risk,
                doubleExtension = doubleExtension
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
            samples.remove(id)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val t = tasks[idx]
                if (t.active) {
                    val stored = storedReceivedLocked(t)
                    tasks[idx] = t.copy(status = Status.PAUSED, speed = 0, received = stored)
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
            tasks[idx] = t.copy(status = Status.QUEUED, error = "", speed = 0)
            persistLocked()
            startWorkerLocked(id)
        }
    }

    fun cancel(id: Long) {
        synchronized(lock) {
            states[id]?.set(true)
            samples.remove(id)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val t = tasks.removeAt(idx)
                runCatching { File(rootDir, t.relPath).delete() }
                runCatching { partDirFor(id).deleteRecursively() }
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
            samples.remove(id)
            runCatching { File(rootDir, t.relPath).delete() }
            runCatching { partDirFor(id).deleteRecursively() }
            persistLocked()
        }
    }

    private fun storedReceivedLocked(task: Task): Long {
        val parts = partBytes(partDirFor(task.id))
        if (parts > 0) return parts
        val file = fileFor(task)
        return if (file.exists()) file.length() else task.received
    }

    private fun startWorkerLocked(id: Long) {
        val existing = states[id]
        if (existing != null && !existing.get()) return
        val stop = AtomicBoolean(false)
        states[id] = stop
        val idx = tasks.indexOfFirst { it.id == id }
        if (idx < 0) return
        tasks[idx] = tasks[idx].copy(status = Status.RUNNING, error = "", speed = 0)
        samples.remove(id)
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

    /** Smoothed live speed in bytes/second. Caller holds [lock]. */
    private fun speedForLocked(id: Long, received: Long): Long {
        val now = System.currentTimeMillis()
        val prev = samples[id]
        if (prev == null) {
            samples[id] = now to received
            return 0
        }
        val dt = now - prev.first
        if (dt < 250) return tasks.firstOrNull { it.id == id }?.speed ?: 0
        val db = received - prev.second
        samples[id] = now to received
        if (db < 0) return 0
        val instant = db * 1000 / dt
        val old = tasks.firstOrNull { it.id == id }?.speed ?: 0
        return if (old <= 0) instant else (old * 2 + instant) / 3
    }

    private fun progress(id: Long, received: Long, total: Long, connections: Int? = null) {
        synchronized(lock) {
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            val running = t.status == Status.RUNNING
            val speed = if (running) speedForLocked(id, received) else 0L
            val newTotal = if (total > 0) total else t.total
            tasks[idx] = t.copy(
                received = received,
                total = newTotal,
                speed = speed,
                connections = connections ?: t.connections
            )
            val now = System.currentTimeMillis()
            if (now - lastPersistAt > 1500) persistLocked()
        }
    }

    private fun markRunning(id: Long, received: Long, total: Long, connections: Int) {
        synchronized(lock) {
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            tasks[idx] = tasks[idx].copy(
                status = Status.RUNNING,
                received = received,
                total = if (total > 0) total else tasks[idx].total,
                connections = connections,
                speed = 0,
                error = ""
            )
        }
    }

    private fun markPaused(id: Long, received: Long, total: Long) {
        synchronized(lock) {
            samples.remove(id)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            tasks[idx] = t.copy(
                status = Status.PAUSED,
                received = received,
                total = if (t.total > 0) t.total else total,
                speed = 0
            )
            persistLocked()
        }
    }

    private fun markDone(id: Long, received: Long, total: Long) {
        synchronized(lock) {
            samples.remove(id)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            tasks[idx] = t.copy(
                status = Status.DONE,
                received = received,
                total = if (total > 0) total else received,
                speed = 0,
                error = ""
            )
            persistLocked()
        }
    }

    private fun markFailed(id: Long, received: Long, total: Long, message: String) {
        synchronized(lock) {
            samples.remove(id)
            val idx = tasks.indexOfFirst { it.id == id }
            if (idx < 0) return
            val t = tasks[idx]
            tasks[idx] = t.copy(
                status = Status.FAILED,
                received = received,
                total = if (t.total > 0) t.total else total,
                speed = 0,
                error = message.take(160)
            )
            persistLocked()
        }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun openGet(task: Task, range: String?): HttpURLConnection =
        (URL(task.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Encoding", "identity")
            if (range != null) setRequestProperty("Range", range)
            if (isHttpUrl(task.pageUrl)) runCatching { setRequestProperty("Referer", task.pageUrl) }
        }

    private fun contentLength(conn: HttpURLConnection): Long =
        runCatching { conn.contentLengthLong }.getOrDefault(-1L).let { if (it > 0) it else -1L }

    private fun runWorker(id: Long, stop: AtomicBoolean) {
        val initial = task(id)
        if (initial == null) {
            synchronized(lock) { states.remove(id) }
            return
        }
        val file = fileFor(initial)
        runCatching { file.parentFile?.mkdirs() }
        val partDir = partDirFor(id)
        var conn: HttpURLConnection? = null
        try {
            var existing = if (file.exists()) file.length() else 0L
            if (existing > 0 && initial.total > 0 && existing >= initial.total) {
                markDone(id, existing, initial.total)
                return
            }
            val hasParts = partBytes(partDir) > 0
            if (hasParts) {
                // Confirm the server still supports ranges for the same size.
                val probe = openGet(initial, "bytes=0-0")
                conn = probe
                val code = probe.responseCode
                if (code == 206) {
                    val cr = DownloadNaming.parseContentRange(probe.getHeaderField("Content-Range"))
                    val total = cr?.getOrNull(2) ?: initial.total
                    val connections = DownloadNaming.connectionsFor(total)
                    runCatching { probe.inputStream?.close() }
                    probe.disconnect()
                    conn = null
                    val sizeChanged = total > 0 && initial.total > 0 && total != initial.total
                    if (!sizeChanged && total > 0 && connections > 1) {
                        runSegmented(id, stop, initial, total, connections, partDir, file)
                        return
                    }
                    // Range supported but one connection is enough (or the file
                    // changed size on the server and the old segment layout is
                    // invalid): start fresh.
                    runCatching { partDir.deleteRecursively() }
                    if (sizeChanged && file.exists()) file.delete()
                    existing = 0L
                } else if (code in 200..299) {
                    // Server no longer honours Range: stream the response we have.
                    runCatching { partDir.deleteRecursively() }
                    if (file.exists()) file.delete()
                    runSingleFromResponse(
                        id, stop, initial, probe, append = false, startOffset = 0L,
                        totalHint = contentLength(probe)
                    )
                    conn = null
                    return
                } else {
                    throw IOException("Server returned HTTP $code")
                }
            }
            val resume = existing > 0
            conn = openGet(initial, if (resume) "bytes=$existing-" else "bytes=0-")
            val code = conn.responseCode
            when {
                code == 206 -> {
                    val cr = DownloadNaming.parseContentRange(conn.getHeaderField("Content-Range"))
                    val start = cr?.getOrNull(0) ?: if (resume) existing else 0L
                    val total = cr?.getOrNull(2) ?: initial.total
                    val connections = DownloadNaming.connectionsFor(total)
                    val sizeChanged = resume && total > 0 && initial.total > 0 && total != initial.total
                    if (sizeChanged) {
                        // The server's file changed size: the saved partial
                        // data no longer matches, so discard it and restart.
                        runCatching { conn.inputStream?.close() }
                        conn.disconnect()
                        conn = null
                        if (file.exists()) file.delete()
                        runCatching { partDir.deleteRecursively() }
                        runWorker(id, stop)
                        return
                    }
                    if (!resume && total > 0 && connections > 1) {
                        runCatching { conn.inputStream?.close() }
                        conn.disconnect()
                        conn = null
                        runSegmented(id, stop, initial, total, connections, partDir, file)
                        return
                    }
                    val append = resume && start == existing && existing > 0
                    if (!append && file.exists()) file.delete()
                    val streamConn = conn
                    conn = null
                    runSingleFromResponse(
                        id, stop, initial, streamConn,
                        append = append,
                        startOffset = if (append) existing else 0L,
                        totalHint = total
                    )
                    return
                }
                code in 200..299 -> {
                    if (file.exists()) file.delete()
                    runCatching { partDir.deleteRecursively() }
                    val streamConn = conn
                    conn = null
                    runSingleFromResponse(
                        id, stop, initial, streamConn,
                        append = false, startOffset = 0L,
                        totalHint = contentLength(streamConn)
                    )
                    return
                }
                else -> throw IOException("Server returned HTTP $code")
            }
        } catch (e: Throwable) {
            val stored = synchronized(lock) {
                val t = task(id)
                if (t != null) storedReceivedLocked(t) else 0L
            }
            if (stop.get()) {
                synchronized(lock) {
                    val idx = tasks.indexOfFirst { it.id == id }
                    if (idx >= 0 && tasks[idx].status == Status.RUNNING) {
                        val t = tasks[idx]
                        tasks[idx] = t.copy(status = Status.PAUSED, received = stored, speed = 0)
                        persistLocked()
                    }
                }
            } else {
                val message = (e as? IOException)?.message ?: e.javaClass.simpleName
                markFailed(
                    id,
                    stored,
                    task(id)?.total ?: -1L,
                    message
                )
            }
        } finally {
            runCatching { conn?.disconnect() }
            synchronized(lock) {
                if (states[id] === stop) states.remove(id)
                if (stop.get() && tasks.none { it.id == id }) {
                    // Cancelled while the worker was unwinding: remove leftovers.
                    runCatching { partDirFor(id).deleteRecursively() }
                    runCatching { fileFor(initial).delete() }
                }
            }
        }
    }

    private fun runSingleFromResponse(
        id: Long,
        stop: AtomicBoolean,
        initial: Task,
        conn: HttpURLConnection,
        append: Boolean,
        startOffset: Long,
        totalHint: Long
    ) {
        val file = fileFor(initial)
        var total = totalHint
        var received = if (append) startOffset else 0L
        markRunning(id, received, total, 1)
        var paused = false
        try {
            conn.inputStream.use { input ->
                RandomAccessFile(file, "rw").use { out ->
                    if (!append) out.setLength(0)
                    out.seek(startOffset)
                    val buf = ByteArray(32 * 1024)
                    var lastEmit = 0L
                    while (true) {
                        if (stop.get()) {
                            paused = true
                            break
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buf, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 300) {
                            lastEmit = now
                            progress(id, received, if (total > 0) total else -1, 1)
                        }
                    }
                }
            }
            if (stop.get() || paused) {
                markPaused(id, received, total)
                return
            }
            if (total <= 0) total = received
            markDone(id, received, total)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun runSegmented(
        id: Long,
        stop: AtomicBoolean,
        initial: Task,
        total: Long,
        connections: Int,
        partDir: File,
        file: File
    ) {
        runCatching { partDir.mkdirs() }
        val ranges = ArrayList<Triple<Int, Long, Long>>()
        for (i in 0 until connections) {
            val range = DownloadNaming.segmentRange(total, i, connections) ?: continue
            ranges.add(Triple(i, range[0], range[1]))
        }
        if (ranges.isEmpty()) throw IOException("Could not plan the download")
        val activeCount = ranges.size
        val parts = HashMap<Int, File>()
        val received = AtomicLong(0)
        for ((i, s, e) in ranges) {
            val part = File(partDir, "part$i")
            parts[i] = part
            val len = if (part.exists()) part.length() else 0L
            val clamped = len.coerceAtMost(e - s + 1)
            if (len > clamped) {
                runCatching { RandomAccessFile(part, "rw").use { it.setLength(clamped) } }
            }
            received.addAndGet(clamped)
        }
        markRunning(id, received.get(), total, activeCount)
        progress(id, received.get(), total, activeCount)
        val errors = ConcurrentLinkedQueue<String>()
        val latch = CountDownLatch(activeCount)
        val lastEmit = AtomicLong(0)
        for ((i, s, e) in ranges) {
            Thread({
                try {
                    val part = parts[i]!!
                    val segLen = e - s + 1
                    var existing = if (part.exists()) part.length().coerceAtMost(segLen) else 0L
                    var attempts = 0
                    while (existing < segLen) {
                        if (stop.get()) return@Thread
                        var c: HttpURLConnection? = null
                        try {
                            c = openGet(initial, "bytes=${s + existing}-$e")
                            val code = c.responseCode
                            if (code == 200) throw IOException("Server stopped supporting range requests")
                            if (code != 206) throw IOException("Server returned HTTP $code")
                            c.inputStream.use { input ->
                                FileOutputStream(part, true).use { out ->
                                    val buf = ByteArray(32 * 1024)
                                    while (existing < segLen) {
                                        if (stop.get()) return@Thread
                                        val want = minOf(buf.size.toLong(), segLen - existing).toInt()
                                        val n = input.read(buf, 0, want)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        out.write(buf, 0, n)
                                        existing += n
                                        val nowTotal = received.addAndGet(n.toLong())
                                        val now = System.currentTimeMillis()
                                        val prev = lastEmit.get()
                                        if (now - prev >= 300 && lastEmit.compareAndSet(prev, now)) {
                                            progress(id, nowTotal, total, activeCount)
                                        }
                                    }
                                }
                            }
                            if (existing < segLen) throw IOException("Connection ended early")
                            attempts = 0
                        } catch (ex: Throwable) {
                            if (stop.get()) return@Thread
                            attempts++
                            if (attempts > 3) throw ex
                            runCatching { Thread.sleep(400L * attempts) }
                        } finally {
                            runCatching { c?.disconnect() }
                        }
                    }
                } catch (ex: Throwable) {
                    if (!stop.get()) {
                        errors.add((ex as? IOException)?.message ?: ex.javaClass.simpleName)
                    }
                } finally {
                    latch.countDown()
                }
            }, "gloam-dl-$id-$i").apply {
                isDaemon = true
                start()
            }
        }
        latch.await()
        if (stop.get()) {
            val stored = synchronized(lock) { task(id)?.let { storedReceivedLocked(it) } ?: received.get() }
            markPaused(id, stored.coerceAtMost(total), total)
            return
        }
        val error = errors.poll()
        if (error != null) throw IOException(error)
        for ((i, s, e) in ranges) {
            val part = parts[i]!!
            if (part.length() < e - s + 1) throw IOException("Incomplete download part")
        }
        mergeParts(file, ranges.map { parts[it.first]!! })
        runCatching { partDir.deleteRecursively() }
        markDone(id, total, total)
    }

    private fun mergeParts(target: File, parts: List<File>) {
        runCatching { target.parentFile?.mkdirs() }
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            val buf = ByteArray(64 * 1024)
            for (part in parts) {
                part.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 Gloam/1.4.2"

        @Volatile
        private var instance: GloamDownloads? = null

        fun get(context: Context): GloamDownloads =
            instance ?: synchronized(this) {
                instance ?: GloamDownloads(context).also { instance = it }
            }
    }
}
