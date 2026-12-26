package app.archdrop.android

import android.content.Context
import android.util.AtomicFile
import okhttp3.tls.HeldCertificate
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.X509TrustManager

fun X509Certificate.fingerprint(): String =
    MessageDigest.getInstance("SHA-256").digest(encoded).toHexString()

// LocalSend pins the complete leaf certificate, not the public key used by CertificatePinner.
@Suppress("CustomX509TrustManager") // Peers are self-signed. Reject any leaf other than the advertised SHA-256.
class PeerTrust(private val expected: String) : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit =
        throw CertificateException("Client authentication unsupported")

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        if (!expected.equals(chain.firstOrNull()?.fingerprint(), ignoreCase = true)) {
            throw CertificateException("Peer certificate differs from announcement")
        }
    }
}

class Identity(private val certificate: HeldCertificate) {
    val fingerprint = certificate.certificate.fingerprint()
    val store: KeyStore = KeyStore.getInstance("PKCS12").apply {
        load(null, null)
        setKeyEntry("archdrop", certificate.keyPair.private, charArrayOf(), arrayOf(certificate.certificate))
    }

    companion object {
        @Synchronized
        fun load(context: Context): Identity {
            val file = AtomicFile(File(context.noBackupFilesDir, "identity.pem"))
            if (file.baseFile.exists()) return Identity(HeldCertificate.decode(file.readFully().decodeToString()))
            val cert = HeldCertificate.Builder().rsa2048().commonName("ArchDrop")
                .duration(3650, TimeUnit.DAYS).build()
            val output = file.startWrite()
            try {
                output.write((cert.certificatePem() + cert.privateKeyPkcs8Pem()).encodeToByteArray())
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            return Identity(cert)
        }
    }
}
