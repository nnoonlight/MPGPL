package io.github.nnoonlight.mpgpl

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Tiny hand-rolled design system: light/dark palette, cards, buttons. */
object Ui {
    class Palette(
        val bg: Int, val surface: Int, val text: Int, val sub: Int,
        val accent: Int, val onAccent: Int,
        val key: Int, val keyAlt: Int, val pressed: Int, val kbBg: Int
    )

    fun palette(ctx: Context): Palette {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        fun c(s: String) = Color.parseColor(s)
        return if (night) Palette(
            c("#101418"), c("#1B2026"), c("#E6E9EE"), c("#9BA3AD"),
            c("#8AB4F8"), c("#0B1B33"),
            c("#2E353D"), c("#232A31"), c("#46505B"), c("#171C21")
        ) else Palette(
            c("#F2F4F7"), c("#FFFFFF"), c("#1B1F24"), c("#5F6874"),
            c("#1A5FD6"), c("#FFFFFF"),
            c("#FFFFFF"), c("#CDD3DB"), c("#B8C0CA"), c("#E3E7EC")
        )
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun shape(ctx: Context, color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(ctx, radiusDp).toFloat()
    }

    fun pressable(ctx: Context, normal: Int, pressed: Int, radiusDp: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), shape(ctx, pressed, radiusDp))
        addState(intArrayOf(), shape(ctx, normal, radiusDp))
    }

    private fun darken(c: Int, f: Float) =
        Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

    /** Key with a soft bottom edge; sinks 2dp when pressed. */
    fun keyDrawable(ctx: Context, face: Int, pressed: Int, radiusDp: Int): StateListDrawable {
        fun layer(c: Int, down: Boolean) = LayerDrawable(
            arrayOf(shape(ctx, darken(c, 0.72f), radiusDp), shape(ctx, c, radiusDp))
        ).apply {
            if (down) setLayerInset(1, 0, dp(ctx, 2), 0, 0) else setLayerInset(1, 0, 0, 0, dp(ctx, 2))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), layer(pressed, true))
            addState(intArrayOf(), layer(face, false))
        }
    }

    fun dim(c: Int) = Color.argb(200, Color.red(c), Color.green(c), Color.blue(c))

    private fun lp(ctx: Context, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(ctx, top); bottomMargin = dp(ctx, bottom) }

    fun title(ctx: Context, p: Palette, main: String, sub: String) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(ctx, 4), 0, 0, dp(ctx, 16))
        addView(TextView(ctx).apply { text = main; textSize = 30f; setTypeface(typeface, Typeface.BOLD); setTextColor(p.text) })
        addView(TextView(ctx).apply { text = sub; textSize = 14f; setTextColor(p.sub) })
    }

    fun card(ctx: Context, p: Palette) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(ctx, p.surface, 18)
        setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 16))
        layoutParams = lp(ctx, bottom = 12)
    }

    fun heading(ctx: Context, p: Palette, s: String) = TextView(ctx).apply {
        text = s; textSize = 17f; setTypeface(typeface, Typeface.BOLD); setTextColor(p.text)
    }

    fun body(ctx: Context, p: Palette, s: String, mono: Boolean = false, selectable: Boolean = false) =
        TextView(ctx).apply {
            text = s; textSize = if (mono) 13f else 14f; setTextColor(p.sub)
            if (mono) typeface = Typeface.MONOSPACE
            setTextIsSelectable(selectable)
            layoutParams = lp(ctx, top = 6)
        }

    private fun button(ctx: Context, s: String, bg: Int, fg: Int, pressed: Int, onClick: () -> Unit) =
        Button(ctx).apply {
            text = s; isAllCaps = false; textSize = 15f; setTextColor(fg)
            stateListAnimator = null
            background = pressable(ctx, bg, pressed, 12)
            minHeight = dp(ctx, 48); minimumHeight = dp(ctx, 48)
            layoutParams = lp(ctx, top = 8)
            setOnClickListener { onClick() }
        }

    fun primary(ctx: Context, p: Palette, s: String, onClick: () -> Unit) =
        button(ctx, s, p.accent, p.onAccent, dim(p.accent), onClick)

    fun tonal(ctx: Context, p: Palette, s: String, onClick: () -> Unit) =
        button(ctx, s, p.keyAlt, p.text, p.pressed, onClick)
}
