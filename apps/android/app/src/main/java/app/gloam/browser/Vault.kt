package app.gloam.browser

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local encrypted vault for imported passwords and contact/autofill details.
 *
 * Everything is stored in one AES-256-GCM encrypted blob under the app's
 * private files directory. The key lives in the Android Keystore and never
 * leaves it. Nothing is synced, uploaded, logged or written in plaintext.
 * Passwords are only filled into normal-tab pages after the user taps Gloam's
 * fill suggestion; private windows/tabs never autofill saved data.
 *
 * Developed by Ayush Gupta · © 2026 Ayush Gupta
 */
class Vault private constructor(context: Context) {

    data class Login(
        val url: String,
        val username: String,
        val password: String,
        val title: String = ""
    )

    data class Profile(
        val name: String = "",
        val email: String = "",
        val phone: String = "",
        val address: String = "",
        val city: String = "",
        val state: String = "",
        val zip: String = "",
        val country: String = "",
        val company: String = ""
    ) {
        fun isEmpty(): Boolean = name.isBlank() && email.isBlank() && phone.isBlank() &&
            address.isBlank() && city.isBlank() && state.isBlank() && zip.isBlank() &&
            country.isBlank() && company.isBlank()

        fun signature(): String = listOf(name, email, phone).joinToString("|") { it.trim().lowercase() }
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private val vaultFile = File(File(appContext.filesDir, "gloam").apply { mkdirs() }, "vault.enc")
    private val logins = ArrayList<Login>()
    private val profiles = ArrayList<Profile>()
    private var loaded = false

    // ------------------------------------------------------------------ load

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val json = decryptVault() ?: return
        runCatching {
            val root = JSONObject(json)
            val loginArr = root.optJSONArray("logins") ?: JSONArray()
            for (i in 0 until loginArr.length()) {
                val o = loginArr.optJSONObject(i) ?: continue
                val url = o.optString("url").trim()
                val username = o.optString("username").trim()
                val password = o.optString("password")
                if (url.isNotBlank() && password.isNotBlank()) {
                    logins.add(Login(url, username, password, o.optString("title").trim()))
                }
            }
            val profileArr = root.optJSONArray("profiles") ?: JSONArray()
            for (i in 0 until profileArr.length()) {
                val o = profileArr.optJSONObject(i) ?: continue
                val p = Profile(
                    name = o.optString("name"),
                    email = o.optString("email"),
                    phone = o.optString("phone"),
                    address = o.optString("address"),
                    city = o.optString("city"),
                    state = o.optString("state"),
                    zip = o.optString("zip"),
                    country = o.optString("country"),
                    company = o.optString("company")
                )
                if (!p.isEmpty()) profiles.add(p)
            }
        }
    }

    private fun decryptVault(): String? {
        if (!vaultFile.exists()) return null
        return runCatching {
            val blob = Base64.decode(vaultFile.readText(), Base64.NO_WRAP)
            if (blob.size <= IV_LENGTH) return null
            val iv = blob.copyOfRange(0, IV_LENGTH)
            val ciphertext = blob.copyOfRange(IV_LENGTH, blob.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun persist(): Boolean = runCatching {
        val root = JSONObject()
        val loginArr = JSONArray()
        for (l in logins) {
            loginArr.put(
                JSONObject()
                    .put("url", l.url)
                    .put("username", l.username)
                    .put("password", l.password)
                    .put("title", l.title)
            )
        }
        val profileArr = JSONArray()
        for (p in profiles) {
            profileArr.put(
                JSONObject()
                    .put("name", p.name).put("email", p.email).put("phone", p.phone)
                    .put("address", p.address).put("city", p.city).put("state", p.state)
                    .put("zip", p.zip).put("country", p.country).put("company", p.company)
            )
        }
        root.put("logins", loginArr).put("profiles", profileArr)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(root.toString().toByteArray(Charsets.UTF_8))
        val combined = iv + encrypted
        val tmp = File(vaultFile.parentFile, "vault.enc.tmp")
        tmp.writeText(Base64.encodeToString(combined, Base64.NO_WRAP))
        if (!tmp.renameTo(vaultFile)) {
            vaultFile.writeText(tmp.readText())
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    // --------------------------------------------------------------- logins

    fun logins(): List<Login> = synchronized(lock) {
        ensureLoaded()
        logins.toList()
    }

    fun profiles(): List<Profile> = synchronized(lock) {
        ensureLoaded()
        profiles.toList()
    }

    fun addLogin(login: Login): Boolean = synchronized(lock) {
        ensureLoaded()
        val normalized = normalizeLogin(login) ?: return false
        val existing = logins.indexOfFirst {
            it.url.equals(normalized.url, ignoreCase = true) &&
                it.username.equals(normalized.username, ignoreCase = true)
        }
        val previous = if (existing >= 0) logins[existing] else null
        if (existing >= 0) {
            logins[existing] = normalized
        } else {
            logins.add(normalized)
        }
        if (!persist()) {
            if (previous != null) logins[existing] = previous else logins.removeAt(logins.lastIndex)
            return false
        }
        true
    }

    fun removeLogin(login: Login): Boolean = synchronized(lock) {
        ensureLoaded()
        val index = logins.indexOf(login)
        if (index < 0) return false
        val removed = logins.removeAt(index)
        if (!persist()) {
            logins.add(index, removed)
            return false
        }
        true
    }

    /** Logins whose saved site host matches [host] (exact or parent/subdomain). */
    fun matchingLogins(host: String): List<Login> = synchronized(lock) {
        ensureLoaded()
        val pageHost = normalizeHost(host)
        if (pageHost.isEmpty()) return emptyList()
        logins.filter { login ->
            val loginHost = normalizeHost(Uri.parse(login.url).host.orEmpty())
            loginHost.isNotEmpty() && hostsMatch(pageHost, loginHost)
        }
    }

    // -------------------------------------------------------------- profiles

    fun addProfile(profile: Profile): Boolean = synchronized(lock) {
        ensureLoaded()
        val clean = cleanProfile(profile)
        if (clean.isEmpty()) return false
        val existing = profiles.indexOfFirst { it.signature() == clean.signature() }
        val previous = if (existing >= 0) profiles[existing] else null
        if (existing >= 0) {
            profiles[existing] = clean
        } else {
            profiles.add(clean)
        }
        if (!persist()) {
            if (previous != null) profiles[existing] = previous else profiles.removeAt(profiles.lastIndex)
            return false
        }
        true
    }

    fun removeProfile(profile: Profile): Boolean = synchronized(lock) {
        ensureLoaded()
        val index = profiles.indexOf(profile)
        if (index < 0) return false
        val removed = profiles.removeAt(index)
        if (!persist()) {
            profiles.add(index, removed)
            return false
        }
        true
    }

    // ---------------------------------------------------------------- import

    /** Bulk import parsed logins/profiles. Returns (addedLogins, addedProfiles). */
    fun importAll(newLogins: List<Login>, newProfiles: List<Profile>): Pair<Int, Int> = synchronized(lock) {
        ensureLoaded()
        val beforeLogins = logins.toList()
        val beforeProfiles = profiles.toList()
        val addedLogins = ArrayList<Login>()
        val addedProfiles = ArrayList<Profile>()
        for (raw in newLogins) {
            val login = normalizeLogin(raw) ?: continue
            val existing = logins.indexOfFirst {
                it.url.equals(login.url, ignoreCase = true) &&
                    it.username.equals(login.username, ignoreCase = true)
            }
            if (existing >= 0) {
                if (logins[existing] != login) logins[existing] = login
            } else {
                logins.add(login)
                addedLogins.add(login)
            }
        }
        for (raw in newProfiles) {
            val profile = cleanProfile(raw)
            if (profile.isEmpty()) continue
            if (profiles.none { it.signature() == profile.signature() }) {
                profiles.add(profile)
                addedProfiles.add(profile)
            }
        }
        val changed = logins != beforeLogins || profiles != beforeProfiles
        if (changed && !persist()) {
            logins.clear()
            logins.addAll(beforeLogins)
            profiles.clear()
            profiles.addAll(beforeProfiles)
            return 0 to 0
        }
        addedLogins.size to addedProfiles.size
    }

    // ---------------------------------------------------------------- sync

    /**
     * Portable plaintext JSON of the vault ({@code logins} + {@code profiles}).
     * Only ever handed to [VaultCrypto.encrypt] for the opt-in paired sync —
     * never written to disk, logged or shown.
     */
    fun exportJson(): String = synchronized(lock) {
        ensureLoaded()
        val root = JSONObject()
        val loginArr = JSONArray()
        for (l in logins) {
            loginArr.put(
                JSONObject()
                    .put("url", l.url)
                    .put("username", l.username)
                    .put("password", l.password)
                    .put("title", l.title)
            )
        }
        val profileArr = JSONArray()
        for (p in profiles) {
            profileArr.put(
                JSONObject()
                    .put("name", p.name).put("email", p.email).put("phone", p.phone)
                    .put("address", p.address).put("city", p.city).put("state", p.state)
                    .put("zip", p.zip).put("country", p.country).put("company", p.company)
            )
        }
        root.put("logins", loginArr).put("profiles", profileArr)
        root.toString()
    }

    /**
     * Additively merge a decoded vault envelope from the paired sync: logins
     * match on (url, username), profiles on their name/email/phone signature.
     * Returns (addedLogins, addedProfiles).
     */
    fun mergeJson(json: String): Pair<Int, Int> {
        val incoming = runCatching {
            val root = JSONObject(json)
            val newLogins = ArrayList<Login>()
            val loginArr = root.optJSONArray("logins") ?: JSONArray()
            for (i in 0 until loginArr.length()) {
                val o = loginArr.optJSONObject(i) ?: continue
                val url = o.optString("url").trim()
                val password = o.optString("password")
                if (url.isNotBlank() && password.isNotBlank()) {
                    newLogins.add(Login(url, o.optString("username"), password, o.optString("title")))
                }
            }
            val newProfiles = ArrayList<Profile>()
            val profileArr = root.optJSONArray("profiles") ?: JSONArray()
            for (i in 0 until profileArr.length()) {
                val o = profileArr.optJSONObject(i) ?: continue
                val p = Profile(
                    name = o.optString("name"),
                    email = o.optString("email"),
                    phone = o.optString("phone"),
                    address = o.optString("address"),
                    city = o.optString("city"),
                    state = o.optString("state"),
                    zip = o.optString("zip"),
                    country = o.optString("country"),
                    company = o.optString("company")
                )
                if (!p.isEmpty()) newProfiles.add(p)
            }
            newLogins to newProfiles
        }.getOrNull() ?: return 0 to 0
        return importAll(incoming.first, incoming.second)
    }

    private fun normalizeLogin(login: Login): Login? {
        var url = login.url.trim()
        if (url.isEmpty() || login.password.isBlank()) return null
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            if (url.contains("://")) return null
            url = "https://$url"
        }
        val host = normalizeHost(Uri.parse(url).host.orEmpty())
        if (host.isEmpty()) return null
        val username = login.username.trim().take(200)
        val title = login.title.trim().take(200)
        return Login(url, username, login.password.take(1000), title)
    }

    private fun cleanProfile(profile: Profile): Profile = Profile(
        name = profile.name.trim().take(160),
        email = profile.email.trim().take(200),
        phone = profile.phone.trim().take(80),
        address = profile.address.trim().take(240),
        city = profile.city.trim().take(120),
        state = profile.state.trim().take(120),
        zip = profile.zip.trim().take(40),
        country = profile.country.trim().take(120),
        company = profile.company.trim().take(160)
    )

    companion object {
        private const val KEY_ALIAS = "gloam.vault.key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128

        private fun normalizeHost(host: String): String =
            host.trim().lowercase().removePrefix("www.").trimEnd('.')

        private fun hostsMatch(a: String, b: String): Boolean =
            a == b || a.endsWith(".$b") || b.endsWith(".$a")

        @Volatile
        private var instance: Vault? = null

        fun get(context: Context): Vault =
            instance ?: synchronized(this) {
                instance ?: Vault(context).also { instance = it }
            }
    }
}
