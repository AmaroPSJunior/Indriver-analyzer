package com.uberanalyzer

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

object LayoutId {
    const val AURORA = "aurora"
    const val COCKPIT = "cockpit"
    const val FLOW = "flow"
    val all = listOf(AURORA, COCKPIT, FLOW)

    fun normalize(raw: String?): String = when (raw?.lowercase()) {
        "classic", AURORA -> AURORA
        "driver", COCKPIT -> COCKPIT
        "queue", FLOW -> FLOW
        else -> AURORA
    }
}

object ThemeMode {
    fun isDark(mode: Int, systemDark: Boolean): Boolean = when (mode) {
        1 -> false
        2 -> true
        else -> systemDark
    }
}

/** Layout identity and brightness are resolved independently: each layout has a light and dark token set. */
object UiDesign {
    data class Palette(
        val background: Int, val surface: Int, val raisedSurface: Int, val accent: Int,
        val text: Int, val secondary: Int, val input: Int, val outline: Int,
        val success: Int, val warning: Int, val negative: Int, val radiusDp: Int
    )

    fun selectedId(context: Context): String {
        val prefs = context.getSharedPreferences("map_layout", Context.MODE_PRIVATE)
        val stored = prefs.getString("main_ui_layout", null)
        val resolved = LayoutId.normalize(stored)
        if (stored != resolved) prefs.edit().putString("main_ui_layout", resolved).apply()
        return resolved
    }

    fun palette(context: Context): Palette = paletteFor(context, selectedId(context))

    fun paletteFor(context: Context, rawId: String): Palette {
        val mode = context.getSharedPreferences("uber_analyzer_prefs", Context.MODE_PRIVATE).getInt("theme_mode", -1)
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return resolvePalette(rawId, ThemeMode.isDark(mode, systemDark))
    }

    /** New Settings follows the OS without touching the legacy app-theme preference. */
    fun settingsPaletteFor(context: Context, rawId: String): Palette {
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return resolvePalette(rawId, systemDark)
    }

    private fun resolvePalette(rawId: String, dark: Boolean): Palette {
        return when (LayoutId.normalize(rawId)) {
            LayoutId.COCKPIT -> if (dark) Palette(Color.rgb(9, 17, 20), Color.rgb(15, 29, 32), Color.rgb(22, 43, 45), Color.rgb(45, 212, 191), Color.rgb(236, 253, 250), Color.rgb(161, 194, 190), Color.rgb(20, 39, 42), Color.rgb(45, 86, 84), Color.rgb(74, 222, 128), Color.rgb(251, 191, 36), Color.rgb(248, 113, 113), 14) else Palette(Color.rgb(235, 245, 243), Color.WHITE, Color.rgb(220, 239, 234), Color.rgb(15, 118, 110), Color.rgb(12, 35, 34), Color.rgb(68, 101, 97), Color.rgb(226, 240, 237), Color.rgb(180, 210, 203), Color.rgb(21, 128, 61), Color.rgb(161, 98, 7), Color.rgb(185, 28, 28), 14)
            LayoutId.FLOW -> if (dark) Palette(Color.rgb(15, 19, 27), Color.rgb(24, 31, 43), Color.rgb(34, 43, 58), Color.rgb(96, 165, 250), Color.rgb(241, 245, 249), Color.rgb(166, 180, 199), Color.rgb(31, 40, 54), Color.rgb(59, 73, 94), Color.rgb(74, 222, 128), Color.rgb(251, 191, 36), Color.rgb(248, 113, 113), 10) else Palette(Color.rgb(244, 247, 251), Color.WHITE, Color.rgb(232, 239, 247), Color.rgb(29, 78, 137), Color.rgb(22, 36, 54), Color.rgb(92, 107, 124), Color.rgb(236, 241, 247), Color.rgb(208, 218, 230), Color.rgb(21, 128, 61), Color.rgb(161, 98, 7), Color.rgb(185, 28, 28), 10)
            else -> if (dark) Palette(Color.rgb(9, 17, 31), Color.rgb(18, 30, 49), Color.rgb(27, 43, 66), Color.rgb(56, 189, 248), Color.rgb(241, 245, 249), Color.rgb(163, 180, 199), Color.rgb(25, 40, 61), Color.rgb(52, 75, 103), Color.rgb(74, 222, 128), Color.rgb(251, 191, 36), Color.rgb(248, 113, 113), 18) else Palette(Color.rgb(238, 246, 251), Color.WHITE, Color.rgb(224, 238, 248), Color.rgb(3, 105, 161), Color.rgb(17, 36, 56), Color.rgb(76, 99, 120), Color.rgb(230, 239, 247), Color.rgb(190, 210, 226), Color.rgb(21, 128, 61), Color.rgb(161, 98, 7), Color.rgb(185, 28, 28), 16)
        }
    }

    fun rounded(context: Context, color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * context.resources.displayMetrics.density
        strokeColor?.let { setStroke((strokeDp * context.resources.displayMetrics.density).toInt(), it) }
    }

    /** Selector thumbnails preview the hierarchy and information density of each experience. */
    fun layoutPreview(context: Context, rawId: String, settingsPalette: Palette? = null): View {
        val id = LayoutId.normalize(rawId)
        val p = settingsPalette ?: paletteFor(context, id)
        val dp = { n: Int -> (n * context.resources.displayMetrics.density).toInt() }
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        fun block(value: String, fill: Int, height: Int, fg: Int = p.text) = TextView(context).apply {
            text = value; gravity = Gravity.CENTER; textSize = 9f; typeface = Typeface.DEFAULT_BOLD; setTextColor(fg)
            background = rounded(context, fill, maxOf(5, p.radiusDp / 2))
            layoutParams = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(3) }
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(9), dp(7), dp(9), dp(7))
            background = rounded(context, p.background, p.radiusDp, p.outline)
            layoutParams = LinearLayout.LayoutParams(-1, dp(158))
        }
        when (id) {
            LayoutId.COCKPIT -> {
                val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                head.addView(text("COCKPIT · ON", 9f, p.accent, true), LinearLayout.LayoutParams(0, dp(17), 1f))
                head.addView(text("Filtros · Ajustes", 8f, p.secondary))
                root.addView(head)
                val hero = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(5), dp(8), dp(5))
                    background = rounded(context, p.surface, 10, p.outline)
                }
                hero.addView(text("R$ 42,50", 24f, p.text, true))
                hero.addView(text("R$ 3,80/km   11,2 km   28 min", 9f, p.accent, true))
                hero.addView(text("Nota 9,1 · destino em direção à zona", 8f, p.secondary))
                root.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                root.addView(block("VALOR/KM     ENDEREÇO     MAPA DA ROTA", p.raisedSurface, 19))
                root.addView(text("ALTERNATIVAS", 8f, p.secondary, true))
                root.addView(block("R$ 31,00      8,1 km      Nota 8,2", p.surface, 18))
                root.addView(block("R$ 28,00      7,4 km      Nota 7,8", p.surface, 18))
            }
            LayoutId.FLOW -> {
                val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                head.addView(text("FLOW / FILA", 10f, p.text, true), LinearLayout.LayoutParams(0, dp(18), 1f))
                head.addView(text("Ordenar · Ajustes", 8f, p.accent, true))
                root.addView(head)
                val summary = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; background = rounded(context, p.surface, 8, p.outline); setPadding(dp(5), dp(3), dp(5), dp(3)) }
                listOf("3 corridas", "R$ 3,80/km", "R$ 42,50").forEach { summary.addView(text(it, 8f, p.text, true), LinearLayout.LayoutParams(0, dp(20), 1f)) }
                root.addView(summary)
                root.addView(block("ORDEM   VALOR   KM / MIN   NOTA", p.raisedSurface, 17, p.secondary))
                root.addView(block("01   R$ 42,50   11,2 / 28   9,1", p.surface, 20))
                root.addView(block("02   R$ 31,00     8,1 / 21   8,2", p.surface, 20))
                root.addView(block("03   R$ 28,00     7,4 / 18   7,8", p.surface, 20))
                root.addView(block("MAPA CONTEXTUAL · 3 ROTAS", p.raisedSurface, 22, p.accent))
            }
            else -> {
                val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                head.addView(text("AURORA", 10f, p.text, true), LinearLayout.LayoutParams(0, dp(18), 1f))
                head.addView(text("Endereço · Ajustes", 8f, p.accent, true))
                root.addView(head)
                root.addView(block("VALOR/KM     FILTRO DE ENDEREÇO", p.surface, 19, p.accent))
                root.addView(block("MAPA AO VIVO · ORIGEM → DESTINO", p.raisedSurface, 48, p.secondary))
                val tray = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(7), dp(3), dp(7), dp(3)); background = rounded(context, p.surface, 9, p.outline) }
                tray.addView(text("PRIORITÁRIA     R$ 42,50", 11f, p.accent, true))
                tray.addView(text("R$ 3,80/km · 11,2 km · Nota 9,1", 8f, p.secondary))
                root.addView(tray, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }
        }
        return root
    }

    fun applyWindow(activity: Activity, p: Palette = palette(activity)) {
         activity.window.statusBarColor = p.background; activity.window.navigationBarColor = p.background
        val light = Color.luminance(p.background) > .5f
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            var flags = activity.window.decorView.systemUiVisibility
            flags = if (light) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            activity.window.decorView.systemUiVisibility = flags
        }
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    }
}
