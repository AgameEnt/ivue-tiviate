package app.tiviate.ivue

import org.json.JSONObject

/** Only the existing playlist portion of the iVUE API is understood by this app. */
internal data class ManagedPlaylist(val name: String, val server: String, val user: String, val pass: String, val userAgent: String, val revision: String) {
    // Do not let a data class's generated toString expose credentials.
    override fun toString(): String = "ManagedPlaylist(redacted)"
}

internal object IvueProtocol {
    fun validCode(code: String) = code.matches(Regex("[0-9]{6}"))

    fun playlist(body: JSONObject): ManagedPlaylist? {
        val config = body.optJSONObject("configuration") ?: error("Missing configuration")
        require(!config.optBoolean("playlist_unavailable")) { "Playlist unavailable" }
        require(config.has("playlist")) { "Missing playlist status" }
        if (config.isNull("playlist")) return null
        val p = config.getJSONObject("playlist")
        fun field(key: String) = p.getString(key).also { require(it.isNotBlank()) }
        val server = field("server")
        val url = java.net.URI(server)
        require(url.scheme in listOf("http", "https") && url.host != null && url.userInfo == null && url.query == null && url.fragment == null)
        return ManagedPlaylist(field("name"), server, field("user"), field("pass"), field("ua"), field("revision"))
    }

    fun message(error: String): String = when (error) {
        "activation_code_used" -> "This code has already been used. Ask your administrator for a new code."
        "activation_code_expired", "invalid_activation_code" -> "This code is invalid or expired. Ask your administrator for a new code."
        "device_limit_reached" -> "The account device limit has been reached."
        "activation_rate_limited" -> "Too many attempts. Wait before trying again."
        "recovery_mismatch", "device_id_in_use", "account_unavailable" -> "This device cannot be registered. Contact your administrator."
        else -> "Registration could not be completed. Please try again."
    }
}
