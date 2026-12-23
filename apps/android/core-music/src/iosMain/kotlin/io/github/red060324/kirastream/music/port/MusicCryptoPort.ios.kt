package io.github.red060324.kirastream.music.port

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.newSingleThreadContext

private class UnsupportedIosMusicCryptoPort : MusicCryptoPort {
    override fun md5Hex(data: ByteArray): String =
        throw UnsupportedOperationException("MusicCryptoPort.md5Hex is not yet implemented on iOS")

    override fun aesEncrypt(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray =
        throw UnsupportedOperationException("MusicCryptoPort.aesEncrypt is not yet implemented on iOS")

    override fun rsaEncrypt(data: ByteArray, publicKeyPem: String): ByteArray =
        throw UnsupportedOperationException("MusicCryptoPort.rsaEncrypt is not yet implemented on iOS")

    override fun zlibInflate(data: ByteArray): ByteArray =
        throw UnsupportedOperationException("MusicCryptoPort.zlibInflate is not yet implemented on iOS")

    override fun zlibDeflate(data: ByteArray): ByteArray =
        throw UnsupportedOperationException("MusicCryptoPort.zlibDeflate is not yet implemented on iOS")
}

actual fun createPlatformMusicCrypto(): MusicCryptoPort = UnsupportedIosMusicCryptoPort()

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
