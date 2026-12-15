package com.uberanalyzer

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** One immutable presentation snapshot; MainActivity remains the owner of ride and map behavior. */
data class MainUiState(
    val layoutId: String,
    val version: String,
    val autoHideEnabled: Boolean,
    val addressFilterEnabled: Boolean,
    val selectedAddress: String,
    val cardsMinimized: Boolean,
    val rideCount: Int,
    val priorityPrice: Double?,
    val priorityPerKm: Double?,
    val priorityPerHour: Double?,
    val priorityDistanceKm: Double?,
    val priorityDurationMin: Int?,
    val priorityScore: Double?,
    val priorityDestination: String
)

interface MainUiCallbacks {
    fun onSplitScreen()
    fun onOpenSettings()
    fun onToggleCards()
}

data class MainUiControls(
    val autoHide: View,
    val addressFilter: View,
    val regionFilter: View,
    val regionEditBar: View,
    val splitScreen: View,
    val settingsButton: View,
    val permissionButton: View,
    val cardsToggle: Button
)

data class RenderedMainLayout(val root: ViewGroup, val cards: LinearLayout)

interface MainLayoutRenderer {
    fun render(context: Context, state: MainUiState, controls: MainUiControls, map: WebView, callbacks: MainUiCallbacks): RenderedMainLayout
}

object MainLayoutRenderers {
    fun forId(id: String): MainLayoutRenderer = when (LayoutId.normalize(id)) {
        LayoutId.COCKPIT -> CockpitLayoutRenderer
        LayoutId.FLOW -> FlowLayoutRenderer
        else -> AuroraLayoutRenderer
    }
}

/** Aurora layers an opportunity tray over a map canvas, similar to map-first mobility apps. */
private object AuroraLayoutRenderer : MainLayoutRenderer {
    override fun render(context: Context, state: MainUiState, controls: MainUiControls, map: WebView, callbacks: MainUiCallbacks): RenderedMainLayout {
        val p = UiDesign.paletteFor(context, LayoutId.AURORA)
        val root = column(context, p.background)
        root.addView(compactMainControls(context, p, state, controls, callbacks))
        val mapCanvas = FrameLayout(context).apply {
            background = UiDesign.rounded(context, p.raisedSurface, 0)
            addView(map, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(mapCanvas, LinearLayout.LayoutParams(-1, 0, 1f))
        val tray = opportunityTray(context, p, state, controls, callbacks, vertical = false, title = "Corridas próximas")
        root.addView(tray.first, LinearLayout.LayoutParams(-1, -2))
        return RenderedMainLayout(root, tray.second)
    }
}

/** Cockpit prioritizes one clear decision, a vertical alternative queue and a small instrument map. */
private object CockpitLayoutRenderer : MainLayoutRenderer {
    override fun render(context: Context, state: MainUiState, controls: MainUiControls, map: WebView, callbacks: MainUiCallbacks): RenderedMainLayout {
        val p = UiDesign.paletteFor(context, LayoutId.COCKPIT)
        val root = column(context, p.background)
        root.addView(compactMainControls(context, p, state, controls, callbacks))
        val decision = LinearLayout(context).apply {
            tag = "expanded_decision"
            orientation = LinearLayout.VERTICAL; setPadding(dp(context, 17), dp(context, 12), dp(context, 17), dp(context, 12))
            background = UiDesign.rounded(context, p.surface, 16, p.outline)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(context, 12), dp(context, 2), dp(context, 12), dp(context, 7)) }
        }
        decision.addView(label(context, p, if (state.priorityPrice == null) "AGUARDANDO OFERTA" else "DECISÃO ATUAL · 1 DE ${state.rideCount}", 10f).apply { tag = "cockpit_ride_count" })
        val valueRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        valueRow.addView(TextView(context).apply {
            tag = "cockpit_price"
            text = state.priorityPrice?.let { String.format(Locale.getDefault(), "R$ %.2f", it) } ?: "—"
            setTextColor(p.text); textSize = 38f; typeface = Typeface.DEFAULT_BOLD; includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        valueRow.addView(TextView(context).apply {
            tag = "cockpit_per_km"
            text = state.priorityPerKm?.let { String.format(Locale.getDefault(), "R$ %.2f/km", it) } ?: "R$/km —"
            setTextColor(p.accent); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END
        })
        decision.addView(valueRow)
        val instrumentRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listOf(
            "${state.priorityDistanceKm?.let { String.format(Locale.getDefault(), "%.1f km", it) } ?: "— km"}",
            "${state.priorityDurationMin ?: "—"} min",
            state.priorityPerHour?.let { String.format(Locale.getDefault(), "R$ %.0f/h", it) } ?: "R$/h —",
            "Nota ${state.priorityScore?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—"}"
        ).forEachIndexed { index, metric ->
            valueRowMetric(context, p, instrumentRow, metric, listOf("cockpit_distance", "cockpit_duration", "cockpit_per_hour", "cockpit_score")[index])
        }
        decision.addView(instrumentRow)
        decision.addView(TextView(context).apply {
            tag = "cockpit_destination"
            text = state.priorityDestination.ifBlank { "Destino ainda não identificado" }
            setTextColor(p.secondary); textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(context, 5), 0, 0)
        })
        root.addView(decision)

        val routeTray = opportunityTray(context, p, state, controls, callbacks, vertical = true, title = "FILA CAPTURADA · ORDEM ATUAL")
        root.addView(routeTray.first, LinearLayout.LayoutParams(-1, 0, 1f))
        val mapStrip = LinearLayout(context).apply {
            tag = "route_map_strip"
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = UiDesign.rounded(context, p.surface, 12, p.outline)
            setPadding(dp(context, 12), dp(context, 6), dp(context, 6), dp(context, 6))
            layoutParams = LinearLayout.LayoutParams(-1, dp(context, 124)).apply { setMargins(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 8)) }
        }
        mapStrip.addView(label(context, p, "ROTA", 10f), LinearLayout.LayoutParams(dp(context, 55), -2))
        val mapFrame = FrameLayout(context).apply { background = UiDesign.rounded(context, p.raisedSurface, 10, p.outline); clipToOutline = true }
        mapFrame.addView(map, FrameLayout.LayoutParams(-1, -1))
        mapStrip.addView(mapFrame, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(mapStrip)
        return RenderedMainLayout(root, routeTray.second)
    }
}

/** Flow is a sortable-feeling work queue: summary, comparison rows, then a map strip. */
private object FlowLayoutRenderer : MainLayoutRenderer {
    override fun render(context: Context, state: MainUiState, controls: MainUiControls, map: WebView, callbacks: MainUiCallbacks): RenderedMainLayout {
        val p = UiDesign.paletteFor(context, LayoutId.FLOW)
        val root = column(context, p.background)
        root.addView(compactMainControls(context, p, state, controls, callbacks))
        val summary = LinearLayout(context).apply {
            tag = "expanded_decision"
            orientation = LinearLayout.HORIZONTAL; background = UiDesign.rounded(context, p.surface, 12, p.outline)
            setPadding(dp(context, 12), dp(context, 7), dp(context, 12), dp(context, 7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(context, 12), dp(context, 2), dp(context, 12), dp(context, 7)) }
        }
        summaryMetric(context, p, summary, "NA FILA", state.rideCount.toString(), "flow_ride_count")
        summaryMetric(context, p, summary, "PRIMEIRO R$/KM", state.priorityPerKm?.let { String.format(Locale.getDefault(), "%.2f", it) } ?: "—", "flow_best_per_km")
        summaryMetric(context, p, summary, "PRIMEIRO VALOR", state.priorityPrice?.let { String.format(Locale.getDefault(), "R$ %.0f", it) } ?: "—", "flow_best_price")
        root.addView(summary)

        val listPanel = opportunityTray(context, p, state, controls, callbacks, vertical = true, title = "Comparação · ordem recebida")
        root.addView(listPanel.first, LinearLayout.LayoutParams(-1, 0, 1f))

        val mapHeader = LinearLayout(context).apply {
            tag = "route_map_strip"
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 12), dp(context, 5), dp(context, 7), dp(context, 5))
            background = UiDesign.rounded(context, p.surface, 12, p.outline)
            layoutParams = LinearLayout.LayoutParams(-1, dp(context, 130)).apply { setMargins(dp(context, 12), dp(context, 3), dp(context, 12), dp(context, 8)) }
        }
        mapHeader.addView(label(context, p, "ROTAS NO MAPA", 10f), LinearLayout.LayoutParams(dp(context, 98), -2))
        val frame = FrameLayout(context).apply { clipToOutline = true; background = UiDesign.rounded(context, p.raisedSurface, 9, p.outline) }
        frame.addView(map, FrameLayout.LayoutParams(-1, -1))
        mapHeader.addView(frame, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(mapHeader)
        return RenderedMainLayout(root, listPanel.second)
    }
}

private fun opportunityTray(
    context: Context,
    p: UiDesign.Palette,
    state: MainUiState,
    controls: MainUiControls,
    callbacks: MainUiCallbacks,
    vertical: Boolean,
    title: String
): Pair<LinearLayout, LinearLayout> {
    val panel = LinearLayout(context).apply {
        tag = "route_queue_panel"
        orientation = LinearLayout.VERTICAL; setPadding(dp(context, 10), dp(context, 2), dp(context, 10), dp(context, 4))
        background = UiDesign.rounded(context, p.surface, p.radiusDp, p.outline)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 7)) }
    }
    val heading = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    heading.addView(label(context, p, title, 11f), LinearLayout.LayoutParams(0, dp(context, 40), 1f))
    controls.cardsToggle.apply {
        text = if (state.cardsMinimized) "Expandir" else "Recolher"
        textSize = 11f; minHeight = dp(context, 48); setTextColor(p.accent)
        background = UiDesign.rounded(context, p.raisedSurface, 10, p.outline)
        setOnClickListener { callbacks.onToggleCards() }
    }
    heading.addView(controls.cardsToggle, LinearLayout.LayoutParams(-2, -2))
    panel.addView(heading)
    val cards = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        tag = "ride_cards"
    }
    val scroll = CompactQueueViewport(context, vertical).apply {
        tag = "route_queue_viewport"
        compact = state.cardsMinimized
        isVerticalScrollBarEnabled = false
        layoutParams = LinearLayout.LayoutParams(-1, -2)
        if (vertical) {
            addView(cards, FrameLayout.LayoutParams(-1, -2))
        } else {
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(cards, FrameLayout.LayoutParams(-2, -2))
            }, FrameLayout.LayoutParams(-1, -2))
        }
    }
    panel.addView(scroll)
    return panel to cards
}

/** When compact, the vertical list shows at least its first measured card without clipping its fare. */
internal class CompactQueueViewport(context: Context, private val verticalCards: Boolean) : ScrollView(context) {
    var compact: Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (!compact || !verticalCards) return
        val cards = getChildAt(0) as? LinearLayout ?: return
        val first = cards.getChildAt(0) ?: return
        val margins = first.layoutParams as? ViewGroup.MarginLayoutParams
        val wholeCard = first.measuredHeight + (margins?.topMargin ?: 0) +
            (margins?.bottomMargin ?: 0) + paddingTop + paddingBottom
        if (wholeCard in 1 until measuredHeight) {
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(wholeCard, View.MeasureSpec.EXACTLY))
        }
    }
}

private fun compactMainControls(
    context: Context, p: UiDesign.Palette, state: MainUiState, controls: MainUiControls, callbacks: MainUiCallbacks
): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(context, 6), 0, dp(context, 6), dp(context, 3))
    background = UiDesign.rounded(context, p.surface, 12, p.outline)
    val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    header.addView(TextView(context).apply {
        tag = "main_ride_count"
        text = if (state.rideCount == 1) "1 corrida" else "${state.rideCount} corridas"
        setTextColor(p.text)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(context, 4), 0, 0, 0)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    compactAction(context, p, controls.splitScreen, "Dividir tela", callbacks::onSplitScreen)
    compactAction(context, p, controls.settingsButton, "Ajustes", callbacks::onOpenSettings)
    header.addView(controls.splitScreen, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(context, 4) })
    header.addView(controls.settingsButton, LinearLayout.LayoutParams(-2, -2))
    addView(header)
    val filters = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    listOf(controls.autoHide, controls.addressFilter, controls.regionFilter).forEachIndexed { index, filter ->
        filters.addView(filter, LinearLayout.LayoutParams(0, -2, if (index == 2) 1.2f else 1f).apply {
            if (index < 2) marginEnd = dp(context, 4)
        })
    }
    addView(filters)
    addView(controls.regionEditBar)
    if (controls.permissionButton.visibility == View.VISIBLE) addView(controls.permissionButton, LinearLayout.LayoutParams(-1, -2))
}

private fun compactAction(context: Context, p: UiDesign.Palette, view: View, text: String, onClick: () -> Unit) {
    (view as? Button)?.apply {
        this.text = text
        isAllCaps = false
        textSize = 11f
        minWidth = dp(context, 48)
        minimumWidth = dp(context, 48)
        minHeight = dp(context, 48)
        minimumHeight = dp(context, 48)
        setPadding(dp(context, 6), dp(context, 3), dp(context, 6), dp(context, 3))
        setTextColor(p.text)
        background = UiDesign.rounded(context, p.raisedSurface, 9, p.outline)
        setOnClickListener { onClick() }
    }
}

private fun valueRowMetric(context: Context, p: UiDesign.Palette, row: LinearLayout, value: String, tag: String) {
    row.addView(TextView(context).apply {
        this.tag = tag; text = value; textSize = 11f; setTextColor(p.secondary); gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, dp(context, 28), 1f)
    })
}

private fun summaryMetric(context: Context, p: UiDesign.Palette, row: LinearLayout, label: String, value: String, valueTag: String) {
    row.addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        addView(TextView(context).apply { text = label; setTextColor(p.secondary); textSize = 9f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
        addView(TextView(context).apply { tag = valueTag; text = value; setTextColor(p.text); textSize = 16f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
    })
}

private fun column(context: Context, color: Int) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(color); layoutParams = LinearLayout.LayoutParams(-1, -1) }
private fun label(context: Context, p: UiDesign.Palette, text: String, size: Float) = TextView(context).apply {
    this.text = text; setTextColor(p.secondary); textSize = size; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
}
private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
