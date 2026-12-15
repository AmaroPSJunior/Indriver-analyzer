package com.uberanalyzer

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.*
import com.uberanalyzer.settings.SettingsManager

class SettingsActivity : androidx.appcompat.app.AppCompatActivity() {

    private lateinit var settings: SettingsManager
    private val selectedColors = mutableMapOf<String, String>()
    private var pendingInputs: (() -> Bundle)? = null
    private var settingsDraft: Bundle? = null
    private fun settingsPalette() = UiDesign.settingsPaletteFor(this, UiDesign.selectedId(this))
    private var persistForm: (() -> Unit)? = null
    
    // Accessible presets for service categories and passenger ratings.
    private val palette = listOf(
        "#F2121212", "#F21A237E", "#F2000000", "#F2E65100", 
        "#F21B5E20", "#F2311B92", "#F20D47A1", "#F2B71C1C",
        "#4CAF50", "#8BC34A", "#FFC107", "#F44336", "#00BCD4", "#9C27B0"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        super.onCreate(savedInstanceState)
        settingsDraft = savedInstanceState?.getBundle("settings_draft")
        UiDesign.applyWindow(this, settingsPalette())
        settings = SettingsManager(this)
        setContentView(buildUI())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingInputs?.let { outState.putBundle("settings_draft", it()) }
        super.onSaveInstanceState(outState)
    }

    private fun buildUI(): View {
        val dp = { value: Int -> (value * resources.displayMetrics.density).toInt() }
        val visual = settingsPalette()
        val currentLayout = UiDesign.selectedId(this)

        val heading = TextView(this).apply {
            text = "Controles do Analyzer"
            setTextColor(visual.text); textSize = 24f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(12))
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        val br = java.text.NumberFormat.getCurrencyInstance(java.util.Locale("pt", "BR"))
        val gains = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(10))
            addView(TextView(this@SettingsActivity).apply {
                text = "${br.format(settings.getMinKmValue())} / km"
                textSize = 20f; setTextColor(visual.text); typeface = Typeface.DEFAULT_BOLD
                contentDescription = "Piso salvo: ${br.format(settings.getMinKmValue())} por quilômetro"
            })
            addView(TextView(this@SettingsActivity).apply {
                text = "${br.format(settings.getMinHourValue())} / hora"
                textSize = 17f; setTextColor(visual.secondary)
                contentDescription = "Meta salva: ${br.format(settings.getMinHourValue())} por hora"
            })
        }
        val editGains = Button(this).apply {
            text = "Editar metas e alertas"; setAllCaps(false); minHeight = dp(48)
            setTextColor(visual.background)
            background = UiDesign.rounded(this@SettingsActivity, visual.accent, visual.radiusDp)
        }
        val layoutButton = Button(this).apply {
            text = "${currentLayout.uppercase()}  ·  Comparar interfaces"
            textSize = 13f; setTextColor(visual.background)
            background = UiDesign.rounded(this@SettingsActivity, visual.accent, visual.radiusDp)
            setAllCaps(false); minHeight = dp(50); setOnClickListener { showDesignChooser() }
        }
        val updateButton = Button(this).apply {
            text = "Atualizações"; setAllCaps(false); minHeight = dp(48)
            textSize = 13f; setTextColor(visual.accent)
            background = UiDesign.rounded(this@SettingsActivity, visual.raisedSurface, visual.radiusDp, visual.outline)
            setOnClickListener { AppUpdateActivity.open(this@SettingsActivity) }
        }

        val kmInput = createEditText(settings.getMinKmValue().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val hourInput = createEditText(settings.getMinHourValue().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val highProfitInput = createEditText(settings.getHighProfitAlertKm().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val protectRateInput = createEditText(settings.getProtectHighProfitRate().toString(), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val protectHighProfitCheck = CheckBox(this).apply {
            setTextColor(visual.text); textSize = 14f
            text = "Proteger corridas rentáveis do descarte automático"
            isChecked = settings.getProtectHighProfitEnabled()
            buttonTintList = android.content.res.ColorStateList.valueOf(visual.accent)
            minHeight = dp(52); setPadding(0, dp(5), 0, dp(5))
        }
        val decisionRules = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(createLabel("Piso de ganho · R$/km", kmInput)); addView(kmInput)
            addView(createLabel("Meta de produtividade · R$/hora", hourInput)); addView(hourInput)
            addView(createLabel("Avisar a partir de · R$/km", highProfitInput)); addView(highProfitInput)
        }
        val autoHideCheck = CheckBox(this).apply {
            text = "Ocultar automaticamente corridas abaixo do piso de R$/km"
            setTextColor(visual.text); textSize = 14f; isChecked = settings.getAutoHideEnabled()
            buttonTintList = android.content.res.ColorStateList.valueOf(visual.accent)
            minHeight = dp(52); setPadding(0, dp(5), 0, dp(5))
        }
        val confirmHideCheck = CheckBox(this).apply {
            text = "Pedir confirmação ao ocultar uma corrida abaixo da meta"
            setTextColor(visual.text); textSize = 14f; isChecked = settings.getConfirmHideBelowMinKm()
            buttonTintList = android.content.res.ColorStateList.valueOf(visual.accent)
            minHeight = dp(52); setPadding(0, dp(5), 0, dp(5))
        }
        val automation = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(autoHideCheck); addView(confirmHideCheck); addView(protectHighProfitCheck)
            addView(createLabel("Proteger a partir de · R$/km", protectRateInput)); addView(protectRateInput)
        }
        val categoryColors = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(createColorPickerSection("Uber X", SettingsManager.KEY_COLOR_UBER_X, SettingsManager.DEFAULT_UBER_X_COLOR, dp))
            addView(createColorPickerSection("Comfort", SettingsManager.KEY_COLOR_COMFORT, SettingsManager.DEFAULT_COMFORT_COLOR, dp))
            addView(createColorPickerSection("Black", SettingsManager.KEY_COLOR_BLACK, SettingsManager.DEFAULT_BLACK_COLOR, dp))
            addView(createColorPickerSection("Flash", SettingsManager.KEY_COLOR_FLASH, SettingsManager.DEFAULT_FLASH_COLOR, dp))
        }
        val ratingColors = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(createColorPickerSection("Excelente", SettingsManager.KEY_COLOR_EXCELLENT, SettingsManager.DEFAULT_EXCELLENT_COLOR, dp))
            addView(createColorPickerSection("Boa", SettingsManager.KEY_COLOR_GOOD, SettingsManager.DEFAULT_GOOD_COLOR, dp))
            addView(createColorPickerSection("Média / OK", SettingsManager.KEY_COLOR_AVERAGE, SettingsManager.DEFAULT_AVERAGE_COLOR, dp))
            addView(createColorPickerSection("Ruim", SettingsManager.KEY_COLOR_BAD, SettingsManager.DEFAULT_BAD_COLOR, dp))
        }
        settingsDraft?.let { draft ->
            val fields = listOf(kmInput, hourInput, highProfitInput, protectRateInput)
            draft.getStringArrayList("inputs")?.zip(fields)?.forEach { (value, input) -> input.setText(value) }
            autoHideCheck.isChecked = draft.getBoolean("hide", autoHideCheck.isChecked)
            confirmHideCheck.isChecked = draft.getBoolean("confirm", confirmHideCheck.isChecked)
            protectHighProfitCheck.isChecked = draft.getBoolean("protect", protectHighProfitCheck.isChecked)
        }
        pendingInputs = {
            Bundle().apply {
                putStringArrayList("inputs", ArrayList(listOf(kmInput, hourInput, highProfitInput, protectRateInput).map { it.text.toString() }))
                putBoolean("hide", autoHideCheck.isChecked)
                putBoolean("confirm", confirmHideCheck.isChecked)
                putBoolean("protect", protectHighProfitCheck.isChecked)
                putBundle("colors", Bundle().apply { selectedColors.forEach { (key, color) -> putString(key, color) } })
            }
        }
        persistForm = {
            settings.setMinKmValue(kmInput.text.toString().toFloatOrNull() ?: 2.0f)
            settings.setAutoHideEnabled(autoHideCheck.isChecked)
            settings.setConfirmHideBelowMinKm(confirmHideCheck.isChecked)
            settings.setMinHourValue(hourInput.text.toString().toFloatOrNull() ?: 45.0f)
            settings.setHighProfitAlertKm(highProfitInput.text.toString().toFloatOrNull() ?: 4.0f)
            settings.setProtectHighProfitEnabled(protectHighProfitCheck.isChecked)
            settings.setProtectHighProfitRate(protectRateInput.text.toString().replace(",", ".").toFloatOrNull() ?: 4.0f)
            selectedColors.forEach { (key, color) ->
                if (key.startsWith("rating_")) settings.setRatingColor(key, color)
                else settings.setCategoryColor(key, color)
            }
        }
        val saveButton = Button(this).apply {
            text = "Aplicar preferências"; setAllCaps(false); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            background = UiDesign.rounded(this@SettingsActivity, visual.accent, visual.radiusDp)
            setTextColor(visual.background); minHeight = dp(56)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(16), 0, dp(10)) }
            setOnClickListener {
                persistForm?.invoke()
                Toast.makeText(this@SettingsActivity, "Preferências salvas", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        return SettingsLayoutRenderers.forId(currentLayout).render(this, visual, SettingsUiParts(
            heading, gains, editGains, decisionRules, automation, layoutButton,
            categoryColors, ratingColors, updateButton, saveButton, back = { finish() }
        ))
    }

    private fun showDesignChooser() {
        val proposals = listOf(
            Triple(LayoutId.AURORA, "AURORA — Dashboard inteligente", "Mapa protagonista, oferta prioritária em destaque e indicadores de produtividade."),
            Triple(LayoutId.COCKPIT, "COCKPIT — Leitura instantânea", "Painel automotivo escuro, números grandes e decisão com poucos elementos."),
            Triple(LayoutId.FLOW, "FLOW — Fila organizada", "Ranking limpo com valores e métricas alinhados para comparar oportunidades.")
        )
        val selected = UiDesign.selectedId(this)
        val density = resources.displayMetrics.density
        val dp = { value: Int -> (value * density).toInt() }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(list) }
        proposals.forEach { (id, name, description) ->
            val colors = UiDesign.settingsPaletteFor(this@SettingsActivity, id)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = UiDesign.rounded(this@SettingsActivity, colors.surface, colors.radiusDp, colors.outline)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            }
            card.addView(TextView(this).apply {
                text = if (id == selected) "✓ $name · ATUAL" else name
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(colors.text)
            })
            card.addView(TextView(this).apply {
                text = description
                textSize = 14f
                setTextColor(colors.secondary)
                setPadding(0, dp(5), 0, dp(7))
            })
            card.addView(UiDesign.layoutPreview(this@SettingsActivity, id, colors))
            card.addView(Button(this).apply {
                text = if (id == selected) "Interface selecionada" else "Experimentar este layout"
                setAllCaps(false)
                minHeight = dp(48)
                isEnabled = id != selected
                setTextColor(if (isEnabled) colors.background else colors.secondary)
                background = UiDesign.rounded(this@SettingsActivity, colors.accent, colors.radiusDp)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
                setOnClickListener {
                    if (id == selected) return@setOnClickListener
                    androidx.appcompat.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Aplicar $name?")
                        .setMessage("A tela principal será reorganizada e receberá outra identidade visual. Corridas, filtros e configurações ficam preservados.")
                        .setNegativeButton("Continuar comparando", null)
                        .setPositiveButton("Confirmar interface") { _, _ ->
                            persistForm?.invoke()
                            getSharedPreferences("map_layout", MODE_PRIVATE).edit().putString("main_ui_layout", LayoutId.normalize(id)).apply()
                            Toast.makeText(this@SettingsActivity, "$name selecionado.", Toast.LENGTH_SHORT).show()
                            recreate()
                        }
                        .show()
                }
            })
            list.addView(card)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Compare as propostas de interface")
            .setView(scroll)
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun createColorPickerSection(label: String, key: String, default: String, dp: (Int) -> Int): LinearLayout {
        val section = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val stored = if (key.contains("rating")) settings.getRatingColor(key, default) else settings.getCategoryColor(key, default)
        selectedColors[key] = settingsDraft?.getBundle("colors")?.getString(key) ?: stored
        val visual = settingsPalette()
        val button = Button(this).apply {
            text = label; setAllCaps(false); textSize = 14f
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minHeight = dp(48); setTextColor(visual.text)
            background = UiDesign.rounded(this@SettingsActivity, visual.input, visual.radiusDp)
        }
        fun describe() {
            button.contentDescription = "$label, mudar cor. Cor atual ${selectedColors[key]}"
            val swatch = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(runCatching { Color.parseColor(selectedColors[key] ?: default) }.getOrDefault(visual.outline))
                setStroke(dp(1), visual.outline); setBounds(0, 0, dp(20), dp(20))
            }
            button.setCompoundDrawablesRelative(swatch, null, null, null)
            button.compoundDrawablePadding = dp(10)
        }
        describe()
        button.setOnClickListener {
            val picker = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val pickerScroll = ScrollView(this).apply { addView(picker) }
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this).setTitle(label).setView(pickerScroll)
                .setNegativeButton("Cancelar", null).create()
            palette.forEach { color ->
                picker.addView(Button(this).apply {
                    val selected = color.equals(selectedColors[key], ignoreCase = true)
                    text = if (selected) "$color  ✓" else color
                    contentDescription = if (selected) "Cor $color, selecionada" else "Selecionar cor $color"
                    setAllCaps(false); minHeight = dp(48); setTextColor(visual.text)
                    val icon = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(color)); setStroke(dp(1), visual.outline); setBounds(0, 0, dp(22), dp(22))
                    }
                    setCompoundDrawablesRelative(icon, null, null, null)
                    compoundDrawablePadding = dp(10)
                    setOnClickListener { selectedColors[key] = color; describe(); dialog.dismiss() }
                }, LinearLayout.LayoutParams(-1, -2))
            }
            dialog.show()
        }
        section.addView(button, LinearLayout.LayoutParams(-1, -2))
        return section
    }

    private fun createLabel(text: String, field: EditText) = TextView(this).apply {
        labelFor = field.id 
        val density = resources.displayMetrics.density
        this.text = text; setTextColor(settingsPalette().secondary); setPadding(0, (8 * density).toInt(), 0, (6 * density).toInt()); textSize = 14f
    }

    private fun createEditText(value: String, inputType: Int) = EditText(this).apply {
        id = View.generateViewId()
        setText(value); setTextColor(settingsPalette().text); setBackground(UiDesign.rounded(this@SettingsActivity, settingsPalette().input, settingsPalette().radiusDp, settingsPalette().outline))
        val density = resources.displayMetrics.density
        this.inputType = inputType; setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
        minHeight = (52 * density).toInt(); textSize = 16f
    }
}
