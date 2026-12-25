package io.github.red060324.kirastream.music.port

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext
import platform.CoreCrypto.CC_MD5
import platform.CoreCrypto.CC_MD5_DIGEST_LENGTH
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCBlockSizeAES128
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFErrorCopyDescription
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringGetCStringPtr
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecKeyCreateEncryptedData
import platform.Security.SecKeyCreateWithData
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeRSA
import platform.Security.kSecKeyAlgorithmRSAEncryptionPKCS1
import platform.posix.memcpy
import platform.posix.size_tVar
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit_
import platform.zlib.z_stream

@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class)
private class IosMusicCryptoPort : MusicCryptoPort {

    override fun md5Hex(data: ByteArray): String {
        if (data.isEmpty()) return EMPTY_MD5_HEX
        val digest = ByteArray(CC_MD5_DIGEST_LENGTH)
        data.usePinned { inputPinned ->
            digest.usePinned { outPinned ->
                CC_MD5(
                    inputPinned.addressOf(0),
                    data.size.convert(),
                    outPinned.addressOf(0).reinterpret(),
                )
            }
        }
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    override fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray {
        require(key.size == 16 || key.size == 24 || key.size == 32) {
            "Invalid AES key length: ${key.size} (expected 16, 24, or 32 bytes)"
        }
        val isEcb = mode.lowercase().contains("ecb")
        val options = if (isEcb) {
            kCCOptionPKCS7Padding or kCCOptionECBMode
        } else {
            kCCOptionPKCS7Padding
        }
        val effectiveIv: ByteArray? = if (isEcb) {
            null
        } else if (iv.size == 16) {
            iv
        } else {
            ByteArray(16).also { out ->
                if (iv.isNotEmpty()) {
                    iv.copyInto(out, 0, 0, minOf(iv.size, 16))
                }
            }
        }

        val outBuf = ByteArray(data.size + kCCBlockSizeAES128.toInt() + 16)
        return memScoped {
            val outMoved = alloc<size_tVar>()
            key.usePinned { keyPinned ->
                outBuf.usePinned { outPinned ->
                    val status = if (effectiveIv != null) {
                        effectiveIv.usePinned { ivPinned ->
                            if (data.isEmpty()) {
                                CCCrypt(
                                    kCCEncrypt,
                                    kCCAlgorithmAES,
                                    options,
                                    keyPinned.addressOf(0),
                                    key.size.convert(),
                                    ivPinned.addressOf(0),
                                    null,
                                    0u,
                                    outPinned.addressOf(0),
                                    outBuf.size.convert(),
                                    outMoved.ptr,
                                )
                            } else {
                                data.usePinned { dataPinned ->
                                    CCCrypt(
                                        kCCEncrypt,
                                        kCCAlgorithmAES,
                                        options,
                                        keyPinned.addressOf(0),
                                        key.size.convert(),
                                        ivPinned.addressOf(0),
                                        dataPinned.addressOf(0),
                                        data.size.convert(),
                                        outPinned.addressOf(0),
                                        outBuf.size.convert(),
                                        outMoved.ptr,
                                    )
                                }
                            }
                        }
                    } else {
                        if (data.isEmpty()) {
                            CCCrypt(
                                kCCEncrypt,
                                kCCAlgorithmAES,
                                options,
                                keyPinned.addressOf(0),
                                key.size.convert(),
                                null,
                                null,
                                0u,
                                outPinned.addressOf(0),
                                outBuf.size.convert(),
                                outMoved.ptr,
                            )
                        } else {
                            data.usePinned { dataPinned ->
                                CCCrypt(
                                    kCCEncrypt,
                                    kCCAlgorithmAES,
                                    options,
                                    keyPinned.addressOf(0),
                                    key.size.convert(),
                                    null,
                                    dataPinned.addressOf(0),
                                    data.size.convert(),
                                    outPinned.addressOf(0),
                                    outBuf.size.convert(),
                                    outMoved.ptr,
                                )
                            }
                        }
                    }
                    check(status == kCCSuccess) { "AES encryption failed with CommonCrypto status $status" }
                    outBuf.copyOf(outMoved.value.toInt())
                }
            }
        }
    }

    override fun rsaEncrypt(data: ByteArray, publicKeyPem: String): ByteArray {
        val cleaned = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("-----BEGIN RSA PUBLIC KEY-----", "")
            .replace("-----END RSA PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        require(cleaned.isNotEmpty()) { "RSA public key PEM is empty" }

        val rawDer = try {
            Base64.decode(cleaned)
        } catch (e: Throwable) {
            throw IllegalArgumentException("Invalid Base64 in RSA public key PEM", e)
        }
        val pkcs1Der = extractPkcs1PublicKeyDer(rawDer)

        return memScoped {
            val keyDataRef = createCfData(pkcs1Der)
                ?: error("Failed to allocate CFData for RSA public key")
            val attrs = CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                2,
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            ) ?: run {
                CFRelease(keyDataRef)
                error("Failed to allocate CFDictionary for RSA key attributes")
            }
            var secKey: platform.Security.SecKeyRef? = null
            var plainDataRef: CFDataRef? = null
            var cipherDataRef: CFDataRef? = null
            val keyErr = alloc<CFErrorRefVar>()
            val encErr = alloc<CFErrorRefVar>()
            try {
                CFDictionarySetValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
                CFDictionarySetValue(attrs, kSecAttrKeyClass, kSecAttrKeyClassPublic)

                secKey = SecKeyCreateWithData(keyDataRef, attrs, keyErr.ptr)
                if (secKey == null) {
                    val desc = cfErrorDescription(keyErr.value)
                    throw IllegalArgumentException("Invalid RSA public key: $desc")
                }

                plainDataRef = createCfData(data)
                    ?: error("Failed to allocate CFData for RSA plaintext")
                cipherDataRef = SecKeyCreateEncryptedData(
                    secKey,
                    kSecKeyAlgorithmRSAEncryptionPKCS1,
                    plainDataRef,
                    encErr.ptr,
                )
                if (cipherDataRef == null) {
                    val desc = cfErrorDescription(encErr.value)
                    throw IllegalStateException("RSA encryption failed: $desc")
                }
                cfDataToByteArray(cipherDataRef)
            } finally {
                if (keyErr.value != null) CFRelease(keyErr.value)
                if (encErr.value != null) CFRelease(encErr.value)
                if (cipherDataRef != null) CFRelease(cipherDataRef)
                if (plainDataRef != null) CFRelease(plainDataRef)
                if (secKey != null) CFRelease(secKey)
                CFRelease(attrs)
                CFRelease(keyDataRef)
            }
        }
    }

    override fun zlibInflate(data: ByteArray): ByteArray {
        if (data.isEmpty()) return ByteArray(0)
        return memScoped {
            val strm = alloc<z_stream>()
            val initRc = inflateInit_(strm.ptr, ZLIB_VERSION, sizeOf<z_stream>().toInt())
            check(initRc == Z_OK) { "zlib inflateInit_ failed with status $initRc" }
            try {
                val outChunks = mutableListOf<ByteArray>()
                var totalOut = 0
                val chunk = ByteArray(ZLIB_CHUNK_SIZE)
                data.usePinned { inPinned ->
                    strm.next_in = inPinned.addressOf(0).reinterpret()
                    strm.avail_in = data.size.convert()
                    chunk.usePinned { outPinned ->
                        while (true) {
                            strm.next_out = outPinned.addressOf(0).reinterpret()
                            strm.avail_out = ZLIB_CHUNK_SIZE.convert()
                            val beforeIn = strm.avail_in
                            val rc = inflate(strm.ptr, Z_NO_FLUSH)
                            val produced = ZLIB_CHUNK_SIZE - strm.avail_out.toInt()
                            if (produced > 0) {
                                totalOut += produced
                                if (totalOut > MAX_ZLIB_INFLATE_BYTES) {
                                    throw IllegalArgumentException(
                                        "zlib inflate output exceeds safety cap ($MAX_ZLIB_INFLATE_BYTES bytes)",
                                    )
                                }
                                outChunks.add(chunk.copyOf(produced))
                            }
                            when (rc) {
                                Z_STREAM_END -> break
                                Z_OK -> {
                                    if (produced == 0 && strm.avail_in == beforeIn) {
                                        throw IllegalArgumentException("zlib inflate stalled on truncated input")
                                    }
                                }
                                Z_BUF_ERROR -> {
                                    throw IllegalArgumentException("zlib inflate encountered truncated or invalid buffer")
                                }
                                else -> {
                                    throw IllegalArgumentException("zlib inflate failed with status $rc")
                                }
                            }
                        }
                    }
                }
                concatChunks(outChunks, totalOut)
            } finally {
                inflateEnd(strm.ptr)
            }
        }
    }

    override fun zlibDeflate(data: ByteArray): ByteArray {
        return memScoped {
            val strm = alloc<z_stream>()
            val initRc = deflateInit_(
                strm.ptr,
                Z_DEFAULT_COMPRESSION,
                ZLIB_VERSION,
                sizeOf<z_stream>().toInt(),
            )
            check(initRc == Z_OK) { "zlib deflateInit_ failed with status $initRc" }
            try {
                val outChunks = mutableListOf<ByteArray>()
                var totalOut = 0
                val chunk = ByteArray(ZLIB_CHUNK_SIZE)

                fun drainDeflate() {
                    chunk.usePinned { outPinned ->
                        while (true) {
                            strm.next_out = outPinned.addressOf(0).reinterpret()
                            strm.avail_out = ZLIB_CHUNK_SIZE.convert()
                            val rc = deflate(strm.ptr, Z_FINISH)
                            val produced = ZLIB_CHUNK_SIZE - strm.avail_out.toInt()
                            if (produced > 0) {
                                totalOut += produced
                                outChunks.add(chunk.copyOf(produced))
                            }
                            when (rc) {
                                Z_STREAM_END -> break
                                Z_OK, Z_BUF_ERROR -> {
                                    if (produced == 0 && strm.avail_in == 0u) {
                                        throw IllegalStateException("zlib deflate stalled without finishing")
                                    }
                                }
                                else -> throw IllegalStateException("zlib deflate failed with status $rc")
                            }
                        }
                    }
                }

                if (data.isEmpty()) {
                    strm.next_in = null
                    strm.avail_in = 0u
                    drainDeflate()
                } else {
                    data.usePinned { inPinned ->
                        strm.next_in = inPinned.addressOf(0).reinterpret()
                        strm.avail_in = data.size.convert()
                        drainDeflate()
                    }
                }
                concatChunks(outChunks, totalOut)
            } finally {
                deflateEnd(strm.ptr)
            }
        }
    }

    private fun createCfData(bytes: ByteArray): CFDataRef? {
        if (bytes.isEmpty()) {
            return CFDataCreate(kCFAllocatorDefault, null, 0)
        }
        return bytes.usePinned { pinned ->
            CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), bytes.size.convert())
        }
    }

    private fun cfDataToByteArray(ref: CFDataRef): ByteArray {
        val len = CFDataGetLength(ref).toInt()
        if (len <= 0) return ByteArray(0)
        val ptr: CPointer<UByteVar> = CFDataGetBytePtr(ref) ?: return ByteArray(0)
        val result = ByteArray(len)
        result.usePinned { pinned ->
            memcpy(pinned.addressOf(0), ptr, len.convert())
        }
        return result
    }

    private fun cfErrorDescription(err: platform.CoreFoundation.CFErrorRef?): String {
        if (err == null) return "unknown Security error"
        val cfStr = CFErrorCopyDescription(err) ?: return "unknown Security error"
        return try {
            CFStringGetCStringPtr(cfStr, kCFStringEncodingUTF8)?.toString() ?: "Security error"
        } finally {
            CFRelease(cfStr)
        }
    }

    private fun concatChunks(chunks: List<ByteArray>, totalLen: Int): ByteArray {
        if (totalLen <= 0) return ByteArray(0)
        val result = ByteArray(totalLen)
        var offset = 0
        for (c in chunks) {
            c.copyInto(result, offset)
            offset += c.size
        }
        return result
    }

    private companion object {
        private const val HEX_CHARS = "0123456789abcdef"
        private const val EMPTY_MD5_HEX = "d41d8cd98f00b204e9800998ecf8427e"
        private const val ZLIB_CHUNK_SIZE = 4096
        private const val MAX_ZLIB_INFLATE_BYTES = 16 * 1024 * 1024

        // OID 1.2.840.113549.1.1.1 (rsaEncryption) DER TLV
        private val RSA_OID_DER = byteArrayOf(
            0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01,
        )

        /**
         * Accepts both X.509 SubjectPublicKeyInfo (`BEGIN PUBLIC KEY`) and raw PKCS#1 (`BEGIN RSA PUBLIC KEY`)
         * DER encodings, parsing short and multi-byte DER lengths (0x81/0x82/0x83) safely.
         */
        fun extractPkcs1PublicKeyDer(der: ByteArray): ByteArray {
            val outer = readDerTlv(der, 0)
            require(outer.tag == 0x30 && outer.nextOffset == der.size) {
                "RSA public key DER must be a single valid ASN.1 SEQUENCE"
            }
            val firstChild = readDerTlv(der, outer.valueStart)
            // PKCS#1 RSAPublicKey starts directly with INTEGER (modulus, tag 0x02)
            if (firstChild.tag == 0x02) {
                return der
            }
            // X.509 SubjectPublicKeyInfo starts with AlgorithmIdentifier SEQUENCE (tag 0x30)
            require(firstChild.tag == 0x30) {
                "Unsupported ASN.1 structure inside RSA public key (tag 0x${firstChild.tag.toString(16)})"
            }
            require(containsSubsequence(der, firstChild.valueStart, firstChild.valueEnd, RSA_OID_DER)) {
                "SPKI AlgorithmIdentifier is not rsaEncryption OID (1.2.840.113549.1.1.1)"
            }
            val bitString = readDerTlv(der, firstChild.nextOffset)
            require(bitString.tag == 0x03 && bitString.valueLength >= 2) {
                "SPKI missing BIT STRING payload"
            }
            require(der[bitString.valueStart] == 0x00.toByte()) {
                "SPKI BIT STRING must have 0 unused bits"
            }
            val innerStart = bitString.valueStart + 1
            val inner = der.copyOfRange(innerStart, bitString.valueEnd)
            val innerSeq = readDerTlv(inner, 0)
            require(innerSeq.tag == 0x30 && innerSeq.nextOffset == inner.size) {
                "Extracted PKCS#1 payload is not a valid ASN.1 SEQUENCE"
            }
            return inner
        }

        private data class DerTlv(
            val tag: Int,
            val valueStart: Int,
            val valueLength: Int,
        ) {
            val valueEnd: Int get() = valueStart + valueLength
            val nextOffset: Int get() = valueEnd
        }

        private fun readDerTlv(buf: ByteArray, offset: Int): DerTlv {
            require(offset + 2 <= buf.size) { "Truncated ASN.1 DER TLV header at $offset" }
            val tag = buf[offset].toInt() and 0xFF
            val lenByte = buf[offset + 1].toInt() and 0xFF
            var pos = offset + 2
            val length = if ((lenByte and 0x80) == 0) {
                lenByte
            } else {
                val numBytes = lenByte and 0x7F
                require(numBytes in 1..3 && pos + numBytes <= buf.size) {
                    "Unsupported or truncated ASN.1 DER length encoding (0x${lenByte.toString(16)})"
                }
                var acc = 0
                for (i in 0 until numBytes) {
                    acc = (acc shl 8) or (buf[pos + i].toInt() and 0xFF)
                }
                pos += numBytes
                acc
            }
            require(length >= 0 && pos + length <= buf.size) {
                "ASN.1 DER value length $length exceeds buffer bounds (${buf.size - pos})"
            }
            return DerTlv(tag = tag, valueStart = pos, valueLength = length)
        }

        private fun containsSubsequence(
            buf: ByteArray,
            start: Int,
            end: Int,
            needle: ByteArray,
        ): Boolean {
            if (needle.isEmpty() || end - start < needle.size) return false
            outer@ for (i in start..(end - needle.size)) {
                for (j in needle.indices) {
                    if (buf[i + j] != needle[j]) continue@outer
                }
                return true
            }
            return false
        }
    }
}

actual fun createPlatformMusicCrypto(): MusicCryptoPort = IosMusicCryptoPort()

internal actual val needsJniReanchorWorkaround: Boolean = false

@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
actual fun createSingleThreadJsDispatcher(name: String): SingleThreadJsDispatcher {
    val ctx = newSingleThreadContext(name)
    return object : SingleThreadJsDispatcher {
        override val dispatcher: CoroutineDispatcher = ctx
        override fun close() {
            ctx.close()
        }
    }
}
