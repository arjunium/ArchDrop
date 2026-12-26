package app.archdrop.android

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.security.MessageDigest

private val reserved = Regex("""CON|CONIN\$|CONOUT\$|NUL|AUX|PRN|(?:COM|LPT)[0-9¹²³]""")
private val checksum = Regex("[0-9a-fA-F]{64}")
private val metadata = Json { ignoreUnknownKeys = true }

private fun String.safeLabel() = isNotBlank() && none {
    it.isISOControl() || it.category == CharCategory.FORMAT ||
        it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
}

fun safeName(name: String): Boolean =
    name.safeLabel() && name.length <= 255 && name.encodeToByteArray(throwOnInvalidSequence = true).size <= 255 &&
        !name.startsWith('.') && !name.endsWith('.') && name == name.trim() &&
        name.none { it in "/\\:*?\"<>|" } &&
        !reserved.matches(name.substringBefore('.').trimEnd().uppercase())

@Serializable
data class IncomingFile(val id: String, val fileName: String, val size: Long, val sha256: String? = null) {
    suspend fun copy(input: ByteReadChannel, output: OutputStream, progress: (Int) -> Unit) {
        val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (true) {
            val count = input.readAvailable(buffer)
            if (count == -1) break
            require(count <= remaining)
            output.write(buffer, 0, count)
            digest?.update(buffer, 0, count)
            remaining -= count
            progress(count)
        }
        input.closedCause?.let { throw it }
        require(remaining == 0L)
        if (digest != null && !digest.digest().toHexString().equals(sha256, true)) throw ChecksumMismatch()
    }
}

class ChecksumMismatch : Exception()

@Serializable
data class SenderInfo(val alias: String, val version: String, val protocol: String)

@Serializable
data class Offer(val info: SenderInfo, val files: Map<String, IncomingFile>) {
    val total: Long get() = files.values.sumOf { it.size }

    companion object {
        fun parse(body: String): Offer {
            val offer = metadata.decodeFromString<Offer>(body)
            require(offer.info.alias.safeLabel() && offer.info.alias.length <= 128)
            require(offer.info.version.startsWith("2.") && offer.info.protocol == "https")
            require(offer.files.size in 1..1000)
            var total = 0L
            for ((id, file) in offer.files) {
                require(id == file.id && id.safeLabel() && id.length <= 256)
                require(safeName(file.fileName) && file.size in 0..(Long.MAX_VALUE - total))
                require(file.sha256 == null || checksum.matches(file.sha256))
                total += file.size
            }
            return offer
        }
    }
}

interface PendingFile : AutoCloseable {
    fun open(): OutputStream
    fun publish()
}

fun interface Destination {
    fun create(name: String): PendingFile
}
