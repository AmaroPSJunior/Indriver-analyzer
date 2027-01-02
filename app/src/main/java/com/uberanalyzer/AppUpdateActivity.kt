package com.uberanalyzer

import android.app.DownloadManager
import android.content.ClipData
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.Settings
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Space
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import com.uberanalyzer.update.AppRelease
import com.uberanalyzer.update.DownloadQueryGate
import com.uberanalyzer.update.InstalledReleaseNotes
import com.uberanalyzer.update.ReleaseClient
import com.uberanalyzer.update.ReleaseHistoryClient
import com.uberanalyzer.update.VersionHistory
import com.uberanalyzer.update.ReleaseNotes
import com.uberanalyzer.update.ReleasePolicy
import com.uberanalyzer.update.UpdateRecoveryPolicy
import com.uberanalyzer.update.UpdateRecoveryPolicy.ExternalPhase
import com.uberanalyzer.update.UpdateRecoveryPolicy.Outcome
import com.uberanalyzer.update.UpdateRecoveryPolicy.QueryObservation
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/** DownloadManager owns the download; this screen resumes it after recreation or reopening. */
class AppUpdateActivity : ThemedActivity() {
    companion object {
        // A blocked provider must not accumulate a new querying thread per recreated Activity.
        private val queryWorker = Executors.newSingleThreadExecutor()
        private val queryGate = DownloadQueryGate()
        fun open(from: android.app.Activity) {
            (from.application as? AnalyzerApplication)?.suppressForegroundOffer()
            from.startActivity(Intent(from, AppUpdateActivity::class.java))
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val historyWorker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("app_update", MODE_PRIVATE) }
    private val notesPrefs by lazy { getSharedPreferences("installed_release_notes", MODE_PRIVATE) }
    private val historyPrefs by lazy { getSharedPreferences("version_history", MODE_PRIVATE) }
    private val downloads by lazy { getSystemService(DOWNLOAD_SERVICE) as DownloadManager }
    private enum class Phase {
        CHECKING, CURRENT, AVAILABLE, DOWNLOADING, WAITING_DOWNLOAD, VALIDATING, READY,
        PERMISSION, CONFIRM_ANDROID, NOT_INSTALLED, ERROR, CANCELLED
    }

    private val palette by lazy { UiDesign.palette(this) }
    // The update screen has a single semantic green treatment in all three layouts.
    private val dark by lazy { Color.luminance(palette.background) <= .5f }
    private val screenColor get() = if (dark) palette.background else Color.rgb(250, 251, 250)
    private val cardColor get() = if (dark) Color.rgb(23, 41, 35) else Color.rgb(241, 247, 243)
    private val greenText get() = if (dark) Color.rgb(171, 235, 190) else Color.rgb(12, 75, 34)
    private val greenWash get() = if (dark) Color.rgb(36, 75, 55) else Color.rgb(211, 241, 218)
    private val greenFill get() = if (dark) Color.rgb(151, 222, 174) else Color.rgb(27, 88, 52)
    private val greenTrack get() = if (dark) Color.rgb(46, 87, 64) else Color.rgb(211, 232, 217)
    private var candidate: AppRelease? = null
    private var installedLabel = ""
    private var installedNotes = ReleaseNotes.UNAVAILABLE
    private var versionHistory: List<VersionHistory.Entry> = emptyList()
    private var historyInstalledCode = -1L
    private var historyBusy = false
    private var historyAttemptAt = 0L
    private var historyRenderKey: Pair<Boolean,List<VersionHistory.Entry>>? = null
    private var shownPhase = Phase.CHECKING
    private val legacyBackfill by lazy { readAssetText("update-notes/backfill.json", VersionHistory.MAX_DOCUMENT_CHARS) }
    private var lastAnnouncedQuarter = 0
    private lateinit var heading: TextView
    private lateinit var installedVersion: TextView
    private lateinit var availableVersion: TextView
    private lateinit var newVersionColumn: LinearLayout
    private lateinit var versionDivider: View
    private lateinit var sizeLabel: TextView
    private lateinit var releaseNotesSection: LinearLayout
    private lateinit var releaseNotesVersion: TextView
    private lateinit var releaseNotesText: TextView
    private lateinit var historySubtitle: TextView
    private lateinit var historyEntries: LinearLayout
    private lateinit var progressRow: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var percentLabel: TextView
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var cancel: Button
    private var busy = false
    private var resumed = false
    private var started = false
    private var readyToInstall = false
    private var validatedId = -1L
    private var cancelingId = -1L
    private var lastProgressBytes = -1L
    private var lastProgressAt = 0L
    private var lastProgressId = -1L
    private val poll = Runnable { resumeDownloadOrCheck() }
    private val queryTimeout = Runnable { presentSlowQuery() }
    private val externalPoll = Runnable { reconcileExternalFlow() }
    private val downloadId: Long get() = prefs.getLong("download_id", -1L)
    private fun isCancelRequested(id: Long = downloadId): Boolean =
        id >= 0L && prefs.getLong("cancel_requested", -1L) == id
    private val externalPhase: ExternalPhase?
        get() = prefs.getString("external_phase", null)?.let { runCatching { ExternalPhase.valueOf(it) }.getOrNull() }
    private var externalLauncher: ActivityResultLauncher<Intent>? = null
    private var registeredExternalToken: String? = null

    /** A stale Activity result from an expired attempt cannot finish a newer attempt. */
    private fun registerExternalResult(token: String) {
        if (registeredExternalToken == token && externalLauncher != null) return
        externalLauncher?.unregister()
        registeredExternalToken = token
        val launcher = activityResultRegistry.register("update-external-$token",
            ActivityResultContracts.StartActivityForResult()) {
            if (prefs.getString("external_token", null) == token)
                reconcileExternalFlow(returned = true)
        }
        // Registration can synchronously deliver a restored result.
        if (registeredExternalToken == token && prefs.getString("external_token", null) == token) {
            externalLauncher = launcher
        } else launcher.unregister()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        candidate = (application as? AnalyzerApplication)?.consumeForegroundOffer()
        UiDesign.applyWindow(this)
        window.statusBarColor = screenColor
        window.navigationBarColor = screenColor
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(16))
            setBackgroundColor(screenColor)
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button(false).apply {
            text = "‹"
            textSize = 30f
            setTextColor(palette.text)
            contentDescription = "Voltar"
            setPadding(0, 0, 0, 0)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), -2))
        header.addView(label("Atualização do app", 20f, palette.text, true).apply {
            markHeading(this)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(22), dp(16), dp(18))
            background = UiDesign.rounded(this@AppUpdateActivity, cardColor, 20)
        }
        val glyph = object : View(this) {
            private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = greenText
                strokeWidth = dp(3).toFloat()
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val center = width / 2f
                val middle = height / 2f
                val wing = dp(8).toFloat()
                canvas.drawLine(center, middle - dp(12), center, middle + dp(6), pen)
                canvas.drawLine(center - wing, middle, center, middle + dp(7), pen)
                canvas.drawLine(center + wing, middle, center, middle + dp(7), pen)
                canvas.drawLine(center - dp(11), middle + dp(13), center + dp(11), middle + dp(13), pen)
            }
        }.apply {
            background = UiDesign.rounded(this@AppUpdateActivity, greenWash, 32)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.addView(glyph, LinearLayout.LayoutParams(dp(62), dp(62)))
        heading = label("", 24f, palette.text, true).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        markHeading(heading)
        card.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val versions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val installedColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(label("Instalada", 14f, palette.secondary))
        }
        installedVersion = label("", 20f, palette.text, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }
        installedColumn.addView(installedVersion)
        versionDivider = View(this).apply {
            setBackgroundColor(greenTrack)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        newVersionColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(label("Nova versão", 14f, greenText))
        }
        availableVersion = label("", 20f, greenText, true).apply {
            gravity = Gravity.CENTER
            background = UiDesign.rounded(this@AppUpdateActivity, greenWash, 9)
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        newVersionColumn.addView(availableVersion)
        versions.addView(installedColumn, LinearLayout.LayoutParams(0, -2, 1f))
        versions.addView(versionDivider, LinearLayout.LayoutParams(dp(1), dp(42)))
        versions.addView(newVersionColumn, LinearLayout.LayoutParams(0, -2, 1f))
        versions.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val stacked = right - left < dp((250 * resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
            val orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (versions.orientation != orientation) {
                versions.orientation = orientation
                installedColumn.layoutParams = if (stacked) LinearLayout.LayoutParams(-1, -2)
                    else LinearLayout.LayoutParams(0, -2, 1f)
                newVersionColumn.layoutParams = if (stacked) LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                    else LinearLayout.LayoutParams(0, -2, 1f)
                versionDivider.layoutParams = if (stacked) LinearLayout.LayoutParams(dp(48), dp(1)).apply { topMargin = dp(6) }
                    else LinearLayout.LayoutParams(dp(1), dp(42))
            }
        }
        card.addView(versions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
        sizeLabel = label("", 13f, palette.secondary).apply { gravity = Gravity.CENTER }
        card.addView(sizeLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        releaseNotesSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = UiDesign.rounded(this@AppUpdateActivity, screenColor, 14)
            visibility = View.GONE
            addView(label("O que há de novo", 18f, palette.text, true).apply {
                markHeading(this)
            }, LinearLayout.LayoutParams(-1, -2))
            releaseNotesVersion = label("", 13f, greenText, true)
            addView(releaseNotesVersion, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
            releaseNotesText = label("", 15f, palette.text).apply {
                setLineSpacing(dp(5).toFloat(), 1f)
            }
            addView(releaseNotesText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        card.addView(releaseNotesSection, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = LayerDrawable(arrayOf(
                UiDesign.rounded(this@AppUpdateActivity, greenTrack, 8),
                ClipDrawable(UiDesign.rounded(this@AppUpdateActivity, greenFill, 8), Gravity.START, ClipDrawable.HORIZONTAL)
            )).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            indeterminateTintList = ColorStateList.valueOf(greenFill)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        progressRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        progressRow.addView(progress, LinearLayout.LayoutParams(0, dp(12), 1f))
        percentLabel = label("", 16f, greenText, true)
        progressRow.addView(percentLabel, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        card.addView(progressRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        action = button(true).apply {
            setOnClickListener {
                if (busy) return@setOnClickListener
                if (externalPhase != null) {
                    reconcileExternalFlow()
                    return@setOnClickListener
                }
                if (isCancelRequested()) {
                    cancelDownload()
                    return@setOnClickListener
                }
                prefs.edit().remove("retry_phase").commit()
                if (readyToInstall) {
                    install()
                    return@setOnClickListener
                }
                val release = candidate
                if (release != null && downloadId == -1L) startDownload(release)
                else {
                    checkVersionHistory(force = true)
                    resumeDownloadOrCheck()
                }
            }
        }
        cancel = button(false).apply {
            text = "Cancelar download"
            setOnClickListener {
                if (busy || downloadId == -1L || externalPhase != null) return@setOnClickListener
                cancelDownload()
            }
        }
        card.addView(action, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        card.addView(cancel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        status = label("", 14f, palette.secondary).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        card.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val historyCard=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(18),dp(16),dp(18))
            background=UiDesign.rounded(this@AppUpdateActivity,cardColor,20)
            addView(label("Histórico de versões",20f,palette.text,true).apply { markHeading(this) })
            historySubtitle=label("",13f,palette.secondary)
            addView(historySubtitle,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(4) })
            historyEntries=LinearLayout(this@AppUpdateActivity).apply { orientation=LinearLayout.VERTICAL }
            addView(historyEntries,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(10) })
        }
        root.addView(historyCard,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(14) })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
        refreshInstalledLabel()
        show(Phase.CHECKING, "Consultando o repositório oficial.")
        prefs.getString("external_token", null)?.let(::registerExternalResult)
    }

    private fun refreshInstalledLabel() {
        val info = packageManager.getPackageInfo(packageName, 0)
        installedLabel = versionLabel(info.versionName ?: code(info).toString())
        refreshInstalledNotes(code(info))
        loadVersionHistory(code(info))
    }

    private fun refreshInstalledNotes(installed: Long = installedCode()) {
        val cached = InstalledReleaseNotes.fromCache(installed, notesPrefs.getString("notes-$installed", null))
        val bundled = readAssetText(InstalledReleaseNotes.assetPath(installed), 4096)
        installedNotes = InstalledReleaseNotes.select(installed, cached, InstalledReleaseNotes.fromBundle(installed, bundled))
    }

    private fun readAssetText(path: String, maxChars: Int): String? = runCatching {
        assets.open(path).bufferedReader().use { reader ->
            val chars=CharArray(maxChars)
            var count=0
            while (count<chars.size) {
                val read=reader.read(chars,count,chars.size-count)
                if (read<0) break
                count+=read
            }
            if (count==chars.size || reader.read()!=-1) null else String(chars,0,count)
        }
    }.getOrNull()

    private fun loadVersionHistory(installed: Long) {
        if (historyInstalledCode!=installed) {
            historyInstalledCode=installed
            historyAttemptAt=0L
            historyRenderKey=null
        }
        val cached=VersionHistory.decode(installed,historyPrefs.getString("history-$installed",null))
        val bundled=VersionHistory.decode(installed,readAssetText(VersionHistory.assetPath(installed),VersionHistory.MAX_DOCUMENT_CHARS))
        versionHistory=VersionHistory.applyBackfill(VersionHistory.select(installed,
            listOf(VersionHistory.Entry(installed,installedNotes)),cached,bundled),legacyBackfill)
        installedNotes=versionHistory.firstOrNull { it.code==installed }?.notes ?: installedNotes
    }

    private fun checkVersionHistory(force: Boolean = false) {
        val installed=installedCode()
        val now=SystemClock.elapsedRealtime()
        if (historyBusy || (!force && historyAttemptAt>0L && now-historyAttemptAt<60_000L)) return
        historyBusy=true
        historyAttemptAt=now
        historyWorker.execute {
            val result=runCatching { ReleaseHistoryClient.recent(installed) }.getOrNull()
            handler.post {
                if (isDestroyed || isFinishing) return@post
                historyBusy=false
                if (installedCode()!=installed || historyInstalledCode!=installed) return@post
                if (result!=null) {
                    versionHistory=VersionHistory.applyBackfill(
                        VersionHistory.select(installed,result,versionHistory),legacyBackfill)
                    installedNotes=versionHistory.firstOrNull { it.code==installed }?.notes ?: installedNotes
                    historyPrefs.edit().clear().putString("history-$installed",VersionHistory.encode(installed,versionHistory)).apply()
                    renderNotes(shownPhase)
                }
            }
        }
    }

    private fun rememberOfficialRelease(release: AppRelease) {
        val record = InstalledReleaseNotes.fromRelease(release) ?: return
        val installed = installedCode()
        // Retain only the current build and the candidate. This preference
        // store survives clearing DownloadManager state and an in-place install.
        val editor = notesPrefs.edit()
        val allowed = setOf("notes-$installed", "notes-${record.code}")
        notesPrefs.all.keys.filter { it !in allowed }.forEach { editor.remove(it) }
        editor.putString("notes-${record.code}", record.text).apply()
        if (record.code == installed) {
            refreshInstalledNotes(installed)
            versionHistory=VersionHistory.select(installed,listOf(VersionHistory.Entry(installed,installedNotes)),versionHistory)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun markHeading(view: View) {
        if (Build.VERSION.SDK_INT >= 28) view.isAccessibilityHeading = true
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(primary: Boolean) = Button(this).apply {
        isAllCaps = false
        minHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = RippleDrawable(
            ColorStateList.valueOf(if (primary && !dark) 0x33FFFFFF else 0x330E7437),
            if (primary) UiDesign.rounded(this@AppUpdateActivity, greenFill, 11) else null,
            UiDesign.rounded(this@AppUpdateActivity, Color.WHITE, 11)
        )
        typeface = Typeface.DEFAULT_BOLD
        textSize = 17f
        setTextColor(if (primary) if (dark) Color.rgb(13, 46, 24) else Color.WHITE else greenText)
    }

    override fun onResume() {
        super.onResume()
        refreshInstalledLabel()
        renderNotes(shownPhase)
        resumed = true
        checkVersionHistory()
        if (reconcileInstalledDownload() || reconcileExternalFlow() || resumePendingCancel() || reconcileRetryState()) return
        if (readyToInstall && UpdateRecoveryPolicy.isCurrentQuery(validatedId, downloadId)) {
            show(Phase.READY, "Arquivo verificado. Confirme a instalação no Android.", "Instalar atualização")
            return
        }
        if (!started || downloadId != -1L) {
            started = true
            resumeDownloadOrCheck()
        }
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(poll)
        handler.removeCallbacks(queryTimeout)
        handler.removeCallbacks(externalPoll)
        super.onPause()
    }

    /** Version is the source of truth even if a self-update killed the original Activity. */
    private fun reconcileInstalledDownload(): Boolean {
        if (downloadId == -1L) return false
        val version = ReleasePolicy.versionCode(prefs.getString("tag", "").orEmpty()) ?: return false
        if (installedCode() < version) return false
        clearDownload()
        candidate = null
        started = true
        show(Phase.CURRENT, "A versão instalada já está atualizada.")
        return true
    }

    private fun clearExternalFlow() {
        handler.removeCallbacks(externalPoll)
        prefs.edit().remove("external_phase").remove("external_started_at").remove("external_token").commit()
        externalLauncher?.unregister()
        externalLauncher = null
        registeredExternalToken = null
    }

    private fun rememberRetry(phase: Outcome) {
        prefs.edit().putString("retry_phase", phase.name).commit()
    }

    /** Returning or recreating must not relaunch a denied/canceled external request. */
    private fun reconcileRetryState(): Boolean {
        if (downloadId == -1L) return false
        val retry = prefs.getString("retry_phase", null)?.let { runCatching { Outcome.valueOf(it) }.getOrNull() } ?: return false
        when (retry) {
            Outcome.READY -> show(Phase.READY, "Arquivo disponível. Toque para conferir e instalar.", "Instalar atualização")
            Outcome.PERMISSION_REQUIRED -> if (packageManager.canRequestPackageInstalls())
                show(Phase.READY, "Permissão concedida. Toque para conferir e instalar.", "Instalar atualização")
            else show(Phase.PERMISSION, "A permissão ainda não foi concedida.", "Continuar instalação")
            Outcome.NOT_INSTALLED -> show(Phase.NOT_INSTALLED,
                "A versão instalada ainda não mudou. Se o instalador estiver aberto, conclua ali.", "Tentar instalar")
            else -> return false
        }
        return true
    }

    private fun reconcileExternalFlow(returned: Boolean = false): Boolean {
        val phase = externalPhase ?: return false
        handler.removeCallbacks(externalPoll)
        val expected = ReleasePolicy.versionCode(prefs.getString("tag", "").orEmpty())
        val outcome = UpdateRecoveryPolicy.resolve(phase, expected, installedCode(),
            packageManager.canRequestPackageInstalls(), returned, prefs.getLong("external_started_at", 0L),
            SystemClock.elapsedRealtime())
        when (outcome) {
            Outcome.INVALID_RECORD -> {
                clearDownload()
                show(Phase.ERROR, "O registro da atualização não está disponível. Consulte novamente.")
            }
            Outcome.INSTALLED -> {
                clearDownload()
                candidate = null
                started = true
                show(Phase.CURRENT, "A versão instalada já está atualizada.")
            }
            Outcome.READY -> {
                rememberRetry(Outcome.READY)
                clearExternalFlow()
                // A restored Activity cannot trust an old in-memory validation.
                show(Phase.READY, "Permissão concedida. Toque para conferir o arquivo e instalar.", "Instalar atualização")
            }
            Outcome.PERMISSION_REQUIRED -> {
                rememberRetry(Outcome.PERMISSION_REQUIRED)
                clearExternalFlow()
                show(Phase.PERMISSION, "A permissão ainda não foi concedida. Tente novamente quando quiser.", "Continuar instalação")
            }
            Outcome.NOT_INSTALLED -> {
                rememberRetry(Outcome.NOT_INSTALLED)
                clearExternalFlow()
                show(Phase.NOT_INSTALLED, "O Android ainda não confirmou a atualização. Se o instalador estiver aberto, conclua ali; senão, tente novamente.", "Tentar instalar")
            }
            Outcome.WAITING_PERMISSION -> {
                show(Phase.PERMISSION, "Aguardando a permissão na tela do Android.", "Verificar permissão")
                if (resumed) handler.postDelayed(externalPoll, 1000L)
            }
            Outcome.WAITING_INSTALLER -> {
                show(Phase.CONFIRM_ANDROID, "Conclua a instalação na janela do Android.", "Verificar instalação")
                if (resumed) handler.postDelayed(externalPoll, 1000L)
            }
        }
        return true
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        externalLauncher?.unregister()
        externalLauncher = null
        worker.shutdownNow()
        historyWorker.shutdownNow()
        super.onDestroy()
    }

    private fun show(
        phase: Phase,
        message: String,
        label: String? = null,
        percent: Int? = null,
        waitTitle: String? = null
    ) {
        shownPhase = phase
        val title = when (phase) {
            Phase.CHECKING -> "Verificando atualizações"
            Phase.CURRENT -> "Você está em dia"
            Phase.AVAILABLE -> "Atualização disponível"
            Phase.DOWNLOADING -> "Baixando atualização"
            Phase.WAITING_DOWNLOAD -> waitTitle ?: "Download em espera"
            Phase.VALIDATING -> "Verificando o arquivo"
            Phase.READY -> "Pronto para instalar"
            Phase.PERMISSION -> "Permissão de instalação"
            Phase.CONFIRM_ANDROID -> "Confirme no Android"
            Phase.NOT_INSTALLED -> "Atualização ainda não instalada"
            Phase.ERROR -> "Não foi possível atualizar"
            Phase.CANCELLED -> "Download cancelado"
        }
        if (heading.text.toString() != title) heading.text = title
        if (installedVersion.text.toString() != installedLabel) installedVersion.text = installedLabel
        val tag = candidate?.tag ?: prefs.getString("tag", null).takeIf { downloadId != -1L }
        val size = candidate?.size ?: prefs.getLong("size", -1L)
        newVersionColumn.visibility = if (tag.isNullOrBlank()) View.GONE else View.VISIBLE
        versionDivider.visibility = newVersionColumn.visibility
        val available = tag?.let(::versionLabel).orEmpty()
        if (availableVersion.text.toString() != available) availableVersion.text = available
        sizeLabel.visibility = if (!tag.isNullOrBlank() && size > 0) View.VISIBLE else View.GONE
        val downloadSize = if (size > 0) android.text.format.Formatter.formatShortFileSize(this, size) else ""
        if (sizeLabel.text.toString() != downloadSize) sizeLabel.text = downloadSize
        renderNotes(phase)
        val detail = if (phase == Phase.AVAILABLE) "Seus dados são mantidos." else message
        status.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE
        if (status.text.toString() != detail) status.text = detail
        val canCancel = externalPhase == null && (phase == Phase.DOWNLOADING || phase == Phase.WAITING_DOWNLOAD ||
            phase == Phase.ERROR)
        val inProgress = phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.VALIDATING ||
            (phase == Phase.WAITING_DOWNLOAD && percent != null)
        progressRow.visibility = if (inProgress) View.VISIBLE else View.GONE
        val indeterminate = percent == null
        if (progress.isIndeterminate != indeterminate) progress.isIndeterminate = indeterminate
        if (percent != null) progress.progress = percent
        if (!canCancel) lastAnnouncedQuarter = 0
        val quarter = if (percent == null) 0 else percent / 25
        val announce = canCancel && quarter > lastAnnouncedQuarter
        if (announce) lastAnnouncedQuarter = quarter
        percentLabel.accessibilityLiveRegion = if (announce) View.ACCESSIBILITY_LIVE_REGION_POLITE
            else View.ACCESSIBILITY_LIVE_REGION_NONE
        val percentText = percent?.let { "$it%" }.orEmpty()
        if (percentLabel.text.toString() != percentText) {
            if (Build.VERSION.SDK_INT >= 30) {
                percentLabel.stateDescription = percent?.let { "$it por cento" }
            } else {
                percentLabel.contentDescription = percent?.let { "Progresso do download: $it por cento" }
            }
            percentLabel.text = percentText
        }
        percentLabel.visibility = if (percent != null) View.VISIBLE else View.GONE
        val primary = label ?: when (phase) {
            Phase.AVAILABLE -> "Baixar atualização"
            Phase.CURRENT, Phase.CANCELLED -> "Verificar novamente"
            Phase.ERROR -> "Tentar novamente"
            else -> null
        }
        action.visibility = if (primary == null) View.GONE else View.VISIBLE
        if (primary != null) action.text = primary
        action.isEnabled = !busy
        cancel.visibility = if (canCancel && downloadId != -1L && !isCancelRequested()) View.VISIBLE else View.GONE
        cancel.isEnabled = !busy && downloadId != -1L
    }

    private fun renderNotes(phase: Phase) {
        val showCandidateNotes = phase == Phase.AVAILABLE && candidate != null
        val showInstalledNotes = !showCandidateNotes && candidate == null && downloadId == -1L &&
            (phase == Phase.CURRENT || phase == Phase.CHECKING || phase == Phase.ERROR || phase == Phase.CANCELLED)
        releaseNotesSection.visibility = if (showCandidateNotes || showInstalledNotes) View.VISIBLE else View.GONE
        val notesVersion = when {
            showCandidateNotes -> candidate?.tag?.let { "Versão ${versionLabel(it)}" }.orEmpty()
            showInstalledNotes -> "Versão $installedLabel · instalada"
            else -> ""
        }
        val notes = when {
            showCandidateNotes -> candidate?.notes ?: ReleaseNotes.UNAVAILABLE
            showInstalledNotes -> installedNotes
            else -> ""
        }
        if (releaseNotesVersion.text.toString() != notesVersion) releaseNotesVersion.text = notesVersion
        if (releaseNotesText.text.toString() != notes) releaseNotesText.text = notes
        renderVersionHistory(showInstalledNotes)
    }

    private fun renderVersionHistory(installedCardVisible: Boolean) {
        val entries=VersionHistory.visibleRows(versionHistory,historyInstalledCode,installedCardVisible)
        val key=installedCardVisible to entries
        if (historyRenderKey==key) return
        historyRenderKey=key
        historySubtitle.text=if (installedCardVisible) "A versão instalada está acima · até 9 versões anteriores"
            else "Até 10 versões, da instalada para trás"
        historyEntries.removeAllViews()
        if (entries.isEmpty()) {
            historyEntries.addView(label("As versões anteriores ainda não estão disponíveis neste aparelho.",14f,palette.secondary))
            return
        }
        entries.forEach { entry ->
            val panel=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(dp(14),dp(12),dp(14),dp(12))
                background=UiDesign.rounded(this@AppUpdateActivity,screenColor,14)
                val suffix=if (entry.code==historyInstalledCode) " · instalada" else ""
                addView(label("Versão 1.0.${entry.code}$suffix",15f,greenText,true).apply { markHeading(this) })
                addView(label(entry.notes ?: ReleaseNotes.UNAVAILABLE,14f,palette.text).apply {
                    setLineSpacing(dp(4).toFloat(),1f)
                },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
            }
            historyEntries.addView(panel,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        }
    }

    private fun versionLabel(raw: String) = raw.removePrefix("v").removePrefix("V")

    private fun <T> background(task: () -> T, failure: () -> Unit = {},
                               stillCurrent: () -> Boolean = { true }, success: (T) -> Unit) {
        busy = true
        action.isEnabled = false
        cancel.isEnabled = false
        worker.execute {
            val result = runCatching(task)
            handler.post {
                if (isDestroyed || isFinishing) return@post
                busy = false
                if (!stillCurrent()) {
                    if (resumed) resumeDownloadOrCheck()
                    return@post
                }
                result.fold(success, { error ->
                    failure()
                    show(Phase.ERROR, if (error is IllegalStateException) error.message ?: "Falha na atualização."
                        else "Não foi possível atualizar. Verifique a conexão e o espaço livre e tente novamente.")
                })
            }
        }
    }

    private fun resumeDownloadOrCheck() {
        if (busy || externalPhase != null) return
        handler.removeCallbacks(poll)
        if (reconcileInstalledDownload() || resumePendingCancel()) return
        val id = downloadId
        if (id == -1L) {
            val available = candidate
            if (available != null && ReleasePolicy.isNewer(available.tag, installedCode())) {
                rememberOfficialRelease(available)
                show(Phase.AVAILABLE, "A atualização mantém seus dados. Depois do download, confirme a instalação no Android.")
                return
            }
            candidate = null
            show(Phase.CHECKING, "Consultando o repositório oficial.")
            background(task = { ReleaseClient.latest() }) { release ->
                rememberOfficialRelease(release)
                if (!ReleasePolicy.isNewer(release.tag, installedCode())) {
                    show(Phase.CURRENT, "Seu aplicativo já está atualizado.")
                } else {
                    candidate = release
                    show(Phase.AVAILABLE, "A atualização mantém seus dados. Depois do download, confirme a instalação no Android.")
                }
            }
            return
        }
        queryDownload(id)
    }

    private data class DownloadState(val status: Int, val reason: Int, val done: Long, val total: Long)
    private data class DownloadQuery(val observation: QueryObservation, val state: DownloadState? = null)

    private fun presentSlowQuery() {
        val active = queryGate.current() ?: return
        if (!resumed || busy || externalPhase != null || downloadId < 0L || isCancelRequested()) return
        val remaining = UpdateRecoveryPolicy.QUERY_WAIT_MS - (SystemClock.elapsedRealtime() - active.startedAt)
        if (remaining > 0) {
            handler.removeCallbacks(queryTimeout)
            handler.postDelayed(queryTimeout, remaining)
            return
        }
        show(Phase.WAITING_DOWNLOAD, "O Android ainda não respondeu à consulta. O download não foi apagado; aguarde ou cancele.",
            label = "Verificar agora", waitTitle = "Aguardando o Android")
    }

    /** DownloadManager owns byte/range resumption. One query may be in flight; never queue retries. */
    private fun queryDownload(id: Long) {
        if (isCancelRequested(id)) return
        val lease = queryGate.tryStart(id, SystemClock.elapsedRealtime())
        if (lease == null) {
            presentSlowQuery()
            // The old Activity may no longer be alive to post its callback. Check the gate
            // without submitting another provider call or creating another thread.
            if (resumed) handler.postDelayed(poll, 700L)
            return
        }
        handler.removeCallbacks(queryTimeout)
        handler.postDelayed(queryTimeout, UpdateRecoveryPolicy.QUERY_WAIT_MS)
        queryWorker.execute {
            val result = runCatching {
                val cursor = downloads.query(DownloadManager.Query().setFilterById(id))
                if (cursor == null) DownloadQuery(QueryObservation.NULL_CURSOR)
                else cursor.use {
                    if (!it.moveToFirst()) DownloadQuery(QueryObservation.EMPTY_CURSOR)
                    else {
                        val state = DownloadState(
                            it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                            it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                            it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                            it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)))
                        DownloadQuery(if (state.status == DownloadManager.STATUS_FAILED) QueryObservation.FAILED
                            else QueryObservation.AVAILABLE, state)
                    }
                }
            }.getOrElse { DownloadQuery(QueryObservation.EXCEPTION) }
            queryGate.complete(lease)
            handler.post {
                // An older completion may deliver after the foreground started a new lease.
                if (queryGate.current() == null) handler.removeCallbacks(queryTimeout)
                if (isDestroyed || isFinishing || !resumed || busy || externalPhase != null || isCancelRequested() ||
                    !queryGate.isLatest(lease)) return@post
                if (!UpdateRecoveryPolicy.isCurrentQuery(id, downloadId, isCancelRequested(id))) {
                    // A canceled/replaced attempt cannot advance or clear its successor.
                    if (downloadId != -1L && externalPhase == null) handler.post(poll)
                    return@post
                }
                presentDownloadState(result)
            }
        }
    }

    private fun presentDownloadState(query: DownloadQuery) {
        val current = query.state
        if (current == null) {
            if (UpdateRecoveryPolicy.shouldClearDownload(query.observation)) {
                clearDownload(removeFromManager = false)
                show(Phase.ERROR, "O download não está mais disponível. Tente novamente.")
            } else show(Phase.ERROR, "Não foi possível consultar o download. O progresso foi mantido; tente novamente.")
            return
        }
        when (current.status) {
            DownloadManager.STATUS_SUCCESSFUL -> validateAndInstall()
            DownloadManager.STATUS_FAILED -> {
                val reason = when (current.reason) {
                    DownloadManager.ERROR_CANNOT_RESUME -> "O Android não conseguiu retomar o download. Baixe novamente."
                    DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Não há espaço livre suficiente. Libere espaço e tente novamente."
                    DownloadManager.ERROR_FILE_ALREADY_EXISTS, DownloadManager.ERROR_FILE_ERROR,
                    DownloadManager.ERROR_DEVICE_NOT_FOUND -> "Não foi possível salvar o APK. Confira o armazenamento e tente novamente."
                    DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_UNHANDLED_HTTP_CODE,
                    DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "O servidor ou a conexão interrompeu o download. Tente novamente."
                    else -> "O download falhou (código ${current.reason}). Tente novamente."
                }
                if (UpdateRecoveryPolicy.shouldClearDownload(query.observation)) clearDownload()
                show(Phase.ERROR, reason)
            }
            DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> {
                if (current.done > ReleasePolicy.MAX_APK_BYTES || current.total > ReleasePolicy.MAX_APK_BYTES) {
                    clearDownload()
                    show(Phase.ERROR, "O arquivo excede o tamanho permitido.")
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (lastProgressId != downloadId || lastProgressBytes != current.done) {
                    lastProgressId = downloadId
                    lastProgressBytes = current.done
                    lastProgressAt = now
                }
                val stalled = UpdateRecoveryPolicy.isStalled(lastProgressAt, now)
                val total = current.total
                val done = current.done
                val percent = if (total > 0) (100 * done / total).coerceIn(0, 100).toInt() else null
                val backNote = if (stalled) "O Android ainda está tentando. O progresso foi mantido; você pode verificar ou cancelar."
                    else "Voltar não cancela o download."
                when (current.status) {
                    DownloadManager.STATUS_PAUSED -> {
                        val title = when (current.reason) {
                            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Aguardando conexão"
                            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Aguardando Wi-Fi"
                            DownloadManager.PAUSED_WAITING_TO_RETRY -> "Aguardando nova tentativa"
                            else -> "Download em espera"
                        }
                        show(Phase.WAITING_DOWNLOAD, backNote, label = if (stalled) "Verificar agora" else null,
                            percent = percent, waitTitle = title)
                    }
                    DownloadManager.STATUS_PENDING ->
                        show(Phase.WAITING_DOWNLOAD, backNote, label = if (stalled) "Verificar agora" else null,
                            percent = percent, waitTitle = "Na fila para baixar")
                    else -> if (stalled) show(Phase.WAITING_DOWNLOAD, backNote, label = "Verificar agora",
                            percent = percent, waitTitle = "Download sem avanço")
                        else show(Phase.DOWNLOADING, backNote, percent = percent)
                }
                if (resumed) handler.postDelayed(poll, 700L)
            }
            else -> {
                show(Phase.WAITING_DOWNLOAD, "Voltar não cancela o download.")
                if (resumed) handler.postDelayed(poll, 700L)
            }
        }
    }

    private fun startDownload(release: AppRelease) {
        if (busy || cancelingId != -1L || downloadId != -1L) return
        if (queryGate.current() != null) {
            show(Phase.ERROR, "Uma consulta anterior do Android ainda está em andamento. Não iniciaremos outro download até ela terminar.", "Tentar novamente")
            return
        }
        if (!ReleasePolicy.isNewer(release.tag, installedCode())) {
            candidate = null
            show(Phase.CURRENT, "Seu aplicativo já está atualizado.")
            return
        }
        try {
            val file = apkFile()
            file.parentFile?.mkdirs()
            check(!file.exists() || file.delete()) { "Não foi possível preparar o download." }
            val request = DownloadManager.Request(Uri.parse(release.url))
                .setTitle("Atualização ${release.tag}")
                .setDescription("inDrive Mapa Rotas")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(file))
            val newId = downloads.enqueue(request)
            if (!prefs.edit().putLong("download_id", newId).putString("tag", release.tag)
                    .putString("digest", release.digest).putLong("size", release.size).commit()) {
                downloads.remove(newId)
                error("Não foi possível salvar o estado do download.")
            }
            candidate = null
            resumeDownloadOrCheck()
        } catch (_: Exception) {
            show(Phase.ERROR, "Não foi possível iniciar o download. Verifique o espaço livre.")
        }
    }

    @Suppress("DEPRECATION")
    private fun code(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    private fun installedCode() = code(packageManager.getPackageInfo(packageName, 0))

    private fun apkFile(): File {
        val directory = getExternalFilesDir(null) ?: error("Armazenamento indisponível.")
        return File(directory, "updates/update.apk")
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return signatures.orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    @Suppress("DEPRECATION")
    private fun validateAndInstall() {
        if (isCancelRequested()) return
        val tag = prefs.getString("tag", "").orEmpty()
        if (ReleasePolicy.versionCode(tag) == null) {
            clearDownload()
            show(Phase.ERROR, "O registro da versão é inválido. Consulte novamente.")
            return
        }
        if (!ReleasePolicy.isNewer(tag, installedCode())) {
            clearDownload()
            show(Phase.CURRENT, "Seu aplicativo já está atualizado.")
            return
        }
        val id = downloadId
        val expectedSize = prefs.getLong("size", -1L)
        val expectedDigest = prefs.getString("digest", "").orEmpty()
        show(Phase.VALIDATING, "Conferindo a integridade e a assinatura do arquivo.")
        background(task = {
            val file = apkFile()
            check(file.isFile && file.length() == expectedSize && file.length() in 1..ReleasePolicy.MAX_APK_BYTES) {
                "O APK está incompleto. Baixe novamente."
            }
            if (expectedDigest.isNotEmpty()) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
                }
                check("sha256:${hex(digest.digest())}".equals(expectedDigest, true)) { "O APK baixado não corresponde à release. Baixe novamente." }
            }
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags) ?: error("O arquivo não é um APK válido.")
            val installed = packageManager.getPackageInfo(packageName, flags)
            check(ReleasePolicy.validArchive(archive.packageName, packageName, code(archive), code(installed), tag, signers(installed), signers(archive))) {
                "O APK não é uma atualização compatível com esta instalação (versão, app ou assinatura diferente)."
            }
            check((archive.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) <= Build.VERSION.SDK_INT) { "Esta atualização exige uma versão mais recente do Android." }
        }, failure = { clearDownload() }, stillCurrent = { UpdateRecoveryPolicy.isCurrentQuery(id, downloadId, isCancelRequested(id)) }) {
            validatedId = id
            readyToInstall = true
            if (resumed && hasWindowFocus()) install()
            else show(Phase.READY, "Arquivo verificado. Confirme a instalação no Android.", "Instalar atualização")
        }
    }

    @Suppress("DEPRECATION")
    private fun install() {
        if (externalPhase != null || !resumed || isCancelRequested()) return
        if (!readyToInstall || !UpdateRecoveryPolicy.isCurrentQuery(validatedId, downloadId)) {
            readyToInstall = false
            resumeDownloadOrCheck()
            return
        }
        readyToInstall = false
        validatedId = -1L
        try {
            if (reconcileInstalledDownload()) return
            if (!packageManager.canRequestPackageInstalls()) {
                beginExternalFlow(ExternalPhase.PERMISSION,
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                reconcileExternalFlow()
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.updates", apkFile())
            // ACTION_INSTALL_PACKAGE supports an explicit result, unlike ACTION_VIEW.
            // Android remains responsible for confirmation, policy and installation.
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                putExtra(Intent.EXTRA_RETURN_RESULT, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("Atualização", uri)
            }
            beginExternalFlow(ExternalPhase.INSTALLER, intent)
            reconcileExternalFlow()
        } catch (_: Exception) {
            rememberRetry(Outcome.NOT_INSTALLED)
            clearExternalFlow()
            show(Phase.ERROR, "Não foi possível abrir o instalador. Verifique se a instalação de apps está permitida.", "Tentar instalar")
        }
    }

    private fun beginExternalFlow(phase: ExternalPhase, intent: Intent) {
        check(externalPhase == null)
        val token = UUID.randomUUID().toString()
        check(prefs.edit().remove("retry_phase").putString("external_phase", phase.name).putString("external_token", token)
            .putLong("external_started_at", SystemClock.elapsedRealtime()).commit()) {
            "Não foi possível salvar o estado da instalação."
        }
        registerExternalResult(token)
        checkNotNull(externalLauncher).launch(intent)
    }

    /** An explicit cancellation may itself need Binder I/O. Keep the request ID until confirmed. */
    private fun resumePendingCancel(): Boolean {
        val id = downloadId
        if (!isCancelRequested(id)) return false
        if (prefs.getBoolean("cancel_failed", false)) {
            show(Phase.ERROR, "O Android não confirmou o cancelamento. A atualização continua bloqueada; tente cancelar novamente.",
                "Tentar cancelar")
        } else if (cancelingId == -1L && !busy) cancelDownload()
        else show(Phase.WAITING_DOWNLOAD, "Aguardando confirmação do Android. Você pode voltar e retornar depois.",
            waitTitle = "Cancelando download")
        return true
    }

    private fun cancelDownload() {
        val id = downloadId
        if (id < 0L || busy || cancelingId != -1L || externalPhase != null) return
        if (!prefs.edit().putLong("cancel_requested", id).putBoolean("cancel_failed", false).commit()) {
            show(Phase.ERROR, "Não foi possível registrar o cancelamento. Tente novamente.")
            return
        }
        handler.removeCallbacks(poll)
        handler.removeCallbacks(queryTimeout)
        cancelingId = id
        show(Phase.WAITING_DOWNLOAD, "Aguardando confirmação do Android. Você pode voltar e retornar depois.",
            waitTitle = "Cancelando download")
        background(task = { runCatching { downloads.remove(id) } },
            stillCurrent = { UpdateRecoveryPolicy.isCurrentQuery(id, downloadId).also { if (!it) cancelingId = -1L } }) { result ->
            cancelingId = -1L
            if (result.isSuccess) {
                // Zero also means it had already been removed; this exact ID cannot be reused.
                clearDownload(removeFromManager = false)
                show(Phase.CANCELLED, "Você pode consultar novamente quando quiser.")
            } else {
                // Never let a previously started successful query launch the installer after
                // the user canceled (even if the Android provider could not remove the row).
                prefs.edit().putBoolean("cancel_failed", true).commit()
                show(Phase.ERROR, "O Android não confirmou o cancelamento. A instalação foi bloqueada; tente cancelar novamente.",
                    "Tentar cancelar")
            }
        }
    }

    private fun clearDownload(removeFromManager: Boolean = true) {
        clearExternalFlow()
        val id = downloadId
        if (removeFromManager && id != -1L) runCatching { downloads.remove(id) }
        prefs.edit().clear().commit()
        handler.removeCallbacks(poll)
        handler.removeCallbacks(queryTimeout)
        handler.removeCallbacks(externalPoll)
        cancelingId = -1L
        lastProgressId = -1L
        lastProgressBytes = -1L
        lastProgressAt = 0L
        validatedId = -1L
        readyToInstall = false
    }
}
