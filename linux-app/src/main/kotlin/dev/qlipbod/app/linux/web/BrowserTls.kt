package dev.qlipbod.app.linux.web

import dev.qlipbod.sync.storage.SecureFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** A distinct browser TLS identity, never the device's sync key. CA private key is not persisted (§14). */
internal object BrowserTls {
    data class Material(val context: SSLContext, val certificate: X509Certificate,
        val authority: X509Certificate, val hosts: Set<String>)

    fun initialize(directory: File, requestedHosts: List<String>) {
        require(requestedHosts.isNotEmpty()) { "provide at least one LAN IP or DNS name with --host" }
        val hosts = (requestedHosts + listOf("localhost", "127.0.0.1", "::1")).map(::host).distinct()
        val names = listOf("browser-ca.crt", "browser-tls.p12", "browser-tls.password")
        check(names.none { File(directory, it).exists() }) { "browser TLS already exists; back it up before explicitly replacing it" }
        val random = SecureRandom()
        fun key() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val caKey = key()
        val serverKey = key()
        val now = System.currentTimeMillis()
        val caName = X500Name("CN=Qlipbod browser CA ${BrowserAccess.secret(4)}")
        val caBuilder = JcaX509v3CertificateBuilder(caName, BigInteger(160, random).setBit(159),
            Date(now - 86_400_000), Date(now + 5L * 365 * 86_400_000), caName, caKey.public).apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(0))
            addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
        }
        val authority = certificate(caBuilder, caKey)
        val leafBuilder = JcaX509v3CertificateBuilder(caName, BigInteger(160, random).setBit(159),
            Date(now - 86_400_000), Date(now + 365L * 86_400_000),
            X500Name("CN=Qlipbod browser server"), serverKey.public).apply {
            addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment))
            addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            addExtension(Extension.subjectAlternativeName, false, GeneralNames(hosts.map { value ->
                GeneralName(if (isIp(value)) GeneralName.iPAddress else GeneralName.dNSName, value)
            }.toTypedArray()))
        }
        val leaf = certificate(leafBuilder, caKey)
        val password = BrowserAccess.secret().toCharArray()
        try {
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("browser", serverKey.private, password, arrayOf(leaf, authority))
            }
            val bytes = ByteArrayOutputStream().apply { store.store(this, password) }.toByteArray()
            SecureFiles.directory(directory)
            SecureFiles.write(File(directory, "browser-tls.p12"), bytes)
            SecureFiles.write(File(directory, "browser-tls.password"), String(password))
            SecureFiles.write(File(directory, "browser-ca.crt"), authority.encoded)
        } finally { password.fill('\u0000') }
        // caKey is never written. Renewing this local CA requires an explicit trust/setup step.
    }

    fun load(directory: File): Material {
        val passwordFile = File(directory, "browser-tls.password")
        check(passwordFile.isFile && passwordFile.length() <= 256) {
            "LAN browser HTTPS is not configured; run browser-init --host <LAN IP> first"
        }
        val password = passwordFile.readText().toCharArray()
        try {
            val store = KeyStore.getInstance("PKCS12").apply {
                File(directory, "browser-tls.p12").inputStream().use { load(it, password) }
            }
            val leaf = store.getCertificate("browser") as X509Certificate
            val authority = File(directory, "browser-ca.crt").inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            leaf.checkValidity(); authority.checkValidity(); leaf.verify(authority.publicKey)
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
            val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
            val hosts = leaf.subjectAlternativeNames.orEmpty().filter { it[0] == 2 || it[0] == 7 }
                .map { host(it[1].toString()) }.toSet()
            check(hosts.isNotEmpty()) { "browser certificate has no usable names" }
            return Material(context, leaf, authority, hosts)
        } finally { password.fill('\u0000') }
    }

    fun host(raw: String): String {
        val value = raw.lowercase().removePrefix("[").removeSuffix("]")
        require(value.length in 1..253 && value.none { it.isISOControl() } &&
            (isIp(value) || value.split('.').all {
                it.length in 1..63 && it.first().isLetterOrDigit() && it.last().isLetterOrDigit() &&
                    it.all { character -> character in 'a'..'z' || character in '0'..'9' || character == '-' }
        })) { "invalid browser certificate host: use a bare IP or DNS name, not a URL or wildcard" }
        require(isIp(value) || value.any { it in 'a'..'z' }) { "invalid numeric IP address" }
        // This only parses a previously validated literal; DNS is never queried for certificate setup.
        return if (isIp(value)) java.net.InetAddress.getByName(value).hostAddress else value
    }

    private fun isIp(value: String): Boolean = org.bouncycastle.util.IPAddress.isValid(value)

    private fun certificate(builder: JcaX509v3CertificateBuilder, signer: KeyPair): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(builder.build(
            JcaContentSignerBuilder("SHA256withRSA").build(signer.private),
        ).encoded.inputStream()) as X509Certificate
}
