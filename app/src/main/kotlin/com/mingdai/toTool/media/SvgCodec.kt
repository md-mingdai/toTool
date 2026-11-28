package com.mingdai.toTool.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import com.caverock.androidsvg.SVG
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/** AndroidSVG 的轻量封装：读取固有尺寸，或按用户指定的像素尺寸渲染成位图。 */
internal object SvgCodec {
    fun probe(context: Context, uri: Uri): ImageProbeInfo? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val svg = SVG.getFromInputStream(input)
                val viewBox = svg.getDocumentViewBox()
                val width = if (svg.documentWidth > 0f) {
                    ceil(svg.documentWidth.toDouble()).toInt()
                } else {
                    ceil(viewBox?.width()?.toDouble() ?: 0.0).toInt()
                }
                val height = if (svg.documentHeight > 0f) {
                    ceil(svg.documentHeight.toDouble()).toInt()
                } else {
                    ceil(viewBox?.height()?.toDouble() ?: 0.0).toInt()
                }
                if (width > 0 && height > 0) ImageProbeInfo(width, height) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun render(
        context: Context,
        uri: Uri,
        width: Int,
        height: Int,
        canceled: AtomicBoolean,
    ): Bitmap? {
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return null
        if (canceled.get()) throw ConvertCanceledException()
        val svg = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                SVG.getFromInputStream(input)
            }
        } catch (e: Exception) {
            null
        } ?: return null
        if (canceled.get()) throw ConvertCanceledException()
        val intrinsicWidth = svg.documentWidth
        val intrinsicHeight = svg.documentHeight
        if (svg.getDocumentViewBox() == null && intrinsicWidth > 0f && intrinsicHeight > 0f) {
            svg.setDocumentViewBox(0f, 0f, intrinsicWidth, intrinsicHeight)
        }
        // AndroidSVG 会把根元素的 width/height 当成渲染视口，导致带显式尺寸的 SVG
        // 忽略 renderToPicture 的目标尺寸、只画在左上角。统一覆盖成用户选择的尺寸。
        svg.setDocumentWidth(width.toFloat())
        svg.setDocumentHeight(height.toFloat())
        val picture = try {
            svg.renderToPicture(width, height)
        } catch (e: Exception) {
            return null
        }
        if (canceled.get()) throw ConvertCanceledException()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawPicture(picture)
            return bitmap
        } catch (e: Exception) {
            bitmap.recycle()
            throw e
        }
    }
}
