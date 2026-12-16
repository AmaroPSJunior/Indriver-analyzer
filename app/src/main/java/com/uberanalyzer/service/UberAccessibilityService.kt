package com.uberanalyzer.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.ocr.MlKitScreenOcrEngine
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.uberanalyzer.model.InDriverJsonFormatter
import com.uberanalyzer.parser.RideParser
import android.location.Geocoder
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class UberAccessibilityService : AccessibilityService() {
    
    private val destinationMemory = com.uberanalyzer.parser.RideDestinationMemory()
    private val executor = Executors.newSingleThreadExecutor()
    private val destinationFilterExecutor = Executors.newSingleThreadExecutor()
    private val destinationCoordinateCache = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val directionRoadLookup = DirectionRoadLookup()
    @Volatile
    private var isTaskPending = false
    private var lastScanTime = 0L
    @Volatile private var recentRides = emptyList<com.uberanalyzer.model.InDriverRide>()
    @Volatile private var recentWindow: android.graphics.Rect? = null
    @Volatile private var capturedAt = 0L
    @Volatile private var scanStartedAt = 0L
    @Volatile private var selectionInvalidatedAt = 0L
    
    private val scanHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var destroyed = false
    @Volatile private var gesturePending = false
    @Volatile private var destinationFilterCheckPending = false
    @Volatile private var nextScanAfter = 0L
    private data class RegionWindow(val id: Int, val packageName: String, val bounds: android.graphics.Rect)
    private data class RegionScan(
        val captureAt: Long,
        val screenRevision: Long,
        val session: RegionDismissSession.Active,
        val window: RegionWindow
    )
    private data class RegionCapture(val scan: RegionScan, val rides: List<com.uberanalyzer.model.InDriverRide>)
    private data class RegionKey(val pickup: String, val dropoff: String, val cents: Long)
    @Volatile private var regionScreenRevision = 0L
    @Volatile private var regionScan: RegionScan? = null
    @Volatile private var regionCapture: RegionCapture? = null
    private data class RegionHold(
        val session: RegionDismissSession.Active,
        val window: RegionWindow,
        val attempts: RegionDismissPolicy.AttemptLedger<RegionKey>
    )
    private var regionHold: RegionHold? = null

    private data class SelectionRequest(
        val identity: RideSelection.Identity,
        val requestedAt: Long,
        val result: (String) -> Unit
    )
    @Volatile private var pendingSelection: SelectionRequest? = null

    fun requestOpenRide(pickup: String, dropoff: String, price: Double, result: (String) -> Unit) {
        if (destroyed || gesturePending) {
            result("Aguarde o gesto atual e tente novamente.")
            return
        }
        if (findRideWindowBounds(inDriveOnly = true) == null) {
            result("Mantenha a lista do inDrive visível em tela dividida para selecionar a corrida.")
            return
        }
        val request = SelectionRequest(RideSelection.Identity(pickup, dropoff, price), android.os.SystemClock.elapsedRealtime(), result)
        pendingSelection = request
        // Reuse a current, uniquely matched capture before scheduling any new OCR.
        tryOpenRequestedRide(recentRides, recentWindow)
        if (pendingSelection !== request) return
        scanHandler.postDelayed({
            if (pendingSelection === request) {
                pendingSelection = null
                result("Não foi possível identificar uma única corrida na lista atual. Atualize o mapa e tente novamente.")
            }
        }, 8000L)
        requestImmediateInDriverScan()
    }

    private fun tryOpenRequestedRide(rides: List<com.uberanalyzer.model.InDriverRide>, bounds: android.graphics.Rect?) {
        val request = pendingSelection ?: return
        val scanTime = capturedAt
        if (bounds == null || !RideSelection.isFresh(scanTime, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return
        val index = RideSelection.findUnique(request.identity, rides.map {
            RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price)
        }) ?: return
        val y = rides[index].screenRowY ?: return
        val open = Runnable {
            val now = android.os.SystemClock.elapsedRealtime()
            if (destroyed || pendingSelection !== request || gesturePending || recentRides !== rides ||
                now - request.requestedAt >= 8000L || !RideSelection.isFresh(scanTime, now, selectionInvalidatedAt) ||
                bounds != findRideWindowBounds(inDriveOnly = true) || y <= bounds.top || y >= bounds.bottom) return@Runnable
            pendingSelection = null
            gesturePending = true
            val path = android.graphics.Path().apply { moveTo(bounds.exactCenterX(), y.toFloat()) }
            val gesture = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 1)).build()
            fun finish(message: String) {
                nextScanAfter = android.os.SystemClock.elapsedRealtime() + 2000L
                gesturePending = false
                recentRides = emptyList()
                recentWindow = null
                request.result(message)
            }
            try {
                val sent = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                        finish("Toque enviado à corrida correspondente no inDrive.")
                    }
                    override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                        finish("O toque foi cancelado. Tente novamente.")
                    }
                }, scanHandler)
                if (!sent) finish("Não foi possível enviar o toque ao inDrive.")
            } catch (_: Exception) {
                finish("Não foi possível enviar o toque ao inDrive.")
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) open.run()
        else scanHandler.post(open)
    }

    private val autoHideMonitor = object : Runnable {
        override fun run() {
            if (destroyed) return
            val settings = com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService)
            if (pendingSelection != null || settings.getAutoHideEnabled() || settings.getDestinationDirectionFilterEnabled() ||
                RegionDismissSession.needsVisualScan || RegionDismissSession.active != null) {
                requestImmediateInDriverScan()
            }
            scanHandler.postDelayed(this, 1800L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString()?.lowercase(java.util.Locale.getDefault()) ?: ""
        
        // Support all inDrive package names, Uber, plus allow system/multi-window events
        val isTargetApp = pkg.contains("indrive") || pkg.contains("indriver") || 
                          pkg.contains("rubus") || pkg.contains("ubercab") || 
                          pkg.contains("sinet")

        val now = System.currentTimeMillis()

        if (isTargetApp && (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            selectionInvalidatedAt = android.os.SystemClock.elapsedRealtime()
            if (isExactInDrivePackage(pkg)) regionScreenRevision++
        }

        // Debounce scan calls to prevent CPU & memory overload
        if (isTaskPending || (now - lastScanTime < 800)) return

        if (!isTargetApp) {
            // In split-screen mode, events might come from system UI or our app while inDrive is visible.
            // Allow a periodic scan if at least 1.5 seconds have passed
            if (now - lastScanTime < 1500) return
        }

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && 
            event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return

        if (now - lastLogTime > 8000) {
            lastLogTime = now
            sendDebugLog("⚡ Vigiando inDriver [Captura Ativa em Tela Dividida]...")
        }

        requestImmediateInDriverScan()
    }

    private fun performInDriverScan() {
        val targetBounds = findRideWindowBounds(inDriveOnly = true)
        if (targetBounds == null) {
            try { processInDriverRides(emptyList(), isOcrSource = false) } finally { isTaskPending = false }
            return
        }
        // Step 1: Attempt direct ML Kit OCR screen capture if Android 11+
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            MlKitScreenOcrEngine.captureAndProcessScreen(
                this,
                targetBounds,
                object : MlKitScreenOcrEngine.OcrResultCallback {
                    override fun onOcrCompleted(
                        extractedText: String, fullImage: android.graphics.Bitmap?,
                        textBlocks: List<MlKitScreenOcrEngine.OcrBlock>,
                        lines: List<MlKitScreenOcrEngine.OcrLine>
                    ) {
                        try {
                            if (destroyed) return
                            if (targetBounds != findRideWindowBounds(inDriveOnly = true)) {
                                performFallbackAccessibilityScan()
                                return
                            }
                            val rideLines = lines.filter { it.boundingBox?.let(targetBounds::contains) == true }
                            val spatial = RideParser.parseInDriverSpatialLines(
                                rideLines, fullImage, includeAddresslessCards = true
                            )
                            // Keep the calibrated experimental parser observational and inside the same window.
                            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && fullImage != null) {
                                runCatching {
                                    val trialLines = rideLines.map { line ->
                                        com.uberanalyzer.parser.StrictSpatialRideParser.Line(line.text, line.boundingBox?.let {
                                            com.uberanalyzer.parser.StrictSpatialRideParser.Box(
                                                it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble()
                                            )
                                        })
                                    }
                                    com.uberanalyzer.parser.SpatialParserTrial.compare(
                                        trialLines, fullImage.width, fullImage.height, spatial.size
                                    )?.let { report ->
                                        Log.d("SpatialParserTrial", "legacy=${report.legacyRideCount}, strict=${report.strict.rides.size}, rejected=${report.strict.rejectedCards}")
                                    }
                                }.onFailure { Log.w("SpatialParserTrial", "Trial failed without changing the production parser.") }
                            }
                            val fallback = if (spatial.isEmpty() || spatial.any { !RideCaptureRecovery.hasBothAddresses(it) }) {
                                readPositionedAccessibilityRides(targetBounds)
                            } else emptyList()
                            val rides = RideCaptureRecovery.resolve(spatial, fallback) {
                                RideParser.parseInDriverList(rideLines.joinToString(" | ") { it.text })
                            }
                            val sourceIsOcr = spatial.isNotEmpty() || fallback.isEmpty()
                            processInDriverRides(rides, isOcrSource = sourceIsOcr, capturedWindow = targetBounds)
                        } finally { isTaskPending = false }
                    }

                    override fun onError(error: Exception) {
                        try { if (!destroyed) performFallbackAccessibilityScan() } finally { isTaskPending = false }
                    }
                }
            )
        } else {
            try { performFallbackAccessibilityScan() } finally { isTaskPending = false }
        }
    }

    private fun isRidePackage(pkg: String): Boolean =
        pkg.contains("indrive", true) || pkg.contains("rubus", true) || pkg.contains("sinet", true) || pkg.contains("ubercab", true)

    private fun isExactInDrivePackage(pkg: String): Boolean = pkg.lowercase(Locale.ROOT) in setOf(
        "sinet.startup.indriver", "com.indriver.android", "com.indrive.driver", "com.indriver"
    )

    private fun findRideWindowBounds(
        inDriveOnly: Boolean = pendingSelection != null, exactInDrive: Boolean = false
    ): android.graphics.Rect? {
        fun matches(pkg: String) = if (exactInDrive) isExactInDrivePackage(pkg)
            else isRidePackage(pkg) && (!inDriveOnly || !pkg.contains("ubercab", true))
        return try {
            windows?.firstNotNullOfOrNull { window ->
                val root = window.root ?: return@firstNotNullOfOrNull null
                try {
                    if (matches(root.packageName?.toString().orEmpty())) {
                        android.graphics.Rect().also { window.getBoundsInScreen(it) }.takeUnless { it.isEmpty }
                    } else null
                } finally { root.recycle() }
            } ?: rootInActiveWindow?.let { root ->
                try {
                    if (matches(root.packageName?.toString().orEmpty())) {
                        android.graphics.Rect().also { root.getBoundsInScreen(it) }.takeUnless { it.isEmpty }
                    } else null
                } finally { root.recycle() }
            }
        } catch (_: Exception) { null }
    }

    /** Require both application panes and one exact inDrive window ID, not just its bounds. */
    private fun findRegionWindow(): RegionWindow? = runCatching {
        val applicationWindows = windows.orEmpty().mapNotNull { window ->
            if (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            val root = window.root ?: return@mapNotNull null
            try {
                val name = root.packageName?.toString() ?: return@mapNotNull null
                val bounds = android.graphics.Rect().also { window.getBoundsInScreen(it) }
                RegionWindow(window.id, name, bounds).takeUnless { bounds.isEmpty }
            } finally { root.recycle() }
        }
        val inDrive = applicationWindows.singleOrNull { isExactInDrivePackage(it.packageName) } ?: return null
        val analyzer = applicationWindows.singleOrNull { it.packageName == packageName } ?: return null
        inDrive.takeUnless { android.graphics.Rect.intersects(it.bounds, analyzer.bounds) }
    }.getOrNull()

    private fun performFallbackAccessibilityScan() {
        val bounds = findRideWindowBounds(inDriveOnly = true)
        val rides = bounds?.let(::readPositionedAccessibilityRides).orEmpty()
        processInDriverRides(rides, isOcrSource = false, capturedWindow = bounds)
    }

    private fun readPositionedAccessibilityRides(bounds: Rect): List<InDriverRide> {
        val lines = mutableListOf<MlKitScreenOcrEngine.OcrLine>()
        fun readRoot(root: AccessibilityNodeInfo) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                if (isRidePackage(pkg) && !pkg.contains("ubercab", true)) collectPositionedText(root, lines)
            } finally { root.recycle() }
        }
        return try {
            val target = windows?.firstOrNull { window -> Rect().also(window::getBoundsInScreen) == bounds }
            target?.root?.let(::readRoot)
            if (lines.isEmpty()) rootInActiveWindow?.let(::readRoot)
            val visible = lines.filter { it.boundingBox?.let(bounds::contains) == true }
                .distinctBy { it.text to it.boundingBox }
            RideParser.parseInDriverSpatialLines(visible, includeAddresslessCards = true)
        } catch (e: Exception) {
            Log.w("UberAccessibility", "Leitura dos elementos da tela falhou (${e.javaClass.simpleName}).")
            emptyList()
        }
    }

    @Synchronized
    private fun processInDriverRides(
        rides: List<com.uberanalyzer.model.InDriverRide>,
        isOcrSource: Boolean,
        capturedWindow: android.graphics.Rect? = null,
        directionFilterAlreadyChecked: Boolean = false,
        directionFilterVerified: Boolean = false,
        directionEligibleIds: Set<String> = emptySet(),
        directionTargetKey: String? = null,
        directionTarget: DirectionPoint? = null,
        directionAlternativeId: String? = null,
        directionEstimatedIds: Set<String> = emptySet(),
        directionExtraMinutes: Map<String, Int> = emptyMap(),
        directionPoints: Map<String, Pair<DirectionPoint, DirectionPoint>> = emptyMap()
    ): Boolean {
        if (destinationFilterCheckPending && !directionFilterAlreadyChecked) return true
        if (rides.isEmpty()) com.uberanalyzer.overlay.RideBorderOverlay.clear()
        recentRides = rides
        recentWindow = capturedWindow?.let { android.graphics.Rect(it) }
        capturedAt = scanStartedAt
        regionCapture = regionScan?.takeIf { it.captureAt == capturedAt && it.window.bounds == capturedWindow &&
            it.session === RegionDismissSession.active && it.screenRevision == regionScreenRevision && rides.isNotEmpty() &&
            it.window == findRegionWindow() }?.let { RegionCapture(it, rides) }
        regionCapture?.let(::observeRegionProgress)
        tryOpenRequestedRide(rides, capturedWindow)
        if (rides.isEmpty()) {
            destinationMemory.update(emptyList(), System.currentTimeMillis())
            val settings = com.uberanalyzer.settings.SettingsManager(this)
            val selected = settings.getSelectedDestinationFilterAddress()
            if (settings.getDestinationDirectionFilterEnabled() && selected.isNotBlank()) {
                sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
                    setPackage(packageName)
                    putExtra("rides_json", "[]")
                    putExtra("direction_filter_verified", true)
                    putExtra("direction_filter_address", selected)
                    putStringArrayListExtra("direction_seen_offer_keys", arrayListOf())
                })
            }
            return false
        }

        val now = System.currentTimeMillis()
        if (!directionFilterAlreadyChecked && now - lastProcessedTime < 600) return false // Cooldown between overlay updates
        
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val directionFilterEnabled = settings.getDestinationDirectionFilterEnabled()
        if (directionFilterEnabled && !directionFilterAlreadyChecked && pendingSelection == null && !gesturePending) {
            if (!destinationFilterCheckPending) {
                destinationFilterCheckPending = true
                val snapshot = rides
                val targetAddress = settings.getSelectedDestinationFilterAddress()
                val reviewedAt = capturedAt
                val reviewedRevision = regionScreenRevision
                val reviewedSplitWindow = findRegionWindow()
                destinationFilterExecutor.execute {
                    val check = runCatching { resolveDirectionCandidates(snapshot, targetAddress) }
                        .getOrElse { DestinationDirectionCheck(null, emptyList()) }
                    fun roadOptIn() = com.uberanalyzer.settings.SettingsManager(this).let {
                        it.getDirectionRoadComparisonEnabled() && it.getDestinationDirectionFilterEnabled() &&
                            it.getSelectedDestinationFilterAddress() == targetAddress
                    }
                    val routingFix = if (roadOptIn())
                        DirectionLocation.currentPreciseGps(this, android.os.SystemClock.elapsedRealtime()) else null
                    val routed = if (routingFix != null && check.target != null) {
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        val exact = check.candidates.filter {
                            val verdict = DirectionFilterPolicy.evaluate(routingFix, check.target, it.pickup, it.dropoff, nowMs)
                            verdict == DirectionVerdict.TOWARD || verdict == DirectionVerdict.ALTERNATIVE
                        }
                        val points = exact.mapNotNull { entry ->
                            val from = entry.pickup ?: return@mapNotNull null
                            val to = entry.dropoff ?: return@mapNotNull null
                            entry.ride.id to (from to to)
                        }
                        val times = directionRoadLookup.lookup(routingFix.point, check.target, points.map { it.second }) {
                            roadOptIn() && DirectionLocation.currentPreciseGps(this, android.os.SystemClock.elapsedRealtime())?.point == routingFix.point
                        }
                        points.map { it.first }.zip(times).toMap()
                    } else emptyMap()
                    scanHandler.post {
                        destinationFilterCheckPending = false
                        if (destroyed) return@post

                        val currentSettings = com.uberanalyzer.settings.SettingsManager(this)
                        if (pendingSelection != null || gesturePending || recentRides !== snapshot) {
                            requestImmediateInDriverScan()
                            return@post
                        }
                        if (!currentSettings.getDestinationDirectionFilterEnabled()) {
                            processInDriverRides(snapshot, isOcrSource, capturedWindow, directionFilterAlreadyChecked = true)
                            return@post
                        }
                        if (currentSettings.getSelectedDestinationFilterAddress() != targetAddress) {
                            requestImmediateInDriverScan()
                            return@post
                        }

                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        if (reviewedAt <= 0 || capturedAt != reviewedAt || nowMs - reviewedAt !in 0..8_000L ||
                            capturedWindow == null || capturedWindow != findRideWindowBounds(inDriveOnly = true, exactInDrive = true) ||
                            reviewedSplitWindow != findRegionWindow()) {
                            requestImmediateInDriverScan()
                            return@post
                        }
                        // Content changes can just be a countdown, but never stage a stale OCR offer.
                        val currentRevision = regionScreenRevision
                        if (currentRevision != reviewedRevision) {
                            val live = readPositionedAccessibilityRides(capturedWindow)
                            val liveIdentities = live.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
                            val matches = check.candidates.isNotEmpty() && check.candidates.all { entry ->
                                RideSelection.findUnique(RideSelection.Identity(entry.ride.pickupAddress,
                                    entry.ride.dropoffAddress, entry.ride.price), liveIdentities) != null
                            }
                            if (!matches || currentRevision != regionScreenRevision) {
                                requestImmediateInDriverScan()
                                return@post
                            }
                        }
                        val location = DirectionLocation.current(this, nowMs)
                        val precise = DirectionLocation.currentPreciseGps(this, nowMs)
                        val roadStillCurrent = currentSettings.getDirectionRoadComparisonEnabled() &&
                            routingFix != null && precise != null && location != null &&
                            DirectionFilterPolicy.closeEnoughForRoadProof(routingFix.point, precise.point) &&
                            DirectionFilterPolicy.closeEnoughForRoadProof(routingFix.point, location.point)
                        val assessments = check.candidates.associate { entry ->
                            entry.ride.id to DirectionFilterPolicy.assess(
                                location, check.target, entry.pickup, entry.dropoff, nowMs,
                                routed[entry.ride.id].takeIf { roadStillCurrent }
                            )
                        }
                        val visibleIds = assessments.filterValues { it.verdict == DirectionVerdict.TOWARD }.keys
                        val alternativeId = assessments.entries.filter { it.value.verdict == DirectionVerdict.ALTERNATIVE }
                            .minByOrNull { it.value.alternativeRank }?.key
                        val estimatedIds = assessments.filterValues { it.road == null }.keys
                        if (!DirectionFilterPolicy.usable(location, nowMs)) {
                            sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s). Filtro aguardando GPS preciso.")
                        } else if (check.target == null) {
                            sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s). O endereço-alvo do filtro não foi localizado.")
                        } else if (visibleIds.isEmpty()) {
                            sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s), nenhuma confirmada na direção do alvo.")
                        }
                        processInDriverRides(
                            snapshot, isOcrSource, capturedWindow, directionFilterAlreadyChecked = true,
                            directionFilterVerified = true, directionEligibleIds = visibleIds,
                            directionTargetKey = targetAddress, directionTarget = check.target,
                            directionAlternativeId = alternativeId, directionEstimatedIds = estimatedIds,
                            directionExtraMinutes = assessments.mapNotNull { (identity, assessment) ->
                                assessment.road?.extraSeconds()?.let { identity to kotlin.math.ceil(it / 60.0).toInt() }
                            }.toMap(),
                            directionPoints = check.candidates.mapNotNull { candidate ->
                                val pickup = candidate.pickup ?: return@mapNotNull null
                                val dropoff = candidate.dropoff ?: return@mapNotNull null
                                candidate.ride.id to (pickup to dropoff)
                            }.toMap()
                        )
                    }
                }
            }
            return true
        }

        val minKm = settings.getMinKmValue().toDouble()
        val autoHide = settings.getAutoHideEnabled()
        val maxRoutes = settings.getMaxRoutes()

        val visibleRouteLimit = if (directionFilterEnabled) minOf(maxRoutes, 3) else maxRoutes
        val visibleRides = if (directionFilterEnabled) rides.filter { it.id in directionEligibleIds } else rides
        val detectedRides = destinationMemory.update(visibleRides, now)
        val capturedRides = detectedRides.take(visibleRouteLimit)
        // Region projects after geometry verification. Other displays keep the original limit.
        val mapRides = if (RegionDismissSession.needsVisualScan) detectedRides else capturedRides
        val alternative = rides.singleOrNull { it.id == directionAlternativeId }
        if (directionFilterEnabled && capturedRides.isEmpty() && alternative == null) {
            com.uberanalyzer.overlay.RideBorderOverlay.clear()
            sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
                setPackage(packageName)
                putExtra("rides_json", "[]")
                putExtra("direction_filter_verified", directionFilterVerified)
                if (directionFilterVerified) {
                    putExtra("direction_filter_address", directionTargetKey)
                    putStringArrayListExtra("direction_seen_offer_keys", directionOfferKeys(rides))
                    directionTarget?.let {
                        putExtra("direction_target_latitude", it.latitude)
                        putExtra("direction_target_longitude", it.longitude)
                    }
                }
            })
            return true
        }
        // Draw only the routes actually sent to the map, preserving their order and colors.
        com.uberanalyzer.overlay.RideBorderOverlay.show(this, capturedRides, capturedWindow)
        if (capturedRides.isNotEmpty() || alternative != null) {
            lastProcessedTime = now

            if (autoHide && pendingSelection == null && !gesturePending && android.os.SystemClock.elapsedRealtime() >= nextScanAfter) {
                val values = (0..2).map { position ->
                    val ride = visibleRides.firstOrNull { it.screenListIndex == position }
                    ride?.earningsPerKm?.takeIf { it.isFinite() && it > 0.0 } ?: Double.POSITIVE_INFINITY
                }
                val protectedValues = values.map { rate ->
                    if (settings.getProtectHighProfitEnabled() && rate.isFinite() && rate >= settings.getProtectHighProfitRate()) Double.POSITIVE_INFINITY else rate
                }
                val index = AutoHidePolicy.firstBelowMinimum(protectedValues, minKm, rides.size)
                if (index != null && capturedWindow != null) {
                    val snapshot = recentRides
                    val intendedDirectionTarget = settings.getSelectedDestinationFilterAddress()
                    scanHandler.post {
                        val currentSettings = com.uberanalyzer.settings.SettingsManager(this)
                        val latestMinimum = currentSettings.getMinKmValue().toDouble()
                        if (!destroyed && pendingSelection == null && recentRides === snapshot && currentSettings.getAutoHideEnabled() &&
                            currentSettings.getDestinationDirectionFilterEnabled() == directionFilterEnabled &&
                            (!directionFilterEnabled || currentSettings.getSelectedDestinationFilterAddress() == intendedDirectionTarget) &&
                            AutoHidePolicy.firstBelowMinimum(values.map { rate ->
                                if (currentSettings.getProtectHighProfitEnabled() && rate.isFinite() && rate >= currentSettings.getProtectHighProfitRate()) Double.POSITIVE_INFINITY else rate
                            }, latestMinimum, snapshot.size) == index) {
                            performSwipeHideItem(index, automatic = true)
                        }
                    }
                }
            }

            val sourceName = if (isOcrSource) "ML Kit OCR (Pixels)" else "Acessibilidade (Nós)"
            sendDebugLog("📥 Capturadas ${capturedRides.size} corridas via $sourceName na Lista inDrive!")

            // CHECK HIGH PROFIT ALERT THRESHOLD AND SOUND BEEP ALARM
            val highProfitKmThreshold = settings.getHighProfitAlertKm().toDouble()
            val hasHighProfitRide = capturedRides.any { ride ->
                val eKm = if (ride.earningsPerKm > 0) ride.earningsPerKm else (if (ride.totalDistanceKm > 0) ride.price / ride.totalDistanceKm else 0.0)
                eKm >= highProfitKmThreshold && eKm > 0.0
            }
            if (hasHighProfitRide) {
                sendDebugLog("🔔 Corrida de Alta Lucratividade Detectada (>= R$ ${String.format(java.util.Locale.US, "%.2f", highProfitKmThreshold)}/km)! Disparando bip sonoro...")
                com.uberanalyzer.audio.SoundManager(this).playHighProfitAlert()
            }
            
            // BROADCAST ROUTE DIRECTLY TO SIDE-BY-SIDE MAP ACTIVITY & OVERLAY
            val bestRide = capturedRides.maxByOrNull { it.earningsPerKm } ?: checkNotNull(alternative)
            val intent = Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
                setPackage(packageName)
                putExtra("pickup_address", bestRide.pickupAddress)
                putExtra("dropoff_address", bestRide.dropoffAddress)
                putExtra("price", bestRide.price)
                putExtra("distance_km", bestRide.totalDistanceKm)
                putExtra("time_min", bestRide.estimatedTimeMin)
                putExtra("earnings_km", bestRide.earningsPerKm)
                putExtra("score", bestRide.score)
                putExtra("passenger", bestRide.passenger)
                putExtra("rating", bestRide.rating)
                putExtra("raw_text", bestRide.rawText)
                val mapJson = org.json.JSONArray()
                (mapRides + listOfNotNull(alternative)).forEach { ride ->
                    mapJson.put(ride.toJsonObject().apply {
                        if (directionFilterEnabled) {
                            put("direction_alternative", ride === alternative)
                            put("direction_estimated", ride.id in directionEstimatedIds)
                            directionExtraMinutes[ride.id]?.let { put("direction_extra_minutes", it) }
                            directionPoints[ride.id]?.let { (pickup, dropoff) ->
                                put("direction_pickup_lat", pickup.latitude); put("direction_pickup_lng", pickup.longitude)
                                put("direction_dropoff_lat", dropoff.latitude); put("direction_dropoff_lng", dropoff.longitude)
                            }
                        }
                    })
                }
                putExtra("rides_json", mapJson.toString())
                putExtra("region_capture_at", regionCapture?.scan?.captureAt ?: 0L)
                putExtra("direction_filter_verified", directionFilterEnabled && directionFilterVerified)
                if (directionFilterEnabled && directionFilterVerified) {
                    putExtra("direction_filter_address", directionTargetKey)
                    putStringArrayListExtra("direction_seen_offer_keys", directionOfferKeys(rides))
                    directionTarget?.let {
                        putExtra("direction_target_latitude", it.latitude)
                        putExtra("direction_target_longitude", it.longitude)
                    }
                }
            }
            sendBroadcast(intent)

            // SAVE TO HISTORY DATABASE
            val db = com.uberanalyzer.db.RideHistoryManager(this)
            capturedRides.forEach { ride ->
                val rideData = com.uberanalyzer.model.RideData(
                    price = ride.price,
                    distanceKm = ride.totalDistanceKm,
                    timeMin = ride.estimatedTimeMin,
                    category = com.uberanalyzer.model.RideCategory.INDRIVER_CITY,
                    raw = ride.rawText,
                    pickupAddress = ride.pickupAddress,
                    dropoffAddress = ride.dropoffAddress
                )
                db.saveRide(rideData, ride.score, com.uberanalyzer.model.ScoreRating.fromScore(ride.score).name)
            }

            return true
        }
        return false
    }

    private fun directionOfferKeys(rides: List<InDriverRide>): ArrayList<String> = ArrayList(
        rides.take(10).mapNotNull { ride ->
            if (!RideCaptureRecovery.hasBothAddresses(ride) || !ride.price.isFinite() || ride.price <= 0.0) return@mapNotNull null
            org.json.JSONArray().put(RideSelection.normalize(ride.pickupAddress))
                .put(RideSelection.normalize(ride.dropoffAddress)).put(ride.price).toString()
        }.distinct()
    )

    private data class DirectionCandidate(
        val ride: com.uberanalyzer.model.InDriverRide, val pickup: DirectionPoint?, val dropoff: DirectionPoint?
    )
    private data class DestinationDirectionCheck(val target: DirectionPoint?, val candidates: List<DirectionCandidate>)

    private fun resolveDirectionCandidates(
        rides: List<com.uberanalyzer.model.InDriverRide>, targetKey: String
    ): DestinationDirectionCheck {
        val target = DirectionFilterPolicy.pointFromKey(targetKey) ?: resolveDirectionFilterCoordinates(targetKey, userSelected = true)
            ?.let { DirectionPoint(it.first, it.second) }
        if (target == null) return DestinationDirectionCheck(null, emptyList())
        val candidates = rides.take(3).map { ride ->
            DirectionCandidate(
                ride,
                resolveDirectionFilterCoordinates(ride.pickupAddress)?.let { DirectionPoint(it.first, it.second) },
                resolveDirectionFilterCoordinates(ride.dropoffAddress)?.let { DirectionPoint(it.first, it.second) }
            )
        }
        return DestinationDirectionCheck(target, candidates)
    }

    private fun resolveDirectionFilterCoordinates(address: String, userSelected: Boolean = false): Pair<Double, Double>? {
        // A hand-entered target may be a neighborhood or landmark; OCR card fields stay stricter.
        if (userSelected) {
            if (address.trim().length !in 3..180 || !address.any { it.isLetter() }) return null
        } else if (!RideParser.isRealAddress(address) || com.uberanalyzer.parser.RideAddressParser.isApproximate(address)) return null
        val query = cleanDirectionFilterAddress(address)
        if (query.isBlank()) return null
        val cacheKey = "${if (userSelected) "target" else "house"}:$query"
        destinationCoordinateCache[cacheKey]?.let { cached ->
            return cached.takeUnless { it == Pair(0.0, 0.0) }
        }

        var resolved: Pair<Double, Double>? = null
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val candidates = Geocoder(this, Locale("pt", "BR")).getFromLocationName(query, if (userSelected) 1 else 5).orEmpty()
                    .filter { it.hasLatitude() && it.hasLongitude() && (userSelected ||
                        exactDirectionHouse(address, it.thoroughfare, it.subThoroughfare, it.countryCode,
                            listOf(it.subLocality, it.locality, it.subAdminArea, it.adminArea, it.postalCode))) }
                    .distinctBy { it.latitude to it.longitude }
                candidates.singleOrNull()?.let { resolved = it.latitude to it.longitude }
            }
        } catch (e: Exception) {
            Log.w("UberAccessibility", "Geocoder não resolveu endereço do filtro (${e.javaClass.simpleName}).")
        }

        if (resolved == null) {
            var connection: HttpURLConnection? = null
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                connection = (URL("https://nominatim.openstreetmap.org/search?format=json&q=$encoded&limit=1&countrycodes=br&addressdetails=1")
                    .openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "inDriveAnalyzer1.0 (Android)")
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                if (connection.responseCode == 200) {
                    val results = org.json.JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                    if (results.length() > 0) {
                        val item = results.getJSONObject(0)
                        val found = item.optJSONObject("address")
                        if (userSelected || exactDirectionHouse(address, found?.optString("road"),
                                found?.optString("house_number"), found?.optString("country_code"),
                                listOf("neighbourhood", "suburb", "city_district", "city", "town", "municipality", "state", "postcode")
                                    .map { found?.optString(it) })) {
                            resolved = Pair(item.getDouble("lat"), item.getDouble("lon"))
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("UberAccessibility", "Nominatim não resolveu endereço do filtro (${e.javaClass.simpleName}).")
            } finally {
                connection?.disconnect()
            }
        }

        if (resolved != null) {
            if (destinationCoordinateCache.size >= 160) destinationCoordinateCache.clear()
            destinationCoordinateCache[cacheKey] = checkNotNull(resolved)
        }
        return resolved
    }

    private fun exactDirectionHouse(
        input: String, street: String?, number: String?, countryCode: String?, places: List<String?>
    ): Boolean {
        val normalize = RideSelection::normalize
        if (normalize(countryCode.orEmpty()) != "br") return false
        val context = places.filterNotNull().map(normalize).toMutableList().apply {
            add("brasil")
            if ("sao paulo" in this || "estado de sao paulo" in this) add("sp")
        }
        return com.uberanalyzer.RegionUiSafety.matchesHouse(normalize(input), normalize(street.orEmpty()),
            number?.let(normalize), context)
    }

    private fun cleanDirectionFilterAddress(rawAddress: String): String {
        var clean = rawAddress.trim()
            .replace(Regex("#[0-9A-Za-z\\-!#]+"), "")
            .replace(Regex("(?i)district\\s+of\\s+[a-zA-Z0-9\\s\\-!#]+"), "")
            .replace("(", ", ").replace(")", ", ").replace("-", ", ").replace("#", "")
        val parts = clean.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("R$") }
        clean = parts.distinct().joinToString(", ")
        if (clean.isBlank()) return ""
        if (!clean.contains("São Paulo", ignoreCase = true) && !clean.contains("SP", ignoreCase = true)) {
            clean += ", São Paulo, SP, Brasil"
        } else if (!clean.contains("Brasil", ignoreCase = true)) {
            clean += ", Brasil"
        }
        return clean
    }

    private fun collectPositionedText(
        node: AccessibilityNodeInfo,
        lines: MutableList<com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine>
    ) {
        if (!node.isVisibleToUser || node.packageName?.toString() == packageName) return
        run {
            val text = node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            if (text != null) {
                val box = android.graphics.Rect()
                node.getBoundsInScreen(box)
                if (!box.isEmpty) lines.add(com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine(text, box))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try { collectPositionedText(child, lines) } finally { child.recycle() }
        }
    }
    private fun sendDebugLog(text: String) {
        val intent = Intent("DEBUG_LOG")
        intent.putExtra("log_text", text)
        intent.setPackage(packageName)
        sendBroadcast(intent)
    }

    private val hideTripReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val idx = intent?.getIntExtra("item_index", 0) ?: 0
            performSwipeHideItem(idx)
        }
    }

    override fun onInterrupt() {}

    internal fun requestRegionDismiss(
        session: RegionDismissSession.Active,
        captureAt: Long,
        evidence: List<RegionDismissSession.Endpoints>
    ) {
        scanHandler.post { tryDismissRegion(session, captureAt, evidence) }
    }

    private fun regionKey(identity: RideSelection.Identity): RegionKey? {
        val pickup = RideSelection.normalize(identity.pickup)
        val dropoff = RideSelection.normalize(identity.dropoff)
        val price = identity.price
        if (pickup.isBlank() || dropoff.isBlank() || !price.isFinite() || price <= 0 || price > Long.MAX_VALUE / 100.0) return null
        return RegionKey(pickup, dropoff, kotlin.math.round(price * 100).toLong())
    }

    private fun regionRows(snapshot: RegionCapture) = snapshot.rides.mapNotNull { ride ->
        val index = ride.regionOriginalRowIndex ?: return@mapNotNull null
        val y = ride.screenRowY ?: return@mapNotNull null
        if (!ride.regionIdentityUnique || !RideCaptureRecovery.hasBothAddresses(ride)) return@mapNotNull null
        val identity = RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price)
        val key = regionKey(identity) ?: return@mapNotNull null
        Triple(ride, key, index to y)
    }.sortedBy { it.third.first }

    private fun observeRegionProgress(snapshot: RegionCapture) {
        val hold = regionHold ?: return
        if (hold.session !== RegionDismissSession.active || hold.session !== snapshot.scan.session ||
            hold.window != snapshot.scan.window || !hold.attempts.awaitingProgress ||
            !RideSelection.isFresh(snapshot.scan.captureAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return
        val rows = regionRows(snapshot)
        val completeRows = rows.takeIf {
            snapshot.rides.all { ride -> ride.regionCaptureComplete } &&
                rows.size == snapshot.rides.size && rows.map { row -> row.second }.distinct().size == rows.size &&
                rows.map { row -> row.third.first } == rows.indices.toList() &&
                rows.zipWithNext().all { (a, b) -> a.third.second < b.third.second }
        }?.map { RegionDismissPolicy.PositionedKey(it.second, it.third.second) }
        hold.attempts.observeProgress(completeRows, snapshot.scan.captureAt)
    }

    private fun awaitingRegionProgress(): Boolean {
        val hold = regionHold ?: return false
        return hold.session === RegionDismissSession.active && hold.attempts.awaitingProgress
    }

    @Synchronized
    private fun tryDismissRegion(
        session: RegionDismissSession.Active,
        captureAt: Long,
        evidence: List<RegionDismissSession.Endpoints>
    ) {
        val snapshot = regionCapture ?: return
        fun isCurrent(now: Long) =
            !destroyed && !gesturePending && !isTaskPending && !destinationFilterCheckPending &&
                pendingSelection == null && now >= nextScanAfter && RegionDismissSession.active === session &&
                snapshot.scan.session === session && snapshot.scan.captureAt == captureAt &&
                snapshot.scan.screenRevision == regionScreenRevision &&
                capturedAt == captureAt && snapshot.rides === recentRides && snapshot.scan.window.bounds == recentWindow &&
                RideSelection.isFresh(captureAt, now, selectionInvalidatedAt)
        if (!isCurrent(android.os.SystemClock.elapsedRealtime())) return
        val prefs = getSharedPreferences("region_filter", MODE_PRIVATE)
        fun geometryMatches() = prefs.getBoolean("enabled", false) &&
            prefs.getString("latitude", null)?.toDoubleOrNull() == session.geometry.center.latitude &&
            prefs.getString("longitude", null)?.toDoubleOrNull() == session.geometry.center.longitude &&
            prefs.getString("radius_km", null)?.toDoubleOrNull() == session.geometry.radiusKm
        if (!geometryMatches() || findRegionWindow() != snapshot.scan.window) return
        observeRegionProgress(snapshot)
        if (awaitingRegionProgress()) return
        val rows = regionRows(snapshot)
        val identities = snapshot.rides.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
        val candidates = evidence.groupBy { regionKey(it.identity) }
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val window = snapshot.scan.window.bounds
        for ((ride, key, position) in rows) {
            val proof = candidates[key]?.singleOrNull() ?: continue
            val (index, y) = position
            if (index !in 0..2 || !RegionDismissPolicy.canDismiss(session.geometry, proof.pickup, proof.dropoff)) continue
            val matched = RideSelection.findUnique(proof.identity, identities) ?: continue
            if (snapshot.rides.getOrNull(matched) !== ride ||
                snapshot.rides.singleOrNull { it.regionOriginalRowIndex == index } !== ride ||
                snapshot.rides.singleOrNull { it.screenRowY == y } !== ride) continue
            val now = android.os.SystemClock.elapsedRealtime()
            val target = SwipeTarget.plan(
                SwipeTarget.Window(window.left, window.top, window.right, window.bottom), y, captureAt, now
            ) ?: continue
            if (!geometryMatches() || findRegionWindow() != snapshot.scan.window ||
                !isCurrent(android.os.SystemClock.elapsedRealtime())) return
            if (!RegionDismissPolicy.allowedByRate(settings.getProtectHighProfitEnabled(),
                    ride.explicitRatePerKm, ride.corroboratingRatePerKm, settings.getProtectHighProfitRate().toDouble())) continue
            // Consume the attempt before dispatch, even if Android cancels or rejects it.
            val attempts = RegionDismissPolicy.AttemptLedger<RegionKey>()
            val fareHeight = (ride.screenPriceBottom ?: y) - (ride.screenPriceTop ?: y)
            attempts.recordAttempt(key, y, (fareHeight / 2).coerceIn(6, 24), captureAt)
            regionHold = RegionHold(session, snapshot.scan.window, attempts)
            dispatchHideGesture(index, target, logGesture = false)
            return
        }
    }

    /**
     * Executes a left-to-right swipe gesture on a specific item (index 0, 1, or 2) in the inDrive list to hide/dismiss the trip
     */
    @Synchronized
    fun performSwipeHideItem(itemIndex: Int = 0, automatic: Boolean = false, addressFilter: Boolean = false): Boolean {
        // While Region cannot confirm the previous row left, don't let another
        // automatic filter swipe a second row in the same uncertain list.
        if (automatic && awaitingRegionProgress()) return false
        if (automatic && recentRides.size <= 1 && !addressFilter) return false
        if (destroyed || pendingSelection != null || itemIndex < 0 || (automatic && itemIndex > 2) || gesturePending || android.os.SystemClock.elapsedRealtime() < nextScanAfter) return false
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        if (addressFilter && !settings.getDestinationDirectionFilterEnabled()) return false
        val rideWindow = findRideWindowBounds(inDriveOnly = automatic, exactInDrive = addressFilter) ?: return false
        if (rideWindow != recentWindow) return false
        if (automatic && !RideSelection.isFresh(capturedAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return false
        val ride = if (automatic) recentRides.singleOrNull { it.screenListIndex == itemIndex }
                   else recentRides.getOrNull(itemIndex)
        if (automatic) {
            if (ride == null || !RideCaptureRecovery.hasBothAddresses(ride)) return false
            val identities = recentRides.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
            val index = RideSelection.findUnique(
                RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price), identities
            ) ?: return false
            if (recentRides.getOrNull(index) !== ride) return false
        }
        val target = SwipeTarget.plan(
            SwipeTarget.Window(rideWindow.left, rideWindow.top, rideWindow.right, rideWindow.bottom),
            ride?.screenRowY, capturedAt, android.os.SystemClock.elapsedRealtime()
        ) ?: return false
        if (automatic && !addressFilter && !settings.getAutoHideEnabled()) return false
        return dispatchHideGesture(itemIndex, target)
    }

    private fun dispatchHideGesture(itemIndex: Int, target: SwipeTarget.Gesture, logGesture: Boolean = true): Boolean {
        gesturePending = true
        return try {
            val startX = target.startX
            val endX = target.endX
            val targetY = target.y
            val path = android.graphics.Path().apply {
                moveTo(startX, targetY)
                lineTo(endX, targetY)
            }

            val gestureBuilder = android.accessibilityservice.GestureDescription.Builder()
            val stroke = android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 280)
            gestureBuilder.addStroke(stroke)

            val success = dispatchGesture(gestureBuilder.build(), object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                    super.onCompleted(gestureDescription)
                    finishHideGesture()
                    if (logGesture) sendDebugLog("🖐️ Gesto de deslizar (item ${itemIndex + 1}) executado no inDrive!")
                }

                override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                    super.onCancelled(gestureDescription)
                    finishHideGesture()
                    if (logGesture) sendDebugLog("⚠️ Gesto de deslizar cancelado pelo sistema Android (verifique se em modo split-screen).")
                }
            }, null)

            if (!success) finishHideGesture()

            if (logGesture) sendDebugLog("👆 Disparando toque/deslize físico na tela para item ${itemIndex + 1} (X: ${startX.toInt()}➔${endX.toInt()}, Y: ${targetY.toInt()})...")
            success
        } catch (e: Exception) {
            finishHideGesture()
            Log.e("UberAccessibility", "Erro ao disparar gesto de ocultar: ${e.message}")
            false
        }
    }

    @Synchronized
    private fun finishHideGesture() {
        // Wait for list animation, then capture the new order before another gesture.
        nextScanAfter = android.os.SystemClock.elapsedRealtime() + 1200L
        gesturePending = false
        recentRides = emptyList()
        recentWindow = null
        regionCapture = null
        scanHandler.postDelayed({ if (!destroyed) requestImmediateInDriverScan() }, 1300L)
    }
    @Synchronized
    fun requestImmediateInDriverScan() {
        val now = System.currentTimeMillis()
        if (destroyed || gesturePending || destinationFilterCheckPending || android.os.SystemClock.elapsedRealtime() < nextScanAfter || isTaskPending || (now - lastScanTime < 1500)) return
        lastScanTime = now
        isTaskPending = true
        scanStartedAt = android.os.SystemClock.elapsedRealtime()
        regionScan = RegionDismissSession.active?.let { active ->
            findRegionWindow()?.let { RegionScan(scanStartedAt, regionScreenRevision, active, it) }
        }
        executor.execute {
            try {
                performInDriverScan()
            } catch (e: Exception) {
                Log.e("UberAccessibility", "Erro no scan manual: ${e.message}", e)
                isTaskPending = false
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        destroyed = false
        scanHandler.removeCallbacks(autoHideMonitor)
        scanHandler.post(autoHideMonitor)
        try {
            val filter = android.content.IntentFilter("com.uberanalyzer.ACTION_HIDE_INDRIVE_TOP_TRIP")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(hideTripReceiver, filter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(hideTripReceiver, filter)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        sendDebugLog("⚡ Leitor inDriver pronto para capturar corridas e ocultar viagens!")
    }

    override fun onDestroy() {
        destroyed = true
        regionCapture = null
        regionScan = null
        regionHold = null
        com.uberanalyzer.overlay.RideBorderOverlay.clear()
        pendingSelection = null
        scanHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        destinationFilterExecutor.shutdownNow()
        super.onDestroy()
        try {
            unregisterReceiver(hideTripReceiver)
        } catch (e: Exception) {
            // ignore
        }
        if (instance == this) {
            instance = null
        }
    }

    companion object {
        var instance: UberAccessibilityService? = null
            private set
        private var lastProcessedTime = 0L
        private var lastLogTime = 0L

        fun triggerScan(context: android.content.Context) {
            val activeInstance = instance
            if (activeInstance != null) {
                activeInstance.requestImmediateInDriverScan()
            }
        }

        fun triggerHideTopTrip(context: android.content.Context, itemIndex: Int = 0) {
            val activeInstance = instance
            if (activeInstance != null) {
                activeInstance.performSwipeHideItem(itemIndex)
            } else {
                val intent = Intent("com.uberanalyzer.ACTION_HIDE_INDRIVE_TOP_TRIP").apply {
                    setPackage(context.packageName)
                    putExtra("item_index", itemIndex)
                }
                context.sendBroadcast(intent)
            }
        }
    }
}
