package com.uberanalyzer.service

import com.uberanalyzer.diagnostics.*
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
import java.util.concurrent.Executors

class UberAccessibilityService : AccessibilityService() {
    
    private val destinationMemory = com.uberanalyzer.parser.RideDestinationMemory()
    private val executor = Executors.newSingleThreadExecutor()
    private val captureCycle = CaptureCycle()
    private val directFareCycle = DirectFareCycle()
    private var lastCommittedGeneration = 0L
    private var queuedRequestedAt: Long? = null
    private val queuedRead = Runnable { requestImmediateInDriverScan() }
    private data class HistoryBatch(val generation: Long, val throughGeneration: Long,
        val entries: List<com.uberanalyzer.db.RideHistoryManager.HistoryEntry>,
        val signature: List<Triple<com.uberanalyzer.model.RideData, Double, String>>)
    private val historyWriter = BoundedWorkWriter<HistoryBatch>(combine = { older, newer ->
        // Only adjacent identical observations combine, retaining every timestamp/row.
        if (older.signature == newer.signature && older.entries.size + newer.entries.size <= 32)
            older.copy(throughGeneration = newer.throughGeneration, entries = older.entries + newer.entries)
        else null
    }) { batch ->
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            com.uberanalyzer.db.RideHistoryManager(applicationContext).saveBatch(batch.entries)
            Log.d("AnalyzerTiming", "gen=${batch.generation} through_gen=${batch.throughGeneration} phase=history_commit elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started} offers=${batch.entries.size}")
        } catch (e: Exception) {
            HistoryDiagnostics.writeFailed(batch.entries.size)
            Log.w("AnalyzerTiming", "gen=${batch.generation} phase=history_error count=${batch.entries.size}")
            sendDebugLog("Histórico: falha de gravação de um lote. Consulte o diagnóstico.")
        }
    }
    private val destinationFilterExecutor = Executors.newSingleThreadExecutor()
    private val directionWorkers = Executors.newFixedThreadPool(DirectionBatchResolver.MAX_CONCURRENT_LOOKUPS)
    private val directionBatch = DirectionBatchResolver(directionWorkers)
    private val destinationCoordinateCache = DirectionCoordinateCache<Pair<Double, Double>>(
        clock = { android.os.SystemClock.elapsedRealtime() })
    private val offerDismissProgress = OfferDismissProgress<RegionKey, RegionWindow>()
    @Volatile
    private var isTaskPending = false
    private var lastScanTime = 0L
    @Volatile private var recentRides = emptyList<com.uberanalyzer.model.InDriverRide>()
    @Volatile private var recentWindow: android.graphics.Rect? = null
    @Volatile private var recentPhysicalWindow: RegionWindow? = null
    @Volatile private var recentActionable = false
    @Volatile private var recentFareActionable = false
    private var recentFareProofKeys: Set<RegionKey>? = null
    private var recentVisualPositions = false
    private val visualAdmission = StaleVisualAdmission<RegionWindow, List<Any>, List<Int?>>()
    private var dismissViewportEpoch = 0L
    private var recentViewportEpoch = 0L
    private var consecutiveStaleCaptures = 0
    private var postGestureCapturePending = false
    @Volatile private var capturedAt = 0L
    @Volatile private var scanStartedAt = 0L
    @Volatile private var selectionInvalidatedAt = 0L
    
    private val scanHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val previewExecutor = Executors.newSingleThreadExecutor()
    private var previewRequested = false
    private var previewQueued = false
    private var previewBusy = false
    private var lastPreviewReadAt = 0L
    private var lastPreviewObservedAt = 0L
    private var latestNodePreviewAt = 0L
    private val previewDedup = CapturePreviewDedup()
    private var previewPublishedWindow: RegionWindow? = null
    private var previewPublishedFilter: String? = null
    private val logicalListSession=LogicalTracePolicy<RegionWindow>(AnalyzerDiagnostics.session)
    private val sessionInstance=java.util.UUID.randomUUID().toString()
    private fun rosterSessionToken()="$sessionInstance:${logicalListSession.epoch}"
    private val visualQueue = RideVisualQueue<Long>()
    private val nodeVisualProofs = PositionedCardVisualProof<Pair<RegionWindow,String>>()
    // Position evidence is independent of queue membership and gesture proof.
    private var positionInvalidatedAt=0L
    private var positionViewportEpoch=0L
    private var visualProjection: RideVisualQueue.Snapshot? = null
    private var visualProjectionWindow: RegionWindow? = null
    private var visualProjectionAt = 0L
    private var visualProjectionGeneration = 0L
    private var visualProjectionPositionEpoch = 0L
    private var stableViewportRows=emptyList<InDriverRide>()
    private val previewActionGate = PreviewActionGate()
    private val previewRead = Runnable { performVisualProbe() }
    private val overlayPositionRecheck = com.uberanalyzer.overlay.OverlayPositionRecheck()
    private val overlayPositionDeadline = Runnable {
        val requiredAt = overlayPositionRecheck.finishWithRevalidation(::reprovePositionDeadline)
        if (requiredAt > 0L) com.uberanalyzer.overlay.RideBorderOverlay.invalidateBefore(requiredAt)
    }
    @Volatile private var destroyed = false
    @Volatile private var gesturePending = false
    @Volatile private var destinationFilterCheckPending = false
    private data class DirectionWorkKey(val target: String, val captured: List<RideSelection.Identity>,
        val eligible: List<RideSelection.Identity>, val filterScope: String)
    private var directionWorkKey: DirectionWorkKey? = null
    private var directionWorkWindow: RegionWindow? = null
    private var directionWorkToken = 0L
    private var directionWork: java.util.concurrent.Future<*>? = null
    private val directionProgressDelivery = DirectionProgressDelivery<() -> Unit>()

    private fun flushDirectionProgress() {
        directionProgressDelivery.current(directionWorkToken, isTaskPending)?.invoke()
    }

    private fun invalidateDirectionWork() {
        directionWorkToken++
        directionProgressDelivery.clear()
        directionWork?.cancel(true)
        directionWork = null
        directionWorkKey = null
        directionWorkWindow = null
        destinationFilterCheckPending = false
    }
    @Volatile private var nextScanAfter = 0L
    private data class RegionWindow(val id: Int, val packageName: String, val bounds: android.graphics.Rect)
    private data class CaptureOptions(val token: CaptureCycle.Token, val window: RegionWindow?,
        val includePhotos: Boolean, val diagnosticTrial: Boolean, val viewportEpoch: Long, val screenRevision: Long, val photoRateFloor: Double?)
    private fun timing(capture: CaptureOptions, phase: String, phaseStarted: Long, count: Int? = null) {
        Log.d("AnalyzerTiming", "gen=${capture.token.generation} phase=$phase elapsed_ms=${android.os.SystemClock.elapsedRealtime() - phaseStarted}" +
            (count?.let { " offers=$it" } ?: ""))
    }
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

    private data class SelectionRequest(
        val identity: RideSelection.Identity,
        val requestedAt: Long,
        val analyzerPane: () -> RideOpenEvidence.Window?,
        val initialPane: RideOpenEvidence.Window,
        val result: (String) -> Unit
    )
    @Volatile private var pendingSelection: SelectionRequest? = null

    internal fun requestOpenRide(pickup: String, dropoff: String, price: Double,
        analyzerPane: () -> RideOpenEvidence.Window?, result: (String) -> Unit) {
        if (destroyed) {
            result("Serviço de acessibilidade indisponível.")
            return
        }
        if (!previewActionGate.canUseProof(capturedAt)) {
            result("Aguarde a confirmação da lista atual antes de selecionar.")
            return
        }
        val identity = RideSelection.Identity(pickup, dropoff, price)
        if (!RideOpenEvidence.validIdentity(identity)) {
            result("Não foi possível identificar esta corrida. Atualize o mapa.")
            return
        }
        val pane = analyzerPane()
        if (pane == null) {
            Log.d("AnalyzerSelection", "request_rejected reason=analyzer_not_in_visible_split")
            result("Mantenha a lista do inDrive visível em tela dividida para selecionar a corrida.")
            return
        }
        val request = SelectionRequest(identity, android.os.SystemClock.elapsedRealtime(), analyzerPane, pane, result)
        // Do not reject a real split-screen due to a transient accessibility window
        // snapshot at click time. Require fresh unique original window before touch.
        if (!gesturePending && findSelectionWindow(request, diagnose = true) == null)
            Log.d("AnalyzerSelection", "request_waiting reason=original_window_not_yet_proven")
        pendingSelection = request
        // A manual selection wins over automatic gestures. If one is already
        // in flight, its completion schedules the fresh read; never reuse its row.
        scanHandler.postDelayed({
            if (pendingSelection === request) {
                findSelectionWindow(request, diagnose = true)
                pendingSelection = null
                result("Não foi possível identificar uma única corrida na lista atual. Atualize o mapa e tente novamente.")
            }
        }, 8000L)
        if (!gesturePending) requestImmediateInDriverScan()
    }

    private fun tryOpenRequestedRide(rides: List<InDriverRide>, window: RegionWindow?,
        lines: List<MlKitScreenOcrEngine.OcrLine>, observedAt: Long, observedEpoch: Long, observedRevision: Long): Boolean {
        val request = pendingSelection ?: return false
        val bounds = window?.bounds ?: return false
        val pane = request.initialPane
        fun current(): Boolean = !destroyed && !gesturePending && pendingSelection === request &&
            previewActionGate.canUseProof(observedAt) && RideOpenEvidence.fresh(request.requestedAt, observedAt, selectionInvalidatedAt,
                android.os.SystemClock.elapsedRealtime(), observedEpoch, dismissViewportEpoch,
                observedRevision, regionScreenRevision) && findSelectionWindow() == window
        if (!current()) return false
        val geometry = lines.mapNotNull { line -> line.boundingBox?.let { box ->
            com.uberanalyzer.parser.RideCardLayout.Line(line.text, box.left, box.top, box.right, box.bottom)
        } }
        if (!RideOpenEvidence.listContext(geometry, rides)) return false
        val tap = RideOpenEvidence.plan(request.identity, rides,
            RideOpenEvidence.Window(bounds.left, bounds.top, bounds.right, bounds.bottom)) ?: return false
        if (!RideOpenEvidence.tapOutsideAnalyzer(tap, pane)) {
            Log.d("AnalyzerSelection", "tap_rejected reason=analyzer_pane")
            return false
        }
        val gesture = runCatching {
            val path = android.graphics.Path().apply { moveTo(tap.x, tap.y) }
            android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 65)).build()
        }.getOrNull() ?: return false
        if (!current()) return false
        if (!originalTapWindowClear(window, tap)) {
            com.uberanalyzer.overlay.RideBorderOverlay.clearForManualTap()
            if (!current() || !originalTapWindowClear(window, tap)) return false
        }
        if (!current()) return false

        pendingSelection = null
        invalidateCaptureForGesture()
        var finished = false
        fun finish(message: String) {
            if (finished) return
            finished = true
            nextScanAfter = android.os.SystemClock.elapsedRealtime() + 2000L
            gesturePending = false
            recentRides = emptyList()
            recentWindow = null
            recentPhysicalWindow = null
            regionCapture = null
            scanHandler.postDelayed({ if (!destroyed) requestImmediateInDriverScan() }, 2100L)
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
        return true
    }

    private fun originalTapWindowClear(window: RegionWindow, tap: RideOpenEvidence.Tap): Boolean = runCatching {
        val visible = windows.orEmpty()
        val target = visible.singleOrNull { it.id == window.id } ?: return false
        RideOpenEvidence.clearWindow(visible.map { above ->
            val isAbove = above.id != target.id && above.layer > target.layer
            val contains = Rect().also(above::getBoundsInScreen).contains(tap.x.toInt(), tap.y.toInt())
            RideOpenEvidence.Obstruction(isAbove, contains, isAbove && contains &&
                com.uberanalyzer.overlay.RideBorderOverlay.ownsNonTouchableWindow(above))
        })
    }.getOrDefault(false)

    private val autoHideMonitor = object : Runnable {
        override fun run() {
            if (destroyed) return
            val settings = com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService)
            checkVisualScope()
            if (pendingSelection != null || settings.getAutoHideEnabled() || settings.getDestinationDirectionFilterEnabled() ||
                RegionDismissSession.needsVisualScan || RegionDismissSession.active != null || visibleAnalyzerAndRidePanes()) {
                scheduleVisualProbe()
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

        val now = android.os.SystemClock.elapsedRealtime()

        if (isTargetApp && (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            selectionInvalidatedAt = android.os.SystemClock.elapsedRealtime()
            recentFareActionable = false
            recentFareProofKeys = null
            if (isExactInDrivePackage(pkg)) {
                regionScreenRevision++
                if(CapturePreviewWatch.visible && AnalyzerDiagnostics.session.recording()) {
                    val reason=when(event.eventType){
                        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED->TraceReason.CONTENT
                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED->TraceReason.WINDOW
                        else->if(android.os.Build.VERSION.SDK_INT>=28 && event.scrollDeltaY!=0)TraceReason.VERTICAL
                            else if(android.os.Build.VERSION.SDK_INT>=28 && event.scrollDeltaX!=0)TraceReason.HORIZONTAL
                            else TraceReason.SCROLL_UNKNOWN
                    }
                    AnalyzerDiagnostics.session.event(TraceStage.EVENT,reason,revision=regionScreenRevision)
                }
                positionInvalidatedAt=now
                // An exact-app mutation revokes the old actionable snapshot.
                // A later row-only visual witness cannot restore authority.
                previewActionGate.invalidate(now)
                recentActionable=false
                recentVisualPositions=false
                regionCapture=null
                // Any scroll event invalidates gesture geometry. RecyclerView can
                // also report a scroll during deletion without any displacement.
                // Revalidate that case promptly instead of blanking the survivors.
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                    dismissViewportEpoch++
                    val moved = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                        com.uberanalyzer.overlay.OverlayPositionRecheck.hasReportedMovement(
                            event.scrollDeltaX, event.scrollDeltaY)
                    if (moved) {
                        positionViewportEpoch++
                        nodeVisualProofs.clear()
                        overlayPositionRecheck.cancel()
                        scanHandler.removeCallbacks(overlayPositionDeadline)
                        com.uberanalyzer.overlay.RideBorderOverlay.clear(TraceReason.POSITION_INVALIDATED)
                    } else if (overlayPositionRecheck.request(now)) {
                        // A repeated event does not extend this safety deadline.
                        scanHandler.postDelayed(overlayPositionDeadline, com.uberanalyzer.overlay.OverlayPositionRecheck.GRACE_MS)
                    }
                } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    val before = recentPhysicalWindow ?: visualProjectionWindow
                    val currentWindow=findRideWindow(inDriveOnly = true, exactInDrive = true)
                    // Null can be a transiently unavailable root on the same
                    // pane. The window inventory check below handles real loss.
                    if (before != null && currentWindow != null && currentWindow != before) {
                        applyListTransition(logicalListSession.suspend(),now)
                        positionViewportEpoch++
                        nodeVisualProofs.clear()
                        overlayPositionRecheck.cancel()
                        scanHandler.removeCallbacks(overlayPositionDeadline)
                        com.uberanalyzer.overlay.RideBorderOverlay.clear(TraceReason.WINDOW_LOST)
                    } else if (overlayPositionRecheck.request(now)) {
                        scanHandler.postDelayed(overlayPositionDeadline,com.uberanalyzer.overlay.OverlayPositionRecheck.GRACE_MS)
                    }
                } else if (overlayPositionRecheck.request(now)) {
                    // Content changes can also reflow rows without reporting a
                    // scroll. Independently re-prove their current positions.
                    scanHandler.postDelayed(overlayPositionDeadline,com.uberanalyzer.overlay.OverlayPositionRecheck.GRACE_MS)
                }
            }
        }

        if(event.eventType==AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) checkVisualScope()

        // Coalesce exact inDrive content events while a read is busy. Do not queue
        // each event or let events from our own cards/overlay create a feedback loop.
        if (isExactInDrivePackage(pkg) && (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            // A lightweight read of original node evidence may update the map
            // even while the older whole-window OCR/recovery pipeline is occupied.
            scheduleVisualProbe()
            if (isTaskPending) {
                captureCycle.requestAnother(now)
                return
            }
            if (!gesturePending && CaptureCadence.nextDelay(now, lastScanTime, nextScanAfter, hasActiveExclusionFilter()) > 0L) {
                queueLatestRead(now)
                return
            }
            // Active, fresh inDrive events use the cadence above, not the legacy
            // 800 ms debounce for unrelated events. The scan still rechecks its guards.
            if (!gesturePending && hasActiveExclusionFilter()) {
                requestImmediateInDriverScan()
                return
            }
        }
        // Debounce other events to prevent CPU & memory overload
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

    /** Only window/node inspection and commit run on the main service thread.
     * OCR and pure parsing receive immutable copied lines and finish before their bitmap is recycled. */
    private fun performInDriverScan(capture: CaptureOptions) {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        val target = capture.window
        val targetBounds = target?.bounds
        if (targetBounds == null) {
            commitScan(capture, emptyList(), isOcrSource = false, confirmedEmpty = false)
            return
        }
        if (pendingSelection != null && target != null && findSelectionWindow() == target) {
            val observedAt = android.os.SystemClock.elapsedRealtime()
            val observedEpoch = dismissViewportEpoch
            val observedRevision = regionScreenRevision
            val lines = readPositionedAccessibilityLines(target)
            if (lines.any { RideParser.directFareLabel(it.text)?.price != null }) {
                executor.execute {
                    val positioned = runCatching {
                        RideParser.parseInDriverSpatialLines(lines, includeAddresslessCards = true, includePassengerPhotos = false)
                    }.getOrDefault(emptyList())
                    scanHandler.post {
                        if (!validateScanWindow(capture)) return@post
                        try {
                            if (pendingSelection != null && lines.toSet() == readPositionedAccessibilityLines(target).toSet() &&
                                tryOpenRequestedRide(positioned, target, lines, observedAt, observedEpoch, observedRevision)) return@post
                            performOcrScan(capture, targetBounds)
                        } catch (_: Exception) {
                            if (captureCycle.isCurrent(capture.token)) finishScan(capture)
                        }
                    }
                }
                return
            }
        }

        // Read the original app's visible text before starting a bitmap capture. The
        // badge is the decision; the other text is used only to prove the exact offer.
        val floor = capture.photoRateFloor
        if (floor != null && floor.isFinite() && floor > 0.0 && target != null &&
            isExactInDrivePackage(target.packageName) && pendingSelection == null &&
            directFareCycle.mayReadNodes(android.os.SystemClock.elapsedRealtime())) {
            val observedAt = android.os.SystemClock.elapsedRealtime()
            val observedEpoch = dismissViewportEpoch
            val observedRevision = regionScreenRevision
            val lines = readPositionedAccessibilityLines(target)
            directFareCycle.onNodeRead(observedAt, RideParser.hasVisibleRateBadge(lines))
            if (RideParser.hasPotentialRejectedBadge(lines, floor)) {
                timing(capture, "direct_nodes_ready", observedAt, lines.size)
                executor.execute {
                    val positioned = runCatching {
                        RideParser.parseInDriverSpatialLines(lines, includeAddresslessCards = true, includePassengerPhotos = false)
                    }.getOrDefault(emptyList())
                    scanHandler.post {
                        if (!validateScanWindow(capture)) return@post
                        try {
                            // The exact visible nodes must still match immediately before
                            // dispatch; a changed or incomplete accessibility tree goes to OCR.
                            if (positioned.isNotEmpty() && lines.toSet() == readPositionedAccessibilityLines(target).toSet() &&
                                tryImmediateFareOnly(capture, positioned, lines, observedAt, observedEpoch, observedRevision)) return@post
                            performOcrScan(capture, targetBounds)
                        } catch (_: Exception) {
                            if (captureCycle.isCurrent(capture.token)) finishScan(capture)
                        }
                    }
                }
                return
            }
        }
        performOcrScan(capture, targetBounds)
    }

    private fun changeRosterAppIfProved(window:RegionWindow,context:LogicalListSession.Context,now:Long):Boolean {
        val prior=logicalListSession.listWindow ?: return false
        if(prior.packageName==window.packageName ||
            context !in setOf(LogicalListSession.Context.LIST,LogicalListSession.Context.EMPTY_LIST)) return false
        val oldSession=rosterSessionToken()
        logicalListSession.reset()
        applyListTransition(LogicalListSession.Transition.RESET,now,oldSession)
        captureCycle.requestAnother(now)
        return true
    }

    private fun positionedGeometry(lines:List<MlKitScreenOcrEngine.OcrLine>)=lines.mapNotNull{line->
        line.boundingBox?.let{com.uberanalyzer.parser.RideCardLayout.Line(line.text,it.left,it.top,it.right,it.bottom)}}
    private fun screenContext(lines:List<MlKitScreenOcrEngine.OcrLine>,rows:List<InDriverRide>,
        listTabSelected:Boolean=false) =
        RideOpenEvidence.screenContext(positionedGeometry(lines),rows,listTabSelected)

    private fun performOcrScan(capture: CaptureOptions, targetBounds: Rect) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            MlKitScreenOcrEngine.captureAndProcessScreen(this, Rect(targetBounds),
                object : MlKitScreenOcrEngine.OcrResultCallback {
                    override fun onOcrCompleted(
                        extractedText: String, fullImage: android.graphics.Bitmap?,
                        textBlocks: List<MlKitScreenOcrEngine.OcrBlock>,
                        lines: List<MlKitScreenOcrEngine.OcrLine>
                    ) {
                        // ML Kit callback uses its explicit background executor.
                        val started = android.os.SystemClock.elapsedRealtime()
                        try {
                            if (destroyed) return
                            timing(capture, "ocr_ready", capture.token.startedAt)
                            val rideLines = lines.filter { it.boundingBox?.let(targetBounds::contains) == true }
                            val spatial = RideParser.parseInDriverSpatialLines(rideLines, fullImage,
                                includeAddresslessCards = true, includePassengerPhotos = capture.includePhotos,
                                photoRateFloor = capture.photoRateFloor, onCoreReady = { core ->
                                    // Give the map the freshly recognized text now, before optional
                                    // avatar encoding or a second parser pass for an unread row.
                                    if (core.isNotEmpty()) {
                                        scanHandler.post {
                                            if (captureCycle.isCurrent(capture.token))
                                                publishCapturePreview(core, capture.window, capture.token.startedAt,
                                                    capture.viewportEpoch, capture.screenRevision, capture.token.generation,
                                                    currentCapture = true, fromNodes = false,context=screenContext(rideLines,core))
                                        }
                                    }
                                })
                            // Normal installed debug-signed APKs do not pay for the comparative parser.
                            if (capture.diagnosticTrial && fullImage != null) runCatching {
                                val trialLines = rideLines.map { line ->
                                    com.uberanalyzer.parser.StrictSpatialRideParser.Line(line.text, line.boundingBox?.let {
                                        com.uberanalyzer.parser.StrictSpatialRideParser.Box(
                                            it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble())
                                    })
                                }
                                com.uberanalyzer.parser.SpatialParserTrial.compare(
                                    trialLines, fullImage.width, fullImage.height, spatial.size
                                )?.let { report ->
                                    Log.d("SpatialParserTrial", "legacy=${report.legacyRideCount}, strict=${report.strict.rides.size}, rejected=${report.strict.rejectedCards}")
                                }
                            }.onFailure { Log.w("SpatialParserTrial", "Trial failed without changing the production parser.") }
                            timing(capture, "parse", started, spatial.size)
                            val visibleText = rideLines.joinToString("\n") { it.text }
                            scanHandler.post {
                                if (!validateScanWindow(capture)) return@post
                                // Prove the list context from current OCR, before recovering
                                // unrelated rows. The manual request takes priority.
                                if (tryOpenRequestedRide(spatial, capture.window, rideLines, capture.token.startedAt,
                                        capture.viewportEpoch, capture.screenRevision)) return@post
                                // A complete original offer can be rejected even if another
                                // card needs address recovery, map enrichment or another filter.
                                if (tryImmediateFareOnly(capture, spatial, rideLines, capture.token.startedAt,
                                        capture.viewportEpoch, capture.screenRevision)) return@post
                                // Even a locally complete OCR parse can omit a whole card.
                                // A current independent node read corroborates membership.
                                recoverScan(capture, spatial, visibleText,rideLines)
                            }
                        } catch (e: Exception) {
                            scanHandler.post { if (validateScanWindow(capture)) recoverScan(capture, emptyList(), "") }
                        }
                    }

                    override fun onError(error: Exception) {
                        scanHandler.post { if (validateScanWindow(capture)) recoverScan(capture, emptyList(), "") }
                    }
                })
        } else recoverScan(capture, emptyList(), "")
    }

    private fun scheduleVisualProbe() {
        if (destroyed || gesturePending || pendingSelection != null) return
        previewRequested = true
        if (previewQueued || previewBusy) return
        previewQueued = true
        val delay = (lastPreviewReadAt + 350L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(100L)
        scanHandler.postDelayed(previewRead, delay)
    }

    private class NativeListHints(var selectedListTab:Boolean=false)
    private data class NodeVisualRead(
        val window:RegionWindow,val filterScope:String,val at:Long,val epoch:Long,val revision:Long,val positionEpoch:Long,
        val lines:List<MlKitScreenOcrEngine.OcrLine>,
        val geometry:List<com.uberanalyzer.parser.RideCardLayout.Line>,
        val groups:List<List<com.uberanalyzer.parser.RideCardLayout.Line>>,val selectedListTab:Boolean
    ) {
        val scope get()=window to filterScope
    }

    /** Capture on the original accessibility thread. A snapshot whose scope
     * changes during the read proves nothing; it is retried, never interpreted
     * as absence. Group matching is exact, not fuzzy OCR. */
    private fun readNodeVisual(window:RegionWindow):NodeVisualRead? {
        val settings=com.uberanalyzer.settings.SettingsManager(this)
        val filter=overlayFilterScope(settings)
        val epoch=dismissViewportEpoch
        val revision=regionScreenRevision
        val positionEpoch=positionViewportEpoch
        if(findRideWindow(inDriveOnly=true,exactInDrive=true)!=window) return null
        val hints=NativeListHints()
        val lines=readPositionedAccessibilityLines(window,hints=hints)
        val geometry=lines.mapNotNull { line -> line.boundingBox?.let {
            com.uberanalyzer.parser.RideCardLayout.Line(line.text,it.left,it.top,it.right,it.bottom)
        } }
        val groups=runCatching { com.uberanalyzer.parser.RideCardLayout.group(geometry).map { cluster->cluster.map{geometry[it]} } }.getOrDefault(emptyList())
        val at=android.os.SystemClock.elapsedRealtime()
        if(epoch!=dismissViewportEpoch || revision!=regionScreenRevision || positionEpoch!=positionViewportEpoch ||
            filter!=overlayFilterScope(settings) || findRideWindow(inDriveOnly=true,exactInDrive=true)!=window) return null
        return NodeVisualRead(window,filter,at,epoch,revision,positionEpoch,lines,geometry,groups,hints.selectedListTab)
    }

    private fun nodeVisualStillCurrent(read:NodeVisualRead):Boolean =
        read.epoch==dismissViewportEpoch && read.revision==regionScreenRevision &&
            read.positionEpoch==positionViewportEpoch &&
            read.filterScope==overlayFilterScope(com.uberanalyzer.settings.SettingsManager(this)) &&
            findRideWindow(inDriveOnly=true,exactInDrive=true)==read.window

    /** The first safety deadline never moves. Before it removes all older
     * boxes, make one fresh original read for known individual witnesses.
     * A newer event on another card is not itself proof of survivor movement. */
    private fun reprovePositionDeadline(requiredAt:Long) {
        if(destroyed || gesturePending || pendingSelection!=null || !CapturePreviewWatch.visible ||
            !nodeVisualProofs.hasWitnesses()) return
        val window=findRideWindow(inDriveOnly=true,exactInDrive=true) ?: return
        val read=readNodeVisual(window) ?: return
        if(read.at<requiredAt || !nodeVisualStillCurrent(read)) return
        val proved=nodeVisualProofs.revalidate(read.scope,read.groups,read.at)
        val membership=nodeVisualProofs.revalidateMembership(read.scope,read.geometry,read.at)
        if((proved.isNotEmpty() || membership.isNotEmpty()) && nodeVisualStillCurrent(read))
            publishCapturePreview(proved,window,read.at,read.epoch,read.revision,maxOf(lastCommittedGeneration,1L),
                currentCapture=true,fromNodes=true,observedMembership=membership,
                context=RideOpenEvidence.screenContext(read.geometry,proved,read.selectedListTab))
    }

    private fun performVisualProbe() {
        previewQueued = false
        if (!previewRequested || destroyed || gesturePending || pendingSelection != null || !visibleAnalyzerAndRidePanes()) {
            previewRequested = false
            return
        }
        previewRequested = false
        val window = findRideWindow(inDriveOnly = true, exactInDrive = true) ?: return
        val read=readNodeVisual(window) ?: run { scheduleVisualProbe();return }
        val generation = maxOf(lastCommittedGeneration, 1L)
        lastPreviewReadAt = read.at
        // Re-prove stable cards directly from this original node sample,
        // before asynchronous parsing of another card can hold up the overlay.
        val proved=nodeVisualProofs.revalidate(read.scope,read.groups,read.at)
        val membership=nodeVisualProofs.revalidateMembership(read.scope,read.geometry,read.at)
        if((proved.isNotEmpty() || membership.isNotEmpty()) && nodeVisualStillCurrent(read))
            publishCapturePreview(proved,window,read.at,read.epoch,read.revision,generation,currentCapture=!destroyed,
                fromNodes=true,observedMembership=membership,
                context=RideOpenEvidence.screenContext(read.geometry,proved,read.selectedListTab))
        // The visual preview need not parse known unchanged local cards again.
        // The definitive capture is still independent and keeps gesture guards.
        if(proved.isNotEmpty() && proved.size==read.groups.size &&
            read.groups.all{group->group.any{RideParser.extractRidePrices(it.text).isNotEmpty()}}) return
        if (read.lines.none { RideParser.directFareLabel(it.text)?.price != null }) return
        previewBusy = true
        previewExecutor.execute {
            val parsed = runCatching {
                RideParser.parseInDriverSpatialLines(read.lines, includeAddresslessCards = true, includePassengerPhotos = false)
            }.getOrDefault(emptyList())
            val witnesses=PositionedCardVisualProof.build(parsed,read.groups,read.at)
            scanHandler.post {
                try {
                    if(destroyed || gesturePending || pendingSelection!=null) return@post
                    if(nodeVisualStillCurrent(read)) {
                        val local=nodeVisualProofs.revalidate(read.scope,read.groups,read.at)
                        val membershipNow=nodeVisualProofs.revalidateMembership(read.scope,read.geometry,read.at)
                        val merged=PositionedCardVisualProof.mergeLocalProofs(parsed,local)
                        val localKeys=local.mapNotNull{RideVisualQueue.key(it)}.toSet()
                        // Do not replace an exact isolated witness with a larger
                        // block that may contain another swiped card's fragments.
                        nodeVisualProofs.remember(read.scope,witnesses.filter{witness->RideVisualQueue.key(witness.row) !in localKeys &&
                            merged.any{row->row===witness.row}},read.at)
                        publishCapturePreview(merged,window,read.at,read.epoch,read.revision,generation,currentCapture=true,
                            fromNodes=true,observedMembership=membershipNow,
                            context=RideOpenEvidence.screenContext(read.geometry,merged,read.selectedListTab))
                    } else if(read.positionEpoch==positionViewportEpoch &&
                        read.filterScope==overlayFilterScope(com.uberanalyzer.settings.SettingsManager(this))) {
                        // A content revision may belong to only one card. Re-read
                        // the original nodes; re-prove each exact surviving
                        // cluster independently against THAT fresh observation.
                        val fresh=readNodeVisual(window)
                        if(fresh!=null && fresh.scope==read.scope && fresh.positionEpoch==read.positionEpoch &&
                            nodeVisualStillCurrent(fresh)) {
                            val revalidated=PositionedCardVisualProof.reprove(witnesses,fresh.groups,fresh.at)
                            val cachedCurrent=nodeVisualProofs.revalidate(fresh.scope,fresh.groups,fresh.at)
                            val retainedMembership=nodeVisualProofs.revalidateMembership(fresh.scope,fresh.geometry,fresh.at)
                            // Both sets refer to this SAME fresh original read.
                            // Conflicting duplicate proofs are omitted, never
                            // combined into a new identity or physical rank.
                            val currentRows=(cachedCurrent+revalidated.map{it.row.copy(regionCaptureComplete=false,selectionPriceLabelVerified=false)})
                                .groupBy{RideVisualQueue.key(it)}.mapNotNull{(key,rows)->
                                    if(key==null) null else rows.first().takeIf{first->rows.all{row->
                                        row.regionOriginalRowIndex==first.regionOriginalRowIndex &&
                                            row.screenRowY==first.screenRowY && row.screenPriceLeft==first.screenPriceLeft &&
                                            row.screenPriceRight==first.screenPriceRight && row.screenPriceTop==first.screenPriceTop &&
                                            row.screenPriceBottom==first.screenPriceBottom
                                    }}
                                }.sortedBy{it.screenRowY}
                            val acceptedKeys=currentRows.mapNotNull{RideVisualQueue.key(it)}.toSet()
                            nodeVisualProofs.forget((cachedCurrent+revalidated.map{it.row}).mapNotNull{RideVisualQueue.key(it)}.toSet()-acceptedKeys)
                            if(currentRows.isNotEmpty() || retainedMembership.isNotEmpty()) {
                                // This is never an admitted action snapshot,
                                // even if every surviving original cluster agrees.
                                previewActionGate.invalidate(fresh.at)
                                recentActionable=false
                                recentFareActionable=false
                                recentFareProofKeys=null
                                recentVisualPositions=false
                                regionCapture=null
                                nodeVisualProofs.remember(fresh.scope,revalidated.filter{RideVisualQueue.key(it.row) in acceptedKeys},fresh.at)
                                publishCapturePreview(currentRows,window,
                                    fresh.at,fresh.epoch,fresh.revision,generation,currentCapture=true,fromNodes=true,
                                    observedMembership=retainedMembership,
                                    context=RideOpenEvidence.screenContext(fresh.geometry,currentRows,fresh.selectedListTab))
                            }
                        }
                        scheduleVisualProbe()
                    }
                } finally {
                    previewBusy = false
                    if (previewRequested) scheduleVisualProbe()
                }
            }
        }
    }

    private fun overlayFilterScope(settings: com.uberanalyzer.settings.SettingsManager): String {
        val region = getSharedPreferences("region_filter", MODE_PRIVATE)
        val regionKey = if (RegionDismissSession.needsVisualScan || RegionDismissSession.active != null)
            listOf(region.getString("latitude", null), region.getString("longitude", null), region.getString("radius_km", null))
        else null
        return listOf(settings.getMaxRoutes(), settings.getAutoHideEnabled(), settings.getMinKmValue(),
            settings.getProtectHighProfitEnabled(), settings.getProtectHighProfitRate(),
            settings.getSelectedDestinationFilterAddress().takeIf { settings.getDestinationDirectionFilterEnabled() },
            regionKey).toString()
    }

    /** Fresh ORIGINAL row evidence renews only previously displayed, matching
     * price borders. This path does not authorize a gesture or alter map/cards. */
    private fun retainOverlayForCurrentProof(rides: List<InDriverRide>, window: RegionWindow?,
        observedAt: Long, generation: Long, settings: com.uberanalyzer.settings.SettingsManager,
        updateOverlay: Boolean = true) {
        if (window == null || gesturePending || !CapturePreviewWatch.visible ||
            !RideSelection.isFresh(observedAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt) ||
            findRideWindow(inDriveOnly = true, exactInDrive = true) != window) return
        val direction = settings.getDestinationDirectionFilterEnabled()
        val region = RegionDismissSession.needsVisualScan || RegionDismissSession.active != null
        val asyncFilter = direction || region
        val verified = FareDismissEvidence.verifiedRows(rides)
        val prefix = if (asyncFilter) verified else FareDismissEvidence.completePrefix(verified)
        // Current independently proved identity changes revoke the preceding
        // action proof even if the rest of the list is too incomplete for a preview.
        val changedKnownRow = verified.any { fresh ->
            val previous = recentRides.singleOrNull { it.screenListIndex == fresh.screenListIndex }
            previous == null || RideSelection.findUnique(FareDismissEvidence.identity(fresh),
                listOf(FareDismissEvidence.identity(previous))) == null
        }
        // Unknown membership must not erase a visual survivor, but it also
        // must not leave an older command pointing at a possibly departed row.
        val omittedKnownRow = rides.size < recentRides.size
        if ((changedKnownRow || omittedKnownRow) && observedAt > capturedAt &&
            (recentActionable || recentFareActionable)) {
            lastPreviewObservedAt = maxOf(lastPreviewObservedAt, observedAt)
            latestNodePreviewAt = maxOf(latestNodePreviewAt, observedAt)
            previewActionGate.invalidate(observedAt)
            recentActionable = false
            recentFareActionable = false
            recentFareProofKeys = null
            recentVisualPositions = false
            regionCapture = null
        }
        // Rank is only derivable from the preceding complete original rows. Async
        // filters retain identity at the same original row until their own map proof.
        if (!updateOverlay) return
        val eligible = CapturePreviewPolicy.valueEligible(prefix, settings.getAutoHideEnabled(),
            settings.getMinKmValue().toDouble(), settings.getProtectHighProfitEnabled(),
            settings.getProtectHighProfitRate().toDouble())
        val visible = if (asyncFilter) eligible else eligible.take(settings.getMaxRoutes())
        if (prefix.isNotEmpty()) overlayPositionRecheck.proof(observedAt)
        com.uberanalyzer.overlay.RideBorderOverlay.mergePartial(this, visible, rides, window.bounds, generation,
            observedAt, window.id, overlayFilterScope(settings), positionInvalidatedAt, asyncFilter, overlayPositionRecheck.graceDeadlineAt())
    }

    /** This path deliberately does not update recentRides, gesture proofs, history,
     * fare-cycle state, or confirmed-empty state. Final capture remains authoritative. */
    private fun publishCapturePreview(rides: List<InDriverRide>, window: RegionWindow?, observedAt: Long,
        epoch: Long, revision: Long, generation: Long, currentCapture: Boolean, fromNodes: Boolean,
        observedMembership: Set<RideVisualQueue.Key> = emptySet(),
        context:LogicalListSession.Context=LogicalListSession.Context.UNKNOWN) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (window == null || !CapturePreviewWatch.visible || revision != regionScreenRevision || !CapturePreviewPolicy.canPublish(
                observedAt, now, selectionInvalidatedAt, epoch, dismissViewportEpoch, currentCapture,
                findRideWindow(inDriveOnly = true, exactInDrive = true) == window, gesturePending, pendingSelection != null) ||
            observedAt < lastPreviewObservedAt || observedAt < capturedAt) {
            if(CapturePreviewWatch.visible && window?.let{isExactInDrivePackage(it.packageName)}==true)
                AnalyzerDiagnostics.session.event(TraceStage.PREVIEW,TraceReason.REJECTED_STALE,rides.size,generation=generation,revision=regionScreenRevision)
            return
        }
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        if(changeRosterAppIfProved(window,context,android.os.SystemClock.elapsedRealtime())) return
        val admission=logicalListSession.admit(window,context)
        if(!admission.allowVisual) {
            applyListTransition(admission.transition,now)
            return
        }
        if(admission.rebindPhysical) visualQueue.rebindPhysical(observedAt)
        val known=visualProjection?.confirmed?.mapNotNull{RideVisualQueue.key(it)}.orEmpty().toSet()
        val currentRows=if(admission.allowComplete) rides else rides.filter{RideVisualQueue.key(it) in known}
        AnalyzerDiagnostics.session.event(TraceStage.PREVIEW,if(admission.allowComplete)TraceReason.ACCEPTED else TraceReason.PARTIAL,
            currentRows.size,flags=if(fromNodes)1 else 0,generation=generation,revision=regionScreenRevision)
        val direction = settings.getDestinationDirectionFilterEnabled()
        val region = RegionDismissSession.needsVisualScan || RegionDismissSession.active != null
        // OCR previews can omit an entire card. Do not retire stationary
        // geometry before the independently positioned node read has run.
        retainOverlayForCurrentProof(currentRows, window, observedAt, generation, settings,
            updateOverlay = false)
        val projection = visualQueue.observe(logicalListSession.epoch, currentRows, complete = false, observedAt = observedAt,
            observedMembership=observedMembership)
        recordVisualProjection(projection, window, observedAt, generation, settings)
        val visible = visibleReadOnlyRows(projection.rows, settings)
        if (fromNodes) {
            com.uberanalyzer.overlay.RideBorderOverlay.mergePartial(this, visible, currentRows,
                window.bounds, generation, observedAt, window.id, overlayFilterScope(settings), positionInvalidatedAt, direction || region, overlayPositionRecheck.graceDeadlineAt())
        }
        // Membership is reconciled before comparing signatures or publishing.
        // A partial read never replaces a valid unrelated row.
        val key = CapturePreviewPolicy.visualSignature(visible)
        val definitive = visibleReadOnlyRows(recentRides, settings)
        val filterScope=overlayFilterScope(settings)
        val sameScope=previewPublishedWindow==window && previewPublishedFilter==filterScope
        if (sameScope && ((definitive.size == visible.size && !CapturePreviewPolicy.hasNewVisualEvidence(definitive, visible) && recentActionable) ||
            previewDedup.isRecent(key, now))) {
            // Suppress repeated rendering, not the row-specific presence clock.
            // This delta cannot grant or renew gesture authority.
            sendReadOnlyProjection(projection, visible, settings, observedAt, generation, presenceOnly = true)
            startReadOnlyDirection(projection, settings)
            return
        }
        previewDedup.record(key, observedAt)
        previewPublishedWindow=window
        previewPublishedFilter=filterScope
        lastPreviewObservedAt = observedAt
        if (fromNodes) latestNodePreviewAt = observedAt
        previewActionGate.invalidate(observedAt)
        recentActionable = false
        recentFareActionable = false
        recentFareProofKeys = null
        recentVisualPositions = false
        regionCapture = null
        sendReadOnlyProjection(projection, visible, settings, observedAt, generation)
        startReadOnlyDirection(projection, settings)
        Log.d("AnalyzerTiming", "gen=$generation phase=${if (fromNodes) "nodes_preview" else "ocr_preview"} elapsed_ms=${now - observedAt} offers=${visible.size}")
    }

    private fun normalizedDirectionKeys(rows: List<InDriverRide>) = rows.mapNotNull { RideVisualQueue.key(it) }
    private fun normalizedDirectionKeysFromProof(rows: List<RideSelection.Identity>) = rows.map {
        RideVisualQueue.Key(RideSelection.normalize(it.pickup),RideSelection.normalize(it.dropoff),
            kotlin.math.round(it.price*100).toLong())
    }

    private fun visualDirectionMatches(key: DirectionWorkKey, expectedWindow: RegionWindow,
        settings: com.uberanalyzer.settings.SettingsManager, now: Long): Boolean {
        val projection=visualProjection ?: return false
        if(!CapturePreviewWatch.visible || !logicalListSession.isPhysicalCurrent(expectedWindow)) return false
        if (!settings.getDestinationDirectionFilterEnabled() ||
            settings.getSelectedDestinationFilterAddress()!=key.target || overlayFilterScope(settings)!=key.filterScope || visualProjectionWindow!=expectedWindow ||
            findRideWindow(inDriveOnly=true)!=expectedWindow) return false
        val current=liveVisualRows(now)
        val eligible=CapturePreviewPolicy.valueEligible(current,settings.getAutoHideEnabled(),
            settings.getMinKmValue().toDouble(),settings.getProtectHighProfitEnabled(),settings.getProtectHighProfitRate().toDouble())
        // The worker may still contribute proof for unchanged identities after
        // another row is omitted, removed, reordered or newly discovered.
        val currentKeys=normalizedDirectionKeys(eligible).toSet()
        return normalizedDirectionKeysFromProof(key.eligible).any { it in currentKeys }
    }

    private fun liveVisualRows(now: Long): List<InDriverRide> {
        val projection=visualProjection ?: return emptyList()
        return projection.readOnlyRows(now)
    }

    private fun recordVisualProjection(projection: RideVisualQueue.Snapshot, window: RegionWindow,
        observedAt: Long, generation: Long, settings: com.uberanalyzer.settings.SettingsManager) {
        if (observedAt<visualProjectionAt) {
            AnalyzerDiagnostics.session.event(TraceStage.QUEUE,TraceReason.REJECTED_STALE,generation=generation)
            return
        }
        if(CapturePreviewWatch.visible && isExactInDrivePackage(window.packageName) && AnalyzerDiagnostics.session.recording()) {
            // Slot flags only, never any identity, price or address identifier.
            val confirmed=projection.confirmed.mapNotNull{RideVisualQueue.key(it)}.toSet()
            val slots=projection.rows.take(3).foldIndexed(0){i,mask,row->
                val key=RideVisualQueue.key(row)
                mask or (if(key!=null && key in projection.present)1 shl i else 0) or (if(key!=null && key in confirmed)1 shl (i+3) else 0)
            }
            AnalyzerDiagnostics.session.event(TraceStage.QUEUE,if(projection.complete)TraceReason.ACCEPTED else TraceReason.PARTIAL,
                projection.rows.size,projection.present.size,flags=slots,generation=generation,revision=regionScreenRevision)
        }
        visualProjection=projection
        visualProjectionWindow=window
        visualProjectionAt=observedAt
        visualProjectionGeneration=generation
        val key=directionWorkKey
        val workWindow=directionWorkWindow
        if (key!=null && workWindow!=null &&
            !visualDirectionMatches(key,workWindow,settings,android.os.SystemClock.elapsedRealtime())) {
            invalidateDirectionWork()
        }
    }

    private fun visibleReadOnlyRows(rides: List<InDriverRide>, settings: com.uberanalyzer.settings.SettingsManager): List<InDriverRide> {
        val eligible = CapturePreviewPolicy.valueEligible(rides, settings.getAutoHideEnabled(),
            settings.getMinKmValue().toDouble(), settings.getProtectHighProfitEnabled(),
            settings.getProtectHighProfitRate().toDouble())
        val limit = if (settings.getDestinationDirectionFilterEnabled()) minOf(settings.getMaxRoutes(), 3)
            else settings.getMaxRoutes()
        return if (RegionDismissSession.needsVisualScan || RegionDismissSession.active != null) eligible else eligible.take(limit)
    }

    private fun freshVisualJson(rides: List<InDriverRide>, observedAt: Long): String {
        val json = InDriverJsonFormatter.toJsonArray(rides)
        rides.indices.forEach { i ->
            json.getJSONObject(i).put("visual_confirmed", true).put("visual_fresh", true)
                .put("visual_expires_at", observedAt+8000L)
        }
        return json.toString()
    }

    private fun visualProjectionJson(projection: RideVisualQueue.Snapshot, visible: List<InDriverRide>, observedAt: Long): String =
        VisualPresenceRefresh.projectionJson(projection,visible,observedAt)

    private fun Intent.putVisualScope(settings: com.uberanalyzer.settings.SettingsManager,
        window: RegionWindow?,session:String=rosterSessionToken()) {
        putExtra("capture_list_session",session)
        putExtra("capture_presence_scope",overlayFilterScope(settings))
        putExtra("capture_window_scope",window?.let { "${it.id}:${it.bounds.flattenToString()}" })
    }

    private fun sendReadOnlyProjection(projection: RideVisualQueue.Snapshot, visible: List<InDriverRide>,
        settings: com.uberanalyzer.settings.SettingsManager, observedAt: Long, generation: Long, presenceOnly: Boolean = false) {
        if(CapturePreviewWatch.visible && visualProjectionWindow?.let{isExactInDrivePackage(it.packageName)}==true)
            AnalyzerDiagnostics.session.event(TraceStage.BROADCAST,if(presenceOnly)TraceReason.HEARTBEAT else TraceReason.FULL,
            visible.size,projection.present.size,generation=generation)
        val json = visualProjectionJson(projection,visible,observedAt)
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putExtra("rides_json", json)
            putExtra("capture_at", observedAt)
            putExtra("capture_generation", generation)
            putExtra("capture_preview", true)
            putExtra("capture_visual_reconciled", true)
            putExtra("capture_presence_only", presenceOnly)
            putVisualScope(settings,visualProjectionWindow)
            if (settings.getDestinationDirectionFilterEnabled()) {
                // Candidate membership only: never introduce an unverified direction.
                putExtra("direction_pending", true)
                putExtra("direction_filter_address", settings.getSelectedDestinationFilterAddress())
            }
        })
    }

    private fun startReadOnlyDirection(projection: RideVisualQueue.Snapshot,
        settings: com.uberanalyzer.settings.SettingsManager) {
        if (!settings.getDestinationDirectionFilterEnabled() || destinationFilterCheckPending ||
            pendingSelection != null || gesturePending) return
        val candidates=visibleReadOnlyRows(projection.readOnlyRows(android.os.SystemClock.elapsedRealtime()),settings)
            .filter(RideCaptureRecovery::hasBothAddresses)
        if (candidates.isNotEmpty()) {
            sendReadOnlyProjection(projection,visibleReadOnlyRows(projection.rows,settings),settings,
                visualProjectionAt,visualProjectionGeneration)
            startDirectionFromVisualRows(candidates)
        }
    }

    private fun startDirectionFromVisualRows(rows: List<InDriverRide>) {
        processInDriverRides(rows, false, visualDirectionOnly = true)
    }

    /** Immediate, fare-only action on a current positioned snapshot. No address
     * lookup, photo, route, or independent filter result can delay this decision. */
    private fun tryImmediateFareOnly(capture: CaptureOptions, positioned: List<InDriverRide>,
        lines: List<MlKitScreenOcrEngine.OcrLine>, observedAt: Long, observedEpoch: Long, observedRevision: Long): Boolean {
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val window = capture.window ?: return false
        if (!directFareCycle.mayAttemptDirect() || capture.photoRateFloor == null || !settings.getAutoHideEnabled() ||
            pendingSelection != null || gesturePending || !captureCycle.isCurrent(capture.token) ||
            !FareDismissEvidence.freshForDirectAction(observedAt, android.os.SystemClock.elapsedRealtime(),
                selectionInvalidatedAt, observedEpoch, dismissViewportEpoch, observedRevision, regionScreenRevision) ||
            findRideWindow(inDriveOnly = true, exactInDrive = true) != window) return false
        val geometry = lines.mapNotNull { line -> line.boundingBox?.let { box ->
            com.uberanalyzer.parser.RideCardLayout.Line(line.text, box.left, box.top, box.right, box.bottom)
        } }
        if(!CapturePreviewWatch.visible || RideOpenEvidence.screenContext(geometry,positioned)!=LogicalListSession.Context.LIST ||
            !logicalListSession.isPhysicalCurrent(window)) return false
        val verified = FareDismissEvidence.verifiedRows(positioned).filter {
            FareBadgeGeometry.compactPrice(it, geometry, window.bounds.height()) != null
        }
        val pruneScope = farePruneScope(settings, window)
        val rejected = FareDismissEvidence.rejectedRows(positioned, settings.getMinKmValue().toDouble(),
            settings.getProtectHighProfitEnabled(), settings.getProtectHighProfitRate().toDouble()).filter {
            FareBadgeGeometry.proves(it, geometry, window.bounds.height())
        }
        if (rejected.isEmpty()) return false

        // Advance the shared post-gesture ledger only with fresh current identities;
        // partial evidence never establishes absence without a contiguous proof.
        val keys = verified.mapNotNull { regionKey(FareDismissEvidence.identity(it)) }.toSet()
        val complete = verified.size == positioned.size && positioned.all(::isGestureReady)
        val progressRows = if (complete) verified else FareDismissEvidence.completePrefix(verified)
        val rows = progressRows.mapNotNull { ride -> regionKey(FareDismissEvidence.identity(ride))
            ?.let { OfferDismissProgress.Row(it, ride.screenRowY!!) } }
        if (keys.size != verified.size || rows.size != progressRows.size) return false
        // Later independently verified cards may be candidates, but a gap can
        // never stand in for a contiguous ledger observation.
        offerDismissProgress.observe(window, rows, observedAt, observedEpoch, completeList = complete,
            absenceProofComplete = complete)
        val candidate = rejected.firstOrNull(::canAttemptDismiss) ?: return false
        val index = candidate.screenListIndex ?: return false
        if (!previewActionGate.admit(observedAt)) return false

        // This snapshot is admitted exclusively for the fare action, never for
        // opening an offer or authorizing an address/region gesture.
        recentRides = positioned
        recentWindow = Rect(window.bounds)
        recentPhysicalWindow = window
        recentViewportEpoch = observedEpoch
        capturedAt = observedAt
        recentActionable = false
        recentFareActionable = true
        recentFareProofKeys = keys
        recentVisualPositions = false
        val attempted = performSwipeHideItem(index, automatic = true, directFreshFare = true)
        if (attempted || !captureCycle.isCurrent(capture.token)) {
            directFareCycle.requireProjection()
            sendFarePruneProjection(capture.token.generation, observedAt, rejected, pruneScope)
            timing(capture, "direct_fare_action", observedAt, rejected.size)
            return true
        }
        recentFareActionable = false
        recentFareProofKeys = null
        return false
    }

    private fun validateScanWindow(capture: CaptureOptions): Boolean {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        if (destroyed || gesturePending || !captureCycle.isCurrent(capture.token)) return false
        // Same physical application window, not merely the same screen bounds.
        if (capture.window != findRideWindow(inDriveOnly = true)) {
            consecutiveStaleCaptures = (consecutiveStaleCaptures + 1).coerceAtMost(2)
            recentFareActionable = false
            recentFareProofKeys = null
            timing(capture, "stale_window", capture.token.startedAt)
            captureCycle.requestAnother(android.os.SystemClock.elapsedRealtime())
            finishScan(capture)
            return false
        }
        return true
    }

    private fun recoverScan(capture: CaptureOptions, spatial: List<InDriverRide>, ocrText: String,
        ocrLines:List<MlKitScreenOcrEngine.OcrLine> = emptyList()) {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        val started = android.os.SystemClock.elapsedRealtime()
        val observedEpoch = dismissViewportEpoch
        val observedRevision = regionScreenRevision
        val collections=mutableListOf<RideVisualQueue.CollectionEvidence>()
        val hints=NativeListHints()
        val lines = capture.window?.let{readPositionedAccessibilityLines(it,collections,hints)}.orEmpty()
        timing(capture, "read_nodes", started, lines.size)
        executor.execute {
            val parsing = android.os.SystemClock.elapsedRealtime()
            try {
                val fallback = RideParser.parseInDriverSpatialLines(lines, includeAddresslessCards = true,
                    includePassengerPhotos = capture.includePhotos, photoRateFloor = capture.photoRateFloor)
                val rides = RideCaptureRecovery.resolve(spatial, fallback) {
                    RideParser.parseInDriverList(ocrText.replace("\n", " | ")).map {
                        if (capture.includePhotos) it else it.copy(passengerPhoto = "")
                    }
                }
                val context=RideOpenEvidence.combinedContext(screenContext(ocrLines,spatial),screenContext(lines,fallback,hints.selectedListTab),
                    firstAvailable=ocrLines.isNotEmpty(),secondAvailable=lines.isNotEmpty(),
                    firstEmptyMarker=RideOpenEvidence.emptyMarker(positionedGeometry(ocrLines),spatial),
                    secondEmptyMarker=RideOpenEvidence.emptyMarker(positionedGeometry(lines),fallback))
                val confirmedEmpty = context==LogicalListSession.Context.EMPTY_LIST && CaptureEmptyPolicy.confirmed(
                    lines.joinToString("\n") { it.text } + "\n" + ocrText, rides.size)
                val corroborated = observedEpoch == capture.viewportEpoch && RideCaptureRecovery.agrees(spatial, fallback)
                // Only an unchanged, internally coherent original reader may
                // provide action evidence. Fused node/OCR rows are read-only.
                val rawOcr = rides.size == spatial.size && rides.zip(spatial).all { (a,b) -> a === b } &&
                    RideVisualQueue.coherent(spatial) && RideCaptureRecovery.compatibleSubset(fallback, spatial)
                val rawNodes = spatial.isEmpty() && rides === fallback && RideVisualQueue.coherent(fallback)
                val rawActionable = corroborated || observedEpoch == capture.viewportEpoch && (rawOcr || rawNodes)
                timing(capture, "recovery_parse", parsing, rides.size)
                scanHandler.post {
                    if (!validateScanWindow(capture)) return@post
                    val window = capture.window
                    if (pendingSelection != null && window != null &&
                        lines.toSet() == readPositionedAccessibilityLines(window).toSet() &&
                        tryOpenRequestedRide(fallback, window, lines, started, observedEpoch, observedRevision)) return@post
                    fun geometry(input:List<MlKitScreenOcrEngine.OcrLine>)=input.mapNotNull{line->
                        line.boundingBox?.let{com.uberanalyzer.parser.RideCardLayout.Line(line.text,it.left,it.top,it.right,it.bottom)}}
                    val collection=if(rawNodes || corroborated) collections.singleOrNull{it.matches(rides)} else null
                    val coverage=if(window!=null && observedRevision==regionScreenRevision &&
                        observedEpoch==dismissViewportEpoch && observedEpoch==capture.viewportEpoch &&
                        (corroborated && ocrLines.isNotEmpty() && lines.isNotEmpty() || collection!=null))
                        RideVisualQueue.TailCoverage(window.bounds.top,window.bounds.bottom,geometry(ocrLines),
                            geometry(lines),capture.token.generation,collection)
                    else null
                    commitScan(capture, rides, isOcrSource = spatial.isNotEmpty(),
                        confirmedEmpty = confirmedEmpty, projectionComplete = corroborated, rawActionable = rawActionable,
                        tailCoverage=coverage,context=context)
                }
            } catch (e: Exception) {
                scanHandler.post { commitScan(capture, emptyList(), isOcrSource = false, confirmedEmpty = false) }
            }
        }
    }

    private fun commitScan(capture: CaptureOptions, rides: List<InDriverRide>, isOcrSource: Boolean, confirmedEmpty: Boolean,
        projectionComplete: Boolean = false, rawActionable: Boolean = false,
        tailCoverage:RideVisualQueue.TailCoverage?=null,
        context:LogicalListSession.Context=LogicalListSession.Context.UNKNOWN) {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        if (!validateScanWindow(capture)) return
        if (selectionInvalidatedAt > capture.token.startedAt + 750L || capture.viewportEpoch != dismissViewportEpoch ||
            capture.screenRevision != regionScreenRevision || latestNodePreviewAt > capture.token.startedAt) {
            consecutiveStaleCaptures = (consecutiveStaleCaptures + 1).coerceAtMost(2)
            timing(capture, "stale_revision", capture.token.startedAt)
            recentActionable = false
            recentFareActionable = false
            recentFareProofKeys = null
            captureCycle.requestAnother(selectionInvalidatedAt)
            recoverCurrentEvidence(capture, rides, isOcrSource,tailCoverage)
            return
        }
        try {
            publishScan(capture, rides, isOcrSource, confirmedEmpty, capture.token.startedAt, capture.viewportEpoch,
                actionable = rawActionable || confirmedEmpty, positions = true,
                projectionComplete = projectionComplete || confirmedEmpty,tailCoverage=tailCoverage,context=context)
        } finally { finishScan(capture) }
    }

    /** One fresh positioned-node recovery after stale OCR. Never retimestamp old pixels for a gesture. */
    private fun recoverCurrentEvidence(capture: CaptureOptions, staleRides: List<InDriverRide>, isOcrSource: Boolean,
        priorCoverage:RideVisualQueue.TailCoverage?=null) {
        val observedAt = android.os.SystemClock.elapsedRealtime()
        val observedEpoch = dismissViewportEpoch
        val observedRevision = regionScreenRevision
        val collections=mutableListOf<RideVisualQueue.CollectionEvidence>()
        val hints=NativeListHints()
        val lines = capture.window?.let{readPositionedAccessibilityLines(it,collections,hints)}.orEmpty()
        if (lines.isEmpty()) {
            publishCorroboratedVisual(capture, staleRides, isOcrSource)
            finishScan(capture)
            return
        }
        executor.execute {
            val positioned = runCatching {
                RideParser.parseInDriverSpatialLines(lines, includeAddresslessCards = true, includePassengerPhotos = false)
            }.getOrDefault(emptyList())
            scanHandler.post {
                if (!validateScanWindow(capture)) return@post
                try {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val window = capture.window
                    if (pendingSelection != null && window != null &&
                        lines.toSet() == readPositionedAccessibilityLines(window).toSet() &&
                        tryOpenRequestedRide(positioned, window, lines, observedAt, observedEpoch, observedRevision)) return@post
                    val context=screenContext(lines,positioned,hints.selectedListTab)
                    if(context==LogicalListSession.Context.DETAIL_OR_MODAL) {
                        publishScan(capture,emptyList(),false,false,observedAt,observedEpoch,false,false,context=context)
                        return@post
                    }
                    if(context==LogicalListSession.Context.EMPTY_LIST && positioned.isEmpty()) {
                        publishScan(capture,emptyList(),false,true,observedAt,observedEpoch,true,true,
                            projectionComplete=true,context=context)
                        return@post
                    }
                    val complete = positioned.isNotEmpty() && positioned.size >= staleRides.size &&
                        positioned.all { isGestureReady(it) } &&
                        positioned.map { it.screenListIndex } == positioned.indices.toList() &&
                        positioned.zipWithNext().all { (a, b) -> a.screenRowY!! < b.screenRowY!! }
                    if (complete && observedEpoch == dismissViewportEpoch && observedRevision == regionScreenRevision &&
                        selectionInvalidatedAt<=observedAt && RideSelection.isFresh(observedAt, now, selectionInvalidatedAt)) {
                        // The newly observed node snapshot has its own geometry/time and proof.
                        val scan = RegionDismissSession.active?.let { active ->
                            findRegionWindow()?.let { RegionScan(observedAt, observedRevision, active, it) }
                        }
                        regionScan = scan
                        timing(capture, "fresh_node_recovery", observedAt, positioned.size)
                        val agrees=RideCaptureRecovery.agrees(staleRides, positioned)
                        // A stale OCR frame may corroborate the same complete
                        // current original read; its raw negative geometry is
                        // usable only within its original viewport and age.
                        val collection=collections.singleOrNull{it.matches(positioned)}
                        val nodeGeometry=lines.mapNotNull{line->line.boundingBox?.let{
                            com.uberanalyzer.parser.RideCardLayout.Line(line.text,it.left,it.top,it.right,it.bottom)}}
                        val coverage=if(capture.viewportEpoch==observedEpoch &&
                            observedAt-capture.token.startedAt in 0L..5000L) {
                            val currentWindow=capture.window
                            if(collection!=null && currentWindow!=null)
                                RideVisualQueue.TailCoverage(currentWindow.bounds.top,currentWindow.bounds.bottom,
                                    priorCoverage?.ocr.orEmpty(),nodeGeometry,capture.token.generation,collection)
                            else priorCoverage?.takeIf{agrees}?.copy(nodes=nodeGeometry,collection=null)
                        } else null
                        publishScan(capture, positioned, false, false, observedAt, observedEpoch,
                            actionable = true, positions = true,
                            projectionComplete = agrees,tailCoverage=coverage,context=context)
                    } else if (observedEpoch == dismissViewportEpoch &&
                        RideSelection.isFresh(observedAt, now, selectionInvalidatedAt) &&
                        tryFreshFareOnly(capture, staleRides, positioned, observedAt, observedEpoch,context)) {
                        // Current node evidence may discard a fare without waiting for unrelated cards/map/photos.
                    } else if (observedEpoch == dismissViewportEpoch && observedRevision == regionScreenRevision &&
                        selectionInvalidatedAt<=observedAt && RideSelection.isFresh(observedAt, now, selectionInvalidatedAt) &&
                        publishFreshVisualPrefix(capture, staleRides, positioned, observedAt, observedEpoch,context)) {
                        // Fresh geometry corroborates a visible prefix, but not the entire gesture list.
                    } else {
                        publishCorroboratedVisual(capture, staleRides, isOcrSource)
                    }
                } finally { finishScan(capture) }
            }
        }
    }

    /** Fast value-only action from current nodes, with independent OCR identity/rate corroboration.
     * A provisional visual snapshot never enters this path. No older pixel coordinate is used. */
    private fun tryFreshFareOnly(capture: CaptureOptions, staleRides: List<InDriverRide>,
        positioned: List<InDriverRide>, observedAt: Long, observedEpoch: Long,
        context:LogicalListSession.Context): Boolean {
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val window = capture.window ?: return false
        if(!CapturePreviewWatch.visible || context!=LogicalListSession.Context.LIST || !logicalListSession.isPhysicalCurrent(window)) return false
        if (!directFareCycle.mayAttemptDirect() || !settings.getAutoHideEnabled() || !canPublishProvisional(settings) ||
            pendingSelection != null || gesturePending || capture.viewportEpoch != observedEpoch ||
            observedEpoch != dismissViewportEpoch || selectionInvalidatedAt > observedAt ||
            findRideWindow(inDriveOnly = true) != window) return false
        val original = FareDismissEvidence.verifiedRows(staleRides)
        val fresh = FareDismissEvidence.verifiedRows(positioned)
        val originalByKey = fresh.mapNotNull { row ->
            val matched = RideSelection.findUnique(FareDismissEvidence.identity(row), original.map(FareDismissEvidence::identity))
                ?.let { original.getOrNull(it) } ?: return@mapNotNull null
            if (!FareDismissEvidence.sameRateEvidence(matched, row)) null
            else regionKey(FareDismissEvidence.identity(row))?.let { it to matched }
        }.toMap()
        val keys = originalByKey.keys
        if (keys.isEmpty() || !previewActionGate.admit(observedAt)) return false
        // Store only current positions. The key allowlist is independent of screen order.
        recentRides = positioned
        recentWindow = Rect(window.bounds)
        recentPhysicalWindow = window
        recentViewportEpoch = observedEpoch
        capturedAt = observedAt
        recentActionable = false
        recentFareActionable = true
        recentFareProofKeys = keys
        recentVisualPositions = false
        observeDismissEvidence(window, positioned)
        val pruneScope = farePruneScope(settings, window)
        fun belowCurrentRule(row: InDriverRide) = FareDismissEvidence.canDismiss(row, settings.getMinKmValue().toDouble(),
            settings.getProtectHighProfitEnabled(), settings.getProtectHighProfitRate().toDouble())
        val rejected = fresh.filter { row -> isFareKeyAdmitted(row) && belowCurrentRule(row) &&
            regionKey(FareDismissEvidence.identity(row))?.let { originalByKey[it]?.let(::belowCurrentRule) } == true
        }
        val candidate = rejected.firstOrNull(::canAttemptDismiss)
        val index = candidate?.screenListIndex
        val attempted = index != null && performSwipeHideItem(index, automatic = true)
        if (attempted || !captureCycle.isCurrent(capture.token)) {
            directFareCycle.requireProjection()
            // The fast action path skips publishScan. Prune only proven rejected identities
            // from the old visual projection now; a partial read never replaces that list.
            sendFarePruneProjection(capture.token.generation, observedAt, rejected, pruneScope)
            timing(capture, "fresh_node_fare_action", observedAt, 1)
            return true
        }
        recentFareActionable = false
        recentFareProofKeys = null
        return false
    }

    private fun isFareKeyAdmitted(ride: InDriverRide): Boolean =
        recentFareActionable && (recentFareProofKeys?.let { keys -> regionKey(FareDismissEvidence.identity(ride))?.let(keys::contains) == true } ?: true)

    private fun observeDismissEvidence(window: RegionWindow, rides: List<InDriverRide>) {
        fun ledgerRows(items: List<InDriverRide>): List<OfferDismissProgress.Row<RegionKey>>? =
            items.mapNotNull { ride -> regionKey(FareDismissEvidence.identity(ride))
                ?.let { OfferDismissProgress.Row(it, ride.screenRowY!!) } }
                .takeIf { it.size == items.size }?.sortedBy { it.y }
        val completeRows = if (recentActionable)
            rides.takeIf { it.isNotEmpty() && it.all(::isGestureReady) }?.let(::ledgerRows)
            else null
        val individuallyVerified = if (recentFareActionable) FareDismissEvidence.verifiedRows(rides).filter(::isFareKeyAdmitted) else emptyList()
        val partialRows = individuallyVerified.takeIf { it.isNotEmpty() }?.let(::ledgerRows)
        offerDismissProgress.observe(window, completeRows ?: partialRows, capturedAt, recentViewportEpoch,
            completeList = completeRows != null,
            absenceProofComplete = FareDismissEvidence.completePrefix(individuallyVerified) == individuallyVerified)
    }

    private fun visualCompletePrefix(rides: List<InDriverRide>, valueEnabled: Boolean): List<InDriverRide> =
        rides.withIndex().takeWhile { (index, ride) ->
            ride.screenListIndex == index && ride.regionOriginalRowIndex == index && ride.regionIdentityUnique &&
                RideCaptureRecovery.hasBothAddresses(ride) && ride.price.isFinite() && ride.price > 0 &&
                ride.earningsPerKm.isFinite() && (!valueEnabled || ride.earningsPerKm > 0)
        }.map { it.value }.let { if (valueEnabled) it.take(3) else it }

    private fun visualKeys(rides: List<InDriverRide>): List<List<Any>> = rides.map { listOf(
        RideSelection.normalize(it.pickupAddress), RideSelection.normalize(it.dropoffAddress),
        it.price, it.earningsPerKm, it.totalDistanceKm
    ) }

    private fun canPublishProvisional(settings: com.uberanalyzer.settings.SettingsManager): Boolean =
        !settings.getDestinationDirectionFilterEnabled() && !RegionDismissSession.needsVisualScan &&
            RegionDismissSession.active == null

    /** Compare independent current node identities with OCR before showing any current price geometry. */
    private fun publishFreshVisualPrefix(capture: CaptureOptions, staleRides: List<InDriverRide>,
        positioned: List<InDriverRide>, observedAt: Long, observedEpoch: Long,
        context:LogicalListSession.Context): Boolean {
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        if (!canPublishProvisional(settings)) return false
        val original = visualCompletePrefix(staleRides, settings.getAutoHideEnabled())
        val current = visualCompletePrefix(positioned, settings.getAutoHideEnabled())
        if (current.isEmpty() || original.size < current.size ||
            visualKeys(original.take(current.size)) != visualKeys(current)) return false
        timing(capture, "fresh_node_visual_prefix", observedAt, current.size)
        // A provisional map/list never grants any gesture capability.
        publishScan(capture, current, false, false, observedAt, observedEpoch, false, true,context=context)
        return true
    }

    private fun publishCorroboratedVisual(capture: CaptureOptions, rides: List<InDriverRide>, isOcrSource: Boolean) {
        // Do not clear or overwrite newer visual output with corroboration of old pixels.
        if (capture.token.startedAt < lastPreviewObservedAt) return
        val window = capture.window ?: return
        if (!validateScanWindow(capture)) return
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        // Async filters require their own fresh direction/region evidence.
        if (!canPublishProvisional(settings)) return
        val completePrefix = visualCompletePrefix(rides, settings.getAutoHideEnabled())
        if (completePrefix.isEmpty()) {
            visualAdmission.clear()
            return
        }
        val keys = visualKeys(completePrefix)
        val positions = completePrefix.map { listOf(it.screenPriceLeft, it.screenPriceTop, it.screenPriceRight, it.screenPriceBottom) }
        val decision = visualAdmission.observe(window, keys, positions, capture.token.startedAt,
            android.os.SystemClock.elapsedRealtime(), capture.viewportEpoch, dismissViewportEpoch)
        if (!decision.show) {
            // An unconfirmed OCR read does not refute a separately proven border.
            return
        }
        timing(capture, "visual_read_only", capture.token.startedAt, rides.size)
        publishScan(capture, completePrefix, isOcrSource, false, capture.token.startedAt, capture.viewportEpoch, false, false)
    }

    private fun publishScan(capture: CaptureOptions, rides: List<InDriverRide>, isOcrSource: Boolean,
        confirmedEmpty: Boolean, observedAt: Long, observedEpoch: Long, actionable: Boolean, positions: Boolean,
        projectionComplete: Boolean = false,tailCoverage:RideVisualQueue.TailCoverage?=null,
        context:LogicalListSession.Context=LogicalListSession.Context.UNKNOWN) {
        // This protects the native overlay/recentRides as well as the map receiver:
        // even a visual-only fallback may not overwrite a more recent preview.
        if (observedAt < lastPreviewObservedAt || !previewActionGate.canProject(observedAt)) {
            if(CapturePreviewWatch.visible && capture.window?.let{isExactInDrivePackage(it.packageName)}==true)
                AnalyzerDiagnostics.session.event(TraceStage.SCAN,TraceReason.REJECTED_STALE,
                rides.size,generation=capture.token.generation,revision=regionScreenRevision)
            captureCycle.requestAnother(android.os.SystemClock.elapsedRealtime())
            return
        }
        val window = capture.window
        if (window == null) {
            recentActionable = false
            recentFareActionable = false
            recentFareProofKeys = null
            return
        }
        if(!CapturePreviewWatch.visible) {
            applyListTransition(logicalListSession.suspend(),android.os.SystemClock.elapsedRealtime())
            return
        }
        val currentSettings = com.uberanalyzer.settings.SettingsManager(this)
        if(changeRosterAppIfProved(window,context,android.os.SystemClock.elapsedRealtime())) return
        val admission=logicalListSession.admit(window,context)
        if(!admission.allowVisual) {
            applyListTransition(admission.transition,android.os.SystemClock.elapsedRealtime())
            return
        }
        if(admission.rebindPhysical) {
            visualQueue.rebindPhysical(observedAt)
            stableViewportRows=emptyList()
        }
        val visualScope=logicalListSession.epoch
        val known=visualProjection?.confirmed?.mapNotNull{RideVisualQueue.key(it)}.orEmpty().toSet()
        val currentRows=if(admission.allowComplete) rides else rides.filter{RideVisualQueue.key(it) in known}
        val canAct=actionable && admission.allowComplete
        val actualEmpty=confirmedEmpty && context==LogicalListSession.Context.EMPTY_LIST
        val old=stableViewportRows
        val reportedVertical=positionViewportEpoch!=visualProjectionPositionEpoch
        val oldKeys=old.mapNotNull{RideVisualQueue.key(it)}
        val nextKeys=rides.mapNotNull{RideVisualQueue.key(it)}
        // A reported scroll alone is not membership removal. A complete
        // comparable original read after a vertical event must independently
        // prove entirely new visible cards or actual changed Y of survivors.
        val shifted=rides.mapNotNull{row->old.singleOrNull{RideVisualQueue.key(it)==RideVisualQueue.key(row)}
            ?.screenRowY?.let{beforeY->row.screenRowY?.let{it-beforeY}}}
        val viewportChanged=reportedVertical && projectionComplete && canAct && positions &&
            oldKeys.isNotEmpty() && nextKeys.isNotEmpty() &&
            (nextKeys.none{it in oldKeys} || shifted.size>=2 && shifted.all{kotlin.math.abs(it)>24 &&
                kotlin.math.abs(it-shifted.first())<=10})
        if(CapturePreviewWatch.visible && isExactInDrivePackage(window.packageName))
            AnalyzerDiagnostics.session.event(TraceStage.SCAN,if(actualEmpty)TraceReason.CONFIRMED_EMPTY else TraceReason.ACCEPTED,
            currentRows.size,flags=(if(canAct)1 else 0) or (if(positions)2 else 0) or (if(projectionComplete)4 else 0),
            generation=capture.token.generation,revision=regionScreenRevision)
        val projection = visualQueue.observe(visualScope, if (positions) currentRows else emptyList(),
            complete = projectionComplete && canAct, observedAt = observedAt,
            confirmedEmpty = actualEmpty, sourceComplete = canAct && positions,tailCoverage=if(canAct) tailCoverage else null,
            viewportChanged=viewportChanged,completeCaptureId=capture.token.generation)
        if(projection.complete) {
            visualProjectionPositionEpoch=positionViewportEpoch
            stableViewportRows=projection.rows.toList()
        }
        recordVisualProjection(projection, window, observedAt, capture.token.generation, currentSettings)
        val currentPresenceConfirmed = canAct &&
            (projection.complete || visualQueue.confirmCurrent(visualScope, rides, observedAt))
        if (currentPresenceConfirmed && !projection.complete)
            recordVisualProjection(visualQueue.confirmedSnapshot(),window,observedAt,capture.token.generation,currentSettings)
        if (!currentPresenceConfirmed) {
            // Keep actions and display membership separate. No fused, cached
            // or uncorroborated list can enable a gesture, history, or filter
            // dismissal. Its independently proved rows can still update UI.
            previewActionGate.invalidate(observedAt)
            recentActionable = false
            recentFareActionable = false
            recentFareProofKeys = null
            recentVisualPositions = false
            regionCapture = null
            recentRides = rides
            recentWindow = Rect(window.bounds)
            recentPhysicalWindow = window
            recentViewportEpoch = observedEpoch
            capturedAt = observedAt
            lastCommittedGeneration = capture.token.generation
            val settings = com.uberanalyzer.settings.SettingsManager(this)
            val visible = visibleReadOnlyRows(projection.rows, settings)
            previewPublishedWindow=window
            previewPublishedFilter=overlayFilterScope(settings)
            if (positions) {
                val asyncFilter=settings.getDestinationDirectionFilterEnabled() ||
                    RegionDismissSession.needsVisualScan || RegionDismissSession.active != null
                com.uberanalyzer.overlay.RideBorderOverlay.mergePartial(this, visible, currentRows, window.bounds,
                    capture.token.generation, observedAt, window.id, overlayFilterScope(settings), positionInvalidatedAt, asyncFilter, overlayPositionRecheck.graceDeadlineAt())
            }
            sendReadOnlyProjection(projection, visible, settings, observedAt, capture.token.generation)
            startReadOnlyDirection(projection, settings)
            directFareCycle.onProjection(false)
            timing(capture, "commit_visual_rows", observedAt, visible.size)
            return
        }
        if (canAct) {
            if (!previewActionGate.admit(observedAt)) {
                captureCycle.requestAnother(android.os.SystemClock.elapsedRealtime())
                return
            }
            previewDedup.clear()
            consecutiveStaleCaptures = CaptureCadence.afterCommit(consecutiveStaleCaptures, rides.isNotEmpty(), confirmedEmpty)
            visualAdmission.clear()
            previewPublishedWindow=window
            previewPublishedFilter=overlayFilterScope(currentSettings)
        }
        recentActionable = canAct
        recentFareActionable = canAct
        recentFareProofKeys = null
        recentVisualPositions = positions
        scanStartedAt = observedAt
        lastCommittedGeneration = capture.token.generation
        val started = android.os.SystemClock.elapsedRealtime()
        val projected = processInDriverRides(rides, isOcrSource, capturedWindow = capture.window?.bounds,
            confirmedEmpty = actualEmpty, captureWindowIdentity = capture.window, captureViewportEpoch = observedEpoch)
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        // A pending direction or region payload is not a definitive projection
        // of eligible offers. Normal value rejection continues while it is pending.
        directFareCycle.onProjection(canAct && (confirmedEmpty || projected && canPublishProvisional(settings)))
        timing(capture, "commit", started, rides.size)
        // Border lifetime is owned by the individual marker ledger. An old
        // visual-only timer must never erase a newer independently proven border.
    }

    private fun finishScan(capture: CaptureOptions) {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        if (!captureCycle.isCurrent(capture.token)) return
        val pending = captureCycle.finish(capture.token)
        isTaskPending = false
        // A geocoder result that arrived during OCR can now be applied to the
        // freshly committed identical list (the delivery revalidates its token/keys).
        flushDirectionProgress()
        if (!destroyed && (pending != null || pendingSelection != null))
            queueLatestRead(pending ?: android.os.SystemClock.elapsedRealtime())
    }

    private fun isRidePackage(pkg: String): Boolean =
        pkg.contains("indrive", true) || pkg.contains("rubus", true) || pkg.contains("sinet", true) || pkg.contains("ubercab", true)

    private fun isExactInDrivePackage(pkg: String): Boolean = pkg.lowercase(Locale.ROOT) in setOf(
        "sinet.startup.indriver", "com.indriver.android", "com.indrive.driver", "com.indriver"
    )

    private fun findRideWindowBounds(
        inDriveOnly: Boolean = pendingSelection != null, exactInDrive: Boolean = false
    ): android.graphics.Rect? = findRideWindow(inDriveOnly, exactInDrive)?.bounds

    private fun findRideWindow(
        inDriveOnly: Boolean = pendingSelection != null, exactInDrive: Boolean = false
    ): RegionWindow? {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        fun matches(pkg: String) = if (exactInDrive) isExactInDrivePackage(pkg)
            else isRidePackage(pkg) && (!inDriveOnly || !pkg.contains("ubercab", true))
        return try {
            val visible = windows.orEmpty()
            val applications = visible.mapNotNull { window ->
                if (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION)
                    return@mapNotNull null
                val root = window.root ?: return@mapNotNull null
                try {
                    if (matches(root.packageName?.toString().orEmpty())) {
                        val bounds = Rect().also { window.getBoundsInScreen(it) }
                        RegionWindow(window.id, root.packageName.toString(), bounds).takeUnless { it.bounds.isEmpty }
                    } else null
                } finally { root.recycle() }
            }
            val application=applications.singleOrNull()
            if (application != null) application
            // Do not replace a missing application pane with a toast or system
            // window from the same package. Only a proven application root may
            // be used on platforms that omit the interactive windows list.
            else if (visible.isNotEmpty()) null
            else rootInActiveWindow?.let { root ->
                try {
                    val rootWindow = root.window
                    val isApplication = try {
                        rootWindow?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
                    } finally { rootWindow?.recycle() }
                    if (isApplication && matches(root.packageName?.toString().orEmpty())) {
                        val bounds = Rect().also { root.getBoundsInScreen(it) }
                        RegionWindow(root.windowId, root.packageName.toString(), bounds).takeUnless { it.bounds.isEmpty }
                    } else null
                } finally { root.recycle() }
            }
        } catch (_: Exception) { null }
    }

    /** Inventory miss is only loss of physical/action evidence. An actual
     * roster reset requires two complete, distinct inventory samples proving
     * the inDrive application is absent. Unknown roots cannot prove exit. */
    private fun checkVisualScope() {
        val before=visualProjectionWindow ?: return
        val oldSession=rosterSessionToken()
        val inventory=runCatching {
            val apps=windows.orEmpty().filter { it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            val names=apps.map{window->window.root?.let { root ->
                try { root.packageName?.toString() } finally {root.recycle()}
            }}
            val matches=names.count{it!=null && (it==before.packageName || isExactInDrivePackage(it))}
            // Empty/missing window lists and transient fullscreen/system
            // dialogs are not proof of app exit. Require a different known
            // application actually occupying the old split pane.
            val replacement=CapturePreviewWatch.visible && apps.zip(names).any{(w,name)->
                val b=Rect().also(w::getBoundsInScreen)
                val overlapWidth=(minOf(b.right,before.bounds.right)-maxOf(b.left,before.bounds.left)).coerceAtLeast(0)
                val overlapHeight=(minOf(b.bottom,before.bounds.bottom)-maxOf(b.top,before.bounds.top)).coerceAtLeast(0)
                name!=null && name!=packageName && name !in setOf("android","com.android.systemui") &&
                    b.width()>0 && b.height()>0 &&
                    overlapWidth*4L>=maxOf(b.width(),before.bounds.width())*3L &&
                    overlapHeight*4L>=maxOf(b.height(),before.bounds.height())*3L
            }
            val app=when {
                matches>0 -> LogicalListSession.Inventory.PRESENT
                replacement && names.all{it!=null} -> LogicalListSession.Inventory.ABSENT
                else -> LogicalListSession.Inventory.UNKNOWN
            }
            val beforePresent=if(apps.isEmpty()) null else matches<=1 &&
                apps.any{it.id==before.id && Rect().also(it::getBoundsInScreen)==before.bounds}
            app to beforePresent
        }.getOrDefault(LogicalListSession.Inventory.UNKNOWN to null)
        val now=android.os.SystemClock.elapsedRealtime()
        val transition=logicalListSession.inspectInventory(inventory.first,inventory.second,CapturePreviewWatch.visible,now)
        applyListTransition(transition,now,oldSession)
    }

    private fun applyListTransition(transition:LogicalListSession.Transition,now:Long,
        oldSession:String=rosterSessionToken()) {
        if(transition==LogicalListSession.Transition.NONE) return
        val before=visualProjectionWindow ?: return
        val reset=transition==LogicalListSession.Transition.RESET
        AnalyzerDiagnostics.session.event(TraceStage.LOGICAL_SCOPE,if(reset)TraceReason.RESET else TraceReason.SUSPENDED)
        if(reset) {
            visualQueue.clear()
            visualProjection=null
            visualProjectionWindow=null
        } else {
            visualQueue.rebindPhysical(now)
            visualProjection=visualQueue.suspendedSnapshot()
        }
        stableViewportRows=emptyList()
        nodeVisualProofs.clear()
        previewDedup.clear()
        positionViewportEpoch++
        dismissViewportEpoch++
        regionScreenRevision++
        positionInvalidatedAt=now
        selectionInvalidatedAt=now
        lastPreviewObservedAt=now
        visualProjectionAt=now
        previewActionGate.invalidate(now)
        recentActionable=false
        recentFareActionable=false
        recentFareProofKeys=null
        recentVisualPositions=false
        regionCapture=null
        invalidateDirectionWork()
        overlayPositionRecheck.cancel()
        scanHandler.removeCallbacks(overlayPositionDeadline)
        com.uberanalyzer.overlay.RideBorderOverlay.clear(if(reset)TraceReason.RESET else TraceReason.SUSPENDED)
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply{
            setPackage(packageName)
            putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),before,oldSession)
            putExtra(if(reset) "capture_scope_reset" else "capture_membership_suspended",true)
            putExtra("capture_at",now)
            putExtra("capture_generation",lastCommittedGeneration)
        })
    }

    private fun visibleAnalyzerAndRidePanes(): Boolean =
        CapturePreviewWatch.visible && findRideWindow(inDriveOnly = true, exactInDrive = true) != null

    /** Manual selection does not depend on Analyzer accessibility root visibility
     * or strictly disjoint window decor bounds. The Activity supplies its current
     * pane. Original app package, window ID, geometry and unobstructed point
     * are still independently proven before a gesture. */
    private fun findSelectionWindow(request: SelectionRequest? = pendingSelection,
        diagnose: Boolean = false): RegionWindow? = runCatching {
        val active = request ?: return null
        val pane = active.analyzerPane()
        if (pane == null || pane != active.initialPane) {
            if (diagnose) Log.d("AnalyzerSelection", "window_rejected reason=analyzer_pane_changed")
            return null
        }
        val visible = windows.orEmpty()
        var missingRoots = 0
        var ownRoots = 0
        val originals = visible.mapNotNull { window ->
            if (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
            val root = window.root
            if (root == null) { missingRoots++; return@mapNotNull null }
            try {
                val name = root.packageName?.toString() ?: return@mapNotNull null
                if (name == packageName) ownRoots++
                if (!isExactInDrivePackage(name)) return@mapNotNull null
                val bounds = Rect().also(window::getBoundsInScreen)
                RegionWindow(window.id, name, bounds).takeUnless { bounds.isEmpty }
            } finally { root.recycle() }
        }
        val selected = RideOpenEvidence.selectPane(pane, originals.map {
            RideOpenEvidence.Pane(it.id, RideOpenEvidence.Window(it.bounds.left, it.bounds.top,
                it.bounds.right, it.bounds.bottom))
        })
        if (diagnose) Log.d("AnalyzerSelection",
            "windows=${visible.size} missingAppRoots=$missingRoots analyzerRoots=$ownRoots originalCandidates=${originals.size} " +
                "analyzerBounds=$pane originalBounds=${originals.map { it.bounds }} reason=" + when {
                    originals.isEmpty() -> "no_exact_original_root"
                    originals.size != 1 -> "ambiguous_original_windows"
                    selected == null -> "invalid_split_geometry"
                    else -> "accepted"
                })
        originals.singleOrNull { it.id == selected?.id }
    }.getOrNull()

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

    private fun readPositionedAccessibilityLines(window: RegionWindow,
        collections:MutableList<RideVisualQueue.CollectionEvidence>?=null,hints:NativeListHints?=null): List<MlKitScreenOcrEngine.OcrLine> {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        val lines = mutableListOf<MlKitScreenOcrEngine.OcrLine>()
        val tree=if(isExactInDrivePackage(window.packageName) && CapturePreviewWatch.visible) AnalyzerDiagnostics.session.beginTree() else null
        fun readRoot(root: AccessibilityNodeInfo) {
            try {
                if (root.packageName?.toString() == window.packageName && root.windowId == window.id)
                    collectPositionedText(root, lines, collections,hints,diagnosticTree=tree,diagnosticWindow=window.bounds)
            } finally { root.recycle() }
        }
        return try {
            val target = windows?.firstOrNull { it.id == window.id && Rect().also(it::getBoundsInScreen) == window.bounds }
            target?.root?.let(::readRoot)
            if (lines.isEmpty()) rootInActiveWindow?.let(::readRoot)
            lines.filter { it.boundingBox?.let(window.bounds::contains) == true }
                .distinctBy { it.text to it.boundingBox }
                .map { it.copy(boundingBox = it.boundingBox?.let(::Rect)) }
        } catch (e: Exception) {
            Log.w("UberAccessibility", "Leitura dos elementos da tela falhou (${e.javaClass.simpleName}).")
            emptyList()
        } finally {
            tree?.let{AnalyzerDiagnostics.session.finishTree(it,lastCommittedGeneration,regionScreenRevision)}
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
        confirmedEmpty: Boolean = false,
        captureWindowIdentity: RegionWindow? = null,
        captureViewportEpoch: Long = -1L,
        visualDirectionOnly: Boolean = false
    ): Boolean {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        if (gesturePending || (directionFilterAlreadyChecked && recentRides !== rides)) return false
        if (!directionFilterAlreadyChecked && !visualDirectionOnly) {
            recentRides = rides
            recentWindow = capturedWindow?.let { android.graphics.Rect(it) }
            recentPhysicalWindow = captureWindowIdentity
            recentViewportEpoch = captureViewportEpoch
            capturedAt = scanStartedAt
            regionCapture = regionScan?.takeIf { recentActionable && it.captureAt == capturedAt && it.window.bounds == capturedWindow &&
                it.session === RegionDismissSession.active && it.screenRevision == regionScreenRevision && rides.isNotEmpty() &&
                it.window == findRegionWindow() }?.let { RegionCapture(it, rides) }
            if ((recentActionable || recentFareActionable) && captureWindowIdentity != null &&
                captureViewportEpoch == dismissViewportEpoch &&
                RideSelection.isFresh(capturedAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt))
                observeDismissEvidence(captureWindowIdentity, rides)
            if (gesturePending || recentRides !== rides) return false
        }
        if (rides.isEmpty()) {
            if (confirmedEmpty) {
                invalidateDirectionWork()
                destinationMemory.update(emptyList(), System.currentTimeMillis())
                if (recentActionable && captureWindowIdentity != null && RideSelection.isFresh(capturedAt,
                        android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt))
                    offerDismissProgress.confirmEmptyForWindow(captureWindowIdentity)
                sendEmptyProjection(listEmpty=true)
            }
            // Failed/partial reads must not be interpreted as a new empty list.
            return false
        }
        if (!directionFilterAlreadyChecked) {
            Log.d("AnalyzerTiming", "capture_ms=${android.os.SystemClock.elapsedRealtime() - capturedAt} offers=${rides.size}")
        }

        val now = System.currentTimeMillis()
        
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val directionFilterEnabled = settings.getDestinationDirectionFilterEnabled()
        val autoHide = settings.getAutoHideEnabled()
        val maxRoutes = settings.getMaxRoutes()
        // The early read and definitive projection share this original-badge rule.
        fun eligibleFor(snapshot: List<InDriverRide>, current: com.uberanalyzer.settings.SettingsManager) =
            CapturePreviewPolicy.valueEligible(snapshot, current.getAutoHideEnabled(), current.getMinKmValue().toDouble(),
                current.getProtectHighProfitEnabled(), current.getProtectHighProfitRate().toDouble())
        val valueEligible = if (visualDirectionOnly) rides else eligibleFor(rides, settings)
        fun availableValueDismiss(current: com.uberanalyzer.settings.SettingsManager, snapshot: List<InDriverRide>): InDriverRide? =
            FareDismissEvidence.verifiedRows(snapshot).firstOrNull { ride ->
                isFareKeyAdmitted(ride) && FareDismissEvidence.canDismiss(ride, current.getMinKmValue().toDouble(),
                    current.getProtectHighProfitEnabled(), current.getProtectHighProfitRate().toDouble()) &&
                    canAttemptDismiss(ride)
            }
        fun scheduleValueDismiss() {
            if (!recentFareActionable || !autoHide || pendingSelection != null || gesturePending || android.os.SystemClock.elapsedRealtime() < nextScanAfter) return
            val candidate = availableValueDismiss(settings, rides) ?: return
            if (capturedWindow == null) return
            val intended = FareDismissEvidence.identity(candidate)
            val intendedDirectionTarget = settings.getSelectedDestinationFilterAddress()
            scanHandler.post {
                val currentSettings = com.uberanalyzer.settings.SettingsManager(this)
                if (!destroyed && recentFareActionable && pendingSelection == null && currentSettings.getAutoHideEnabled() &&
                    currentSettings.getDestinationDirectionFilterEnabled() == directionFilterEnabled &&
                    (!directionFilterEnabled || currentSettings.getSelectedDestinationFilterAddress() == intendedDirectionTarget)) {
                    // Identity, not a saved index, follows the offer through a fresh reorder.
                    val target = FareDismissEvidence.findRejected(intended, recentRides,
                        currentSettings.getMinKmValue().toDouble(), currentSettings.getProtectHighProfitEnabled(),
                        currentSettings.getProtectHighProfitRate().toDouble())
                    if (target != null && isFareKeyAdmitted(target) && canAttemptDismiss(target))
                        target.screenListIndex?.let { performSwipeHideItem(it, automatic = true) }
                }
            }
        }
        if (valueEligible.isEmpty()) {
            if (!directionFilterAlreadyChecked) invalidateDirectionWork()
            if (!recentActionable) {
                if (recentVisualPositions) retainOverlayForCurrentProof(rides, recentPhysicalWindow, capturedAt,
                    lastCommittedGeneration, settings)
                sendVisualEmptyProjection()
                scheduleValueDismiss()
                return true
            }
            destinationMemory.update(emptyList(), now)
            lastProcessedTime = now
            sendEmptyProjection()
            // All captured positions failed value filtering: there are no
            // survivors waiting on a direction/region projection in this batch.
            directFareCycle.onProjection(true)
            scheduleValueDismiss()
            return true
        }
        if (visualDirectionOnly && !directionFilterEnabled) return false
        if (!directionFilterEnabled && !directionFilterAlreadyChecked) invalidateDirectionWork()
        if (directionFilterEnabled && !directionFilterAlreadyChecked && pendingSelection == null && !gesturePending) {
            val targetAddress = settings.getSelectedDestinationFilterAddress()
            // Preserve only the previously proved, currently matching original
            // highlights while direction checks run independently.
            if (!visualDirectionOnly && recentVisualPositions) retainOverlayForCurrentProof(rides, recentPhysicalWindow, capturedAt,
                lastCommittedGeneration, settings)
            // Remove departed/rejected offers immediately; never introduce unverified direction offers.
            if (!visualDirectionOnly) {
                sendPendingDirectionProjection(valueEligible, targetAddress)
                scheduleValueDismiss()
            }
            fun keys(list: List<InDriverRide>) = list.map {
                RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price)
            }
            val workKey = DirectionWorkKey(targetAddress, keys(rides), keys(valueEligible), overlayFilterScope(settings))
            if (!destinationFilterCheckPending || directionWorkKey != workKey) {
                // A new/reordered queue must not wait for a slow, departed offer's
                // deadline. Completed address lookups remain in the shared cache.
                invalidateDirectionWork()
                destinationFilterCheckPending = true
                directionWorkKey = workKey
                directionWorkWindow = if (visualDirectionOnly) visualProjectionWindow else recentPhysicalWindow
                val expectedWorkWindow = directionWorkWindow
                val workToken = directionWorkToken
                val snapshot = rides
                val candidateSnapshot = valueEligible
                val batchCaptureAt = capturedAt
                fun applyProof(check: DestinationDirectionCheck, final: Boolean) {
                    if (destroyed || directionWorkToken != workToken) return
                    if (final) {
                        destinationFilterCheckPending = false
                        directionWork = null
                        directionWorkKey = null
                        directionWorkWindow = null
                    }
                    val currentSettings = com.uberanalyzer.settings.SettingsManager(this)
                    val rawLatest = recentRides
                    val latestWindow = recentWindow
                    val now = android.os.SystemClock.elapsedRealtime()
                    val actualProof = !visualDirectionOnly && recentActionable && CapturePreviewWatch.visible &&
                        expectedWorkWindow!=null && logicalListSession.isPhysicalCurrent(expectedWorkWindow) && overlayFilterScope(currentSettings)==workKey.filterScope && expectedWorkWindow==recentPhysicalWindow && pendingSelection == null && !gesturePending && !isTaskPending &&
                        latestWindow != null && capturedAt >= batchCaptureAt && previewActionGate.canUseProof(capturedAt) &&
                        capturedAt >= latestNodePreviewAt && keys(rawLatest) == keys(snapshot) &&
                        RideSelection.isFresh(capturedAt, now, selectionInvalidatedAt)
                    val visualProof = pendingSelection == null && !gesturePending && expectedWorkWindow != null &&
                        visualDirectionMatches(workKey, expectedWorkWindow, currentSettings, now)
                    // A partial capture can revoke action authorization without
                    // revoking the address/direction proof of unchanged identities.
                    if (!actualProof && !visualProof) {
                        if (final) requestImmediateInDriverScan()
                        return
                    }
                    val latest = if (actualProof) rawLatest else liveVisualRows(now)
                    if (!currentSettings.getDestinationDirectionFilterEnabled()) {
                        if (final && actualProof) processInDriverRides(rawLatest, isOcrSource, latestWindow, directionFilterAlreadyChecked = true)
                        return
                    }
                    if (currentSettings.getSelectedDestinationFilterAddress() != targetAddress) {
                        if (final) requestImmediateInDriverScan()
                        return
                    }

                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    val location = DirectionLocation.current(this, nowMs)
                    val visibleIds = mutableSetOf<String>()
                    val evaluated = mutableListOf<InDriverRide>()
                    var dismissedIndex: Int? = null
                    check.candidates.forEach { entry ->
                        val identity = RideSelection.Identity(entry.ride.pickupAddress, entry.ride.dropoffAddress, entry.ride.price)
                        val matched = RideSelection.findUnique(identity, keys(latest)) ?: return@forEach
                        val ride = latest[matched]
                        val verdict = DirectionFilterPolicy.evaluate(location, check.target, entry.pickup, entry.dropoff, nowMs)
                        // UNKNOWN (temporarily missing GPS/lookups or margin)
                        // is not negative proof about an earlier verified ride.
                        if (DirectionFilterPolicy.definitive(verdict)) evaluated.add(ride)
                        if (verdict == DirectionVerdict.TOWARD) visibleIds.add(ride.id)
                        val protected = currentSettings.getProtectHighProfitEnabled() &&
                            ride.earningsPerKm.isFinite() &&
                            ride.earningsPerKm >= currentSettings.getProtectHighProfitRate()
                        val index = ride.screenListIndex
                        // Partial lookups drive only the visible map. They must
                        // not trigger an automatic gesture or complete the fare cycle.
                        if (final && actualProof && dismissedIndex == null && index != null && index in 0..2 &&
                            isGestureReady(ride) && canAttemptDismiss(ride) && DirectionFilterPolicy.canDismiss(verdict, protected)) dismissedIndex = index
                    }
                    val unresolved=DirectionFilterPolicy.hasUnresolved(
                        candidateSnapshot.mapNotNull{RideVisualQueue.key(it)}.filter{it in normalizedDirectionKeys(latest)},
                        evaluated.mapNotNull{RideVisualQueue.key(it)})
                    if (!final || !actualProof || unresolved) {
                        // Prior verified survivors not yet evaluated remain in
                        // their slots; a completed negative result is explicit.
                        val eligible = eligibleFor(latest, currentSettings).filter { it.id in visibleIds }
                            .take(minOf(currentSettings.getMaxRoutes(), 3))
                        sendDirectionProgressProjection(eligible, targetAddress, check.target, evaluated,
                            final = final && !unresolved, readOnly = !actualProof)
                        if (final && !actualProof) requestImmediateInDriverScan()
                        return
                    }
                    if (!DirectionFilterPolicy.usable(location, nowMs)) {
                        sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s). Filtro aguardando GPS preciso.")
                    } else if (check.target == null) {
                        sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s). O endereço-alvo do filtro não foi localizado.")
                    } else if (visibleIds.isEmpty()) {
                        sendDebugLog("Leitor: ${snapshot.size} oferta(s) detectada(s), nenhuma confirmada na direção do alvo.")
                    }
                    dismissedIndex?.let { index ->
                        if (performSwipeHideItem(index, automatic = true, addressFilter = true)) {
                            sendDebugLog("📍 Gesto de dispensa enviado para oferta que afasta do alvo.")
                        }
                    }
                    val projected = processInDriverRides(
                        latest, isOcrSource, latestWindow, directionFilterAlreadyChecked = true,
                        directionFilterVerified = true, directionEligibleIds = visibleIds,
                        directionTargetKey = targetAddress, directionTarget = check.target
                    )
                    directFareCycle.onProjection(projected && recentActionable && !RegionDismissSession.needsVisualScan &&
                        RegionDismissSession.active == null)
                }
                fun publish(check: DestinationDirectionCheck, final: Boolean) {
                    scanHandler.post {
                        if (destroyed || directionWorkToken != workToken) return@post
                        directionProgressDelivery.offer(workToken, { applyProof(check, final) }, final)
                        flushDirectionProgress()
                    }
                }
                directionWork = destinationFilterExecutor.submit {
                    val started = android.os.SystemClock.elapsedRealtime()
                    try {
                        val check = resolveDirectionCandidates(candidateSnapshot, targetAddress) { publish(it, final = false) }
                        Log.d("AnalyzerTiming", "direction_ms=${android.os.SystemClock.elapsedRealtime() - started} offers=${snapshot.size}")
                        publish(check, final = true)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } catch (e: Exception) {
                        publish(DestinationDirectionCheck(null, emptyList()), final = true)
                    }
                }
            }
            return true
        }

        if (visualDirectionOnly) return false
        val visibleRouteLimit = if (directionFilterEnabled) minOf(maxRoutes, 3) else maxRoutes
        val visibleRides = valueEligible.filter { !directionFilterEnabled || it.id in directionEligibleIds }
        val detectedRides = if (recentActionable) destinationMemory.update(visibleRides, now) else visibleRides
        val capturedRides = detectedRides.take(visibleRouteLimit)
        // Region projects after geometry verification. Other displays keep the original limit.
        val mapRides = if (RegionDismissSession.needsVisualScan) detectedRides else capturedRides
        if (RegionDismissSession.needsVisualScan) {
            if (recentVisualPositions) retainOverlayForCurrentProof(rides, recentPhysicalWindow, capturedAt,
                lastCommittedGeneration, settings)
        } else if (recentVisualPositions) {
            if (!recentActionable && capturedRides.isEmpty()) {
                retainOverlayForCurrentProof(rides, recentPhysicalWindow, capturedAt, lastCommittedGeneration, settings)
            } else {
                val window = recentPhysicalWindow
                if (window != null) {
                    overlayPositionRecheck.proof(capturedAt)
                    com.uberanalyzer.overlay.RideBorderOverlay.show(this, capturedRides,
                        capturedWindow, lastCommittedGeneration, capturedAt, window.id, overlayFilterScope(settings))
                }
            }
        }
        // A read without position evidence is not a verified removal. Existing
        // markers expire individually unless fresh proof renews them.

        // Projection is immediate, gestures remain sequential and require a fresh original row.
        scheduleValueDismiss()
        if (recentActionable) lastProcessedTime = now
        Log.d("AnalyzerTiming", "decision_ms=${android.os.SystemClock.elapsedRealtime() - capturedAt} detected=${rides.size} visible=${mapRides.size}")
        if (capturedRides.isEmpty()) {
            if (!recentActionable) {
                sendVisualEmptyProjection()
                return true
            }
            if (!directionFilterEnabled || directionFilterVerified) {
                sendEmptyProjection(directionFilterVerified, directionTargetKey, directionTarget)
            }
            return true
        }
        if (capturedRides.isNotEmpty()) {

            val sourceName = if (isOcrSource) "ML Kit OCR (Pixels)" else "Acessibilidade (Nós)"
            sendDebugLog("📥 Capturadas ${capturedRides.size} corridas via $sourceName na Lista inDrive!")

            // CHECK HIGH PROFIT ALERT THRESHOLD AND SOUND BEEP ALARM
            val highProfitKmThreshold = settings.getHighProfitAlertKm().toDouble()
            val hasHighProfitRide = capturedRides.any { ride ->
                val eKm = if (ride.earningsPerKm > 0) ride.earningsPerKm else (if (ride.totalDistanceKm > 0) ride.price / ride.totalDistanceKm else 0.0)
                eKm >= highProfitKmThreshold && eKm > 0.0
            }
            if (recentActionable && hasHighProfitRide) {
                sendDebugLog("🔔 Corrida de Alta Lucratividade Detectada (>= R$ ${String.format(java.util.Locale.US, "%.2f", highProfitKmThreshold)}/km)! Disparando bip sonoro...")
                com.uberanalyzer.audio.SoundManager(this).playHighProfitAlert()
            }
            
            // BROADCAST ROUTE DIRECTLY TO SIDE-BY-SIDE MAP ACTIVITY & OVERLAY
            val bestRide = capturedRides.maxByOrNull { it.earningsPerKm } ?: capturedRides[0]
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
                putExtra("rides_json", freshVisualJson(mapRides, capturedAt))
                putVisualScope(settings,recentPhysicalWindow)
                putExtra("region_capture_at", regionCapture?.scan?.captureAt ?: 0L)
                putExtra("capture_at", capturedAt)
                putExtra("capture_visual_only", !recentActionable)
            putExtra("capture_generation", lastCommittedGeneration)
                putExtra("direction_filter_verified", directionFilterEnabled && directionFilterVerified)
                if (directionFilterEnabled && directionFilterVerified) {
                    putExtra("direction_filter_address", directionTargetKey)
                    directionTarget?.let {
                        putExtra("direction_target_latitude", it.latitude)
                        putExtra("direction_target_longitude", it.longitude)
                    }
                }
            }
            sendBroadcast(intent)

            if (!recentActionable) return true
            // Snapshot once; database work is never on the capture or UI thread.
            val wallTime = System.currentTimeMillis()
            val entries = capturedRides.map { ride ->
                val rideData = com.uberanalyzer.model.RideData(
                    price = ride.price,
                    distanceKm = ride.totalDistanceKm,
                    timeMin = ride.estimatedTimeMin,
                    category = com.uberanalyzer.model.RideCategory.INDRIVER_CITY,
                    raw = ride.rawText,
                    pickupAddress = ride.pickupAddress,
                    dropoffAddress = ride.dropoffAddress
                )
                com.uberanalyzer.db.RideHistoryManager.HistoryEntry(rideData, ride.score,
                    com.uberanalyzer.model.ScoreRating.fromScore(ride.score).name, wallTime)
            }
            val signature = entries.map { Triple(it.ride, it.score, it.rating) }
            if (!historyWriter.submit(HistoryBatch(lastCommittedGeneration, lastCommittedGeneration, entries, signature))) {
                HistoryDiagnostics.queueFull(entries.size)
                Log.w("AnalyzerTiming", "gen=$lastCommittedGeneration phase=history_queue_full count=${entries.size}")
                sendDebugLog("Histórico ocupado: uma leitura não pôde ser registrada.")
            }

            return true
        }
        return false
    }

    private fun farePruneScope(settings: com.uberanalyzer.settings.SettingsManager,window: RegionWindow) =
        FareProjectionPrune.Scope(overlayFilterScope(settings),"${window.id}:${window.bounds.flattenToString()}")

    private fun sendFarePruneProjection(generation: Long, observedAt: Long, rejected: List<InDriverRide>,
        scope: FareProjectionPrune.Scope) {
        val payload = org.json.JSONArray()
        rejected.forEach { ride ->
            val rate = FareDismissEvidence.knownRate(ride) ?: return@forEach
            payload.put(org.json.JSONObject().apply {
                put("pickup", ride.pickupAddress)
                put("dropoff", ride.dropoffAddress)
                put("price", ride.price)
                put("rate", rate)
            })
        }
        if (payload.length() == 0) return
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putExtra("capture_list_session",rosterSessionToken())
            putExtra("capture_presence_scope",scope.filterKey)
            putExtra("capture_window_scope",scope.windowKey)
            putExtra("fare_prune_only", true)
            putExtra("fare_rejected_json", payload.toString())
            putExtra("capture_at", observedAt)
            putExtra("capture_generation", generation)
        })
    }

    private fun sendPendingDirectionProjection(rides: List<InDriverRide>, targetKey: String) {
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),recentPhysicalWindow)
            putExtra("rides_json", freshVisualJson(rides, capturedAt))
            putExtra("capture_at", capturedAt)
            putExtra("capture_generation", lastCommittedGeneration)
            putExtra("direction_pending", true)
            putExtra("direction_filter_address", targetKey)
        })
    }

    private fun sendDirectionProgressProjection(rides: List<InDriverRide>, targetKey: String, target: DirectionPoint?,
        evaluated: List<InDriverRide>, final: Boolean, readOnly: Boolean) {
        val at=if (readOnly) visualProjectionAt else capturedAt
        val generation=if (readOnly) visualProjectionGeneration else lastCommittedGeneration
        val json=if (readOnly) {
            val projection=visualProjection ?: return
            visualProjectionJson(projection,rides,at)
        } else freshVisualJson(rides,at)
        val proofs=org.json.JSONArray()
        evaluated.forEach { ride ->
            proofs.put(org.json.JSONObject().put("pickup",ride.pickupAddress)
                .put("dropoff",ride.dropoffAddress).put("price",ride.price))
        }
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),if(readOnly) visualProjectionWindow else recentPhysicalWindow)
            putExtra("rides_json", json)
            putExtra("capture_at", at)
            putExtra("capture_generation", generation)
            putExtra("capture_preview", readOnly)
            putExtra("capture_visual_reconciled", readOnly)
            putExtra("direction_filter_verified", true)
            // A visual-only final result may cover only the still-current
            // subset of an earlier worker. Do not erase unrelated candidates.
            putExtra("direction_partial", !final || readOnly)
            putExtra("direction_evaluated_json", proofs.toString())
            putExtra("direction_filter_address", targetKey)
            target?.let {
                putExtra("direction_target_latitude", it.latitude)
                putExtra("direction_target_longitude", it.longitude)
            }
        })
    }

    private fun sendVisualEmptyProjection() {
        if(CapturePreviewWatch.visible) AnalyzerDiagnostics.session.event(TraceStage.BROADCAST,TraceReason.VISUAL_EMPTY)
        // A provisional empty projection does not prove the original price rows vanished.
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),recentPhysicalWindow)
            putExtra("rides_json", "[]")
            putExtra("capture_visual_only", true)
            putExtra("capture_at", capturedAt)
            putExtra("capture_generation", lastCommittedGeneration)
        })
    }

    private fun sendEmptyProjection(directionVerified: Boolean = false, targetKey: String? = null, target: DirectionPoint? = null,
        listEmpty:Boolean=false) {
        if(CapturePreviewWatch.visible && visualProjectionWindow?.let{isExactInDrivePackage(it.packageName)}==true)
            AnalyzerDiagnostics.session.event(TraceStage.BROADCAST,if(listEmpty)TraceReason.CONFIRMED_EMPTY else TraceReason.FILTER_EMPTY)
        com.uberanalyzer.overlay.RideBorderOverlay.clear(if(listEmpty)TraceReason.CONFIRMED_EMPTY else TraceReason.FILTER_EMPTY)
        sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
            setPackage(packageName)
            putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),recentPhysicalWindow)
            putExtra("rides_json", "[]")
            if(listEmpty) putExtra("capture_empty_confirmed", true)
            else putExtra("capture_filter_empty",true)
            putExtra("capture_at", capturedAt)
            putExtra("capture_generation", lastCommittedGeneration)
            putExtra("direction_filter_verified", directionVerified)
            if (directionVerified) {
                putExtra("direction_filter_address", targetKey)
                target?.let {
                    putExtra("direction_target_latitude", it.latitude)
                    putExtra("direction_target_longitude", it.longitude)
                }
            }
        })
    }

    private data class DirectionCandidate(
        val ride: com.uberanalyzer.model.InDriverRide, val pickup: DirectionPoint?, val dropoff: DirectionPoint?
    )
    private data class DestinationDirectionCheck(val target: DirectionPoint?, val candidates: List<DirectionCandidate>)

    private fun resolveDirectionCandidates(
        rides: List<com.uberanalyzer.model.InDriverRide>, targetKey: String,
        onProgress: (DestinationDirectionCheck) -> Unit
    ): DestinationDirectionCheck {
        val pin = DirectionFilterPolicy.pointFromKey(targetKey)
        val visible = rides.take(3)
        val endpoints = visible.flatMap { listOf(it.pickupAddress to false, it.dropoffAddress to false) }
        val keys = if (pin == null) listOf(targetKey to true) + endpoints else endpoints
        var reported = emptyList<DirectionCandidate>()
        fun snapshot(coordinates: Map<Pair<String, Boolean>, DirectionPoint?>): DestinationDirectionCheck {
            val target = pin ?: coordinates[targetKey to true]
            if (target == null) return DestinationDirectionCheck(null, emptyList())
            return DestinationDirectionCheck(target, visible.mapNotNull { ride ->
                val pickup = ride.pickupAddress to false
                val dropoff = ride.dropoffAddress to false
                if (!coordinates.containsKey(pickup) || !coordinates.containsKey(dropoff)) null
                else DirectionCandidate(ride, coordinates[pickup], coordinates[dropoff])
            })
        }
        val cached = mutableMapOf<Pair<String, Boolean>, DirectionPoint?>()
        keys.distinct().forEach { key ->
            val query = validDirectionQuery(key.first, key.second)
            if (query == null) cached[key] = null
            else destinationCoordinateCache.get(query)?.let { entry ->
                cached[key] = entry.value?.let { DirectionPoint(it.first, it.second) }
            }
        }
        fun report(coordinates: Map<Pair<String, Boolean>, DirectionPoint?>) {
            val check = snapshot(coordinates)
            if (check.candidates != reported) {
                reported = check.candidates
                onProgress(check)
            }
        }
        report(cached)
        val coordinates = directionBatch.resolve(keys.filterNot(cached::containsKey), onProgress = { partial ->
            report(cached + partial)
        }) { (address, userSelected) ->
            resolveDirectionFilterCoordinates(address, userSelected)?.let { DirectionPoint(it.first, it.second) }
        }
        return snapshot(cached + coordinates)
    }

    private fun validDirectionQuery(address: String, userSelected: Boolean): String? {
        if (userSelected) {
            if (address.trim().length !in 3..180 || !address.any { it.isLetter() }) return null
        } else if (!RideParser.isRealAddress(address) || com.uberanalyzer.parser.RideAddressParser.isApproximate(address)) return null
        return cleanDirectionFilterAddress(address).takeIf { it.isNotBlank() }
    }

    private fun resolveDirectionFilterCoordinates(address: String, userSelected: Boolean = false): Pair<Double, Double>? {
        val query = validDirectionQuery(address, userSelected) ?: return null
        destinationCoordinateCache.get(query)?.let { return it.value }
        if (Thread.currentThread().isInterrupted) return null

        var resolved: Pair<Double, Double>? = null
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val result = Geocoder(this, Locale("pt", "BR")).getFromLocationName(query, 1)
                if (!result.isNullOrEmpty()) resolved = Pair(result[0].latitude, result[0].longitude)
            }
        } catch (e: Exception) {
            Log.w("UberAccessibility", "Geocoder do filtro indisponível (${e.javaClass.simpleName}).")
        }

        if (resolved == null && !Thread.currentThread().isInterrupted) synchronized(PublicGeocoderThrottle.lock) {
            destinationCoordinateCache.get(query)?.let { return it.value }
            if (Thread.currentThread().isInterrupted) return null
            var connection: HttpURLConnection? = null
            try {
                PublicGeocoderThrottle.awaitSlot()
                if (Thread.currentThread().isInterrupted) return null
                val encoded = URLEncoder.encode(query, "UTF-8")
                connection = (URL("https://nominatim.openstreetmap.org/search?format=json&q=$encoded&limit=1&countrycodes=br")
                    .openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "inDriveAnalyzer1.0 (Android)")
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                if (connection.responseCode == 200) {
                    val results = org.json.JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                    if (results.length() > 0) {
                        val item = results.getJSONObject(0)
                        resolved = Pair(item.getDouble("lat"), item.getDouble("lon"))
                    }
                }
                Unit
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            } catch (e: Exception) {
                Log.w("UberAccessibility", "Geocodificação pública do filtro indisponível.")
            } finally {
                connection?.disconnect()
            }
        }

        if (!Thread.currentThread().isInterrupted) destinationCoordinateCache.put(query, resolved)
        return resolved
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
        lines: MutableList<com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine>,
        collections: MutableList<RideVisualQueue.CollectionEvidence>?=null,
        hints:NativeListHints?=null,selectedClickableParent:Boolean=false,
        diagnosticTree:TraceTree?=null,diagnosticWindow:Rect?=null,parent:Int=-1,order:Int=0
    ) {
        if (!node.isVisibleToUser || node.packageName?.toString() == packageName) return
        val diagnosticIndex=if(diagnosticTree!=null && diagnosticWindow!=null && diagnosticTree.canAdd() &&
            isExactInDrivePackage(node.packageName?.toString().orEmpty())) runCatching {
                val bounds=Rect().also(node::getBoundsInScreen)
                val label=if(node.isPassword) "" else node.text?.toString() ?: node.contentDescription?.toString().orEmpty()
                val role=when {
                    node.collectionInfo!=null->NodeRole.COLLECTION
                    node.collectionItemInfo!=null->NodeRole.COLLECTION_ITEM
                    RideParser.directFareLabel(label)?.price!=null->NodeRole.FARE
                    label.contains("R$") && label.contains("/km",true)->NodeRole.RATE
                    com.uberanalyzer.parser.RideAddressParser.isAddress(label)->NodeRole.ADDRESS
                    com.uberanalyzer.parser.RideCardLayout.isCardEnd(label)->NodeRole.ACTION
                    node.isClickable->NodeRole.CONTROL
                    label.isNotBlank()->NodeRole.LABEL
                    node.childCount>0->NodeRole.CONTAINER
                    else->NodeRole.UNKNOWN
                }
                fun band(value:Int,start:Int,end:Int,horizontal:Boolean):NodeBand {
                    if(value !in start until end || end<=start)return NodeBand.OUTSIDE
                    return when((value-start).toLong()*3/(end-start)){
                        0L->if(horizontal)NodeBand.LEFT else NodeBand.TOP
                        1L->NodeBand.CENTER
                        else->if(horizontal)NodeBand.RIGHT else NodeBand.BOTTOM
                    }
                }
                val flags=(if(node.isClickable)1 else 0) or (if(node.isScrollable)2 else 0) or
                    (if(node.isEnabled)4 else 0) or (if(node.isSelected)8 else 0) or
                    (if(node.isFocusable)16 else 0) or (if(node.isPassword)32 else 0)
                diagnosticTree.node(parent,order,role,
                    band(bounds.centerX(),diagnosticWindow.left,diagnosticWindow.right,true),
                    band(bounds.centerY(),diagnosticWindow.top,diagnosticWindow.bottom,false),flags)
            }.getOrDefault(-1) else -1
        run {
            val text = node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            if (text != null) {
                if(hints!=null && (node.isSelected || selectedClickableParent) && RideOpenEvidence.isListTabLabel(text))
                    hints.selectedListTab=true
                val box = android.graphics.Rect()
                node.getBoundsInScreen(box)
                if (!box.isEmpty) lines.add(com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine(text, box))
            }
        }
        val collectionInfo=if(collections!=null) node.collectionInfo else null
        val collectionId=if(collectionInfo!=null) node.viewIdResourceName.orEmpty() else ""
        val listCandidate=collectionInfo!=null && collectionInfo.rowCount in 1..100 &&
            collectionInfo.columnCount==1 && !collectionInfo.isHierarchical && collectionId.isNotBlank()
        val items=mutableListOf<RideVisualQueue.CollectionEvidence.Item>()
        fun proofBox(n:AccessibilityNodeInfo):RideVisualQueue.CollectionEvidence.Box {
            val r=Rect().also(n::getBoundsInScreen)
            return RideVisualQueue.CollectionEvidence.Box(r.left,r.top,r.right,r.bottom)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                if(listCandidate && child.isVisibleToUser) child.collectionItemInfo?.let { item ->
                    items.add(RideVisualQueue.CollectionEvidence.Item(item.rowIndex,item.rowSpan,
                        item.columnIndex,item.columnSpan,proofBox(child)))
                }
                collectPositionedText(child, lines, collections,hints,node.isSelected && node.isClickable,
                    diagnosticTree.takeIf{diagnosticIndex>=0},diagnosticWindow,diagnosticIndex,i)
            } finally { child.recycle() }
        }
        if(listCandidate && collectionInfo!=null) {
            // Do not infer row count from the number of parser results/visible
            // child nodes. The actual native collection supplies total count,
            // direct child row indices, scroll capability and item bounds.
            val scroll=node.isScrollable || node.actionList.any { it.id in setOf(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) }
            if(node.childCount==items.size) collections?.add(RideVisualQueue.CollectionEvidence(
                collectionId,collectionInfo.rowCount,proofBox(node),items.toList(),scroll))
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

    @Synchronized
    private fun tryDismissRegion(
        session: RegionDismissSession.Active,
        captureAt: Long,
        evidence: List<RegionDismissSession.Endpoints>
    ) {
        val snapshot = regionCapture ?: return
        fun isCurrent(now: Long) =
            !destroyed && recentActionable && previewActionGate.canUseProof(capturedAt) &&
                !gesturePending && !isTaskPending && !destinationFilterCheckPending &&
                pendingSelection == null && !offerDismissProgress.awaitingProgress &&
                now >= nextScanAfter && RegionDismissSession.active === session &&
                snapshot.scan.session === session && snapshot.scan.captureAt == captureAt &&
                snapshot.scan.screenRevision == regionScreenRevision &&
                capturedAt == captureAt && snapshot.rides === recentRides && snapshot.scan.window.bounds == recentWindow && snapshot.scan.window == recentPhysicalWindow && recentViewportEpoch == dismissViewportEpoch &&
                RideSelection.isFresh(captureAt, now, selectionInvalidatedAt)
        if (!isCurrent(android.os.SystemClock.elapsedRealtime())) return
        val prefs = getSharedPreferences("region_filter", MODE_PRIVATE)
        fun geometryMatches() = prefs.getBoolean("enabled", false) &&
            prefs.getString("latitude", null)?.toDoubleOrNull() == session.geometry.center.latitude &&
            prefs.getString("longitude", null)?.toDoubleOrNull() == session.geometry.center.longitude &&
            prefs.getString("radius_km", null)?.toDoubleOrNull() == session.geometry.radiusKm
        if (!geometryMatches() || findRegionWindow() != snapshot.scan.window) return
        val rows = regionRows(snapshot)
        if (!snapshot.rides.all { ride -> ride.regionCaptureComplete } || rows.size != snapshot.rides.size ||
            rows.map { it.second }.distinct().size != rows.size ||
            rows.map { it.third.first } != rows.indices.toList() ||
            !rows.zipWithNext().all { (a, b) -> a.third.second < b.third.second }) return
        val identities = snapshot.rides.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
        val candidates = evidence.groupBy { regionKey(it.identity) }
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val window = snapshot.scan.window.bounds
        for ((ride, key, position) in rows) {
            if (!offerDismissProgress.canAttempt(key)) continue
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
            val fareHeight = (ride.screenPriceBottom ?: y) - (ride.screenPriceTop ?: y)
            offerDismissProgress.record(key, snapshot.scan.window, y, (fareHeight / 2).coerceIn(6, 24), captureAt, recentViewportEpoch)
            dispatchHideGesture(index, target, logGesture = false)
            return
        }
    }

    /**
     * Executes a left-to-right swipe gesture on a specific item (index 0, 1, or 2) in the inDrive list to hide/dismiss the trip
     */
    private fun isGestureReady(ride: InDriverRide): Boolean =
        ride.regionIdentityUnique && ride.regionCaptureComplete && ride.screenRowY != null &&
            RideCaptureRecovery.hasBothAddresses(ride)

    private fun canAttemptDismiss(ride: InDriverRide): Boolean {
        val key = regionKey(RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price)) ?: return false
        return offerDismissProgress.canAttempt(key)
    }

    @Synchronized
    fun performSwipeHideItem(itemIndex: Int = 0, automatic: Boolean = false, addressFilter: Boolean = false,
        directFreshFare: Boolean = false): Boolean {
        if (!previewActionGate.canUseProof(capturedAt)) return false
        val fareFilter = automatic && !addressFilter
        if (fareFilter) {
            if (!recentFareActionable) return false
        } else if (!recentActionable) return false
        // Every automatic filter shares one verified gesture ledger.
        if (automatic && offerDismissProgress.awaitingProgress) return false
        if (destroyed || pendingSelection != null || itemIndex < 0 || (automatic && itemIndex > (if (fareFilter) 3 else 2)) || gesturePending || android.os.SystemClock.elapsedRealtime() < nextScanAfter) return false
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        if (addressFilter && !settings.getDestinationDirectionFilterEnabled()) return false
        val physicalWindow = findRideWindow(inDriveOnly = true, exactInDrive = addressFilter) ?: return false
        if(!CapturePreviewWatch.visible || !logicalListSession.isPhysicalCurrent(physicalWindow)) return false
        val rideWindow = physicalWindow.bounds
        if (rideWindow != recentWindow || physicalWindow != recentPhysicalWindow || recentViewportEpoch != dismissViewportEpoch) return false
        if (!RideSelection.isFresh(capturedAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return false
        val ride = if (automatic) recentRides.singleOrNull { it.screenListIndex == itemIndex }
                   else recentRides.getOrNull(itemIndex)
        if (ride == null) return false
        if (fareFilter) {
            if (directFreshFare && (recentFareProofKeys == null || selectionInvalidatedAt > capturedAt ||
                    !isExactInDrivePackage(physicalWindow.packageName))) return false
            if (!directFreshFare && !recentActionable && !canPublishProvisional(settings)) return false
            if (!settings.getAutoHideEnabled() || !isFareKeyAdmitted(ride) || FareDismissEvidence.verifiedRows(recentRides).none { it === ride } ||
                !FareDismissEvidence.canDismiss(ride, settings.getMinKmValue().toDouble(),
                    settings.getProtectHighProfitEnabled(), settings.getProtectHighProfitRate().toDouble())) return false
        } else if (!isGestureReady(ride) || recentRides.any { !isGestureReady(it) }) return false
        val identities = recentRides.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
        val index = RideSelection.findUnique(
            RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price), identities
        ) ?: return false
        if (recentRides.getOrNull(index) !== ride) return false
        val target = SwipeTarget.plan(
            SwipeTarget.Window(rideWindow.left, rideWindow.top, rideWindow.right, rideWindow.bottom),
            ride.screenRowY, capturedAt, android.os.SystemClock.elapsedRealtime()
        ) ?: return false
        if (automatic && !addressFilter && !settings.getAutoHideEnabled()) return false
        if (automatic) {
            if (!canAttemptDismiss(ride)) return false
            val key = regionKey(RideSelection.Identity(ride.pickupAddress, ride.dropoffAddress, ride.price)) ?: return false
            val y = ride.screenRowY ?: return false
            val height = (ride.screenPriceBottom ?: y) - (ride.screenPriceTop ?: y)
            offerDismissProgress.record(key, physicalWindow, y, (height / 2).coerceIn(6,24), capturedAt,
                recentViewportEpoch, allowPartialPrefix = fareFilter)
        }
        return dispatchHideGesture(itemIndex, target)
    }

    internal fun showRegionProjection(capture: Long, identities: List<RideSelection.Identity>) {
        scanHandler.post {
            val snapshot = recentRides
            if (gesturePending || !previewActionGate.canUseProof(capture) || !RegionDismissSession.needsVisualScan ||
                !recentActionable || !recentVisualPositions || capturedAt != capture ||
                !RideSelection.isFresh(capture, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return@post
            val bounds = recentWindow ?: return@post
            if (findRideWindowBounds(inDriveOnly = true) != bounds) return@post
            val keys = snapshot.map { RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price) }
            val selected = identities.mapNotNull { RideSelection.findUnique(it, keys)?.let(snapshot::get) }
            if (selected.size == identities.size && selected.distinct().size == selected.size) {
                val window = recentPhysicalWindow ?: return@post
                val settings = com.uberanalyzer.settings.SettingsManager(this)
                overlayPositionRecheck.proof(capturedAt)
                com.uberanalyzer.overlay.RideBorderOverlay.show(this, selected, bounds, lastCommittedGeneration,
                    capturedAt, window.id, overlayFilterScope(settings))
            } else {
                // A missing region identity cannot clear all unrelated proven
                // positions. Revalidate only current identities without inventing rank.
                val window=recentPhysicalWindow ?: return@post
                val settings=com.uberanalyzer.settings.SettingsManager(this)
                retainOverlayForCurrentProof(snapshot,window,capturedAt,lastCommittedGeneration,settings)
            }
        }
    }

    @Synchronized internal fun requestHideRide(identity: RideSelection.Identity): Boolean {
        if (!previewActionGate.canUseProof(capturedAt)) return false
        if (!RideSelection.isFresh(capturedAt, android.os.SystemClock.elapsedRealtime(), selectionInvalidatedAt)) return false
        val index = RideSelection.findUnique(identity, recentRides.map {
            RideSelection.Identity(it.pickupAddress, it.dropoffAddress, it.price)
        }) ?: return false
        if (recentRides.any { !isGestureReady(it) }) return false
        return performSwipeHideItem(index)
    }

    // A physical action invalidates all observations started before it, even when
    // Android cancels the gesture or sends no content-change event.
    private fun invalidateCaptureForGesture() {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        gesturePending = true
        previewRequested = false
        previewQueued = false
        scanHandler.removeCallbacks(previewRead)
        invalidateDirectionWork()
        recentActionable = false
        recentFareActionable = false
        recentFareProofKeys = null
        visualAdmission.clear()
        captureCycle.invalidate()
        isTaskPending = false
        scanHandler.removeCallbacks(queuedRead)
        queuedRequestedAt = null
        // Retire the previous committed snapshot too: an already queued region
        // projection must not redraw its old markers during the gesture.
        recentRides = emptyList()
        recentWindow = null
        recentPhysicalWindow = null
        regionCapture = null
        regionScan = null
        selectionInvalidatedAt = android.os.SystemClock.elapsedRealtime()
    }

    private fun dispatchHideGesture(itemIndex: Int, target: SwipeTarget.Gesture, logGesture: Boolean = true): Boolean {
        val traceToken=if(CapturePreviewWatch.visible && recentPhysicalWindow?.let{isExactInDrivePackage(it.packageName)}==true &&
            AnalyzerDiagnostics.session.recording())AnalyzerDiagnostics.session.activeToken()else null
        AnalyzerDiagnostics.session.gestureOutcome(traceToken,TraceReason.GESTURE_REQUEST,itemIndex)
        invalidateCaptureForGesture()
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
                    AnalyzerDiagnostics.session.gestureOutcome(traceToken,TraceReason.GESTURE_COMPLETED,itemIndex)
                    finishHideGesture()
                    if (logGesture) sendDebugLog("🖐️ Gesto de deslizar (item ${itemIndex + 1}) executado no inDrive!")
                }

                override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                    super.onCancelled(gestureDescription)
                    AnalyzerDiagnostics.session.gestureOutcome(traceToken,TraceReason.GESTURE_CANCELLED,itemIndex)
                    finishHideGesture()
                    if (logGesture) sendDebugLog("⚠️ Gesto de deslizar cancelado pelo sistema Android (verifique se em modo split-screen).")
                }
            }, scanHandler)

            if (!success) {
                AnalyzerDiagnostics.session.gestureOutcome(traceToken,TraceReason.GESTURE_FAILED,itemIndex)
                finishHideGesture()
            }

            if (logGesture) sendDebugLog("👆 Disparando toque/deslize físico na tela para item ${itemIndex + 1} (X: ${startX.toInt()}➔${endX.toInt()}, Y: ${targetY.toInt()})...")
            success
        } catch (e: Exception) {
            AnalyzerDiagnostics.session.gestureOutcome(traceToken,TraceReason.GESTURE_FAILED,itemIndex)
            finishHideGesture()
            Log.e("UberAccessibility", "Erro ao disparar gesto de ocultar: ${e.message}")
            false
        }
    }

    @Synchronized
    private fun finishHideGesture() {
        // Wait for list animation, then capture the new order before another gesture.
        nextScanAfter = android.os.SystemClock.elapsedRealtime() + CaptureCadence.POST_GESTURE_SETTLE_MS
        consecutiveStaleCaptures = 0
        postGestureCapturePending = true
        gesturePending = false
        recentRides = emptyList()
        recentWindow = null
        recentPhysicalWindow = null
        regionCapture = null
        queueLatestRead(android.os.SystemClock.elapsedRealtime())
    }
    private val captureCadenceSettings by lazy { com.uberanalyzer.settings.SettingsManager(this) }
    private fun hasActiveExclusionFilter(): Boolean {
        if (pendingSelection != null) return true
        return CaptureCadence.fast(
            valueEnabled = captureCadenceSettings.getAutoHideEnabled(),
            asyncProofEnabled = captureCadenceSettings.getDestinationDirectionFilterEnabled() ||
                RegionDismissSession.needsVisualScan || RegionDismissSession.active != null,
            awaitingProgress = postGestureCapturePending || offerDismissProgress.awaitingProgress,
            staleCount = consecutiveStaleCaptures
        )
    }

    private fun queueLatestRead(requestedAt: Long) {
        check(android.os.Looper.myLooper() == scanHandler.looper)
        queuedRequestedAt = maxOf(queuedRequestedAt ?: requestedAt, requestedAt)
        scanHandler.removeCallbacks(queuedRead)
        val now = android.os.SystemClock.elapsedRealtime()
        scanHandler.postDelayed(queuedRead, CaptureCadence.nextDelay(now, lastScanTime, nextScanAfter, hasActiveExclusionFilter()).coerceAtLeast(1L))
    }

    @Synchronized
    fun requestImmediateInDriverScan() {
        if (android.os.Looper.myLooper() != scanHandler.looper) {
            scanHandler.post { requestImmediateInDriverScan() }
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val requested = queuedRequestedAt ?: now
        queuedRequestedAt = null
        if (destroyed || gesturePending) return
        if (isTaskPending) {
            captureCycle.requestAnother(requested)
            return
        }
        if (CaptureCadence.nextDelay(now, lastScanTime, nextScanAfter, hasActiveExclusionFilter()) > 0L) {
            queueLatestRead(requested)
            return
        }
        val token = captureCycle.begin(now, requested) ?: return
        scanHandler.removeCallbacks(queuedRead)
        postGestureCapturePending = false
        lastScanTime = now
        isTaskPending = true
        scanStartedAt = now
        val settings = com.uberanalyzer.settings.SettingsManager(this)
        val options = CaptureOptions(token, findRideWindow(inDriveOnly = true), settings.getShowPassengerPhoto(),
            settings.getSpatialParserDiagnosticEnabled() &&
                applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0, dismissViewportEpoch, regionScreenRevision,
            if (settings.getAutoHideEnabled()) minOf(settings.getMinKmValue().toDouble(),
                if (settings.getProtectHighProfitEnabled()) settings.getProtectHighProfitRate().toDouble() else Double.POSITIVE_INFINITY) else null)
        regionScan = RegionDismissSession.active?.let { active ->
            findRegionWindow()?.let { RegionScan(scanStartedAt, regionScreenRevision, active, it) }
        }
        timing(options, "event_to_scan", token.requestedAt)
        try {
            performInDriverScan(options)
        } catch (e: Exception) {
            Log.w("AnalyzerTiming", "gen=${token.generation} phase=scan_error")
            finishScan(options)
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
        visualProjectionWindow?.let { oldWindow ->
            sendBroadcast(Intent("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED").apply {
                setPackage(packageName)
                putVisualScope(com.uberanalyzer.settings.SettingsManager(this@UberAccessibilityService),oldWindow)
                putExtra("capture_scope_reset",true)
                putExtra("capture_at",android.os.SystemClock.elapsedRealtime())
                putExtra("capture_generation",lastCommittedGeneration)
            })
        }
        destroyed = true
        recentFareActionable = false
        recentFareProofKeys = null
        captureCycle.invalidate()
        isTaskPending = false
        regionCapture = null
        regionScan = null
        offerDismissProgress.confirmEmpty()
        com.uberanalyzer.overlay.RideBorderOverlay.release(this)
        pendingSelection = null
        scanHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        previewExecutor.shutdownNow()
        historyWriter.close()
        destinationFilterExecutor.shutdownNow()
        directionWorkers.shutdownNow()
        if(AnalyzerDiagnostics.session.recording())AnalyzerDiagnostics.stop()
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
