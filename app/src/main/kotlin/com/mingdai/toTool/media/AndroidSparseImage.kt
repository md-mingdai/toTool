package com.mingdai.toTool.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 稀疏镜像（sparse image，`.simg`）编解码。
 *
 * 文件头 28 字节：magic 0xED26FF3A、版本 1.0、block 大小 4096、总块数、总 chunk 数；
 * chunk 头 12 字节：类型、保留、块数、跟随数据的字节数。
 * 支持 RAW（原始数据）、FILL（4 字节模式重复）、DONT_CARE（全零/跳过）和 CRC32（跳过）。
 */
internal object AndroidSparseImage {
    private const val MAGIC = 0xED26FF3A.toInt()
    private const val HEADER_BYTES = 28
    private const val CHUNK_HEADER_BYTES = 12
    private const val CHUNK_RAW = 0xCAC1
    private const val CHUNK_FILL = 0xCAC2
    private const val CHUNK_DONT_CARE = 0xCAC3
    private const val CHUNK_CRC32 = 0xCAC4
    private const val BLOCK_BYTES = 4096
    private const val MAX_CHUNK_BLOCKS = 1024 // 一次最多 4 MiB，兼顾内存和 chunk 数量

    fun looksSparse(file: File): Boolean {
        if (file.length() < HEADER_BYTES) return false
        return runCatching {
            RandomAccessFile(file, "r").use { input ->
                val buffer = ByteArray(4)
                input.readFully(buffer)
                looksSparse(buffer)
            }
        }.getOrDefault(false)
    }

    /** 头部 4 字节是否为稀疏镜像 magic（用于流式探测，不必读取整个文件）。 */
    fun looksSparse(header: ByteArray): Boolean =
        header.size >= 4 && ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == MAGIC

    /** 普通镜像 -> Android 稀疏镜像。返回 (sparse 文件大小, 原始大小)。 */
    fun toSparse(
        input: File,
        output: File,
        canceled: AtomicBoolean,
        onProgress: (Float?) -> Unit,
    ): Pair<Long, Long> {
        val inputSize = input.length()
        if (inputSize < 0L) throw ConvertException("无法读取输入文件大小。")
        val totalBlocksLong = (inputSize + BLOCK_BYTES - 1) / BLOCK_BYTES
        if (totalBlocksLong > Int.MAX_VALUE) throw ConvertException("文件太大，超出稀疏镜像格式上限。")
        val totalBlocks = totalBlocksLong.toInt()

        RandomAccessFile(output, "rw").use { out ->
            out.setLength(0L)
            out.write(makeHeader(totalBlocks, 0))

            val windowBytes = MAX_CHUNK_BLOCKS * BLOCK_BYTES
            val window = ByteArray(windowBytes)
            val rawPayload = ByteArray(windowBytes)
            var blockIndex = 0
            var chunkCount = 0

            input.inputStream().use { source ->
                while (blockIndex < totalBlocks) {
                    if (canceled.get()) throw ConvertCanceledException()
                    val blocksInWindow = minOf(MAX_CHUNK_BLOCKS, totalBlocks - blockIndex)
                    val want = blocksInWindow * BLOCK_BYTES
                    var read = 0
                    while (read < want) {
                        val n = source.read(window, read, want - read)
                        if (n < 0) break
                        read += n
                    }
                    if (read < want) Arrays.fill(window, read, want, 0)
                    if (read <= 0) break

                    var runZero = isZeroBlock(window, 0)
                    var runBlocks = 0
                    var rawBytes = 0
                    for (block in 0 until blocksInWindow) {
                        val zero = isZeroBlock(window, block * BLOCK_BYTES)
                        if (runBlocks > 0 && zero != runZero) {
                            writeChunk(out, runZero, rawPayload, rawBytes, runBlocks)
                            chunkCount++
                            runBlocks = 0
                            rawBytes = 0
                        }
                        runZero = zero
                        if (!zero) {
                            System.arraycopy(
                                window,
                                block * BLOCK_BYTES,
                                rawPayload,
                                rawBytes,
                                BLOCK_BYTES,
                            )
                            rawBytes += BLOCK_BYTES
                        }
                        runBlocks++
                        if (runBlocks == MAX_CHUNK_BLOCKS) {
                            writeChunk(out, runZero, rawPayload, rawBytes, runBlocks)
                            chunkCount++
                            runBlocks = 0
                            rawBytes = 0
                        }
                        blockIndex++
                        if (blockIndex % 256 == 0) {
                            onProgress(blockIndex.toFloat() / totalBlocks)
                        }
                    }
                    if (runBlocks > 0) {
                        writeChunk(out, runZero, rawPayload, rawBytes, runBlocks)
                        chunkCount++
                    }
                }
            }

            out.seek(0L)
            out.write(makeHeader(totalBlocks, chunkCount))
            out.fd.sync()
        }
        onProgress(1f)
        return output.length() to inputSize
    }

    /** Android 稀疏镜像 -> 普通镜像。返回还原后的字节数。 */
    fun toRaw(
        input: File,
        output: File,
        canceled: AtomicBoolean,
        onProgress: (Float?) -> Unit,
    ): Long {
        RandomAccessFile(input, "r").use { source ->
            if (source.length() < HEADER_BYTES) throw ConvertException("不是有效的稀疏镜像：文件太短。")
            val header = ByteArray(HEADER_BYTES)
            source.readFully(header)
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val magic = buffer.int
            buffer.short // major
            buffer.short // minor
            val fileHeaderBytes = buffer.short.toInt() and 0xFFFF
            val chunkHeaderBytes = buffer.short.toInt() and 0xFFFF
            val blockBytes = buffer.int
            val totalBlocks = buffer.int
            buffer.int // total_chunks
            buffer.int // checksum

            if (magic != MAGIC) throw ConvertException("不是有效的稀疏镜像（magic 不匹配）。")
            if (fileHeaderBytes < HEADER_BYTES) throw ConvertException("稀疏镜像头长度异常。")
            if (chunkHeaderBytes < CHUNK_HEADER_BYTES) throw ConvertException("稀疏镜像 chunk 头长度异常。")
            if (blockBytes !in 1..(1024 * 1024)) throw ConvertException("稀疏镜像 block 大小异常：$blockBytes。")
            if (totalBlocks <= 0) throw ConvertException("稀疏镜像块数为 0。")
            if (fileHeaderBytes > HEADER_BYTES) {
                source.seek(fileHeaderBytes.toLong())
            }

            var blocksDone = 0
            val fill = ByteArray(blockBytes)
            var lastReport = 0L
            RandomAccessFile(output, "rw").use { out ->
                out.setLength(0L)
                while (blocksDone < totalBlocks) {
                    if (canceled.get()) throw ConvertCanceledException()
                    val chunkHeader = ByteArray(chunkHeaderBytes)
                    try {
                        source.readFully(chunkHeader)
                    } catch (e: Exception) {
                        break
                    }
                    val chunk = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN)
                    val type = chunk.short.toInt() and 0xFFFF
                    chunk.short // reserved
                    val chunkBlocks = chunk.int
                    val payloadBytes = chunk.int
                    val blocks = chunkBlocks.coerceIn(0, totalBlocks - blocksDone)
                    when (type) {
                        CHUNK_RAW -> {
                            val expected = blocks.toLong() * blockBytes
                            copyLimited(source, out, expected, canceled, blockBytes)
                            // 有些工具会在 chunk 里补齐到 4 字节，跳过剩余部分。
                            val consumed = expected
                            if (payloadBytes > consumed) source.seek(source.filePointer + (payloadBytes - consumed))
                        }
                        CHUNK_FILL -> {
                            val value = ByteArray(4)
                            source.readFully(value)
                            for (i in fill.indices) fill[i] = value[i % 4]
                            var left = blocks.toLong() * blockBytes
                            while (left > 0L) {
                                if (canceled.get()) throw ConvertCanceledException()
                                val n = minOf(left, blockBytes.toLong()).toInt()
                                out.write(fill, 0, n)
                                left -= n
                            }
                            val extra = payloadBytes - 4L
                            if (extra > 0L) source.seek(source.filePointer + extra)
                        }
                        CHUNK_DONT_CARE -> {
                            out.seek(out.filePointer + blocks.toLong() * blockBytes)
                        }
                        CHUNK_CRC32 -> {
                            if (payloadBytes > 0) source.seek(source.filePointer + payloadBytes)
                        }
                        else -> {
                            if (payloadBytes > 0) source.seek(source.filePointer + payloadBytes)
                        }
                    }
                    blocksDone += blocks
                    val written = blocksDone.toLong() * blockBytes
                    if (written - lastReport >= 4L * 1024 * 1024) {
                        lastReport = written
                        onProgress(blocksDone.toFloat() / totalBlocks)
                    }
                }
                if (blocksDone < totalBlocks) {
                    throw ConvertException(
                        "稀疏镜像数据不完整：只还原了 $blocksDone / $totalBlocks 块。",
                    )
                }
                out.setLength(totalBlocks.toLong() * blockBytes)
                out.fd.sync()
            }
            onProgress(1f)
            return totalBlocks.toLong() * blockBytes
        }
    }

    private fun copyLimited(
        source: RandomAccessFile,
        out: RandomAccessFile,
        bytes: Long,
        canceled: AtomicBoolean,
        blockBytes: Int,
    ) {
        val buffer = ByteArray(minOf(bytes, blockBytes.toLong() * 64).toInt().coerceAtLeast(4096))
        var left = bytes
        while (left > 0L) {
            if (canceled.get()) throw ConvertCanceledException()
            val n = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw ConvertException("稀疏镜像数据提前结束。")
            out.write(buffer, 0, n)
            left -= n
        }
    }

    private fun makeHeader(totalBlocks: Int, totalChunks: Int): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(MAGIC)
            putShort(1)
            putShort(0)
            putShort(HEADER_BYTES.toShort())
            putShort(CHUNK_HEADER_BYTES.toShort())
            putInt(BLOCK_BYTES)
            putInt(totalBlocks)
            putInt(totalChunks)
            putInt(0)
        }.array()

    private fun writeChunk(
        out: RandomAccessFile,
        zero: Boolean,
        payload: ByteArray,
        payloadBytes: Int,
        blocks: Int,
    ) {
        val type = if (zero) CHUNK_DONT_CARE else CHUNK_RAW
        val header = ByteBuffer.allocate(CHUNK_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(type.toShort())
            putShort(0)
            putInt(blocks)
            putInt(if (zero) 0 else payloadBytes)
        }.array()
        out.write(header)
        if (!zero) out.write(payload, 0, payloadBytes)
    }

    private fun isZeroBlock(buffer: ByteArray, offset: Int): Boolean {
        for (i in offset until offset + BLOCK_BYTES) {
            if (buffer[i].toInt() != 0) return false
        }
        return true
    }
}
