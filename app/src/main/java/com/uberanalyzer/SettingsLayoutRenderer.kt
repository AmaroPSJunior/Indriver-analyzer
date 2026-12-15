package com.uberanalyzer

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

data class SettingsUiParts(
    val heading: View,
    val gains: View,
    val editGains: View,
    val decisionRules: View,
    val automation: View,
    val layoutChooser: View,
    val categoryColors: View,
    val ratingColors: View,
    val updater: View,
    val save: View,
    val back: () -> Unit
)

interface SettingsLayoutRenderer {
    fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts): View
}

object SettingsLayoutRenderers {
    fun forId(id: String): SettingsLayoutRenderer = when (LayoutId.normalize(id)) {
        LayoutId.COCKPIT -> CockpitSettings
        LayoutId.FLOW -> FlowSettings
        else -> AuroraSettings
    }
}

private enum class SettingsStyle { AURORA, COCKPIT, FLOW }
private object AuroraSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts) =
        renderSettings(context, p, parts, SettingsStyle.AURORA)
}
private object CockpitSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts) =
        renderSettings(context, p, parts, SettingsStyle.COCKPIT)
}
private object FlowSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts) =
        renderSettings(context, p, parts, SettingsStyle.FLOW)
}

private fun renderSettings(context: Context, p: UiDesign.Palette, parts: SettingsUiParts, style: SettingsStyle): View {
    val root = column(context).apply { setBackgroundColor(p.background) }
    val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(context, 8), dp(context, 4), dp(context, 12), dp(context, 4))
        setBackgroundColor(p.surface)
    }
    header.addView(Button(context).apply {
        text = "‹"; contentDescription = "Voltar"; minWidth = dp(context, 48); minHeight = dp(context, 48)
        background = UiDesign.rounded(context, p.surface, p.radiusDp)
        setTextColor(p.accent); textSize = 28f; setPadding(0, 0, 0, 0)
        setOnClickListener { parts.back() }
    }, LinearLayout.LayoutParams(dp(context, 48), -2))
    header.addView(label(context, p, "Ajustes", 21f, true), LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = dp(context, 8)
    })
    root.addView(header)

    val scroll = ScrollView(context).apply { isFillViewport = true; clipToPadding = false }
    val content = column(context).apply {
        val horizontal = dp(context, if (style == SettingsStyle.COCKPIT) 12 else 16)
        setPadding(horizontal, dp(context, 14), horizontal, dp(context, 18))
    }
    content.addView(parts.heading)

    val hero = shell(context, p, style, hero = true)
    hero.addView(label(context, p, "Metas de ganho", 20f, true))
    hero.addView(parts.gains)
    hero.addView(parts.editGains, LinearLayout.LayoutParams(-1, -2))
    hero.addView(parts.decisionRules)
    toggle(parts.editGains, parts.decisionRules, "Editar metas e alertas")
    content.addView(hero)
    divider(context, content, p, style)

    fun addSection(title: String, hint: String, body: View) {
        val section = shell(context, p, style)
        val control = Button(context).apply {
            setAllCaps(false); gravity = Gravity.CENTER_VERTICAL or Gravity.START
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(context, 48); minWidth = 0; setTextColor(p.text)
            background = UiDesign.rounded(context, if (style == SettingsStyle.FLOW) p.background else p.surface,
                if (style == SettingsStyle.FLOW) 0 else p.radiusDp)
            setPadding(dp(context, 4), dp(context, 2), dp(context, 4), dp(context, 2))
        }
        section.addView(control, LinearLayout.LayoutParams(-1, -2))
        section.addView(label(context, p, hint, 13f).apply {
            setTextColor(p.secondary); setPadding(dp(context, 4), 0, dp(context, 4), dp(context, 8))
        })
        section.addView(body)
        toggle(control, body, title)
        content.addView(section)
        divider(context, content, p, style)
    }
    addSection("Filtros e automações", "Filtros de valor e proteção de corridas", parts.automation)
    addSection("Aparência", "Escolha e compare a organização da tela", parts.layoutChooser)
    addSection("Cores e legendas", "Categorias e avaliações do passageiro", column(context).apply {
        addView(parts.categoryColors)
        addView(parts.ratingColors)
    })
    val updates = shell(context, p, style).apply { addView(parts.updater, LinearLayout.LayoutParams(-1, -2)) }
    content.addView(updates)
    if (style != SettingsStyle.COCKPIT) content.addView(parts.save)
    scroll.addView(content)
    root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    if (style == SettingsStyle.COCKPIT) root.addView(column(context).apply {
        setPadding(dp(context, 12), 0, dp(context, 12), 0)
        setBackgroundColor(p.surface)
        addView(parts.save)
    })
    return root
}

private fun toggle(control: View, body: View, title: String) {
    body.visibility = View.GONE
    fun state() {
        val open = body.visibility == View.VISIBLE
        (control as? Button)?.text = if (open) "$title  ▴" else "$title  ▾"
        control.contentDescription = if (open) "$title, expandido" else "$title, recolhido"
    }
    state()
    control.setOnClickListener {
        body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        state()
    }
}

private fun shell(context: Context, p: UiDesign.Palette, style: SettingsStyle, hero: Boolean = false) = column(context).apply {
    val pad = dp(context, when (style) {
        SettingsStyle.AURORA -> if (hero) 18 else 12
        SettingsStyle.COCKPIT -> if (hero) 14 else 8
        SettingsStyle.FLOW -> if (hero) 12 else 2
    })
    setPadding(pad, pad, pad, pad)
    val margin = if (style == SettingsStyle.FLOW) 4 else 10
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, margin) }
    background = when (style) {
        SettingsStyle.AURORA -> UiDesign.rounded(context, if (hero) p.raisedSurface else p.surface, p.radiusDp)
        SettingsStyle.COCKPIT -> UiDesign.rounded(context, p.surface, 8, p.outline)
        SettingsStyle.FLOW -> if (hero) UiDesign.rounded(context, p.raisedSurface, 2) else null
    }
}

private fun divider(context: Context, target: LinearLayout, p: UiDesign.Palette, style: SettingsStyle) {
    if (style == SettingsStyle.FLOW) target.addView(View(context).apply { setBackgroundColor(p.outline) },
        LinearLayout.LayoutParams(-1, dp(context, 1)))
}
private fun label(context: Context, p: UiDesign.Palette, value: String, size: Float, bold: Boolean = false) =
    TextView(context).apply {
        text = value; textSize = size; setTextColor(p.text)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
private fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
