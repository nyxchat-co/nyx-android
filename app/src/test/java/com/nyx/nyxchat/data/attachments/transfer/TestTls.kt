package com.nyx.nyxchat.data.attachments.transfer

import okhttp3.CertificatePinner
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * A TLS identity for `localhost`, made fresh for each test run: a P-256 key and a self-signed
 * certificate whose subject alternative names are `localhost` and `127.0.0.1`. Nothing is read
 * from or written to disk, so no key lives in the repository.
 *
 * The certificate is written as DER by hand, because the test classpath has no certificate builder
 * (`okhttp-tls` is not a dependency): a version 3 TBSCertificate signed with ECDSA over SHA-256.
 */
internal class TestTls private constructor(
    val certificate: X509Certificate,
    private val keyPair: KeyPair,
) {
    /** The certificate's pin as OkHttp writes it, `sha256/<base64 of the SPKI hash>`. */
    val pin: String = CertificatePinner.pin(certificate)

    /** What a [mockwebserver3.MockWebServer] serves HTTPS with. */
    val serverSocketFactory: SSLSocketFactory by lazy {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("server", keyPair.private, PASSWORD, arrayOf(certificate))
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, PASSWORD) }.keyManagers
        SSLContext.getInstance("TLS").apply { init(keyManagers, null, SecureRandom()) }.socketFactory
    }

    /** A trust manager that trusts this certificate and nothing else. */
    val trustManager: X509TrustManager by lazy {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("server", certificate)
        }
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    /** The client side: a socket factory that trusts this certificate only. */
    val clientSocketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }.socketFactory
    }

    companion object {
        private val PASSWORD = "test".toCharArray()

        private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
        private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)
        private val OID_SUBJECT_ALT_NAME = byteArrayOf(0x55, 0x1D, 0x11)
        private const val DAY_MS = 86_400_000L

        /** A fresh identity for `localhost`, valid from yesterday to tomorrow. */
        fun localhost(): TestTls {
            val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = sequence(set(sequence(oid(OID_COMMON_NAME), utf8("localhost"))))
            val algorithm = sequence(oid(OID_ECDSA_SHA256))
            val altNames = sequence(
                tagged(0x82, "localhost".toByteArray(Charsets.US_ASCII)),
                tagged(0x87, byteArrayOf(127, 0, 0, 1)),
            )
            val extensions = explicit(3, sequence(sequence(oid(OID_SUBJECT_ALT_NAME), tagged(0x04, altNames))))
            val tbs = sequence(
                explicit(0, integer(BigInteger.valueOf(2))),
                integer(BigInteger(64, SecureRandom()).setBit(62)),
                algorithm,
                name,
                sequence(utcTime(Date(now - DAY_MS)), utcTime(Date(now + DAY_MS))),
                name,
                keyPair.public.encoded,
                extensions,
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(tbs)
                sign()
            }
            val der = sequence(tbs, algorithm, tagged(0x03, byteArrayOf(0) + signature))
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            return TestTls(certificate, keyPair)
        }

        private fun tagged(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val length = content.size
            when {
                length < 0x80 -> out.write(length)
                length < 0x100 -> {
                    out.write(0x81)
                    out.write(length)
                }
                else -> {
                    out.write(0x82)
                    out.write(length shr 8)
                    out.write(length and 0xFF)
                }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun sequence(vararg parts: ByteArray) = tagged(0x30, parts.fold(ByteArray(0)) { all, part -> all + part })

        private fun set(vararg parts: ByteArray) = tagged(0x31, parts.fold(ByteArray(0)) { all, part -> all + part })

        private fun explicit(number: Int, content: ByteArray) = tagged(0xA0 or number, content)

        private fun integer(value: BigInteger) = tagged(0x02, value.toByteArray())

        private fun oid(encoded: ByteArray) = tagged(0x06, encoded)

        private fun utf8(text: String) = tagged(0x0C, text.toByteArray(Charsets.UTF_8))

        private fun utcTime(date: Date): ByteArray {
            val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return tagged(0x17, format.format(date).toByteArray(Charsets.US_ASCII))
        }
    }
}
