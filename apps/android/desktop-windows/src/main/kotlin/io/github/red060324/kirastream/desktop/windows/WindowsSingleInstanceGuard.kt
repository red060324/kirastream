package io.github.red060324.kirastream.desktop.windows

import io.github.red060324.kirastream.desktop.shared.port.DesktopSingleInstancePort
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OS-level single-instance file lock (`FileChannel.tryLock()`) paired with an authenticated
 * `127.0.0.1:0` loopback wake-up channel (`app.lock.wake`).
 *
 * Guarantees:
 * - OS kernel automatically releases the lock on crash / `SIGKILL` / `TerminateProcess` (self-healing).
 * - Second instance fails to lock, reads `app.lock.wake`, sends constant-time authenticated `WAKE <token>`,
 *   causing the running primary instance to restore & focus its window (including from minimized tray state).
 * - Unauthorized wake connections are rejected without waking the window.
 */
class WindowsSingleInstanceGuard(
    private val lockFile: Path,
    private val wakeFile: Path,
) : DesktopSingleInstancePort {

    private val released = AtomicBoolean(false)
    private var lockChannel: FileChannel? = null
    private var fileLock: FileLock? = null
    private var wakeServer: ServerSocket? = null
    private var wakeThread: Thread? = null
    private var wakeToken: String = ""

    override fun tryAcquire(onWakeUp: () -> Unit): Boolean {
        val normLock = lockFile.toAbsolutePath().normalize()
        val normWake = wakeFile.toAbsolutePath().normalize()
        normLock.parent?.let { Files.createDirectories(it) }

        // On Windows, TerminateProcess (hard crash / Task Manager kill) signals process exit before
        // NTFS finishes releasing byte-range locks asynchronously. If the lock is busy AND no live
        // primary instance answers our authenticated wake probe, retry briefly to self-heal cleanly.
        val maxAttempts = 25
        for (attempt in 0 until maxAttempts) {
            val ch = try {
                FileChannel.open(
                    normLock,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.READ,
                )
            } catch (_: Throwable) {
                if (sendWakeSignalToExistingInstance(normWake)) {
                    return false
                }
                if (attempt + 1 < maxAttempts) {
                    Thread.sleep(80L)
                }
                continue
            }

            val acquiredLock = try {
                ch.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (_: Throwable) {
                null
            }

            if (acquiredLock != null) {
                lockChannel = ch
                fileLock = acquiredLock
                released.set(false)
                startWakeListener(normWake, onWakeUp)
                return true
            }

            runCatching { ch.close() }

            if (sendWakeSignalToExistingInstance(normWake)) {
                return false
            }

            if (attempt + 1 < maxAttempts) {
                Thread.sleep(80L)
            }
        }
        return false
    }

    fun isHoldingLock(): Boolean = fileLock?.isValid == true && !released.get()

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        runCatching { wakeServer?.close() }
        wakeServer = null
        runCatching { wakeThread?.join(1_000L) }
        wakeThread = null
        runCatching { Files.deleteIfExists(wakeFile.toAbsolutePath().normalize()) }
        runCatching { fileLock?.release() }
        fileLock = null
        runCatching { lockChannel?.close() }
        lockChannel = null
    }

    private fun startWakeListener(normWake: Path, onWakeUp: () -> Unit) {
        val tokenBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val token = tokenBytes.joinToString("") { "%02x".format(it) }
        wakeToken = token

        val server = ServerSocket()
        server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        wakeServer = server

        val payload = "${server.localPort}:$token\n"
        val tmp = normWake.resolveSibling("${normWake.fileName}.tmp")
        Files.writeString(tmp, payload, Charsets.UTF_8)
        try {
            Files.move(tmp, normWake, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Throwable) {
            runCatching { Files.move(tmp, normWake, StandardCopyOption.REPLACE_EXISTING) }
        }

        wakeThread = Thread(
            {
                while (!released.get() && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    try {
                        client.use { sock ->
                            sock.soTimeout = 1_500
                            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                            val line = reader.readLine()?.trim().orEmpty()
                            val expected = "WAKE $token"
                            val matched = MessageDigest.isEqual(
                                line.toByteArray(Charsets.UTF_8),
                                expected.toByteArray(Charsets.UTF_8),
                            )
                            val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                            if (matched) {
                                writer.write("OK\n")
                                writer.flush()
                                runCatching { onWakeUp() }
                            } else {
                                writer.write("DENIED\n")
                                writer.flush()
                            }
                        }
                    } catch (_: Throwable) {
                        // Ignore transient malformed probe
                    }
                }
            },
            "kira-windows-single-instance-wake",
        ).apply {
            isDaemon = true
            start()
        }
    }

    internal fun sendWakeSignalToExistingInstance(normWake: Path): Boolean {
        if (!Files.isRegularFile(normWake)) return false
        val raw = runCatching { Files.readString(normWake, Charsets.UTF_8).trim() }.getOrNull().orEmpty()
        val colon = raw.indexOf(':')
        if (colon <= 0) return false
        val port = raw.substring(0, colon).toIntOrNull() ?: return false
        val token = raw.substring(colon + 1).trim()
        if (port !in 1..65535 || token.isEmpty()) return false
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1_500)
                sock.soTimeout = 1_500
                val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                writer.write("WAKE $token\n")
                writer.flush()
                val reply = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()?.trim()
                reply == "OK"
            }
        }.getOrDefault(false)
    }
}
