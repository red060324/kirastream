package io.github.red060324.kirastream.desktop.shared.storage

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** A single writer per file. Publishing a snapshot never waits for serialization or disk I/O. */
internal class AtomicSnapshotWriter<T : Any>(
    private val path: Path,
    private val write: (Path, String) -> Unit,
    private val encode: (T) -> String,
) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val stateLock = Any()
    private val ioLock = Any()
    private var pending: T? = null
    private var scheduled = false
    private var closed = false

    fun submit(snapshot: T) {
        synchronized(stateLock) {
            if (closed) return
            pending = snapshot
            if (scheduled) return
            scheduled = true
            scope.launch { drain() }
        }
    }

    private fun drain() {
        synchronized(ioLock) {
            while (true) {
                val item = synchronized(stateLock) {
                    if (closed || pending == null) {
                        scheduled = false
                        return
                    }
                    takePending()
                }
                try {
                    write(path, encode(item))
                } catch (_: Exception) {
                    // Keep the newest snapshot for the next mutation or the final synchronous retry.
                    synchronized(stateLock) {
                        if (pending == null) {
                            pending = item
                            scheduled = false
                            return
                        }
                    }
                }
            }
        }
    }

    private fun takePending(): T = checkNotNull(pending).also { pending = null }

    /** Terminal flush. Shutdown takes ownership only after an in-flight write has completed. */
    override fun close() {
        synchronized(stateLock) { closed = true }
        scope.cancel()
        synchronized(ioLock) {
            val item = synchronized(stateLock) { pending } ?: return
            write(path, encode(item))
            synchronized(stateLock) { pending = null }
        }
    }
}

internal fun writeAtomicText(file: Path, value: String) {
    val dir = file.toAbsolutePath().parent
    Files.createDirectories(dir)
    val temp = Files.createTempFile(dir, file.fileName.toString(), ".tmp")
    try {
        Files.writeString(temp, value)
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}
