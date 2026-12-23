package io.github.z1812.hyperdock.xposed.hook.Sidebar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/** ＋入口的图标。纯代码绘制，避免给模块 APK 增资源/适配不同宿主资源。 */
internal object EditEntryArt {
    /** 透明底 + 白色加号：供 styleTileIcon 着色并配圆角底。 */
    fun plusGlyph(): Drawable {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = size * 0.12f
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }
        canvas.drawLine(size * 0.24f, size * 0.5f, size * 0.76f, size * 0.5f, paint)
        canvas.drawLine(size * 0.5f, size * 0.24f, size * 0.5f, size * 0.76f, paint)
        return BitmapDrawable(null, bitmap)
    }

    /** 左侧 dock 格子的＋：强调色圆底 + 白色加号，与宿主 +/− 徽标视觉接近。 */
    fun plusBadge(context: Context): Drawable {
        val density = context.resources.displayMetrics.density
        val size = (48f * density).toInt().coerceAtLeast(64)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF3982FA") }
        val r = size * 0.5f
        canvas.drawCircle(r, r, r, bg)
        val plus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = size * 0.11f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(size * 0.28f, r, size * 0.72f, r, plus)
        canvas.drawLine(r, size * 0.28f, r, size * 0.72f, plus)
        return BitmapDrawable(context.resources, bitmap)
    }
}
