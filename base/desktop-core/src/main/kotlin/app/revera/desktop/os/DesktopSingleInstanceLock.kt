/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Ensures only a single Revera Desktop process owns the user's data directory and browser profiles.
 * A second launch signals the running instance over loopback to bring its window to the front.
 */
class DesktopSingleInstanceLock private constructor(
    private val channel: FileChannel,
    private val fileLock: FileLock,
    private val portFile: File,
    private val serverSocket: ServerSocket,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val pendingRaise = AtomicBoolean(false)
    private val onRaiseRef = AtomicReference<(() -> Unit)?>(null)
    private val listenerThread = Thread({ acceptLoop() }, "revera-single-instance").apply {
        isDaemon = true
        start()
    }

    val loopbackPort: Int
        get() = serverSocket.localPort

    fun setOnRaise(callback: () -> Unit) {
        onRaiseRef.set(callback)
        if (pendingRaise.compareAndSet(true, false)) {
            callback()
        }
    }

    private fun acceptLoop() {
        while (!closed.get() && !serverSocket.isClosed) {
            val client = try {
                serverSocket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                continue
            }
            try {
                client.soTimeout = CLIENT_TIMEOUT_MS
                val line = client.getInputStream().bufferedReader(Charsets.UTF_8).readLine().orEmpty().trim()
                if (line == RAISE_COMMAND) {
                    val cb = onRaiseRef.get()
                    if (cb != null) {
                        cb()
                    } else {
                        pendingRaise.set(true)
                    }
                }
            } catch (_: IOException) {
                // Ignore transient probe disconnect.
            } finally {
                try {
                    client.close()
                } catch (_: IOException) {
                    // Best-effort cleanup.
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            serverSocket.close()
        } catch (_: IOException) {
            // Already closed.
        }
        listenerThread.interrupt()
        try {
            portFile.delete()
        } catch (_: SecurityException) {
            // Best-effort cleanup.
        }
        try {
            fileLock.release()
        } catch (_: IOException) {
            // Already released.
        }
        try {
            channel.close()
        } catch (_: IOException) {
            // Already closed.
        }
    }

    companion object {
        const val LOCK_FILE_NAME = "revera.instance.lock"
        const val PORT_FILE_NAME = "revera.instance.port"
        private const val RAISE_COMMAND = "RAISE"
        private const val CLIENT_TIMEOUT_MS = 1_500

        /**
         * Attempts to acquire the primary instance lock inside [dataDir].
         * Returns a live [DesktopSingleInstanceLock] if this process is the primary instance,
         * or `null` after notifying an already-running instance to raise its window.
         */
        fun acquireOrNotifyExisting(dataDir: File): DesktopSingleInstanceLock? {
            if (!dataDir.exists()) {
                dataDir.mkdirs()
            }
            val lockFile = File(dataDir, LOCK_FILE_NAME)
            val portFile = File(dataDir, PORT_FILE_NAME)

            val channel = try {
                FileChannel.open(
                    lockFile.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
            } catch (_: IOException) {
                return null
            }

            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (_: IOException) {
                null
            }

            if (lock == null) {
                try {
                    channel.close()
                } catch (_: IOException) {
                    // Ignore close error.
                }
                notifyExistingInstance(portFile)
                return null
            }

            val server = try {
                ServerSocket(0, 8, InetAddress.getLoopbackAddress()).apply {
                    reuseAddress = true
                    soTimeout = 500
                }
            } catch (_: IOException) {
                try {
                    lock.release()
                } catch (_: IOException) {
                    // Best-effort cleanup.
                }
                try {
                    channel.close()
                } catch (_: IOException) {
                    // Best-effort cleanup.
                }
                return null
            }

            try {
                AtomicFileStore.writeTextAtomically(portFile, server.localPort.toString())
            } catch (_: IOException) {
                // Instance still owns the lock even if port hint write fails.
            }

            return DesktopSingleInstanceLock(
                channel = channel,
                fileLock = lock,
                portFile = portFile,
                serverSocket = server,
            )
        }

        internal fun notifyExistingInstance(portFile: File): Boolean {
            val port = try {
                AtomicFileStore.readTextOrNull(portFile)?.trim()?.toIntOrNull()
            } catch (_: IOException) {
                null
            } ?: return false
            if (port !in 1..65535) return false

            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), CLIENT_TIMEOUT_MS)
                    socket.getOutputStream().write("$RAISE_COMMAND\n".toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().flush()
                }
                true
            } catch (_: IOException) {
                false
            }
        }
    }
}
