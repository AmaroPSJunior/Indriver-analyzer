package com.uberanalyzer.overlay

import com.uberanalyzer.diagnostics.*

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.graphics.PixelFormat
import com.uberanalyzer.MainActivity
import com.uberanalyzer.model.InDriverRide

/**
 * Non-interactive highlighting over the original inDrive list.
 * Only draws rides present in the same ordered snapshot sent to the map.
 * Does not alter the inDrive UI or intercept touches.
 */
object RideBorderOverlay {
    private const val WINDOW_TITLE = "AnalyzerRideBorder"
    private val handler = Handler(Looper.getMainLooper())
    private var manager: WindowManager? = null
    private var view: BorderView? = null
    private var owner: AccessibilityService? = null
    private var ledgerOwner: AccessibilityService? = null
    private var ledger = BorderProjectionLedger()
    private val expire: Runnable = Runnable {
        val service = ledgerOwner ?: return@Runnable
        applySnapshot(service, ledger.expire(SystemClock.elapsedRealtime()), 0L, 0L, TraceReason.EXPIRED)
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == handler.looper) action() else handler.post { action() }
    }

    private fun selectOwner(service: AccessibilityService) {
        if (ledgerOwner !== service) {
            detachWindow()
            ledger = BorderProjectionLedger()
            ledgerOwner = service
        }
    }

    private fun box(rect: Rect) = BorderProjectionLedger.Box(rect.left, rect.top, rect.right, rect.bottom)

    private fun identity(ride: InDriverRide): BorderProjectionLedger.Identity? =
        if (ride.regionIdentityUnique)
            com.uberanalyzer.service.RideVisualQueue.key(ride)?.let {
                BorderProjectionLedger.Identity(it.pickup,it.dropoff,it.cents)
            } else null

    private fun evidence(ride: InDriverRide, slot: Int?): BorderProjectionLedger.Evidence? {
        if (ride.screenRowY == null || !ride.farePositionVerified) return null
        val left = ride.screenPriceLeft ?: return null
        val top = ride.screenPriceTop ?: return null
        val right = ride.screenPriceRight ?: return null
        val bottom = ride.screenPriceBottom ?: return null
        return BorderProjectionLedger.Evidence(identity(ride), ride.regionOriginalRowIndex, slot,
            BorderProjectionLedger.Box(left, top, right, bottom))
    }

    fun show(service: AccessibilityService, rides: List<InDriverRide>, window: Rect?, captureGeneration: Long,
        captureAt: Long, windowId: Int, filterKey: String) {
        onMain {
            if (window == null || window.isEmpty) {
                clearOnMain(TraceReason.WINDOW_LOST)
                return@onMain
            }
            selectOwner(service)
            val now = SystemClock.elapsedRealtime()
            val scope = BorderProjectionLedger.Scope(windowId, box(window), filterKey)
            val rows = rides.mapIndexedNotNull { index, ride -> evidence(ride, index) }
            applySnapshot(service, ledger.replace(scope, rows, captureAt, now), captureGeneration, captureAt)
        }
    }

    /** Partial original observations are independent position proofs, not a
     * complete replacement. Missing boxes cannot invalidate another current
     * row, renew an omitted clock, or supply a gesture target. */
    fun mergePartial(service: AccessibilityService, rides: List<InDriverRide>, original: List<InDriverRide>,
        window: Rect, captureGeneration: Long, captureAt: Long, windowId: Int, filterKey: String,
        invalidatedAt: Long, asyncFilter: Boolean, graceDeadlineAt: Long = 0L) {
        onMain {
            selectOwner(service)
            val now=SystemClock.elapsedRealtime()
            val scope=BorderProjectionLedger.Scope(windowId,box(window),filterKey)
            val rows=rides.mapIndexedNotNull { index,ride->evidence(ride,if(asyncFilter) null else index) }
            val mentioned=original.mapNotNull { ride ->
                com.uberanalyzer.service.RideVisualQueue.key(ride)?.let {
                    BorderProjectionLedger.Identity(it.pickup,it.dropoff,it.cents)
                }
            }
            val rawBoxes=original.mapNotNull { evidence(it,null) }
            val ranks=if(asyncFilter) null else rides.map(::identity)
            applySnapshot(service,ledger.mergePartial(scope,rows,ranks,mentioned,captureAt,invalidatedAt,now,rawBoxes,graceDeadlineAt),
                captureGeneration,captureAt)
        }
    }

    /** A current, independently verified original prefix can refresh a subset
     * before the whole projection is ready. Never create a border for an unconfirmed
     * map slot, and never recycle the window merely because another row disappeared. */
    fun retain(service: AccessibilityService, rides: List<InDriverRide>?, window: Rect,
        captureGeneration: Long, captureAt: Long, windowId: Int, filterKey: String, asyncFilter: Boolean) {
        onMain {
            selectOwner(service)
            val now = SystemClock.elapsedRealtime()
            val scope = BorderProjectionLedger.Scope(windowId, box(window), filterKey)
            val rows = rides?.mapIndexedNotNull { index, ride -> evidence(ride, if (asyncFilter) null else index) }
            applySnapshot(service, ledger.retain(scope, rows, captureAt, now),captureGeneration,captureAt)
        }
    }

    private fun applySnapshot(service: AccessibilityService, snapshot: BorderProjectionLedger.Snapshot,
        captureGeneration: Long, captureAt: Long, reason:TraceReason=TraceReason.OBSERVED) {
        handler.removeCallbacks(expire)
        if(com.uberanalyzer.service.CapturePreviewWatch.visible &&
            com.uberanalyzer.diagnostics.AnalyzerDiagnostics.session.recording()) {
            val slots=snapshot.markers.fold(0){mask,marker->mask or (1 shl marker.slot.coerceIn(0,5))}
            com.uberanalyzer.diagnostics.AnalyzerDiagnostics.session.event(
                com.uberanalyzer.diagnostics.TraceStage.BORDER,
                if(snapshot.markers.isEmpty() && reason==TraceReason.OBSERVED)TraceReason.CLEARED else reason,
                snapshot.markers.size,flags=slots,generation=captureGeneration.takeIf{it>0})
        }
        val scope = snapshot.scope
        val current = snapshot.markers.map { marker ->
            val b = marker.evidence.box
            Marker(Rect(b.left, b.top, b.right, b.bottom),
                Color.parseColor(MainActivity.ROUTE_COLORS[marker.slot % MainActivity.ROUTE_COLORS.size]))
        }
        if (scope == null || current.isEmpty()) {
            detachWindow()
            return
        }
        try {
            if (owner !== service || view == null) {
                detachWindow()
                manager = service.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
                view = BorderView(service)
                manager?.addView(view, WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    setTitle(WINDOW_TITLE)
                })
                owner = service
            }
            val b = scope.bounds
            view?.update(Rect(b.left, b.top, b.right, b.bottom), current, captureGeneration, captureAt)
            val deadline = snapshot.markers.minOf { it.expiresAt }
            handler.postDelayed(expire, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        } catch (_: Exception) {
            clearOnMain(TraceReason.OVERLAY_ERROR)
        }
    }

    /** A foreign or unidentified accessibility overlay may intercept a tap.
     * Only this active view's own window, explicitly titled and non-touchable,
     * is eligible for the manual-selection exception. */
    internal fun ownsNonTouchableWindow(window: android.view.accessibility.AccessibilityWindowInfo): Boolean {
        val service = owner ?: return false
        val title = window.title?.toString()
        val params = view?.layoutParams as? WindowManager.LayoutParams ?: return false
        if (window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
            title != WINDOW_TITLE || params.title?.toString() != WINDOW_TITLE ||
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0) return false
        val root = window.root ?: return false
        return try { root.packageName?.toString() == service.packageName } finally { root.recycle() }
    }

    /** The manual tap can remove our highlight if the platform does not expose
     * its identity. Never remove or ignore any other overlay. */
    internal fun clearForManualTap() {
        check(Looper.myLooper() == handler.looper)
        clearOnMain(TraceReason.MANUAL_TAP)
    }

    /** Deadline for a suspected move is measured per marker, not per list. */
    fun invalidateBefore(requiredAt: Long) {
        onMain {
            val service = ledgerOwner ?: return@onMain
            if (requiredAt > 0L) applySnapshot(service,
                ledger.invalidateBefore(requiredAt, SystemClock.elapsedRealtime()), 0L, 0L, TraceReason.POSITION_INVALIDATED)
        }
    }

    internal fun reconcileRanks(expected: List<BorderProjectionLedger.Identity?>, captureAt: Long) {
        onMain {
            val service=ledgerOwner ?: return@onMain
            applySnapshot(service,ledger.reconcileRanks(expected,captureAt,SystemClock.elapsedRealtime()),0L,0L, TraceReason.RANK_RECHECK)
        }
    }

    internal fun clear(reason:TraceReason=TraceReason.CLEARED) { onMain { clearOnMain(reason) } }

    fun release(service: AccessibilityService) {
        onMain {
            if (ledgerOwner === service) {
                clearOnMain(TraceReason.OWNER_RELEASED)
                ledgerOwner = null
            }
        }
    }

    private fun clearOnMain(reason:TraceReason) {
        if(ledgerOwner!=null) AnalyzerDiagnostics.session.event(TraceStage.BORDER,reason,count=0)
        handler.removeCallbacks(expire)
        ledger.clear(SystemClock.elapsedRealtime())
        detachWindow()
    }

    private fun detachWindow() {
        try { view?.let { manager?.removeViewImmediate(it) } } catch (_: Exception) {}
        view = null
        manager = null
        owner = null
    }

    private data class Marker(val priceBounds: Rect, val color: Int)

    private class BorderView(service: AccessibilityService) : View(service) {
        private var bounds = Rect()
        private var markers = emptyList<Marker>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 4f
        }

        private var drawGeneration = 0L
        private var drawCaptureAt = 0L
        private var reportedGeneration = 0L

        fun update(window: Rect, current: List<Marker>, captureGeneration: Long, captureAt: Long) {
            if (bounds == window && markers == current) {
                if (captureGeneration > 0L && reportedGeneration != captureGeneration) {
                    reportedGeneration = captureGeneration
                    Log.d("AnalyzerTiming", "gen=$captureGeneration phase=overlay_same elapsed_ms=${SystemClock.elapsedRealtime() - captureAt} offers=${current.size}")
                }
                return
            }
            bounds = window
            markers = current
            drawGeneration = captureGeneration
            drawCaptureAt = captureAt
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density
            val horizontalPadding = 9f * density
            val verticalPadding = 6f * density
            val radius = 15f * density
            for (marker in markers) {
                paint.color = marker.color
                val price = marker.priceBounds
                val halfStroke = paint.strokeWidth / 2
                val left = maxOf(bounds.left.toFloat() + halfStroke, price.left - horizontalPadding)
                val top = maxOf(bounds.top.toFloat() + halfStroke, price.top - verticalPadding)
                val right = minOf(bounds.right.toFloat() - halfStroke, price.right + horizontalPadding)
                val bottom = minOf(bounds.bottom.toFloat() - halfStroke, price.bottom + verticalPadding)
                if (right > left && bottom > top) {
                    canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
                }
            }
            if (drawGeneration > 0 && drawCaptureAt > 0 && reportedGeneration != drawGeneration) {
                reportedGeneration = drawGeneration
                Log.d("AnalyzerTiming", "gen=$drawGeneration phase=overlay_draw elapsed_ms=${SystemClock.elapsedRealtime() - drawCaptureAt} offers=${markers.size}")
            }
        }
    }
}
