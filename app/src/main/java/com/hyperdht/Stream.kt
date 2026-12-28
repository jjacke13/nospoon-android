package com.hyperdht

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Encrypted read/write stream over an established connection.
 *
 * All native calls are routed to the libuv event loop thread via
 * [postToLoop]. libuv is NOT thread-safe — calling native functions
 * from any other thread corrupts the handle queue and crashes in uv_run.
 */
class Stream internal constructor(
    @Volatile private var handle: Long,
    private val dhtHandle: Long,
    private val connPtr: Long,
    private val postToLoop: (Runnable) -> Unit,
) {
    @Volatile private var closed = false
    @Volatile private var opened = false
    private val ready = CompletableDeferred<Unit>()

    // Eagerly created channel — no data loss before collection.
    private val dataChannel = Channel<ByteArray>(Channel.UNLIMITED)

    /** True when the SecretStream header exchange is complete. */
    val isOpen: Boolean get() = opened && !closed && handle != 0L

    /** Suspend until the stream is open (header exchange complete). */
    suspend fun awaitOpen() {
        ready.await()
        if (closed) throw IOException("Stream closed while waiting for open")
    }

    /** Incoming data as a Flow. Collect to receive stream data. */
    val data: Flow<ByteArray> = dataChannel.receiveAsFlow()

    /**
     * Write data to the encrypted stream. Thread-safe — posts to the
     * loop thread and suspends until the write completes.
     */
    suspend fun write(data: ByteArray): Int {
        check(!closed) { "Stream is closed" }
        return suspendCancellableCoroutine { cont ->
            postToLoop(Runnable {
                val rc = if (handle != 0L) Native.streamWrite(handle, data) else -1
                cont.resume(rc)
            })
        }
    }

    /**
     * Close the stream gracefully. Thread-safe — posts to the loop
     * thread (fire-and-forget, does not wait for close to complete).
     *
     * The dataChannel is NOT closed here — it stays open so that
     * in-flight data arriving on the libuv thread (via fireData)
     * is not silently dropped by trySend on a closed channel.
     * The channel is closed later by fireClose() when the native
     * on_close callback fires, guaranteeing correct ordering:
     * all data callbacks complete before the channel shuts down.
     */
    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        failPendingOpen()
        // Native close can free the pointer before this task runs.
        postToLoop(Runnable {
            val h = handle
            handle = 0L
            if (h != 0L) Native.streamClose(h)
        })
    }

    private fun failPendingOpen() {
        if (!ready.isCompleted) ready.completeExceptionally(IOException("Stream closed before open"))
    }

    // Called from JNI on the libuv thread
    internal fun fireOpen() {
        synchronized(this) {
            if (closed || opened) return
            opened = true
        }
        ready.complete(Unit)
    }

    internal fun fireData(bytes: ByteArray) {
        dataChannel.trySend(bytes)
    }

    internal fun fireClose() {
        synchronized(this) {
            closed = true
            handle = 0L
        }
        failPendingOpen()
        dataChannel.close()
        onCloseCallback?.invoke()
    }

    internal var onCloseCallback: (() -> Unit)? = null

    // prevent GC of callback objects passed to JNI
    @Suppress("unused")
    internal var _refs: Array<Any>? = null

    private fun setHandle(h: Long): Boolean = synchronized(this) {
        if (closed || h == 0L || handle != 0L) return false
        handle = h
        true
    }

    internal suspend fun awaitConnection(start: suspend (ConnectCallback) -> Unit): Stream {
        val result = CompletableDeferred<Stream>()
        try {
            start(ConnectCallback { error, h ->
                when {
                    error != 0 -> result.completeExceptionally(DhtException(error))
                    setHandle(h) -> result.complete(this)
                    else -> result.completeExceptionally(IOException("No live stream after connect"))
                }
            })
            val connected = result.await()
            currentCoroutineContext().ensureActive()
            return connected
        } catch (e: CancellationException) {
            // Cancellation can win before the callback or while success is queued.
            result.invokeOnCompletion { if (it == null) close() }
            throw e
        }
    }

    internal fun retainCallbacks(vararg refs: Any) { _refs = arrayOf(*refs) }

    companion object {
        /** Create a pending stream (handle set later by connectAndOpenStream). */
        internal fun createPending(dhtHandle: Long, postToLoop: (Runnable) -> Unit): Stream =
            Stream(0L, dhtHandle, 0L, postToLoop)

        /**
         * Open a stream synchronously from a valid connection pointer.
         * MUST be called during the connection callback — connPtr is
         * invalidated after the callback returns.
         */
        internal fun open(
            dhtHandle: Long, connPtr: Long, postToLoop: (Runnable) -> Unit,
        ): Stream {
            val stream = Stream(0L, dhtHandle, connPtr, postToLoop)

            val onOpen = Runnable { stream.fireOpen() }
            val onData = DataCallback { data -> stream.fireData(data) }
            val onClose = Runnable { stream.fireClose() }

            val handle = Native.streamOpen(dhtHandle, connPtr, onOpen, onData, onClose)
            check(stream.setHandle(handle)) { "Failed to open stream" }
            stream._refs = arrayOf(onOpen, onData, onClose)

            return stream
        }
    }
}
