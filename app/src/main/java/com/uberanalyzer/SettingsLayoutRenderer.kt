package com.uberanalyzer

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

enum class SettingsPage(val heading: String) {
    HOME("Ajustes"), GOALS("Metas e alertas"), AUTOMATION("Filtros e automações"),
    DIRECTION("Filtro Endereço"), APPEARANCE("Aparência"), LEGENDS("Cores e legendas")
}

data class SettingsUiParts(
    val heading: View,
    val gains: View,
    val editGains: View,
    val decisionRules: View,
    val automation: View,
    val directionFilter: View,
    val layoutChooser: View,
    val categoryColors: View,
    val ratingColors: View,
    val updater: () -> Unit,
    val save: View,
    val layoutLabel: String,
    val dirty: () -> Boolean,
    val exit: () -> Unit
)

interface SettingsLayoutRenderer {
    fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts, initialPage: SettingsPage): SettingsScreen
}

object SettingsLayoutRenderers {
    fun forId(id: String): SettingsLayoutRenderer = when (LayoutId.normalize(id)) {
        LayoutId.COCKPIT -> CockpitSettings
        LayoutId.FLOW -> FlowSettings
        else -> AuroraSettings
    }
}

internal enum class SettingsStyle { AURORA, COCKPIT, FLOW }
private object AuroraSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts, initialPage: SettingsPage) =
        SettingsScreen(context, p, parts, SettingsStyle.AURORA, initialPage)
}
private object CockpitSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts, initialPage: SettingsPage) =
        SettingsScreen(context, p, parts, SettingsStyle.COCKPIT, initialPage)
}
private object FlowSettings : SettingsLayoutRenderer {
    override fun render(context: Context, p: UiDesign.Palette, parts: SettingsUiParts, initialPage: SettingsPage) =
        SettingsScreen(context, p, parts, SettingsStyle.FLOW, initialPage)
}

class SettingsScreen internal constructor(
    private val context: Context, private val p: UiDesign.Palette, private val parts: SettingsUiParts,
    private val style: SettingsStyle, initialPage: SettingsPage
) {
    val view = column(context).apply { setBackgroundColor(p.background) }
    private val headerTitle = label(context, p, "Ajustes", 21f, true)
    private val footer = column(context).apply {
        setPadding(dp(context, 12), 0, dp(context, 12), 0)
        setBackgroundColor(if (style == SettingsStyle.COCKPIT) p.surface else p.background)
    }
    private val scroll = ScrollView(context).apply { isFillViewport = true; clipToPadding = false }
    private val content = column(context).apply {
        val horizontal = dp(context, if (style == SettingsStyle.COCKPIT) 12 else 16)
        setPadding(horizontal, dp(context, 14), horizontal, dp(context, 18))
    }
    var screen: SettingsPage = initialPage
        private set

    init {
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 8), dp(context, 4), dp(context, 12), dp(context, 4))
            setBackgroundColor(p.surface)
        }
        header.addView(Button(context).apply {
            text = "‹"; contentDescription = "Voltar"; minWidth = dp(context, 48); minHeight = dp(context, 48)
            background = UiDesign.rounded(context, p.surface, p.radiusDp)
            setTextColor(p.accent); textSize = 28f; setPadding(0, 0, 0, 0)
            setOnClickListener { back() }
        }, LinearLayout.LayoutParams(dp(context, 48), -2))
        if (android.os.Build.VERSION.SDK_INT >= 28) headerTitle.isAccessibilityHeading = true
        header.addView(headerTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(context, 8) })
        view.addView(header)
        scroll.addView(content)
        view.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        view.addView(footer)
        navigate(initialPage)
    }

    fun back() {
        if (screen == SettingsPage.HOME) parts.exit() else navigate(SettingsPage.HOME)
    }

    private fun navigate(page: SettingsPage) {
        screen = page
        headerTitle.text = page.heading
        content.removeAllViews()
        footer.removeAllViews()
        if (screen == SettingsPage.HOME) showOverview() else showDetail(page)
        val showSave = screen == SettingsPage.GOALS || screen == SettingsPage.AUTOMATION || screen == SettingsPage.DIRECTION || screen == SettingsPage.LEGENDS ||
            (screen == SettingsPage.HOME && parts.dirty())
        footer.visibility = if (showSave && style == SettingsStyle.COCKPIT) View.VISIBLE else View.GONE
        if (showSave) {
            (parts.save.parent as? ViewGroup)?.removeView(parts.save)
            (if (style == SettingsStyle.COCKPIT) footer else content).addView(parts.save)
        }
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun addTo(container: LinearLayout, child: View) {
        (child.parent as? ViewGroup)?.removeView(child)
        container.addView(child)
    }

    private fun showOverview() {
        addTo(content, parts.heading)
        val hero = shell(context, p, style, hero = true)
        hero.addView(label(context, p, "Metas de ganho", 20f, true))
        addTo(hero, parts.gains)
        addTo(hero, parts.editGains)
        parts.editGains.setOnClickListener { navigate(SettingsPage.GOALS) }
        content.addView(hero)
        navigationRow("◎", "Filtros e automações", "Ocultação, confirmação e proteção") { navigate(SettingsPage.AUTOMATION) }
        navigationRow("⌖", "Filtro Endereço", "Tempo da alternativa no caminho") { navigate(SettingsPage.DIRECTION) }
        navigationRow("◈", "Aparência", parts.layoutLabel) { navigate(SettingsPage.APPEARANCE) }
        navigationRow("◉", "Cores e legendas", "Serviços e avaliações") { navigate(SettingsPage.LEGENDS) }
        navigationRow("↓", "Atualizações", "Verificar nova versão", parts.updater)
    }

    private fun showDetail(page: SettingsPage) {
        val description = when (page) {
            SettingsPage.GOALS -> "Defina suas metas e o aviso de alto valor"
            SettingsPage.AUTOMATION -> "Veja o que o Analyzer pode fazer sozinho"
            SettingsPage.DIRECTION -> "Controle quando a alternativa some do Analyzer"
            SettingsPage.APPEARANCE -> "Compare as interfaces do Analyzer"
            SettingsPage.LEGENDS -> "Personalize as cores de serviços e avaliações"
            SettingsPage.HOME -> ""
        }
        content.addView(label(context, p, description, 14f).apply {
            setTextColor(p.secondary); setPadding(0, 0, 0, dp(context, 10))
        })
        val section = shell(context, p, style)
        when (page) {
            SettingsPage.GOALS -> addTo(section, parts.decisionRules)
            SettingsPage.AUTOMATION -> addTo(content, parts.automation)
            SettingsPage.DIRECTION -> addTo(section, parts.directionFilter)
            SettingsPage.APPEARANCE -> addTo(section, parts.layoutChooser)
            SettingsPage.LEGENDS -> {
                section.addView(label(context, p, "Categorias de serviço", 16f, true))
                addTo(section, parts.categoryColors)
                section.addView(label(context, p, "Avaliações do passageiro", 16f, true))
                addTo(section, parts.ratingColors)
            }
            SettingsPage.HOME -> Unit
        }
        if (page != SettingsPage.AUTOMATION) content.addView(section)
    }

    private fun navigationRow(symbol: String, title: String, hint: String, action: () -> Unit) {
        val section = shell(context, p, style)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 48)
            isClickable = true; isFocusable = true
            contentDescription = "$title. $hint"
            setOnClickListener { action() }
        }
        val icon = label(context, p, symbol, 19f, true).apply {
            gravity = Gravity.CENTER; setTextColor(p.accent)
            background = UiDesign.rounded(context, p.raisedSurface, if (style == SettingsStyle.FLOW) 4 else p.radiusDp)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(context, 34), dp(context, 34)))
        val copy = column(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(label(context, p, title, 16f, true))
            addView(label(context, p, hint, 13f).apply { setTextColor(p.secondary) })
        }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(context, 10) })
        val chevron = label(context, p, "›", 22f).apply {
            gravity = Gravity.CENTER; setTextColor(p.accent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(chevron, LinearLayout.LayoutParams(dp(context, 24), -2))
        section.addView(row)
        content.addView(section)
        divider(context, content, p, style)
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
