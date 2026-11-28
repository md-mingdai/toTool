package com.mingdai.toTool.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * 用内置 FFmpeg 读写 ICO。
 *
 * 解码时从目录里挑最大的一张，交给 FFmpeg 转成 PNG 再读入 Bitmap；
 * 编码时输出 16–256 的多尺寸 PNG 条目，比项目内的保底实现支持更多
 * DIB/位深变体。没有 FFmpeg 时调用方会回退到 [IcoCodec]。
 */
internal object IcoFfmpeg {
    private val FILTERS = listOf("split", "scale", "pad")

    fun canUse(ffmpeg: File?, capabilities: FfmpegCapabilities?): Boolean {
        if (ffmpeg == null || !ffmpeg.exists() || !ffmpeg.canExecute()) return false
        val encoders = capabilities?.encoders
        if (encoders != null && "png" !in encoders) return false
        val filters = capabilities?.filters
        if (filters != null && !filters.containsAll(FILTERS)) return false
        return true
    }

    fun decodeLargest(
        context: Context,
        uri: Uri,
        ffmpeg: File,
        control: ConversionControl,
    ): Bitmap? {
        val index = IcoCodec.largestStreamIndex(context, uri) ?: return null
        val stamp = System.nanoTime()
        val dir = context.cacheDir
        val input = File(dir, "conv_ico_${stamp}.ico")
        val output = File(dir, "conv_ico_${stamp}.png")
        try {
            context.contentResolver.openInputStream(uri)?.use { source ->
                input.outputStream().use { sink -> source.copyTo(sink) }
            } ?: return null
            if (control.canceled) throw ConvertCanceledException()
            val command = listOf(
                ffmpeg.absolutePath,
                "-hide_banner",
                "-nostdin",
                "-y",
                "-i", input.absolutePath,
                "-map", "0:v:$index",
                "-frames:v", "1",
                "-c:v", "png",
                "-update", "1",
                output.absolutePath,
            )
            when (val result = runFfmpeg(command, control, null) {}) {
                ConvertResult.Success -> Unit
                ConvertResult.Canceled -> throw ConvertCanceledException()
                is ConvertResult.Failure -> return null
            }
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(output.absolutePath, options) ?: return null
            if (decoded.config == Bitmap.Config.ARGB_8888) return decoded
            val converted = decoded.copy(Bitmap.Config.ARGB_8888, false)
            if (converted !== decoded) decoded.recycle()
            return converted
        } catch (e: ConvertCanceledException) {
            throw e
        } catch (e: Exception) {
            return null
        } finally {
            input.delete()
            output.delete()
        }
    }

    fun encode(
        bitmap: Bitmap,
        ffmpeg: File,
        dir: File,
        output: File,
        control: ConversionControl,
    ) {
        val input = File(dir, "conv_ico_${System.nanoTime()}.png")
        try {
            input.outputStream().use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException("ICO 编码失败：无法写入临时 PNG")
                }
            }
            if (control.canceled) throw ConvertCanceledException()
            val sizes = IcoCodec.ICON_SIZES
            val split = sizes.indices.joinToString("") { "[s$it]" }
            val filter = buildString {
                append("[0:v]split=${sizes.size}$split;")
                sizes.forEachIndexed { index, size ->
                    append("[s$index]scale=$size:$size:force_original_aspect_ratio=decrease,")
                    append("pad=$size:$size:(ow-iw)/2:(oh-ih)/2:color=0x00000000,")
                    append("format=rgba[o$index]")
                    if (index != sizes.lastIndex) append(';')
                }
            }
            val command = mutableListOf(
                ffmpeg.absolutePath,
                "-hide_banner",
                "-nostdin",
                "-y",
                "-i", input.absolutePath,
                "-filter_complex", filter,
            )
            sizes.indices.forEach { command += listOf("-map", "[o$it]") }
            command += listOf("-c:v", "png", "-frames:v", "1", output.absolutePath)
            when (val result = runFfmpeg(command, control, null) {}) {
                ConvertResult.Success -> Unit
                ConvertResult.Canceled -> throw ConvertCanceledException()
                is ConvertResult.Failure -> throw ConvertException("ICO 编码失败。${result.message}")
            }
        } finally {
            input.delete()
        }
    }
}
