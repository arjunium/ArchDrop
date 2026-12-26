package app.archdrop.android

import org.json.JSONException
import org.json.JSONObject

const val PORT = 53317
const val REGISTER = "/api/localsend/v2/register"
const val MAX_MESSAGE = 16_384

data class Peer(
    val alias: String,
    val fingerprint: String,
    val port: Int,
    val model: String,
    val type: String,
    val announce: Boolean = false,
) {
    fun json(announcement: Boolean? = null, response: Boolean = false): String = JSONObject().apply {
        put("alias", alias)
        put("version", "2.2")
        put("deviceModel", model)
        put("deviceType", type)
        put("fingerprint", fingerprint)
        if (!response) {
            put("port", port)
            put("protocol", "https")
        }
        if (announcement != null) put("announce", announcement)
    }.toString()

    companion object {
        private val hash = Regex("[0-9a-fA-F]{64}")
        private val version = Regex("2\\.[0-9]+")

        fun parse(body: String, self: String): Peer? {
            if (body.length > MAX_MESSAGE) return null
            return try {
                val json = JSONObject(body)
                val alias = json.opt("alias") as? String ?: return null
                val fingerprint = json.opt("fingerprint") as? String ?: return null
                val port = json.opt("port") as? Int ?: return null
                if (alias.isBlank() || alias.length > 128 || alias.any(Char::isISOControl) ||
                    !hash.matches(fingerprint) || self.equals(fingerprint, ignoreCase = true) ||
                    !version.matches(json.optString("version")) || json.opt("protocol") != "https" ||
                    port !in 1..65535
                ) return null
                Peer(alias, fingerprint.lowercase(), port, json.optString("deviceModel"),
                    json.optString("deviceType"), json.opt("announce") == true)
            } catch (_: JSONException) {
                null
            }
        }
    }
}
