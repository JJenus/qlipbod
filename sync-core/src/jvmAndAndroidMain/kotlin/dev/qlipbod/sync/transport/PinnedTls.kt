package dev.qlipbod.sync.transport

import dev.qlipbod.sync.crypto.Fingerprint
import dev.qlipbod.sync.identity.GeneratedIdentity
import dev.qlipbod.sync.identity.LocalIdentity
import dev.qlipbod.sync.protocol.UnverifiedPeerException
import dev.qlipbod.sync.trust.TrustStore
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** TLS proves private-key ownership; only the paired leaf fingerprint grants trust (§4/§6). */
internal object PinnedTls {
    fun authenticate(socket: Socket, identity: LocalIdentity, trust: TrustStore, client: Boolean): SSLSocket {
        val material = identity as? GeneratedIdentity ?: error("TLS requires a private-key identity")
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(material.certDer.inputStream()) as X509Certificate
        val password = CharArray(32) { '0' }
        var refused: String? = null
        try {
            val keys = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("identity", material.keyPair.private, password, arrayOf(cert))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keys, password)
            }
            val verifier = object : X509TrustManager {
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                private fun verify(chain: Array<X509Certificate>) {
                    if (chain.isEmpty()) throw CertificateException("missing peer certificate")
                    val fingerprint = Fingerprint.of(chain[0].encoded)
                    if (!trust.isTrusted(fingerprint)) {
                        refused = fingerprint.hex
                        throw CertificateException("unpaired peer")
                    }
                    chain[0].checkValidity()
                }
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = verify(chain)
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = verify(chain)
            }
            val context = SSLContext.getInstance("TLS").apply {
                init(managers.keyManagers, arrayOf(verifier), null)
            }
            val tls = context.socketFactory.createSocket(
                socket, socket.inetAddress.hostAddress, socket.port, true,
            ) as SSLSocket
            tls.useClientMode = client
            tls.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2")
            if (!client) tls.needClientAuth = true
            tls.soTimeout = 10_000
            tls.startHandshake()
            return tls
        } catch (error: Exception) {
            refused?.let { throw UnverifiedPeerException(it) }
            throw error
        } finally {
            password.fill('\u0000')
        }
    }
}
