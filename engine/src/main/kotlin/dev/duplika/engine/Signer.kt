package dev.duplika.engine

import com.android.apksig.ApkSigner
import com.android.apksig.KeyConfig
import java.io.*
import java.math.BigInteger
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.*

/**
 * Identidad de firma. Se guarda como PKCS#12 porque actualizar un clon exige firmarlo siempre con la misma clave:
 * si se pierde, hay que desinstalar el clon (y perder sus datos) para instalar una versión nueva.
 */
class SigningKey(val key: PrivateKey, val cert: X509Certificate) {
    fun export(out: OutputStream, password: CharArray) {
        KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry(ALIAS, key, password, arrayOf(cert)) }.store(out, password)
    }

    companion object {
        private const val ALIAS = "duplika"

        fun import(input: InputStream, password: CharArray): SigningKey {
            val ks = KeyStore.getInstance("PKCS12").apply { load(input, password) }
            val a = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: throw IOException("El almacén no contiene ninguna clave privada")
            return SigningKey(ks.getKey(a, password) as PrivateKey, ks.getCertificate(a) as X509Certificate)
        }

        fun loadOrCreate(file: File, password: CharArray): SigningKey {
            if (file.exists()) return file.inputStream().use { import(it, password) }
            val k = generate()
            val tmp = File(file.path + ".tmp"); tmp.outputStream().use { k.export(it, password) }
            if (!tmp.renameTo(file)) throw IOException("No se pudo guardar la clave")
            return k
        }

        fun generate(name: String = "Duplika"): SigningKey {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            // Certificado X.509 v3 autofirmado, codificado a mano en DER.
            fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
                val n = parts.sumOf { it.size }; val o = ByteArrayOutputStream(); o.write(tag)
                if (n < 128) o.write(n) else { val b = BigInteger.valueOf(n.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray(); o.write(0x80 or b.size); o.write(b) }
                parts.forEach { o.write(it) }; return o.toByteArray()
            }
            val sha256Rsa = tlv(0x30, byteArrayOf(6, 9, 0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 1, 1, 0x0b), byteArrayOf(5, 0))
            val dn = tlv(0x30, tlv(0x31, tlv(0x30, byteArrayOf(6, 3, 0x55, 4, 3), tlv(0x0c, name.toByteArray()))))
            fun time(year: Int): ByteArray {
                val c = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply { clear(); set(year, 0, 1) }
                val utc = year < 2050
                val f = SimpleDateFormat(if (utc) "yyMMddHHmmss'Z'" else "yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                return tlv(if (utc) 0x17 else 0x18, f.format(c.time).toByteArray())
            }
            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val tbs = tlv(0x30, tlv(0xa0, tlv(2, byteArrayOf(2))), tlv(2, serial.toByteArray()), sha256Rsa, dn, tlv(0x30, time(2024), time(2124)), dn, kp.public.encoded)
            val sig = Signature.getInstance("SHA256withRSA").apply { initSign(kp.private); update(tbs) }.sign()
            val der = tlv(0x30, tbs, sha256Rsa, tlv(3, byteArrayOf(0), sig))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            cert.verify(kp.public)
            return SigningKey(kp.private, cert)
        }
    }

    fun sign(input: File, output: File, minSdk: Int) {
        val cfg = ApkSigner.SignerConfig.Builder("CERT", KeyConfig.Jca(key), listOf(cert)).build()
        ApkSigner.Builder(listOf(cfg)).setInputApk(input).setOutputApk(output).setMinSdkVersion(minSdk.coerceAtLeast(1))
            .setV1SigningEnabled(minSdk < 24).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .setLibraryPageAlignmentBytes(16384).setOtherSignersSignaturesPreserved(false).setCreatedBy("Duplika").build().sign()
    }
}
