package com.example.cryptokb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import java.io.File

/** Keyboard colour themes: follow the system, a preset, or three user-picked colours. */
object KbTheme {
    val names = arrayOf("System (wallpaper)", "Midnight", "AMOLED black", "Forest", "Rose", "Custom")
    const val CUSTOM = 5

    // background, keys, accent
    private val presets = arrayOf(
        arrayOf("#0F172A", "#1E293B", "#38BDF8"),
        arrayOf("#000000", "#161616", "#BB86FC"),
        arrayOf("#13201A", "#22352B", "#7BD88F"),
        arrayOf("#FCE7EF", "#FFFFFF", "#C2255C")
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun selected(ctx: Context) = prefs(ctx).getInt("kb_theme", 0).coerceIn(0, CUSTOM)

    fun select(ctx: Context, i: Int) =
        prefs(ctx).edit().putInt("kb_theme", i).remove("kb_keycolor").apply()

    fun keyColor(ctx: Context): String? = prefs(ctx).getString("kb_keycolor", null)

    fun setKeyColor(ctx: Context, hex: String) = prefs(ctx).edit().putString("kb_keycolor", hex).apply()

    fun image(ctx: Context) = File(ctx.filesDir, "kb_bg.jpg")

    /** Decodes the picked photo at high resolution, for cropping. */
    fun loadImage(ctx: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (long > 4096) d.setTargetSize(
                maxOf(1, info.size.width * 4096 / long), maxOf(1, info.size.height * 4096 / long))
        }

    fun saveImage(ctx: Context, bmp: Bitmap) {
        image(ctx).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    /** Centre-cropped, dimmed photo. Has no intrinsic size, so it never changes the keyboard's height. */
    fun background(ctx: Context): Drawable? {
        val bmp = BitmapFactory.decodeFile(image(ctx).path) ?: return null
        return object : Drawable() {
            private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            override fun draw(c: Canvas) {
                val b = bounds
                val s = maxOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
                val m = Matrix()
                m.setScale(s, s)
                m.postTranslate((b.width() - bmp.width * s) / 2f, (b.height() - bmp.height * s) / 2f)
                c.save(); c.clipRect(b)
                c.drawBitmap(bmp, m, paint)
                c.drawColor(0x55000000)
                c.restore()
            }
            override fun setAlpha(a: Int) {}
            override fun setColorFilter(f: ColorFilter?) {}
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = PixelFormat.OPAQUE
        }
    }

    /** Back to the original look: system colours, no photo, no custom colours. */
    fun reset(ctx: Context) {
        image(ctx).delete()
        prefs(ctx).edit().remove("kb_theme").remove("kb_keycolor")
            .remove("kb_bg").remove("kb_key").remove("kb_accent").apply()
    }

    fun custom(ctx: Context): Array<String> = arrayOf(
        prefs(ctx).getString("kb_bg", "#101418")!!,
        prefs(ctx).getString("kb_key", "#2A3038")!!,
        prefs(ctx).getString("kb_accent", "#FF9F43")!!
    )

    fun saveCustom(ctx: Context, bg: String, key: String, accent: String) = prefs(ctx).edit()
        .putString("kb_bg", bg).putString("kb_key", key).putString("kb_accent", accent)
        .putInt("kb_theme", CUSTOM).remove("kb_keycolor").apply()

    /** Changes whenever the keyboard needs to be redrawn. */
    fun signature(ctx: Context) = "${selected(ctx)}:${custom(ctx).joinToString()}:${keyColor(ctx)}:${image(ctx).lastModified()}"

    fun isLight(c: Int) = Color.luminance(c) > 0.18f

    private fun on(c: Int) = if (isLight(c)) Color.parseColor("#111418") else Color.WHITE

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    fun palette(ctx: Context): Ui.Palette {
        val i = selected(ctx)
        val override = keyColor(ctx)
        val photo = image(ctx).exists()
        val system = Ui.palette(ctx)
        if (i == 0 && override == null && !photo) return system
        val c = when (i) {
            0 -> null
            CUSTOM -> custom(ctx)
            else -> presets[i - 1]
        }
        val bg = if (c == null) system.kbBg else Color.parseColor(c[0])
        val key = Color.parseColor(override ?: c?.get(1) ?: String.format("#%06X", system.key and 0xFFFFFF))
        val accent = if (c == null) system.accent else Color.parseColor(c[2])
        val text = on(key)
        // Over a photo the keys are slightly see-through.
        fun face(col: Int) = if (photo) (col and 0x00FFFFFF) or (0xC8 shl 24) else col
        return Ui.Palette(
            bg = bg, surface = key, text = text, sub = mix(text, key, 0.3f),
            accent = accent, onAccent = on(accent),
            key = face(key), keyAlt = face(mix(key, text, 0.12f)),
            pressed = face(mix(key, text, 0.25f)), kbBg = bg
        )
    }
}
