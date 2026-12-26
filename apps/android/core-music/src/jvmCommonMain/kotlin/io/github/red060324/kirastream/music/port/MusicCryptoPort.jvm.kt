package io.github.red060324.kirastream.music.port

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

private class JvmMusicCryptoPort : MusicCryptoPort {
    override fun md5Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(data)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    override fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray {
        val normalized = mode.lowercase()
        val transformation = when {
            normalized.contains("ecb") -> "AES/ECB/PKCS5Padding"
            normalized.contains("cbc") -> "AES/CBC/PKCS5Padding"
            else -> "AES/CBC/PKCS5Padding"
        }
        val cipher = Cipher.getInstance(transformation)
        val secretKey = SecretKeySpec(key, "AES")
        if (transformation.contains("/ECB/")) {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        } else {
            val paddedIv = if (iv.size == 16) iv else ByteArray(16).also { out ->
                iv.copyInto(out, 0, 0, minOf(iv.size, 16))
            }
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, IvParameterSpec(paddedIv))
        }
        return cipher.doFinal(data)
    }

    override fun rsaEncrypt(data: ByteArray, publicKeyPem: String): ByteArray {
        val cleaned = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("-----BEGIN RSA PUBLIC KEY-----", "")
            .replace("-----END RSA PUBLIC KEY-----", "")
            .replace("\\s".toRegex(), "")
        val keyBytes = Base64.getDecoder().decode(cleaned)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return cipher.doFinal(data)
    }

    override fun zlibInflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(data)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    output.write(buffer, 0, count)
                }
            }
            output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    override fun zlibDeflate(data: ByteArray): ByteArray {
        val deflater = Deflater()
        return try {
            deflater.setInput(data)
            deflater.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) output.write(buffer, 0, count)
            }
            output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private companion object {
        private const val HEX_CHARS = "0123456789abcdef"
    }
}

actual fun createPlatformMusicCrypto(): MusicCryptoPort = JvmMusicCryptoPort()

internal actual val needsJniReanchorWorkaround: Boolean = true

actual fun createSingleThreadJsDispatcher(name: String): SingleThreadJsDispatcher {
    val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }
    val coroutineDispatcher = executor.asCoroutineDispatcher()
    return object : SingleThreadJsDispatcher {
        override val dispatcher: CoroutineDispatcher = coroutineDispatcher
        override fun close() {
            coroutineDispatcher.close()
            executor.shutdownNow()
        }
    }
}
