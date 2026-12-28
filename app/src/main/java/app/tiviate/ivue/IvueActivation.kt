package app.tiviate.ivue

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.tiviate.AppGraph
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

/**
 * Separate from Tiviate playback. Registration uses the existing Worker; delivered credentials go
 * through the same playlist repository as a manual Xtream login. No admin credentials are embedded.
 */
class IvueActivation(context: Context, private val graph: AppGraph) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("ivue_activation_preview", Context.MODE_PRIVATE)
    private val lock = Mutex()

    data class Result(val message: String, val playlistId: Long? = null, val needsSync: Boolean = false, val removedActive: Boolean = false)

    fun registered(): Boolean = prefs.contains("token")
    fun managedId(): Long? = prefs.getLong("playlist_id", -1).takeIf { it > 0 }
    fun managedRevision(id: Long): String? = if (managedId() == id) prefs.getString("revision", null) else null

    suspend fun redeem(code: String): Result = lock.withLock {
        safe {
            if (registered()) return@safe refreshLocked()
            if (!IvueProtocol.validCode(code)) return@safe Result("Enter the six-digit management code.")
            // Create the encryption key before consuming a code.
            key()
            val id = prefs.getString("installation_id", null) ?: UUID.randomUUID().toString().also {
                check(prefs.edit().putString("installation_id", it).commit())
            }
            val reply = request("/v1/activation/redeem", JSONObject()
                .put("activation_code", code).put("device_id", id).put("device_name", "iVUE Tiviate"))
            if (reply.status != 200) return@safe Result(IvueProtocol.message(reply.body.optString("error")))
            val token = reply.body.getString("device_token")
            require(token.isNotBlank())
            val deviceId = reply.body.getJSONObject("device").getString("id")
            check(prefs.edit().putString("installation_id", deviceId).putString("token", encrypt(token)).commit())
            // Fetch with the device token; the redeem response alone need not contain a playlist.
            refreshLocked()
        }
    }

    suspend fun refresh(): Result = lock.withLock {
        safe { if (registered()) refreshLocked() else Result("Enter a management code.") }
    }

    suspend fun disconnect(): Result = lock.withLock {
        safe {
            if (!registered()) return@safe Result("This app is not registered.")
            val reply = request("/v1/device/remove", JSONObject(), token())
            if (reply.status !in listOf(200, 401, 403)) return@safe Result("Could not disconnect. Please try again.")
            val removed = clearManaged()
            clearRegistration()
            Result("Device disconnected. A new code is required.", removedActive = removed)
        }
    }

    private suspend fun refreshLocked(): Result {
        val session = token()
        val response = request("/v1/account?managed_playlist=1", token = session)
        if (response.status == 401 || response.status == 403) {
            val removed = clearManaged()
            clearRegistration()
            return Result("Device access is no longer active. Contact your administrator.", removedActive = removed)
        }
        if (response.status != 200) return Result("iVUE is temporarily unavailable. Try again.")
        val p = IvueProtocol.playlist(response.body)
        if (p == null) {
            val removed = clearManaged()
            return Result("Registered. Waiting for the administrator to assign a playlist.", removedActive = removed)
        }
        val oldId = managedId()
        val old = oldId?.let { graph.playlists.get(it) }?.takeIf { matches(it) }
        val revision = prefs.getString("revision", null)
        if (old != null && revision == p.revision) {
            val pending = prefs.getBoolean("needs_sync", true) || old.lastSyncAt == null
            if (!pending) reportLocked(old.id, true)
            return Result("Device registered.", old.id, pending)
        }

        val creds = XtreamCredentials(p.server, p.user, p.pass)
        val id = if (old != null) {
            graph.playlists.updateXtream(old.id, p.name, creds, userAgent = p.userAgent)
            old.id
        } else {
            graph.playlists.addXtream(p.name, creds, preferHls = false, userAgent = p.userAgent)
        }
        val current = checkNotNull(graph.playlists.get(id))
        check(prefs.edit().putLong("playlist_id", id).putString("fingerprint", fingerprint(current))
            .putString("revision", p.revision).putBoolean("needs_sync", true).remove("reported_revision").commit())
        return Result("Device registered. Loading the managed playlist.", id, true)
    }

    // This identifies only our own imported row; an unrelated restored/manual playlist must never be deleted.
    private fun matches(p: PlaylistEntity): Boolean =
        p.type == PlaylistType.XTREAM && prefs.getString("fingerprint", null) == fingerprint(p)

    private fun fingerprint(p: PlaylistEntity): String =
        MessageDigest.getInstance("SHA-256").digest(
            JSONObject().put("server", p.xtreamServer).put("user", p.xtreamUser).put("pass", p.xtreamPass)
                .toString().toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it.toInt() and 255) }

    private suspend fun clearManaged(): Boolean {
        val id = managedId() ?: return false
        val p = graph.playlists.get(id)
        if (p == null || !matches(p)) {
            prefs.edit().remove("playlist_id").remove("revision").remove("fingerprint").remove("reported_revision").remove("needs_sync").commit()
            return false
        }
        val active = graph.settings.settings.first().activePlaylistId == id
        if (active || graph.player.current.value?.playlistId == id) graph.player.stop()
        graph.playlists.delete(id)
        if (active) {
            val next = graph.db.playlists().all().let { rows -> rows.firstOrNull { it.enabled } ?: rows.firstOrNull() }
            graph.settings.update { it.copy(activePlaylistId = next?.id, lastChannelKey = null, lastGroup = null) }
        }
        check(prefs.edit().remove("playlist_id").remove("revision").remove("fingerprint").remove("reported_revision").remove("needs_sync").commit())
        return active
    }

    private fun clearRegistration() {
        check(prefs.edit().remove("token").commit())
    }

    suspend fun reportApplied(id: Long, success: Boolean, expectedRevision: String?) = lock.withLock {
        if (expectedRevision == null || managedRevision(id) != expectedRevision) return@withLock
        try {
            if (registered() && managedId() == id && success) prefs.edit().putBoolean("needs_sync", false).commit()
            reportLocked(id, success)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    private suspend fun reportLocked(id: Long, success: Boolean) {
        if (!registered() || managedId() != id) return
        val revision = prefs.getString("revision", null) ?: return
        if (success && prefs.getString("reported_revision", null) == revision) return
        val payload = JSONObject().put("playlist_revision", if (success) revision else "")
            .put("playlist_failed_revision", if (success) "" else revision)
        val reply = request("/v1/device/remote-controls", payload, token())
        if (reply.status == 200 && success) prefs.edit().putString("reported_revision", revision).apply()
    }

    private suspend fun safe(action: suspend () -> Result): Result = try { action() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result("iVUE could not complete the request. Check the connection and try again.") }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun token(): String {
        val parts = checkNotNull(prefs.getString("token", null)).split(":")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        }
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }

    private fun recovery(): String? {
        val id = android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
            ?.trim()?.lowercase(java.util.Locale.ROOT) ?: return null
        if (!id.matches(Regex("[0-9a-f]{1,16}")) || id.all { it == '0' } || id == "9774d56d682e549c") return null
        return MessageDigest.getInstance("SHA-256").digest(("ivue-recovery-v1:" + id).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private data class Reply(val status: Int, val body: JSONObject)
    private suspend fun request(path: String, body: JSONObject? = null, token: String? = null): Reply = withContext(Dispatchers.IO) {
        val c = URL(ENDPOINT + path).openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 7000
            c.readTimeout = 7000
            c.setRequestProperty("Accept", "application/json")
            if (path.startsWith("/v1/account") || path == "/v1/activation/redeem")
                recovery()?.let { c.setRequestProperty("X-Ivue-Recovery", it) }
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            Reply(status, if (raw.isBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrDefault(JSONObject()))
        } finally { c.disconnect() }
    }

    private companion object {
        const val ENDPOINT = "https://ivue-activation-preview.newtech3272.workers.dev"
        const val KEY = "ivue-tiviate-activation-preview"
    }
}
