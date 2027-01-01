package app.gloam.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Built-in update checker for Gloam on Android.
 *
 * Queries the same public repository that serves the Windows installer and
 * looks for a newer published release that carries an Android APK asset. The
 * repository is a built-in constant: it is never shown, linked or configurable
 * in the app, and no source/host/URL appears in any user-facing string.
 *
 * A release qualifies when it is not a draft/prerelease, its tag parses to a
 * version newer than the installed one, and it exposes an HTTPS `*.apk` asset.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
object UpdateClient {

    private const val RELEASES_URL =
        "https://api.github.com/repos/learnerarchitecture-debug/gloam/releases?per_page=20"

    class UpdateException(message: String) : Exception(message)

    data class UpdateInfo(
        val available: Boolean,
        val tag: String,
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long,
        val apkDigest: String
    )

    /**
     * Check for a newer published release with an Android APK. Returns
     * [UpdateInfo] with `available = false` when the installed version is
     * current or no suitable release exists. Throws [UpdateException] on a
     * network/parse failure so the caller can stay quiet or report generically.
     */
    fun check(currentVersion: String): UpdateInfo {
        val json = getReleases()
        val releases = parseReleases(json)
        val current = parseVersion(currentVersion)

        var best: JSONObject? = null
        var bestVersion: IntArray? = null
        for (release in releases) {
            if (release.optBoolean("draft", false)) continue
            if (release.optBoolean("prerelease", false)) continue
            val tag = release.optString("tag_name")
            val version = parseVersion(tag)
            if (bestVersion == null || compare(version, bestVersion!!) > 0) {
                bestVersion = version
                best = release
            }
        }

        val release = best ?: return UpdateInfo(false, "", currentVersion, "", "", "", 0, "")
        val tag = release.optString("tag_name")
        val versionText = tag.removePrefix("v").removePrefix("V")
        val newer = compare(parseVersion(versionText), current) > 0

        val asset = pickApkAsset(release.optJSONArray("assets"))
            ?: return UpdateInfo(false, tag, versionText, release.optString("body"), "", "", 0, "")

        return UpdateInfo(
            available = newer,
            tag = tag,
            version = versionText,
            notes = release.optString("body"),
            apkUrl = asset.optString("browser_download_url"),
            apkName = asset.optString("name"),
            apkSize = asset.optLong("size", 0),
            apkDigest = asset.optString("digest")
        )
    }

    private fun getReleases(): JSONArray {
        val conn = (URL(RELEASES_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(20).toInt()
            useCaches = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Gloam-Android/1.4.1")
        }
        try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream.readTextSafely()
            if (status !in 200..299) {
                throw UpdateException("Update check failed (HTTP $status).")
            }
            val parsed = org.json.JSONTokener(text).nextValue()
            return parsed as? JSONArray ?: throw UpdateException("Unexpected update response.")
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("Could not check for updates right now.")
        } finally {
            conn.disconnect()
        }
    }

    private fun InputStream.readTextSafely(): String =
        bufferedReader().use(BufferedReader::readText)

    private fun parseReleases(array: JSONArray): List<JSONObject> {
        val out = ArrayList<JSONObject>(array.length())
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(out::add)
        }
        return out
    }

    /** Prefer `Gloam-<version>.apk`, then any `Gloam*.apk`, then any `*.apk`. */
    private fun pickApkAsset(assets: JSONArray?): JSONObject? {
        if (assets == null) return null
        val list = ArrayList<JSONObject>()
        for (i in 0 until assets.length()) {
            assets.optJSONObject(i)?.let(list::add)
        }
        fun isHttpsApk(o: JSONObject): Boolean {
            val url = o.optString("browser_download_url")
            val name = o.optString("name").lowercase()
            return url.startsWith("https://") && name.endsWith(".apk")
        }
        return list.firstOrNull { isHttpsApk(it) && it.optString("name").lowercase().startsWith("gloam-") }
            ?: list.firstOrNull { isHttpsApk(it) && it.optString("name").lowercase().startsWith("gloam") }
            ?: list.firstOrNull { isHttpsApk(it) }
    }

    private fun parseVersion(text: String): IntArray {
        val cleaned = text.trim().removePrefix("v").removePrefix("V")
        val parts = cleaned.split(".", "-", "+").map { it.takeWhile(Char::isDigit) }
        val nums = IntArray(3)
        for (i in 0 until minOf(3, parts.size)) {
            nums[i] = parts[i].toIntOrNull() ?: 0
        }
        return nums
    }

    private fun compare(a: IntArray, b: IntArray): Int {
        for (i in 0 until 3) {
            if (a[i] != b[i]) return a[i].coerceAtLeast(0).compareTo(b[i].coerceAtLeast(0))
        }
        return 0
    }

    // ---------------------------------------------------------------- download

    /**
     * Download the APK to [dest] and return it once complete. Verifies the file
     * is a real APK (ZIP "PK" header), matches the expected size when known and
     * matches the published `sha256:` digest when provided.
     */
    fun downloadApk(
        apkUrl: String,
        dest: File,
        expectedSize: Long,
        expectedDigest: String,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): File {
        if (!apkUrl.startsWith("https://")) {
            throw UpdateException("The update could not be verified as secure.")
        }
        val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TimeUnit.SECONDS.toMillis(15).toInt()
            readTimeout = TimeUnit.SECONDS.toMillis(60).toInt()
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Gloam-Android/1.4.1")
        }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            conn.connect()
            if (conn.responseCode !in 200..299) {
                throw UpdateException("The update download failed (HTTP ${conn.responseCode}).")
            }
            val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else expectedSize
            var received = 0L
            val sha256 = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (isCancelled()) {
                            tmp.delete()
                            throw UpdateException("cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        sha256.update(buffer, 0, read)
                        received += read
                        if (total > 0) {
                            onProgress(((received * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (expectedSize > 0 && tmp.length() != expectedSize) {
                tmp.delete()
                throw UpdateException("The downloaded update was incomplete. Please try again.")
            }
            val expectedHex = expectedDigest.trim().lowercase()
                .removePrefix("sha256:").trim()
            if (expectedHex.isNotEmpty()) {
                val actualHex = sha256.digest().joinToString("") { "%02x".format(it) }
                if (actualHex != expectedHex) {
                    tmp.delete()
                    throw UpdateException("The downloaded update could not be verified. Please try again.")
                }
            }
            // APK files are ZIP archives; a valid one starts with "PK".
            tmp.inputStream().use { input ->
                val magic = ByteArray(2)
                val n = input.read(magic)
                if (n < 2 || magic[0] != 'P'.code.toByte() || magic[1] != 'K'.code.toByte()) {
                    tmp.delete()
                    throw UpdateException("The downloaded update is not a valid app package.")
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            onProgress(100)
            return dest
        } catch (e: UpdateException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            throw UpdateException("The update could not be downloaded. Please try again.")
        } finally {
            conn.disconnect()
        }
    }
}
