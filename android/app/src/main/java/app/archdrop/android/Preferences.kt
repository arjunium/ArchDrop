package app.archdrop.android

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class Options(
    val alias: String,
    val port: Int = PORT,
    val theme: String = "System",
    val folder: String? = null,
    val pinHash: String? = null,
) {
    val valid get() = alias.isNotBlank() && alias.length <= 64 &&
        alias.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
        port in 1024..65535 && theme in listOf("System", "Light", "Dark")
}

class Preferences(context: Context) {
    private val prefs = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
    val options = MutableStateFlow(Options(
        prefs.getString("alias", null) ?: Build.MODEL,
        prefs.getInt("port", PORT),
        prefs.getString("theme", null) ?: "System",
        prefs.getString("folder", null),
        prefs.getString("pin", null),
    ))

    fun save(value: Options) {
        require(value.valid)
        prefs.edit {
            putString("alias", value.alias)
            putInt("port", value.port)
            putString("theme", value.theme)
            putString("folder", value.folder)
            putString("pin", value.pinHash)
        }
        options.value = value
    }
}

object Pin {
    fun valid(value: String) = value.length == 6 && value.all { it in '0'..'9' }

    private fun derive(value: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(value.toCharArray(), salt, 600_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hash(value: String): String {
        require(valid(value))
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        return (salt + derive(value, salt)).toHexString()
    }

    fun matches(value: String, encoded: String): Boolean = valid(value) && encoded.length == 96 &&
        MessageDigest.isEqual(derive(value, encoded.take(32).hexToByteArray()), encoded.drop(32).hexToByteArray())
}

class PinGate(private val now: () -> Long = System::nanoTime) {
    private val attempts = mutableMapOf<String, MutableList<Long>>()

    @Synchronized private fun reserve(ip: String): Boolean {
        val time = now()
        attempts.values.forEach { list -> list.removeAll { time - it >= 60_000_000_000L } }
        attempts.values.removeAll { it.isEmpty() }
        if (attempts.size >= 256 && ip !in attempts) return false
        val list = attempts.getOrPut(ip) { mutableListOf() }
        if (list.size >= 5) return false
        list.add(time)
        return true
    }

    fun check(ip: String, supplied: String?, stored: String?): Int {
        if (stored == null) return 200
        if (supplied.isNullOrEmpty()) return 401
        if (!reserve(ip)) return 429
        if (!Pin.matches(supplied, stored)) return 401
        synchronized(this) { attempts.remove(ip) }
        return 200
    }
}
