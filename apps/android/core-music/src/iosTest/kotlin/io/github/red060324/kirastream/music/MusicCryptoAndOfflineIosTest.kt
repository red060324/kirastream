package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.port.createPlatformMusicCrypto
import io.github.red060324.kirastream.music.port.needsJniReanchorWorkaround
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.runBlocking
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUUID
import platform.Security.SecKeyCreateDecryptedData
import platform.Security.SecKeyCreateWithData
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPrivate
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeRSA
import platform.Security.kSecKeyAlgorithmRSAEncryptionPKCS1
import platform.posix.memcpy

/**
 * V-4.a, V-5.a, V-13.a (KMP iOS native simulator test suite):
 * - Cross-platform MD5 / AES-128/192/256 ECB/CBC / RSA (SPKI & PKCS#1) / zlib vectors
 * - Empty inputs, invalid AES key length, invalid PEM, corrupt/truncated zlib & >16MB bomb
 * - Real QuickJS CInterop active slot surviving validateScript + probeScript close
 * - MusicOfflineFilePort path traversal guards, empty write safety, atomic move, NSURLIsExcludedFromBackupKey
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class, BetaInteropApi::class)
class MusicCryptoAndOfflineIosTest {

    @Test
    fun musicCrypto_matchesCrossPlatformVectors_andHandlesBoundaryFailures() {
        val crypto = createPlatformMusicCrypto()

        // 1. MD5 (empty + sample)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", crypto.md5Hex(ByteArray(0)))
        assertEquals("72401747136827bced92f24479a089b9", crypto.md5Hex("kirastream-ios".encodeToByteArray()))

        // 2. AES ECB/CBC with 16/24/32-byte keys, empty/8/16/24-byte IVs, and empty plaintext
        val k16 = "0123456789abcdef".encodeToByteArray()
        val k24 = "0123456789abcdef01234567".encodeToByteArray()
        val k32 = "0123456789abcdef0123456789abcdef".encodeToByteArray()
        val iv8 = "12345678".encodeToByteArray()
        val iv16 = "abcdef0123456789".encodeToByteArray()
        val iv24 = "0123456789abcdef99999999".encodeToByteArray()
        val msg = "hello kirastream!".encodeToByteArray()

        assertEquals(
            "377222e061a924c591cd9c27ea163ed4",
            crypto.aesEncrypt(ByteArray(0), "aes-128-ecb", k16, ByteArray(0)).toHex(),
        )
        assertEquals(
            "48c40a5fd0dba59d7a04111752a42c087878eb080714a197cc1a305b0b3629c0",
            crypto.aesEncrypt(msg, "aes-128-ecb", k16, ByteArray(0)).toHex(),
        )
        assertEquals(
            "e83f52ea14466052b58230a1fccb4120cbfb034535db4ca6381825cdf45bbc16",
            crypto.aesEncrypt(msg, "aes-192-cbc", k24, iv8).toHex(),
        )
        assertEquals(
            "88b4cc6d51c9a632d6f493bd984456092f6235e689c196c853effc10565dfa1f",
            crypto.aesEncrypt(msg, "aes-256-cbc", k32, iv24).toHex(),
        )
        assertEquals(
            "6196d2f2d69adbd918908e4dea50c394",
            crypto.aesEncrypt(ByteArray(0), "aes-128-cbc", k16, iv16).toHex(),
        )
        assertFailsWith<IllegalArgumentException> {
            crypto.aesEncrypt(msg, "aes-128-cbc", ByteArray(10), iv16)
        }

        // 3. RSA PKCS#1 encryption for both SPKI (BEGIN PUBLIC KEY) & PKCS#1 (BEGIN RSA PUBLIC KEY), verified via SecKeyCreateDecryptedData
        val plainRsa = "kirastream-rsa-pkcs1-vector".encodeToByteArray()
        val cipherSpki = crypto.rsaEncrypt(plainRsa, TEST_RSA_SPKI_PEM)
        assertContentEquals(plainRsa, decryptWithTestPrivateKey(cipherSpki))

        val cipherPkcs1 = crypto.rsaEncrypt(plainRsa, TEST_RSA_PKCS1_PEM)
        assertContentEquals(plainRsa, decryptWithTestPrivateKey(cipherPkcs1))

        // Empty plaintext RSA must also succeed without pinned.addressOf(0) crash
        val cipherEmpty = crypto.rsaEncrypt(ByteArray(0), TEST_RSA_SPKI_PEM)
        assertContentEquals(ByteArray(0), decryptWithTestPrivateKey(cipherEmpty))

        // Invalid PEM must throw deterministically
        assertFailsWith<IllegalArgumentException> {
            crypto.rsaEncrypt(plainRsa, "-----BEGIN PUBLIC KEY-----\nNOT_VALID_ASN1\n-----END PUBLIC KEY-----")
        }

        // 4. Zlib empty, roundtrip, cross-platform vector, corrupt/truncated, and >16MB bomb
        assertContentEquals(ByteArray(0), crypto.zlibInflate(ByteArray(0)))
        val emptyDeflated = crypto.zlibDeflate(ByteArray(0))
        assertEquals("789c030000000001", emptyDeflated.toHex())
        assertContentEquals(ByteArray(0), crypto.zlibInflate(emptyDeflated))

        val sampleBytes = ("KiraStream iOS Native Zlib Vector 1234567890 ".repeat(8)).encodeToByteArray()
        val expectedZlib = Base64.decode("eJzzzixKDC4pSk3MVcj0D1bwSyzJLEtViMrJTFIIS00uyS9SMDQyNjE1M7ewNFDwHlVMrmIAMo9xsQ==")
        assertContentEquals(sampleBytes, crypto.zlibInflate(expectedZlib))
        assertContentEquals(sampleBytes, crypto.zlibInflate(crypto.zlibDeflate(sampleBytes)))

        // Corrupt / truncated streams throw deterministically without spinning
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(byteArrayOf(0x78, 0x9C.toByte(), 0x01, 0x02))
        }
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(byteArrayOf(0x00, 0x01, 0x02, 0x03))
        }

        // >16MB decompression bomb throws deterministically
        val bombCompressed = crypto.zlibDeflate(ByteArray(17 * 1024 * 1024))
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(bombCompressed)
        }
    }

    @Test
    fun quickJsCInterop_activeSlotSurvivesValidateAndProbeClose(): Unit = runBlocking {
        assertFalse(needsJniReanchorWorkaround, "iOS must not use JVM JNI re-anchor workaround")

        val mockEngine = MockEngine {
            respond(
                """{"url":"https://cdn.example.com/ios-quickjs-ok.mp3"}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val sandbox = QuickJsSandboxAdapter(httpClient = HttpClient(mockEngine))
        try {
            val script = """
                /*!
                 * @name IosQuickJsCheck
                 * @version 1.0.0
                 */
                const { EVENT_NAMES, on, send, request, utils } = globalThis.lx;
                on(EVENT_NAMES.request, ({ source, info }) => {
                    const hash = utils.crypto.md5(source + ":" + info.musicInfo.songmid);
                    return utils.zlib.deflate(utils.buffer.from(hash, "utf8"))
                        .then((zipped) => utils.zlib.inflate(zipped))
                        .then((unzippedBuf) => {
                            const unzipped = utils.buffer.bufToString(unzippedBuf, "utf8");
                            if (unzipped !== hash) {
                                throw new Error("zlib mismatch: " + unzipped + " != " + hash);
                            }
                            return new Promise((resolve, reject) => {
                                request("https://api.example.com/ios?h=" + hash, {}, (err, resp, body) => {
                                    if (err) reject(err);
                                    else resolve(body.url);
                                });
                            });
                        });
                });
                send(EVENT_NAMES.inited, {
                    sources: {
                        wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] }
                    }
                });
            """.trimIndent()

            val validation = sandbox.validateScript(script)
            val record = LxScriptRecord(
                id = "ios_qjs_1",
                metadata = validation.metadata,
                rawScript = script,
                supportedSources = validation.supportedSources,
                isActive = true,
            )
            val track = AudioTrack(
                key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ios_song_1"),
                title = "iOS Song",
                artist = "Artist",
                extra = mapOf("songmid" to "ios_song_1"),
            )

            // 1. Prime active slot
            val first = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/ios-quickjs-ok.mp3", first.url)

            // 2. Run ephemeral validateScript & probeScript (both close temporary QuickJs runtimes)
            sandbox.validateScript(script)
            val probeResults = sandbox.probeScript(record, listOf(track to AudioQuality.Q320K))
            assertEquals(1, probeResults.size)
            assertTrue(probeResults.first().reachable, "Probe result should be reachable: $probeResults")

            // 3. Active slot MUST still resolve cleanly without JNI re-anchor
            val second = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/ios-quickjs-ok.mp3", second.url)
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun musicOfflineFilePort_enforcesPathGuards_atomicMove_andExcludeFromBackup() {
        val tempRoot = "${NSTemporaryDirectory()}kira_ios_offline_${NSUUID().UUIDString}"
        val port = createPlatformMusicOfflineFilePort(tempRoot)
        try {
            // 1. Path traversal / separator guards
            assertFailsWith<IllegalArgumentException> { port.partLength("../evil.part") }
            assertFailsWith<IllegalArgumentException> { port.finalExists("a/b.mp3") }
            assertFailsWith<IllegalArgumentException> { port.absoluteFinalPath("a\\b.mp3") }
            assertFailsWith<IllegalArgumentException> { port.appendPart("../escape.part", byteArrayOf(1), 1) }

            // 2. Empty write safety + chunked append + atomic move
            port.ensureTracksDir()
            port.appendPart("track1.part", ByteArray(0), 0)
            assertEquals(0L, port.partLength("track1.part"))

            port.truncatePart("track1.part")
            val chunk1 = "hello-".encodeToByteArray()
            val chunk2 = "offline-ios".encodeToByteArray()
            port.appendPart("track1.part", chunk1, chunk1.size)
            port.appendPart("track1.part", chunk2, chunk2.size)
            assertEquals((chunk1.size + chunk2.size).toLong(), port.partLength("track1.part"))
            assertTrue(port.listPartFileNames().contains("track1.part"))

            assertTrue(port.atomicMovePartToFinal("track1.part", "track1.mp3"))
            assertFalse(port.listPartFileNames().contains("track1.part"))
            assertTrue(port.finalExists("track1.mp3"))
            assertEquals((chunk1.size + chunk2.size).toLong(), port.finalLength("track1.mp3"))

            // 3. Verify NSURLIsExcludedFromBackupKey == true on root and tracks directories
            assertTrue(isExcludedFromBackup(tempRoot), "Offline root dir must set NSURLIsExcludedFromBackupKey=true")
            assertTrue(isExcludedFromBackup("$tempRoot/tracks"), "Offline tracks dir must set NSURLIsExcludedFromBackupKey=true")

            port.deleteFinal("track1.mp3")
            assertFalse(port.finalExists("track1.mp3"))
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(tempRoot, error = null)
        }
    }

    private fun isExcludedFromBackup(path: String): Boolean = memScoped {
        val url = NSURL.fileURLWithPath(path)
        val outVal = alloc<ObjCObjectVar<Any?>>()
        val ok = url.getResourceValue(outVal.ptr, forKey = NSURLIsExcludedFromBackupKey, error = null)
        if (!ok) return false
        (outVal.value as? NSNumber)?.boolValue == true
    }

    private fun decryptWithTestPrivateKey(cipherBytes: ByteArray): ByteArray {
        val privDer = Base64.decode(TEST_RSA_PRIV_PKCS1_DER_B64)
        return memScoped {
            val keyData = privDer.usePinned { pinned ->
                CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), privDer.size.convert())
            } ?: error("Failed to create private key CFData")
            val attrs = CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                2,
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            ) ?: run {
                CFRelease(keyData)
                error("Failed to create key attributes")
            }
            var secKey: platform.Security.SecKeyRef? = null
            var cipherRef: CFDataRef? = null
            var plainRef: CFDataRef? = null
            val keyErr = alloc<CFErrorRefVar>()
            val decErr = alloc<CFErrorRefVar>()
            try {
                CFDictionarySetValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
                CFDictionarySetValue(attrs, kSecAttrKeyClass, kSecAttrKeyClassPrivate)
                secKey = SecKeyCreateWithData(keyData, attrs, keyErr.ptr)
                    ?: error("Failed to import test private key")
                cipherRef = cipherBytes.usePinned { pinned ->
                    CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), cipherBytes.size.convert())
                } ?: error("Failed to create cipher CFData")
                plainRef = SecKeyCreateDecryptedData(
                    secKey,
                    kSecKeyAlgorithmRSAEncryptionPKCS1,
                    cipherRef,
                    decErr.ptr,
                ) ?: error("RSA decryption failed")
                val len = CFDataGetLength(plainRef).toInt()
                if (len <= 0) return@memScoped ByteArray(0)
                val ptr: CPointer<UByteVar> = CFDataGetBytePtr(plainRef) ?: return@memScoped ByteArray(0)
                val out = ByteArray(len)
                out.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, len.convert()) }
                out
            } finally {
                if (keyErr.value != null) CFRelease(keyErr.value)
                if (decErr.value != null) CFRelease(decErr.value)
                if (plainRef != null) CFRelease(plainRef)
                if (cipherRef != null) CFRelease(cipherRef)
                if (secKey != null) CFRelease(secKey)
                CFRelease(attrs)
                CFRelease(keyData)
            }
        }
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        val chars = "0123456789abcdef"
        for (b in this@toHex) {
            val v = b.toInt() and 0xFF
            append(chars[v ushr 4])
            append(chars[v and 0x0F])
        }
    }

    private companion object {
        // Test-only ephemeral 2048-bit RSA keypair generated solely for unit-test encryption roundtrip verification.
        private const val TEST_RSA_SPKI_PEM = """
-----BEGIN PUBLIC KEY-----
MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEArWQC4T/BC5Fy/7CucMdD
jypDJZpCstZs5PRCm0igMfkWLijPrknPeNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlk
Erlgq9Q6ZNGCiHYdzAa21BopZeLSdZBvjDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pY
r+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQAUxINrTcS4LmBuDS0VgZz2Av8MjPjBCy
k7ACPRMvHxFVblBsq9lBpA2r0AjeIAxhfp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1
SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjD
YwIDAQAB
-----END PUBLIC KEY-----
"""
        private const val TEST_RSA_PKCS1_PEM = """
-----BEGIN RSA PUBLIC KEY-----
MIIBCgKCAQEArWQC4T/BC5Fy/7CucMdDjypDJZpCstZs5PRCm0igMfkWLijPrknP
eNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlkErlgq9Q6ZNGCiHYdzAa21BopZeLSdZBv
jDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pYr+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQ
AUxINrTcS4LmBuDS0VgZz2Av8MjPjBCyk7ACPRMvHxFVblBsq9lBpA2r0AjeIAxh
fp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz
3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjDYwIDAQAB
-----END RSA PUBLIC KEY-----
"""
        private const val TEST_RSA_PRIV_PKCS1_DER_B64 =
            "MIIEogIBAAKCAQEArWQC4T/BC5Fy/7CucMdDjypDJZpCstZs5PRCm0igMfkWLijPrknPeNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlkErlgq9Q6ZNGCiHYdzAa21BopZeLSdZBvjDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pYr+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQAUxINrTcS4LmBuDS0VgZz2Av8MjPjBCyk7ACPRMvHxFVblBsq9lBpA2r0AjeIAxhfp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjDYwIDAQABAoIBAE+RB2lKElI2qqj+8O274xq9cBa/VUAv+cSO+km76BdGkJEaFUOLh3OS9Z9dEjRpn3JIjvgSAJJX63kQ9iWAC7Yz71KqjylYoyfv2/iWVCu83aZtkdp1L1sLr4N8Db3PWxGJTDMEJkZPV14BtBBVGoGLirC00TTXzJAxJk7r5Khrm2XHd/I9snz4PwPTqXTdfJUOOuSak2ZH4XJ7o4+QAJWJtNKiiLc7qp/IfUSEtNRi/lxqlgkQrrj5J141tinl6JLD+BswUt1yLhbmwoqfKG6Tl+l+IMGnqKOPr6ZlYVDwVYfKu9g6aKXvd/ADHGX0bXiJ9YFHcXTRyND6vte2C2ECgYEA3zvkJ7PfX5lXZu1RnwHLKc0rokzNSQHOPiKkM5PpvS3Y8JmA6IlhCicLNNyK8rmacV5vBaJrywNWKwxfVbOUGVEK+zow5ifv11FbHoKkkpVTjMnLLF5/ktBgUvtdO2gxYcTDIBjN3Yq/qKovvpBgGcTLZxRrEP13GyZRvISLyZkCgYEAxtc86dEQdvNdh+O15nmD1OxxYXTiUopuUHE66USl00APVRZ58/dJsASgV5YWEHXDtu7k/R0gFl+1BfD6+uUuA+rY4Pv5flImuhp4kFj/B77mjvybyIu7nE4ZO7kaPlhL/OIYK5nSAFes8YHpGAr+MJJGHthgYHZlq96DSJ+dKlsCgYBbwchkMWEtcGAmpIGaNCiIBBddXOg8jAt0KtUHhlLbOc8kBlSgQGesvqOylLxgTL4Yv1IvJLXd+n8errU5CtljFpbG8QJMeDnzbTNg9R4kSlDPW9qxYB5cAF63fS6zTn6Ny0zREqD74R4qe9moILv/m45nzlK75xNgC34pWOoEcQKBgCv5ojEb2YZVIFRTWgFU0oEeoZyqGvuiPe9we1Tnp7zmp/1rcSExiYxyGXwFZ2/Qe65TezU3YcdQ91oPB5LBaMHZCIoJcA4t4P67p/pUlGKEJ71rxJA/xwg0hYQd1d3/7R5KaooKBNWqjkcDMiftFnZrgzKDLB1pUecG2QYQttONAoGAOtMRsi0G4AXDY5FvwP2XZ+SKbjbktJAjeuXcCx9YJf3YwIwxduU9ovHipxi1I+QeYC9Ihm1YlqWsx8SkeHnXGy5pTbVXK+UtZ/CEr69Q4bJdc+cbjotghE8Tme/GVndfOqZ66pCqKqHUOzEoLJcVlKMV8JU30i6JpRX5hnbFulo="
    }
}
