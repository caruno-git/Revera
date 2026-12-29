// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine.android

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Media3's view of a [CdnItem]: a progressive source whose reads become the Web Player's range
 * requests, one whole chunk at a time over the engine's [app.myspoti.engine.Http] (Chromium,
 * same stack as the API calls). Whole chunks are what MSE appends too (`ms_first_append_done_latency`),
 * and a segment is about 165 KB, so holding one in memory is cheap.
 *
 * The player reads it with FragmentedMp4Extractor: the init chunk carries a `sidx` with the 16
 * fragment offsets (audio-init), so seeks land exactly on a seektable segment start and open a
 * new range there, as the Web Player's resume at 60.3 s did (`bytes=991353-1156735`).
 */
@OptIn(UnstableApi::class)
internal class SegmentDataSource(private val items: (Uri) -> CdnItem?) : BaseDataSource(true) {
    private var item: CdnItem? = null
    private var spec: DataSpec? = null
    private var buffer = EMPTY_BYTES
    private var bufferAt = 0
    private var position = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        val it = items(dataSpec.uri) ?: throw IOException("unknown item ${dataSpec.uri}")
        item = it
        spec = dataSpec
        transferInitializing(dataSpec)
        position = dataSpec.position
        val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) position + dataSpec.length
            else if (it.length != C.LENGTH_UNSET.toLong()) it.length else Long.MAX_VALUE
        remaining = end - position
        load(it)
        transferStarted(dataSpec)
        return if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else remaining
    }

    private fun load(it: CdnItem) {
        try {
            if (position == 0L && it.mayPrefetch(position) && it.prefetchJob == null && it.prefixAt(position) == null) {
                // Let the foreground loader own a cold startup instead of racing itself.
                runBlocking { it.prefetch() }
            } else if (it.mayPrefetch(position) && it.prefixAt(position) == null) {
                // Do not inherit the entire deadline of a speculative combined fetch. A seek past
                // its range is never related to it, and a cold startup can fetch the small init alone.
                it.prefetchJob?.let { job ->
                    if (job.isActive) {
                        runBlocking { withTimeoutOrNull(PREFETCH_HANDOFF_MS) { job.join() } }
                    }
                }
            }
            it.prefixAt(position)?.let { bytes ->
                buffer = bytes
                bufferAt = position.toInt()
                return
            }
            val chunk = it.chunkAt(position)
            val last = if (remaining == Long.MAX_VALUE) chunk.last else minOf(chunk.last, position + remaining - 1)
            buffer = runBlocking { it.fetch(position..last) }
            bufferAt = 0
        } catch (e: InterruptedException) {
            throw InterruptedIOException("cdn fetch interrupted")
        }
        if (buffer.isEmpty()) throw IOException("empty CDN answer at $position")
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val it = item ?: throw IOException("not open")
        if (bufferAt >= buffer.size) {
            if (it.length != C.LENGTH_UNSET.toLong() && position >= it.length) return C.RESULT_END_OF_INPUT
            load(it)
        }
        val n = minOf(length.toLong(), (buffer.size - bufferAt).toLong(), remaining).toInt()
        System.arraycopy(buffer, bufferAt, target, offset, n)
        bufferAt += n
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        if (spec != null) {
            spec = null
            item = null
            buffer = EMPTY_BYTES
            transferEnded()
        }
    }

    class Factory(private val items: (Uri) -> CdnItem?) : DataSource.Factory {
        override fun createDataSource(): DataSource = SegmentDataSource(items)
    }

    private companion object {
        const val PREFETCH_HANDOFF_MS = 150L
        val EMPTY_BYTES = ByteArray(0)
    }
}
