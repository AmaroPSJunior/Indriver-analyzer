package com.uberanalyzer

import com.uberanalyzer.diagnostics.*
import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.Uri
import android.widget.ScrollView
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.RadioGroup
import android.widget.RadioButton
import android.accessibilityservice.AccessibilityService
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.uberanalyzer.parser.RideAddressParser
import com.uberanalyzer.service.DirectionFilterPolicy
import com.uberanalyzer.service.DirectionLocation
import com.uberanalyzer.service.DirectionPoint
import com.uberanalyzer.service.FareProjectionPrune
import com.uberanalyzer.service.HistoryDiagnostics
import com.uberanalyzer.service.PublicGeocoderThrottle
import com.uberanalyzer.service.RegionPoint
import com.uberanalyzer.service.RegionDismissPolicy
import com.uberanalyzer.service.RegionDismissSession
import com.uberanalyzer.service.RideSelection
import com.uberanalyzer.service.RegionMatch
import com.uberanalyzer.service.RegionRadiusPolicy
import com.uberanalyzer.service.UberAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class MainActivity : ThemedActivity() {

    private lateinit var accButton: Button
    private lateinit var titleText: TextView
    private var cardsMinimized = false
    private var uiLayoutMode = LayoutId.AURORA
    private lateinit var routesCardsContainer: LinearLayout
    private lateinit var webView: WebView
    private var mainLayoutRoot: View? = null

    private var isMapLoaded = false
    private var pendingRoutes: List<RouteData>? = null
    private var currentActiveRoutes: MutableList<RouteData> = mutableListOf()
    private var latestCapturedRoutes: List<RouteData> = emptyList()
    private var latestRoutesDirectionFilterAddress: String? = null
    private var pickingDirectionPoint = false
    private lateinit var settingsManager: com.uberanalyzer.settings.SettingsManager
    private var syncingFareSwitch = false
    private var filterWheelDialog: FilterWheelDialog? = null
    private lateinit var autoHideSwitch: androidx.appcompat.widget.SwitchCompat
    private lateinit var destinationDirectionFilterSwitch: androidx.appcompat.widget.SwitchCompat

    private data class RegionSelection(val center: RegionPoint, val radiusKm: Double)
    private val regionPreferences by lazy { getSharedPreferences("region_filter", MODE_PRIVATE) }
    private var regionCommitted: RegionSelection? = null
    private var regionProof: Pair<String, (String) -> Unit>? = null
    private var regionProofSelection: RegionSelection? = null
    private var regionVisibleProofIds: Set<String> = emptySet()
    private var regionDraft: RegionSelection? = null
    private val regionGestureOwner = Any()
    private var regionGestureVisible = false
    private var regionGestureCaptureAt = 0L
    private var latestCaptureAt = 0L
    private var latestCaptureGeneration = 0L
    private var latestCaptureVisualOnly = false
    private var latestCapturePreview = false
    private val capturePreviewExpiry = com.uberanalyzer.service.CapturePreviewExpiry()
    private data class CardsRenderState(val routes: List<RouteData>, val layout: String, val palette: UiDesign.Palette,
        val minimized: Boolean, val photo: Boolean, val name: Boolean, val metrics: Boolean,
        val minKm: Float, val alertKm: Float)
    private var lastRenderedCards: CardsRenderState? = null
    private val photoDecoder = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
        java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue<Runnable>(8))
    private val avatarCache = android.util.LruCache<String, android.graphics.Bitmap>(8)
    private var directionProjectionPending = false
    private var directionPendingCandidates: List<RouteData> = emptyList()
    private var directionPendingTarget: String? = null
    private var fareProjectionPending = false
    private var lastRegionProjectionInputs: Pair<List<MapInput>, Int>? = null
    private var regionLastOfferAt = 0L
    private val regionProjectionHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expireRegionProjection = Runnable {
        if (regionCommitted != null &&
            android.os.SystemClock.elapsedRealtime() - regionLastOfferAt >= 8_000L) {
            regionGestureCaptureAt = 0L
            expireUnconfirmedRoutes()
            updateReadingHealth()
        }
    }
    private val readingHealthDeadline=Runnable {
        updateReadingHealth()
        refreshActiveRouteStatus()
    }
    private var lastRegionGps: Location? = null
    private var displayedRegionMarker: RegionUiSafety.MarkerFix? = null
    private val regionMarkerHistory by lazy { getSharedPreferences("region_marker_history", MODE_PRIVATE) }
    private lateinit var regionFilterButton: Button
    private lateinit var regionEditBar: LinearLayout
    private lateinit var regionEditLabel: TextView
    private var unverifiedRegionRoutes: Set<RouteData> = emptySet()
    private var userLat: Double? = null
    private var userLng: Double? = null
    private var locationManager: LocationManager? = null
    private var currentLocationListener: LocationListener? = null
    private val LOCATION_PERMISSION_REQUEST_CODE = 1001

    companion object {
        private const val MAP_PAGE_URL = "https://indrive-analyzer.invalid/"
        val ROUTE_COLORS = listOf(
            "#00E5FF", // 1: Cyan Neon
            "#22C55E", // 2: Verde Esmeralda
            "#F59E0B", // 3: Laranja Âmbar
            "#EC4899", // 4: Rosa Magenta
            "#A855F7", // 5: Roxo Neon
            "#EAB308", // 6: Amarelo Ouro
            "#14B8A6", // 7: Turquesa
            "#3B82F6", // 8: Azul Real
            "#F43F5E"  // 9: Vermelho Rosa
        )
    }

    data class RouteData(
        val pickup: String,
        val dropoff: String,
        val price: Double,
        val distanceKm: Double,
        val timeMin: Int,
        val earningsPerKm: Double,
        val score: Double,
        val passenger: String = "Passageiro",
        val passengerPhoto: String = "",
        val visualConfirmed: Boolean = true,
        val visualExpiresAt: Long = Long.MAX_VALUE,
        val visualFresh: Boolean = true
    )

    private var diagnosticBadge:TextView?=null
    private val diagnosticHandler=Handler(Looper.getMainLooper())
    private val diagnosticTick=object:Runnable{
        override fun run(){
            if(isDestroyed)return
            refreshDiagnosticBadge()
        }
    }
    private fun refreshDiagnosticBadge(){
        diagnosticHandler.removeCallbacks(diagnosticTick)
        val state=AnalyzerDiagnostics.session.status()
        diagnosticBadge?.apply{
            visibility=if(state.recording)View.VISIBLE else View.GONE
            text=if(state.recording)"● Diagnóstico ativo • ${(state.remainingMs+999)/1000} s" else ""
        }
        if(state.recording)diagnosticHandler.postDelayed(diagnosticTick,1000L)
    }
    private val diagnosticExportGate by lazy { DiagnosticExportGate(AnalyzerDiagnostics.session) }
    private var diagnosticLauncher:androidx.activity.result.ActivityResultLauncher<String>?=null
    private fun launchDiagnosticExport(expectedSession:Long){
        val request=diagnosticExportGate.begin(expectedSession)
        if(request==null){
            Toast.makeText(this,"A sessão expirou ou já há uma exportação pendente.",Toast.LENGTH_LONG).show()
            return
        }
        runCatching{
            // Fresh, process-local key; after recreation the old key is never
            // registered again and cannot route to a new consent.
            val launcher=activityResultRegistry.register(request.key,
                androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")){uri->
                val current=diagnosticExportGate.isPending(request.key)
                val permit=diagnosticExportGate.consume(request.key,uri!=null && !isDestroyed && !isFinishing)
                // Only the matching pending result may release the current launcher.
                if(current){
                    diagnosticLauncher?.unregister()
                    diagnosticLauncher=null
                }
                if(permit!=null && uri!=null)DiagnosticPanel.export(this,uri,permit)
            }
            diagnosticLauncher=launcher
            launcher.launch("analyzer-diagnostico.json")
        }.onFailure{
            diagnosticExportGate.cancel()
            diagnosticLauncher?.unregister()
            diagnosticLauncher=null
            Toast.makeText(this,"Não foi possível abrir o seletor de arquivos.",Toast.LENGTH_LONG).show()
        }
    }
    private var lastDetectedRidesJsonStr: String? = null
    private var activeJsonDialog: androidx.appcompat.app.AlertDialog? = null

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val scopeReset=intent?.getBooleanExtra("capture_scope_reset",false)==true
            val suspended=intent?.getBooleanExtra("capture_membership_suspended",false)==true
            if(!regionGestureVisible && !scopeReset && !suspended) return
            val ridesJsonStr = intent?.getStringExtra("rides_json")
            val confirmedEmpty = intent?.getBooleanExtra("capture_empty_confirmed", false) == true
            val filterEmpty=intent?.getBooleanExtra("capture_filter_empty",false)==true
            val capture = intent?.getLongExtra("capture_at", 0L) ?: 0L
            val captureGen = intent?.getLongExtra("capture_generation", 0L) ?: 0L
            val visualOnly = intent?.getBooleanExtra("capture_visual_only", false) == true
            val capturePreview = intent?.getBooleanExtra("capture_preview", false) == true
            val reconciled = intent?.getBooleanExtra("capture_visual_reconciled", false) == true
            fun outcome(reason:TraceReason,count:Int=0){
                if(capture>0L)AnalyzerDiagnostics.session.event(TraceStage.RECEIVER,reason,count,
                    flags=(if(capturePreview)1 else 0) or (if(reconciled)2 else 0),generation=captureGen)
            }
            // Notifications are not an original list capture.
            if(capture<=0L && (latestListSession!=null || isInMultiWindowMode)) return
            if (capture>0L) {
                val scope=intent?.getStringExtra("capture_presence_scope") ?: run{outcome(TraceReason.INVALID_PAYLOAD);return}
                val window=intent?.getStringExtra("capture_window_scope") ?: run{outcome(TraceReason.INVALID_PAYLOAD);return}
                val session=intent?.getStringExtra("capture_list_session") ?: run{outcome(TraceReason.INVALID_PAYLOAD);return}
                if(capture<latestCaptureAt || capture==latestCaptureAt && captureGen<latestCaptureGeneration){outcome(TraceReason.REJECTED_STALE);return}
                if(scopeReset || suspended) {
                    if(session==latestListSession) {
                        latestCaptureAt=capture
                        latestCaptureGeneration=captureGen
                        outcome(if(scopeReset)TraceReason.RESET else TraceReason.SUSPENDED,if(scopeReset)0 else latestCapturedRoutes.size)
                        if(scopeReset) clearVisibleMembership() else suspendVisibleMembership(capture)
                    }else outcome(TraceReason.REJECTED_SCOPE)
                    return
                }
                if(scope!=currentVisualPresenceScope()){outcome(TraceReason.REJECTED_SCOPE);return}
                val changedSession=session!=latestListSession
                val changedFilter=scope!=latestVisualScope
                val changedPhysical=window!=latestVisualWindow
                val delta=intent?.getBooleanExtra("capture_presence_only",false)==true ||
                    intent?.getBooleanExtra("fare_prune_only",false)==true || intent?.getBooleanExtra("direction_partial",false)==true
                if(changedSession || changedFilter || changedPhysical) {
                    if(delta){outcome(TraceReason.REJECTED_SCOPE);return}
                    AnalyzerDiagnostics.session.event(TraceStage.LOGICAL_SCOPE,when{
                        changedSession->TraceReason.SESSION_CHANGED;changedFilter->TraceReason.FILTER_CHANGED;else->TraceReason.PHYSICAL_REBOUND},
                        flags=(if(changedSession)1 else 0) or (if(changedFilter)2 else 0) or (if(changedPhysical)4 else 0),generation=captureGen)
                    latestListSession=session
                    latestVisualScope=scope
                    latestVisualWindow=window
                    latestVisualPresenceAt=0L
                    regionGestureCaptureAt=0L
                    if(changedSession) {
                        latestCapturedRoutes=emptyList()
                        directionPendingCandidates=emptyList()
                        directionPendingTarget=null
                        latestRoutesDirectionFilterAddress=null
                    } else if(changedFilter) {
                        // Filter output is reevaluated from the same roster.
                        // Keep stable visual identities for the next result.
                        directionPendingCandidates=emptyList()
                        directionPendingTarget=null
                        latestRoutesDirectionFilterAddress=null
                    }
                }
            }
            if (intent?.getBooleanExtra("fare_prune_only", false) == true) {
                // This is a removal-only delta, not a new or an empty capture. Recheck
                // current settings and generation before touching the previous projection.
                if (!settingsManager.getAutoHideEnabled() || settingsManager.getDestinationDirectionFilterEnabled() ||
                    regionCommitted != null || regionPreferences.getBoolean("enabled", false) ||
                    latestCaptureVisualOnly || !FareProjectionPrune.isCurrent(capture, captureGen,
                        latestCaptureAt, latestCaptureGeneration, android.os.SystemClock.elapsedRealtime())) {outcome(TraceReason.FILTER_REJECTED);return}
                val proofs = runCatching {
                    val array = JSONArray(intent.getStringExtra("fare_rejected_json") ?: "[]")
                    (0 until array.length()).map { index ->
                        val item = array.getJSONObject(index)
                        FareProjectionPrune.Proof(RideSelection.Identity(item.getString("pickup"),
                            item.getString("dropoff"), item.getDouble("price")), item.getDouble("rate"))
                    }
                }.getOrNull() ?: run{outcome(TraceReason.INVALID_PAYLOAD);return}
                val retained = FareProjectionPrune.retain(latestCapturedRoutes, proofs,
                    settingsManager.getMinKmValue().toDouble(), settingsManager.getProtectHighProfitEnabled(),
                    settingsManager.getProtectHighProfitRate().toDouble()) {
                    RideSelection.Identity(it.pickup, it.dropoff, it.price)
                }
                if (retained.size == latestCapturedRoutes.size){outcome(TraceReason.NO_CHANGE,retained.size);return}
                latestCaptureAt = capture
                latestCaptureGeneration = captureGen
                fareProjectionPending = true
                regionGestureCaptureAt = 0L
                regionLastOfferAt = 0L
                outcome(if(retained.isEmpty())TraceReason.FILTER_EMPTY else TraceReason.ACCEPTED,retained.size)
                displayRoutesOnMap(retained, allowCached = false)
                scheduleCapturePreviewExpiry(capture)
                return
            }
            if (visualOnly && (settingsManager.getDestinationDirectionFilterEnabled() || regionCommitted != null ||
                    regionPreferences.getBoolean("enabled", false))) {outcome(TraceReason.FILTER_REJECTED);return}
            val directionPending = intent?.getBooleanExtra("direction_pending", false) == true
            val pendingTarget = if (directionPending) intent?.getStringExtra("direction_filter_address") else null
            if (capture > 0L && (capture < latestCaptureAt ||
                (capture == latestCaptureAt && captureGen < latestCaptureGeneration))) {outcome(TraceReason.REJECTED_STALE);return}
            if (intent?.getBooleanExtra("capture_presence_only", false) == true) {
                if (capture <= 0L || intent?.getStringExtra("capture_presence_scope")!=currentVisualPresenceScope() ||
                    directionPending != settingsManager.getDestinationDirectionFilterEnabled() ||
                    directionPending && pendingTarget != settingsManager.getSelectedDestinationFilterAddress()) {outcome(TraceReason.FILTER_REJECTED);return}
                val accepted=refreshVisualPresence(ridesJsonStr, capture)
                outcome(accepted,latestCapturedRoutes.size)
                return
            }
            // A late lightweight result cannot downgrade the same definitive capture.
            if (capturePreview && capture == latestCaptureAt && captureGen == latestCaptureGeneration &&
                !latestCapturePreview) {outcome(TraceReason.REJECTED_STALE);return}
            if (directionPending && (!settingsManager.getDestinationDirectionFilterEnabled() ||
                    pendingTarget.isNullOrBlank() || pendingTarget != settingsManager.getSelectedDestinationFilterAddress())) {outcome(TraceReason.FILTER_REJECTED);return}
            val directionPartial = intent?.getBooleanExtra("direction_partial", false) == true
            val directionFilterVerified = intent?.getBooleanExtra("direction_filter_verified", false) == true
            val verifiedTarget = if (directionFilterVerified) intent?.getStringExtra("direction_filter_address") else null
            if (verifiedTarget != null && (!settingsManager.getDestinationDirectionFilterEnabled() ||
                    verifiedTarget != settingsManager.getSelectedDestinationFilterAddress())) {outcome(TraceReason.FILTER_REJECTED);return}
            if (verifiedTarget != null) {
                val lat = intent?.getDoubleExtra("direction_target_latitude", Double.NaN) ?: Double.NaN
                val lng = intent?.getDoubleExtra("direction_target_longitude", Double.NaN) ?: Double.NaN
                val point = if (lat in -90.0..90.0 && lng in -180.0..180.0) DirectionPoint(lat, lng) else null
                val resolved = point?.let { verifiedTarget to it }
                if (verifiedDirectionPoint != resolved) {
                    verifiedDirectionPoint = resolved
                    updateDirectionPinUi()
                }
            }
            if (!ridesJsonStr.isNullOrBlank()) lastDetectedRidesJsonStr = ridesJsonStr
            val routesList = mutableListOf<RouteData>()

            if (!ridesJsonStr.isNullOrBlank()) {
                try {
                    val array = JSONArray(ridesJsonStr)
                    for (i in 0 until array.length()) {
                        val obj = array.getJSONObject(i)
                        val pickup = obj.optString("pickup_address", "").trim()
                        val dropoff = obj.optString("dropoff_address", "").trim()
                        val price = obj.optDouble("price_brl", 0.0)
                        val dist = obj.optDouble("total_distance_km", 0.0)
                        val time = obj.optInt("estimated_time_min", 15)
                        val earningsKm = obj.optDouble("earnings_per_km_brl", if (dist > 0) price / dist else 0.0)
                        val score = obj.optDouble("score", 8.5)
                        val passName = obj.optString("passenger", "").trim()
                        val passPhoto = obj.optString("passenger_photo", "")
                        
                        val invalidPassengerLabel = passName.isBlank() ||
                            passName.equals("Passageiro", true) ||
                            passName.equals("Passageiro inDrive", true) ||
                            passName.equals("Passageiro inDriver", true) ||
                            passName.contains("Spotify", true) ||
                            passName.contains("Waze", true) ||
                            passName.contains("Wi-Fi", true) ||
                            passName.contains("Wifi", true) ||
                            passName.contains("System", true) ||
                            passName.contains("Atalho", true)
                        val displayPassenger = if (invalidPassengerLabel) "Passageiro inDrive" else passName

                        val isValidPickup = com.uberanalyzer.parser.RideParser.isRealAddress(pickup)
                        val isValidDropoff = com.uberanalyzer.parser.RideParser.isRealAddress(dropoff)

                        val hasAnyAddress = isValidPickup || isValidDropoff ||
                            RideAddressParser.isArea(pickup) || RideAddressParser.isArea(dropoff)

                        if (price > 0.0 && price.isFinite() && dist >= 0.0 && dist.isFinite() && (hasAnyAddress || capturePreview)) {
                            routesList.add(RouteData(pickup, dropoff, price, dist, time, earningsKm, score, displayPassenger, passPhoto,
                                visualConfirmed = obj.optBoolean("visual_confirmed", !capturePreview && !visualOnly),
                                visualExpiresAt = obj.optLong("visual_expires_at", if (capture > 0L) capture + (if (capturePreview || visualOnly) 5000L else 8000L) else Long.MAX_VALUE),
                                visualFresh = obj.optBoolean("visual_fresh", true)))
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            if (routesList.isEmpty() && intent != null) {
                val pickup = intent.getStringExtra("pickup_address") ?: ""
                val dropoff = intent.getStringExtra("dropoff_address") ?: ""
                val passName = intent.getStringExtra("passenger") ?: "Passageiro"
                
                val invalidPassengerLabel = passName.isBlank() ||
                    passName.equals("Passageiro", true) ||
                    passName.equals("Passageiro inDrive", true) ||
                    passName.equals("Passageiro inDriver", true) ||
                    passName.contains("Spotify", true) ||
                    passName.contains("Waze", true) ||
                    passName.contains("Wi-Fi", true) ||
                    passName.contains("Wifi", true) ||
                    passName.contains("System", true) ||
                    passName.contains("Atalho", true)
                val displayPassenger = if (invalidPassengerLabel) "Passageiro inDrive" else passName

                val isValidPickup = com.uberanalyzer.parser.RideParser.isRealAddress(pickup)
                val isValidDropoff = com.uberanalyzer.parser.RideParser.isRealAddress(dropoff)
                val hasAnyAddress = isValidPickup || isValidDropoff ||
                    RideAddressParser.isArea(pickup) || RideAddressParser.isArea(dropoff)

                if (hasAnyAddress) {
                    val price = intent.getDoubleExtra("price", 0.0)
                    val dist = intent.getDoubleExtra("distance_km", 0.0)
                    val time = intent.getIntExtra("time_min", 0)
                    val earningsKm = intent.getDoubleExtra("earnings_km", if (dist > 0) price / dist else 0.0)
                    val score = intent.getDoubleExtra("score", 8.5)
                    val passPhoto = intent.getStringExtra("passenger_photo") ?: ""
                    if (price > 0.0 && dist >= 0.0 && dist.isFinite()) {
                        routesList.add(RouteData(pickup, dropoff, price, dist, time, earningsKm, score, displayPassenger, passPhoto))
                    }
                }
            }

            if (capture>0L) {
                val merged=mergeIncomingVisualPresence(routesList,capture)
                routesList.clear()
                routesList.addAll(merged)
            }

            if ((capturePreview || visualOnly) && routesList.isEmpty() && !reconciled && !confirmedEmpty) {outcome(TraceReason.UNCONFIRMED_EMPTY);return}
            if (directionPending) {
                // Retain only prior confirmed identities present in this fresh capture and order.
                // New directions are not exposed while their coordinates are being verified.
                val previouslyVerified = if (latestRoutesDirectionFilterAddress == pendingTarget) latestCapturedRoutes else emptyList()
                directionPendingCandidates = routesList.toList()
                directionPendingTarget = pendingTarget
                val retained = RideSelection.retainPreviouslyVerified(routesList, previouslyVerified) {
                    RideSelection.Identity(it.pickup, it.dropoff, it.price)
                }.map { it.copy(visualConfirmed = true) }
                if (capture > 0L) { latestCaptureAt = capture; latestCaptureGeneration = captureGen }
                latestCaptureVisualOnly = false
                latestCapturePreview = capturePreview
                directionProjectionPending = true
                fareProjectionPending = false
                regionGestureCaptureAt = 0L
                regionLastOfferAt = if (retained.isEmpty()) 0L else android.os.SystemClock.elapsedRealtime()
                outcome(if(retained.isEmpty())TraceReason.FILTER_EMPTY else TraceReason.PARTIAL,retained.size)
                displayRoutesOnMap(retained, allowCached = false)
                scheduleCapturePreviewExpiry(capture)
                return
            }
            // A verified empty result clears stale routes; transient, unverified reads do not.
            if (routesList.isEmpty() && verifiedTarget == null && !confirmedEmpty && !filterEmpty && !visualOnly && !reconciled){outcome(TraceReason.UNCONFIRMED_EMPTY);return}
            if (directionPartial && (verifiedTarget==null || verifiedTarget!=directionPendingTarget)){outcome(TraceReason.FILTER_REJECTED);return}
            if (directionPartial && verifiedTarget != null && verifiedTarget == directionPendingTarget) {
                // An individual direction lookup can finish before the others.
                // Pending does not refute still-present previously verified routes.
                fun identity(r: RouteData)=RideSelection.Identity(r.pickup,r.dropoff,r.price)
                val preferred = routesList.toList()
                val prior = if (latestRoutesDirectionFilterAddress==verifiedTarget) latestCapturedRoutes else emptyList()
                val evaluated = runCatching {
                    val json = JSONArray(intent?.getStringExtra("direction_evaluated_json") ?: "[]")
                    (0 until json.length()).map { i ->
                        val item=json.getJSONObject(i)
                        RideSelection.Identity(item.getString("pickup"),item.getString("dropoff"),item.getDouble("price"))
                    }
                }.getOrDefault(emptyList())
                val liveCandidates=directionPendingCandidates.filter { it.visualConfirmed || it.visualExpiresAt>android.os.SystemClock.elapsedRealtime() }
                val ordered = RideSelection.mergeDirectionProgress(liveCandidates,preferred,prior,evaluated,::identity)
                    .map { it.copy(visualConfirmed=true) }
                routesList.clear()
                routesList.addAll(ordered)
            } else if (!directionPartial) {
                directionPendingCandidates = emptyList()
                directionPendingTarget = null
            }
            directionProjectionPending = directionPartial
            fareProjectionPending = false
            latestCaptureVisualOnly = visualOnly
            latestCapturePreview = capturePreview
            if (capture > 0L) { latestCaptureAt = capture; latestCaptureGeneration = captureGen }
            latestRoutesDirectionFilterAddress = verifiedTarget

            regionGestureCaptureAt = if (visualOnly || directionPartial || capturePreview) 0L else intent?.getLongExtra("region_capture_at", 0L) ?: 0L
            regionLastOfferAt = if (visualOnly || routesList.isEmpty()) 0L else android.os.SystemClock.elapsedRealtime()
            outcome(when{confirmedEmpty->TraceReason.CONFIRMED_EMPTY;filterEmpty||routesList.isEmpty()&&verifiedTarget!=null->TraceReason.FILTER_EMPTY;
                routesList.isEmpty()->TraceReason.VISUAL_EMPTY;capturePreview||directionPartial->TraceReason.PARTIAL;else->TraceReason.ACCEPTED},routesList.size)
            displayRoutesOnMap(routesList, allowCached = verifiedTarget == null && !confirmedEmpty && !filterEmpty && !visualOnly && !capturePreview,
                authoritativeEmpty=confirmedEmpty || filterEmpty || directionFilterVerified && !directionProjectionPending)
            scheduleCapturePreviewExpiry(capture)
            if (visualOnly && capture > 0L) {
                // This corroborated display is provisional, not a confirmed empty screen or a gesture proof.
                val expiresIn = (capture + 5000L - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                regionProjectionHandler.postDelayed({
                    if (!isDestroyed && !isFinishing && latestCaptureVisualOnly && latestCaptureAt == capture && latestCaptureGeneration == captureGen) {
                        regionGestureCaptureAt = 0L
                        regionLastOfferAt = 0L
                        expireUnconfirmedRoutes()
                    }
                }, expiresIn)
            }
        }
    }

    private fun currentVisualPresenceScope(): String {
        val regionKey=if (RegionDismissSession.needsVisualScan || RegionDismissSession.active!=null)
            listOf(regionPreferences.getString("latitude",null),regionPreferences.getString("longitude",null),regionPreferences.getString("radius_km",null))
        else null
        return listOf(settingsManager.getMaxRoutes(),settingsManager.getAutoHideEnabled(),settingsManager.getMinKmValue(),
            settingsManager.getProtectHighProfitEnabled(),settingsManager.getProtectHighProfitRate(),
            settingsManager.getSelectedDestinationFilterAddress().takeIf { settingsManager.getDestinationDirectionFilterEnabled() },regionKey).toString()
    }

    private var latestVisualPresenceAt=0L
    private var latestVisualScope:String?=null
    private var latestVisualWindow:String?=null
    private var latestListSession:String?=null

    private fun mergeIncomingVisualPresence(rows: List<RouteData>,capture: Long): List<RouteData> {
        val now=android.os.SystemClock.elapsedRealtime()
        fun key(row: RouteData)=Triple(RideSelection.normalize(row.pickup),RideSelection.normalize(row.dropoff),
            kotlin.math.round(row.price*100).toLong())
        return rows.map { row ->
            if (rows.count { key(it)==key(row) }!=1) return@map row
            val matching=listOf(latestCapturedRoutes,directionPendingCandidates).mapNotNull { list->
                list.singleOrNull { key(it)==key(row) }
            }
            val prior=matching.maxByOrNull { it.visualExpiresAt } ?: return@map row
            val merged=com.uberanalyzer.service.VisualPresenceRefresh.mergeFull(
                com.uberanalyzer.service.VisualPresenceRefresh.State(row.visualExpiresAt,row.visualFresh),
                com.uberanalyzer.service.VisualPresenceRefresh.State(prior.visualExpiresAt,prior.visualFresh),now, capture<latestVisualPresenceAt)
            // Preserve the already drawn wording only for a unique confirmed
            // visual identity. Definitive broadcasts still carry raw OCR text;
            // the service independently validates current original rows for actions.
            val rawIdentity=RideSelection.Identity(row.pickup,row.dropoff,row.price)
            val stable=matching.firstOrNull{it.visualConfirmed}?.let { visible->
                RideSelection.stabilizeVisualText(rawIdentity,RideSelection.Identity(visible.pickup,visible.dropoff,visible.price))
            } ?: rawIdentity
            row.copy(pickup=stable.pickup,dropoff=stable.dropoff,visualExpiresAt=merged.expiresAt,visualFresh=merged.fresh)
        }.filter {it.visualConfirmed || it.visualExpiresAt>now}
    }

    private fun refreshVisualPresence(json: String?, capture: Long):TraceReason {
        val proofs = runCatching {
            val array=JSONArray(json ?: "[]")
            (0 until array.length()).map { i -> array.getJSONObject(i) }
        }.getOrNull() ?: return TraceReason.INVALID_PAYLOAD
        val now = android.os.SystemClock.elapsedRealtime()
        if (capture > now || now-capture >= 5000L || capture<latestVisualPresenceAt) return TraceReason.REJECTED_STALE
        latestVisualPresenceAt=capture
        fun refresh(rows: List<RouteData>): List<RouteData> = rows.map { row ->
            val proposed=com.uberanalyzer.service.VisualPresenceRefresh.matchingProof(proofs,row.pickup,row.dropoff,row.price)
                ?: return@map row
            // A heartbeat may only renew a uniquely matched live row. It cannot
            // introduce a route, change rank, or grant any gesture authorization.
            val merged=com.uberanalyzer.service.VisualPresenceRefresh.merge(
                com.uberanalyzer.service.VisualPresenceRefresh.State(row.visualExpiresAt,row.visualFresh),proposed,now,
                allowExpiredKnown=row.visualConfirmed)
            row.copy(visualExpiresAt=merged.expiresAt,visualFresh=merged.fresh)
        }
        directionPendingCandidates=refresh(directionPendingCandidates)
        val previous=latestCapturedRoutes
        val updated=refresh(previous)
        if (updated==previous) return TraceReason.NO_CHANGE
        latestCapturedRoutes=updated
        if (regionCommitted!=null && updated.zip(previous).any { (a,b)->a.visualFresh && a.visualExpiresAt>b.visualExpiresAt }) {
            regionLastOfferAt=now
            regionProjectionHandler.removeCallbacks(expireRegionProjection)
            regionProjectionHandler.postDelayed(expireRegionProjection,8000L)
        }
        refreshActiveRouteStatus()
        scheduleCapturePreviewExpiry(latestCaptureAt)
        updateReadingHealth()
        return TraceReason.HEARTBEAT
    }

    private fun latestRouteState(route:RouteData):RouteData =
        latestCapturedRoutes.singleOrNull{it.pickup==route.pickup && it.dropoff==route.dropoff && it.price==route.price} ?: route

    private fun refreshActiveRouteStatus() {
        if(currentActiveRoutes.isEmpty() || !::routesCardsContainer.isInitialized) return
        currentActiveRoutes=currentActiveRoutes.map(::latestRouteState).toMutableList()
        renderCardsUi(currentActiveRoutes,notifyProfit=false,skipIfUnchanged=true)
    }

    private fun updateReadingHealth() {
        if(!::titleText.isInitialized || isDestroyed) return
        regionProjectionHandler.removeCallbacks(readingHealthDeadline)
        val now=android.os.SystemClock.elapsedRealtime()
        val confirmed=latestCapturedRoutes.filter{it.visualConfirmed}
        val uncertain=confirmed.filter{com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(it.visualConfirmed,it.visualExpiresAt,now)}
        titleText.text=getAppVersionName() + if(uncertain.isNotEmpty())
            " · ${uncertain.size} sem confirmação recente" else ""
        val next=confirmed.map{it.visualExpiresAt}.filter{it>now && it<Long.MAX_VALUE}.minOrNull()
        if(next!=null) regionProjectionHandler.postDelayed(readingHealthDeadline,next-now)
        if(::webView.isInitialized && isMapLoaded) {
            val ids=JSONArray()
            uncertain.forEach{ids.put(JSONArray().put(it.pickup).put(it.dropoff).put(it.price))}
            webView.evaluateJavascript("if(window.setUncertainRidePresence)window.setUncertainRidePresence($ids);",null)
        }
    }

    /** Activity/modal transitions revoke interaction, but cannot prove a
     * confirmed ride disappeared from the original list. Preserve its map
     * geometry and signal historical presence until current capture returns. */
    private fun suspendVisibleMembership(at:Long=android.os.SystemClock.elapsedRealtime()) {
        AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.SUSPENDED,latestCapturedRoutes.size)
        latestCaptureAt=maxOf(latestCaptureAt,at)
        latestCapturePreview=true
        latestCaptureVisualOnly=false
        regionGestureCaptureAt=0L
        regionLastOfferAt=0L
        fun historical(rows:List<RouteData>)=rows.map{row->
            row.copy(visualFresh=false,visualExpiresAt=if(row.visualConfirmed) minOf(row.visualExpiresAt,at) else row.visualExpiresAt)}
        latestCapturedRoutes=historical(latestCapturedRoutes)
        directionPendingCandidates=historical(directionPendingCandidates)
        refreshActiveRouteStatus()
        updateReadingHealth()
        scheduleCapturePreviewExpiry(latestCaptureAt)
    }

    private fun clearVisibleMembership() {
        AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.RESET)
        latestCaptureAt=maxOf(latestCaptureAt,android.os.SystemClock.elapsedRealtime())
        latestVisualScope=null
        latestVisualWindow=null
        latestListSession=null
        latestVisualPresenceAt=0L
        directionPendingCandidates=emptyList()
        directionPendingTarget=null
        latestRoutesDirectionFilterAddress=null
        latestCaptureVisualOnly=false
        latestCapturePreview=false
        directionProjectionPending=false
        fareProjectionPending=false
        regionGestureCaptureAt=0L
        regionLastOfferAt=0L
        capturePreviewExpiry.begin()
        if(::webView.isInitialized) displayRoutesOnMap(emptyList(),allowCached=false,authoritativeEmpty=true)
        else latestCapturedRoutes=emptyList()
        updateReadingHealth()
    }

    private fun scheduleCapturePreviewExpiry(capture: Long) {
        if (capture <= 0L) return
        val expiryToken = capturePreviewExpiry.begin()
        val deadline = latestCapturedRoutes.filterNot{it.visualConfirmed}.minOfOrNull { it.visualExpiresAt }
            ?.takeIf { it < Long.MAX_VALUE } ?: return
        val expiresIn = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        regionProjectionHandler.postDelayed({
            if (!isDestroyed && !isFinishing && capturePreviewExpiry.canExpire(expiryToken, latestCapturePreview || latestCaptureAt == capture)) {
                // Each identity has its own last positive proof deadline.
                // Never remove another still-fresh row merely because one expires.
                regionGestureCaptureAt = 0L
                expireUnconfirmedRoutes()
                scheduleCapturePreviewExpiry(capture)
            }
        }, expiresIn)
    }

    private fun expireUnconfirmedRoutes() {
        val now = android.os.SystemClock.elapsedRealtime()
        val retained = latestCapturedRoutes.filter { it.visualConfirmed || it.visualExpiresAt > now }
        if (retained.size == latestCapturedRoutes.size) return
        AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.EXPIRED,retained.size,latestCapturedRoutes.size)
        // A timed-out visual identity is not a confirmed deletion or fresh gesture proof.
        latestCapturePreview = true
        if (retained.isEmpty()) regionLastOfferAt = 0L
        displayRoutesOnMap(retained, allowCached = false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        UiDesign.applyWindow(this)
        settingsManager = com.uberanalyzer.settings.SettingsManager(this)
        settingsManager.syncMapInterestPoints()
        regionCommitted = if (regionPreferences.getBoolean("enabled", false)) readSavedRegion() else null
        setContentView(buildUI())

        val filter = IntentFilter("com.uberanalyzer.ACTION_INDRIVE_ROUTE_DETECTED")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(routeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(routeReceiver, filter)
        }

        setupWebView()
        setupLocationTracking()

        // Automatically display initial queue routes on start
        loadInitialQueueRoutes()

        startupSplitPending = StartupSplitPolicy.fromLauncher(intent.isLauncherEntry(), savedInstanceState != null)
        if (startupSplitPending) scheduleStartupSplit()
    }

    private var startupSplitPending = false
    private val startupSplitCheck = Runnable {
        if (!startupSplitPending || !hasWindowFocus() || isFinishing || isDestroyed) return@Runnable
        startupSplitPending = false
        // Match the manual action: Android 12L+ can split without overlay or accessibility.
        // The launch method handles the accessibility requirement on older Android versions.
        if (StartupSplitPolicy.shouldSplit(autoSplitEnabled(), true, isInMultiWindowMode)) {
            launchSplitScreenWithInDrive()
        }
    }

    private fun Intent?.isLauncherEntry() =
        this != null && action == Intent.ACTION_MAIN && hasCategory(Intent.CATEGORY_LAUNCHER)

    private fun autoSplitEnabled() =
        getSharedPreferences("split_screen", MODE_PRIVATE).getBoolean("auto_open", true)

    private fun scheduleStartupSplit() {
        window.decorView.removeCallbacks(startupSplitCheck)
        window.decorView.postDelayed(startupSplitCheck, 650)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.isLauncherEntry()) {
            startupSplitPending = true
            scheduleStartupSplit()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && startupSplitPending) scheduleStartupSplit()
    }

    /** Native Activity geometry, not JS bounds or a second accessibility root.
     * Re-read before dispatch; an activity leaving split-screen invalidates selection. */
    private fun currentSelectionPane(): com.uberanalyzer.service.RideOpenEvidence.Window? {
        if (isDestroyed || isFinishing || !isInMultiWindowMode || isInPictureInPictureMode) return null
        val decor = window.decorView
        if (!decor.isAttachedToWindow || !decor.isShown || decor.windowVisibility != android.view.View.VISIBLE ||
            decor.width <= 0 || decor.height <= 0) return null
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        return com.uberanalyzer.service.RideOpenEvidence.Window(location[0], location[1],
            location[0] + decor.width, location[1] + decor.height)
    }

    private fun getInDriveLaunchIntent(): Intent? {
        return listOf(
            "sinet.startup.inDriver",
            "com.indriver.android",
            "com.indrive.driver",
            "com.indrive.passenger",
            "com.indriver"
        ).firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
    }

    private var lastManualSplitAt: Long? = null

    private fun requestManualSplitScreen() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastManualSplitAt?.let { now - it < 1_500L } == true) return
        lastManualSplitAt = now
        launchSplitScreenWithInDrive(force = true)
    }

    private fun launchSplitScreenWithInDrive(force: Boolean = false) {
        if (!force && isInMultiWindowMode) return
        val inDriveIntent = getInDriveLaunchIntent()
        if (inDriveIntent == null) {
            if (force) Toast.makeText(this, "App inDrive não encontrado.", Toast.LENGTH_SHORT).show()
            return
        }
        inDriveIntent.addFlags(
            Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK
        )
        if (isInMultiWindowMode || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
            openAdjacentInDrive(inDriveIntent, force)
            return
        }

        // Before Android 12L, launch-adjacent needs split screen to be active first.
        val service = UberAccessibilityService.instance
        val splitRequested = try {
            service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) == true
        } catch (_: RuntimeException) {
            false
        }
        if (splitRequested) {
            window.decorView.postDelayed({
                if (!isDestroyed && !isFinishing && isInMultiWindowMode) {
                    openAdjacentInDrive(inDriveIntent, force)
                } else if (force && !isDestroyed && !isFinishing) {
                    showSplitScreenUnavailable()
                }
            }, 500)
        } else if (force) {
            showSplitScreenUnavailable()
        }
    }

    private fun openAdjacentInDrive(intent: Intent, showErrors: Boolean) {
        try {
            startActivity(intent)
        } catch (_: RuntimeException) {
            if (showErrors) showSplitScreenUnavailable()
        }
    }

    private fun showSplitScreenUnavailable() {
        Toast.makeText(this, "Não foi possível dividir a tela. Tente pelo menu Recentes do Android.", Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        regionGestureVisible = true
        syncRegionDismissSession()
        if(isInMultiWindowMode) UberAccessibilityService.instance?.requestImmediateInDriverScan()
    }

    override fun onStop() {
        regionGestureVisible = false
        syncRegionDismissSession()
        suspendVisibleMembership()
        super.onStop()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        syncRegionDismissSession(isInMultiWindowMode)
        if(!isInMultiWindowMode) suspendVisibleMembership()
        else UberAccessibilityService.instance?.requestImmediateInDriverScan()
    }

    private fun syncRegionDismissSession(split: Boolean = isInMultiWindowMode) {
        // Native split-pane visibility is independent of the accessibility
        // framework reporting an application root for Analyzer itself.
        com.uberanalyzer.service.CapturePreviewWatch.set(regionGestureOwner,
            regionGestureVisible && split && !isInPictureInPictureMode && !isDestroyed)
        // Watch the visible list for rendering even before dismissal consent or during an edit.
        RegionDismissSession.setVisualWatch(regionGestureOwner, regionCommitted != null && regionGestureVisible && split)
        val region = regionCommitted?.takeIf {
            regionPreferences.getInt("dismiss_confirm_revision", 0) == 1 && regionGestureVisible && split && regionDraft == null
        }
        RegionDismissSession.set(regionGestureOwner, region?.let {
            RegionDismissPolicy.Geometry(it.center, it.radiusKm)
        })
    }

    override fun onDestroy() {
        diagnosticHandler.removeCallbacks(diagnosticTick)
        diagnosticExportGate.cancel()
        diagnosticLauncher?.unregister()
        diagnosticLauncher=null
        diagnosticBadge=null
        if(isFinishing && AnalyzerDiagnostics.session.recording())AnalyzerDiagnostics.stop()
        filterWheelDialog?.dismiss()
        filterWheelDialog = null
        regionProjectionHandler.removeCallbacks(expireRegionProjection)
        regionProjectionHandler.removeCallbacks(readingHealthDeadline)
        com.uberanalyzer.service.CapturePreviewWatch.set(regionGestureOwner, false)
        super.onDestroy()
        window.decorView.removeCallbacks(startupSplitCheck)
        routeRenderGeneration++
        retainMapLookups(emptySet())
        mapGeocoder.shutdownNow()
        photoDecoder.shutdownNow()
        avatarCache.evictAll()
        if (::webView.isInitialized) { webView.removeJavascriptInterface("AndroidBridge"); webView.destroy() }
        try { currentLocationListener?.let { locationManager?.removeUpdates(it) } } catch (_: Exception) {}
        try { unregisterReceiver(routeReceiver) } catch (e: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        UiDesign.applyWindow(this)
        val savedLayout = UiDesign.selectedId(this)
        if (::webView.isInitialized && savedLayout != uiLayoutMode) {
            applyUiLayout(savedLayout)
            return
        }
        updateStatusView()
        if (::autoHideSwitch.isInitialized) {
            val isEnabled = settingsManager.getAutoHideEnabled()
            syncFareSwitch()
            if (isEnabled) UberAccessibilityService.triggerScan(this)
        }
        if (::destinationDirectionFilterSwitch.isInitialized) {
            val wasEnabled = destinationDirectionFilterSwitch.isChecked
            destinationDirectionFilterSwitch.isChecked = settingsManager.getDestinationDirectionFilterEnabled()
            if (wasEnabled == destinationDirectionFilterSwitch.isChecked && latestCapturedRoutes.isNotEmpty()) {
                displayRoutesOnMap(latestCapturedRoutes)
            }
        }
    }

    private fun updateStatusView() {
        val accEnabled = isAccessibilityServiceEnabled()
        accButton.visibility = if (accEnabled) View.GONE else View.VISIBLE
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, UberAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains(expected)
    }

    private fun buildUI(existingMap: WebView? = null): View {
        val visual = UiDesign.palette(this)
        val preferences = getSharedPreferences("map_layout", MODE_PRIVATE)
        cardsMinimized = preferences.getBoolean("cards_minimized", true)
        uiLayoutMode = UiDesign.selectedId(this)
        val density = resources.displayMetrics.density
        val dp = { n: Int -> (n * density).toInt() }

        titleText = TextView(this).apply { text = getAppVersionName(); setTextColor(visual.text) }
        autoHideSwitch = androidx.appcompat.widget.SwitchCompat(this).apply {
            contentDescription = "Ativar ou desativar o filtro de valor por quilômetro"
            isChecked = settingsManager.getAutoHideEnabled()
            configureCompactSwitch(this, "Valor/km")
            setOnCheckedChangeListener { _, checked ->
                configureCompactSwitch(this, "Valor/km")
                if (!syncingFareSwitch) {
                    if (checked) {
                        // Show an uncommitted draft with the switch still off.
                        syncFareSwitch()
                        showFareMinimumDialog()
                    } else {
                        settingsManager.setAutoHideEnabled(false)
                        refreshFareProjection()
                    }
                }
            }
        }
        destinationDirectionFilterSwitch = androidx.appcompat.widget.SwitchCompat(this).apply {
            contentDescription = "Filtrar viagens pela direção do endereço selecionado"
            isChecked = settingsManager.getDestinationDirectionFilterEnabled()
            configureCompactSwitch(this, "Endereço")
            setOnCheckedChangeListener { _, checked ->
                configureCompactSwitch(this, "Endereço")
                if (checked) showDestinationDirectionFilterDialog() else {
                    pickingDirectionPoint = false
                    settingsManager.setDestinationDirectionFilterEnabled(false)
                    latestRoutesDirectionFilterAddress = null
                    updateInterestPointsOnMap()
                    updateDirectionPinUi()
                    displayRoutesOnMap(latestCapturedRoutes)
                    UberAccessibilityService.triggerScan(this@MainActivity)
                }
            }
        }
        regionFilterButton = Button(this).apply {
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minimumHeight = dp(48)
            setPadding(dp(4), dp(3), dp(4), dp(3))
            setOnClickListener {
                if (regionCommitted == null) showRegionRadiusDialog() else showActiveRegionActions()
            }
        }
        regionEditLabel = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setTextColor(visual.text)
        }
        regionEditBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
            background = UiDesign.rounded(this@MainActivity, visual.surface, 10, visual.outline)
            addView(regionEditLabel)
            addView(Button(context).apply {
                text = "Cancelar"
                setOnClickListener { cancelRegionDraft() }
            })
            addView(Button(context).apply {
                text = "Confirmar"
                setOnClickListener {
                    val draft = regionDraft ?: return@setOnClickListener
                    commitRegion(draft)
                }
            })
            visibility = View.GONE
        }
        syncRegionControls()
        val splitScreenButton = Button(this).apply { contentDescription = "Dividir tela com inDrive" }
        val configButton = Button(this).apply { text = "Ajustes"; contentDescription = "Abrir configurações" }
        val permissionButton = Button(this).apply {
            text = "Ativar leitor de corridas"; textSize = 13f; setTextColor(visual.background)
            background = UiDesign.rounded(this@MainActivity, visual.accent, 12)
            setOnClickListener { showPermissionChecklistDialog() }
        }
        accButton = permissionButton
        val cardsToggle = Button(this).apply { contentDescription = if (cardsMinimized) "Expandir cards" else "Recolher cards" }
        val controls = MainUiControls(autoHideSwitch, destinationDirectionFilterSwitch, regionFilterButton, regionEditBar, splitScreenButton, configButton, permissionButton, cardsToggle)
        val layoutRoutes = if (regionCommitted == null && currentActiveRoutes.isEmpty()) latestCapturedRoutes else currentActiveRoutes
        val priority = layoutRoutes.firstOrNull()
        val state = MainUiState(
            layoutId = uiLayoutMode, version = getAppVersionName(),
            autoHideEnabled = settingsManager.getAutoHideEnabled(),
            addressFilterEnabled = settingsManager.getDestinationDirectionFilterEnabled(),
            selectedAddress = settingsManager.getSelectedDestinationFilterAddress().let {
                if (DirectionFilterPolicy.pointFromKey(it) != null) "Ponto no mapa" else it
            },
            cardsMinimized = cardsMinimized,
            rideCount = layoutRoutes.size,
            priorityPrice = priority?.price,
            priorityPerKm = priority?.let { it.earningsPerKm.takeIf { rate -> rate > 0 && rate.isFinite() } ?: (it.price / it.distanceKm).takeIf { rate -> it.distanceKm > 0 && rate.isFinite() } },
            priorityPerHour = priority?.let { if (it.timeMin > 0) it.price * 60.0 / it.timeMin else null },
            priorityDistanceKm = priority?.distanceKm,
            priorityDurationMin = priority?.timeMin,
            priorityScore = priority?.score,
            priorityDestination = priority?.dropoff.orEmpty()
        )
        webView = existingMap ?: WebView(this).apply {
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (isMapLoaded && (right-left != oldRight-oldLeft || bottom-top != oldBottom-oldTop)) {
                    evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                }
            }
        }
        webView.setBackgroundColor(visual.background)
        val rendered = MainLayoutRenderers.forId(uiLayoutMode).render(this, state, controls, webView, object : MainUiCallbacks {
            override fun onSplitScreen() = requestManualSplitScreen()
            override fun onOpenSettings() = showMapSettingsDialog()
            override fun onToggleCards() {
                cardsMinimized = !cardsMinimized
                preferences.edit().putBoolean("cards_minimized", cardsMinimized).apply()
                applyCardsDisplayMode()
                cardsToggle.text = if (cardsMinimized) "Expandir" else "Recolher"
                cardsToggle.contentDescription = if (cardsMinimized) "Expandir cards" else "Recolher cards"
            }
        })
        routesCardsContainer = rendered.cards
        mainLayoutRoot = rendered.root
        diagnosticBadge=TextView(this).apply{
            textSize=12f;setTextColor(visual.text);setBackgroundColor(visual.outline)
            setPadding(dp(8),dp(4),dp(8),dp(4));visibility=View.GONE
            setOnClickListener{DiagnosticPanel.show(this@MainActivity,this@MainActivity::refreshDiagnosticBadge,this@MainActivity::launchDiagnosticExport)}
        }
        rendered.root.addView(diagnosticBadge,0)
        refreshDiagnosticBadge()
        applyCardsDisplayMode()
        return rendered.root
    }

    private fun showLayoutSelectionDialog() {
        val proposals = listOf(
            Triple(LayoutId.AURORA, "AURORA — Dashboard inteligente", "Mapa protagonista, corrida prioritária em destaque e oportunidades compactas."),
            Triple(LayoutId.COCKPIT, "COCKPIT — Leitura instantânea", "Painel de telemetria, decisão rápida e controles maiores."),
            Triple(LayoutId.FLOW, "FLOW — Fila organizada", "Comparação em ranking, linhas alinhadas e mapa contextual.")
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val scroll = ScrollView(this).apply {
            setPadding(dp(18), 0, dp(18), 0)
            addView(content)
        }
        proposals.forEach { (id, title, description) ->
            val sample = UiDesign.paletteFor(this@MainActivity, id)
            val preview = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = UiDesign.rounded(this@MainActivity, sample.surface, sample.radiusDp, sample.outline)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            }
            preview.addView(TextView(this).apply {
                text = title
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(sample.text)
            })
            preview.addView(TextView(this).apply {
                text = description
                textSize = 14f
                setTextColor(sample.secondary)
                setPadding(0, dp(6), 0, dp(12))
            })
            preview.addView(UiDesign.layoutPreview(this@MainActivity, id))
            preview.addView(Button(this).apply {
                text = if (id == uiLayoutMode) "✓ Selecionado" else "Experimentar este layout"
                isEnabled = id != uiLayoutMode
                setTextColor(if (isEnabled) sample.background else sample.secondary)
                background = UiDesign.rounded(this@MainActivity, sample.accent, sample.radiusDp)
                layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) }
                setOnClickListener {
                    if (id == uiLayoutMode) return@setOnClickListener
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Usar ${title.substringAfter(' ')}?")
                        .setMessage("A tela inteira será redesenhada com esta proposta. Filtros, corridas, pontos do mapa e configurações serão mantidos. Você pode voltar e comparar as outras opções quando quiser.")
                        .setNegativeButton("Continuar comparando", null)
                        .setPositiveButton("Confirmar e aplicar") { _, _ -> applyUiLayout(id) }
                        .show()
                }
            })
            content.addView(preview)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Compare as propostas visuais")
            .setView(scroll)
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun applyUiLayout(mode: String) {
        val resolvedMode = LayoutId.normalize(mode)
        if (resolvedMode == uiLayoutMode) return
        getSharedPreferences("map_layout", MODE_PRIVATE).edit().putString("main_ui_layout", resolvedMode).apply()
        UiDesign.applyWindow(this)
        val oldMap = if (::webView.isInitialized) webView else null
        (oldMap?.parent as? android.view.ViewGroup)?.removeView(oldMap)
        setContentView(buildUI(oldMap))
        if (oldMap == null) {
            pendingRoutes = latestCapturedRoutes
            setupWebView()
        } else if (isMapLoaded) {
            applyMapProvider()
        }
        renderCardsUi(currentActiveRoutes.toList(), notifyProfit = false)
        updateStatusView()
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setGeolocationEnabled(true)
            userAgentString = userAgentString + " inDriveAnalyzer"
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun onInterestPointsReady() {
                runOnUiThread { updateInterestPointsOnMap() }
            }

            @android.webkit.JavascriptInterface
            fun onMapReady() {
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    isMapLoaded = true
                    lastMapInputs = null
                    applyMapProvider()
                    userLat?.let { uLat ->
                        userLng?.let { uLng ->
                            updateDriverLocationOnMap(uLat, uLng)
                        }
                    }
                    val routes = pendingRoutes ?: latestCapturedRoutes
                    pendingRoutes = null
                    displayRoutesOnMap(routes, allowCached = false)
                    updateDirectionPinUi()
                    updateRegionMap()
                }
            }

            @android.webkit.JavascriptInterface
            fun onRouteDrawn(generation: Long, captureAt: Long, position: Int) {
                runOnUiThread {
                    if (isDestroyed || isFinishing || webView.url != MAP_PAGE_URL ||
                        generation != latestCaptureGeneration || captureAt != latestCaptureAt || position !in 0..3 || captureAt <= 0L) return@runOnUiThread
                    AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.DRAWN,position,
                        generation=generation)
                    Log.d("AnalyzerTiming", "gen=$generation phase=route_drawn position=$position elapsed_ms=${android.os.SystemClock.elapsedRealtime() - latestCaptureAt}")
                }
            }

            @android.webkit.JavascriptInterface
            fun onRegionGeometryVerdicts(token: String, verdicts: String) {
                runOnUiThread {
                    if (isDestroyed || isFinishing || webView.url != MAP_PAGE_URL) return@runOnUiThread
                    if (verdicts.length > 16_384) return@runOnUiThread
                    regionProof?.takeIf { it.first == token }?.second?.invoke(verdicts)
                }
            }

            @android.webkit.JavascriptInterface
            fun onRegionPreview(latitude: Double, longitude: Double, radiusMeters: Double) {
                runOnUiThread {
                    if (regionDraft == null || isDestroyed || isFinishing) return@runOnUiThread
                    val point = regionPoint(latitude, longitude) ?: return@runOnUiThread
                    val radius = (radiusMeters / 1000.0).takeIf { it.isFinite() && it > 0.0 } ?: return@runOnUiThread
                    regionDraft = RegionSelection(point, radius)
                    syncRegionControls()
                }
            }

            @android.webkit.JavascriptInterface
            fun proposeDirectionPin(latitude: Double, longitude: Double) {
                runOnUiThread {
                    if (!pickingDirectionPoint || isDestroyed || isFinishing) return@runOnUiThread
                    val key = DirectionFilterPolicy.pinKey(DirectionPoint(latitude, longitude)) ?: return@runOnUiThread
                    pickingDirectionPoint = false
                    updateDirectionPinUi()
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("📍 Usar este ponto como direção?")
                        .setMessage("Só ficam no mapa corridas que te aproximam desse ponto.")
                        .setPositiveButton("Usar ponto") { _, _ -> applyDirectionTarget(key) }
                        .setNegativeButton("Cancelar") { _, _ -> destinationDirectionFilterSwitch.isChecked = false }
                        .setOnCancelListener { destinationDirectionFilterSwitch.isChecked = false }
                        .show()
                }
            }

            @android.webkit.JavascriptInterface
            fun openRide(payload: String) {
                runOnUiThread {
                    if (isDestroyed || isFinishing || webView.url != MAP_PAGE_URL || payload.length > 16_384) return@runOnUiThread
                    if (latestCapturePreview) return@runOnUiThread
                    try {
                        val data = JSONObject(payload)
                        val pickup = data.getString("pickup")
                        val dropoff = data.getString("dropoff")
                        val price = data.getDouble("price")
                        val matches = currentActiveRoutes.filter { it.pickup == pickup && it.dropoff == dropoff && it.price == price }
                        if (matches.size != 1 || !com.uberanalyzer.service.RideOpenEvidence.validIdentity(
                                RideSelection.Identity(pickup, dropoff, price))) {
                            android.widget.Toast.makeText(this@MainActivity, "Corrida indisponível ou ambígua. Atualize o mapa.", android.widget.Toast.LENGTH_SHORT).show()
                            return@runOnUiThread
                        }
                        val selected=latestRouteState(matches.single())
                        if(com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(selected.visualConfirmed,
                                selected.visualExpiresAt,android.os.SystemClock.elapsedRealtime())) return@runOnUiThread
                        if (pickingDirectionPoint || regionDraft != null ||
                            (regionCommitted != null && matches.single() in unverifiedRegionRoutes)) return@runOnUiThread
                        val service = com.uberanalyzer.service.UberAccessibilityService.instance
                        if (service == null) {
                            android.widget.Toast.makeText(this@MainActivity, "Ative a acessibilidade para selecionar a corrida.", android.widget.Toast.LENGTH_LONG).show()
                        } else {
                            service.requestOpenRide(pickup, dropoff, price, this@MainActivity::currentSelectionPane) { message ->
                                android.widget.Toast.makeText(applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    } catch (_: Exception) {
                        android.widget.Toast.makeText(applicationContext, "Atualize o mapa e tente novamente.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            @android.webkit.JavascriptInterface
            fun hideTopTrip() {
                runOnUiThread {
                    hideTopRideAndCascade(0)
                }
            }
        }, "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                request.isForMainFrame && request.url.toString() != MAP_PAGE_URL
        }
        val mapProvidersJs = assets.open("map-providers.js").bufferedReader().use { it.readText() }
        val regionGeometryJs = assets.open("region-geometry.js").bufferedReader().use { it.readText() }
        val mapPalette = UiDesign.palette(this)
        val cssColor = { value: Int -> String.format(Locale.US, "#%06X", value and 0xFFFFFF) }
        val mapBgCss = cssColor(mapPalette.background)
        val mapSurfaceCss = cssColor(mapPalette.surface)
        val mapTextCss = cssColor(mapPalette.text)
        val mapAccentCss = cssColor(mapPalette.accent)
        isMapLoaded = false

        val mapHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                <style>
                    :root { --map-bg: $mapBgCss; --map-surface: $mapSurfaceCss; --map-text: $mapTextCss; --map-accent: $mapAccentCss; }
                    #map-status { position: absolute; top: 8px; left: 8px; right: 8px; z-index: 1000; padding: 8px; border-radius: 6px; background: var(--map-surface); color: var(--map-text); font: 13px sans-serif; }
                    body, html, #map { margin: 0; padding: 0; width: 100%; height: 100%; background: var(--map-bg); }
                    .leaflet-popup-content-wrapper { background: var(--map-surface); color: var(--map-text); border-radius: 8px; border: 1px solid var(--map-accent); font-family: sans-serif; font-size: 13px; }
                    /* Only OSM base tiles are filtered; route colors and markers stay intact. */
                    .osm-dark-tiles { filter: invert(1) hue-rotate(180deg) brightness(0.85) contrast(0.9); }
                    .leaflet-control-attribution { background: var(--map-surface) !important; color: var(--map-text); }
                    .leaflet-control-attribution a { color: var(--map-accent); }
                    .leaflet-popup-tip { background: var(--map-surface); }
                    .custom-badge {
                        width: 32px; height: 32px; border-radius: 50%;
                        display: flex; align-items: center; justify-content: center;
                        border: 2px solid #FFF; box-shadow: 0 3px 10px rgba(0,0,0,0.8);
                        font-weight: 900; font-size: 13px; color: #0F172A;
                    }
                    .ride-marker-container {
                        position: absolute; bottom: 0; width: 32px; display: flex; flex-direction: column; align-items: center; pointer-events: auto;
                    }
                    .ride-price-pill {
                        margin-top: 3px;
                        background: $mapSurfaceCss;
                        color: $mapTextCss;
                        font-size: 11px;
                        font-weight: 800;
                        padding: 2px 8px;
                        border-radius: 12px;
                        border: 1.5px solid #FFF;
                        box-shadow: 0 2px 6px rgba(0,0,0,0.9);
                        white-space: nowrap;
                        text-align: center;
                    }
                    .origin-circle, .destination-circle {
                        font-family: sans-serif;
                        font-weight: 900;
                    }
                    .origin-circle {
                        box-sizing: border-box; flex-shrink: 0; width: 32px; height: 32px; border-radius: 50%; font-size: 18px;
                        display: flex; align-items: center; justify-content: center;
                        background: #16A34A; color: #FFFFFF;
                        box-shadow: 0 2px 4px rgba(0,0,0,0.6);
                        margin-top: 4px;
                    }
                    .destination-circle {
                        box-sizing: border-box; flex-shrink: 0; width: 32px; height: 32px; border-radius: 50%; font-size: 18px;
                        display: flex; align-items: center; justify-content: center;
                        background: #DC2626; color: #FFFFFF;
                        box-shadow: 0 2px 4px rgba(0,0,0,0.6);
                    }
                ${if (UiDesign.selectedId(this) == LayoutId.FLOW) "@media all" else "@media not all"} {
                        body, html, #map { background: $mapBgCss; }
                        .leaflet-popup-content-wrapper, .leaflet-popup-tip { background: #FFFFFF; color: #0F172A; }
                        .ride-price-pill { background: #FFFFFF; color: #0F172A; }
                    }
                </style>
            </head>
            <body>
                <div id="map"></div>
                <div id="map-status" role="status">Carregando mapa…</div>
                <script>
                    function initializeMap() {
                    var map = L.map('map', {zoomControl: false}).setView([-23.56168, -46.65598], 13);
                    ${mapProvidersJs}
                    ${regionGeometryJs}

                    function escapeHtml(value) {
                        return String(value).replace(/[&<>"']/g, function(c) {
                            return {'&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'}[c];
                        });
                    }
                    var routeLayers = [];
                    var routeEntries = [];
                    var ROUTE_COLORS = ['#00E5FF', '#22C55E', '#F59E0B', '#EC4899', '#A855F7', '#EAB308', '#14B8A6', '#3B82F6', '#F43F5E'];
                    var allRoutesData = [];
                    var uncertainRideKeys = new Set();
                    window.setUncertainRidePresence = function(items) {
                        uncertainRideKeys = new Set((items || []).map(function(identity){return JSON.stringify(identity);}));
                        routeEntries.forEach(function(entry) {
                            if (entry.setPresenceUncertain) entry.setPresenceUncertain(uncertainRideKeys.has(entry.identity));
                        });
                    };
                    var routeLinesMap = {};
                    var driverLocationMarker = null;
                    var directionPin = null;
                    var pickingDirectionPin = false;
                    var manualViewport = false;
                    var directionPinKey = '';
                    var interestGeneration = 0;
                    var surface = map.getContainer();
                    surface.addEventListener('dblclick', function() { manualViewport = true; });
                    var regionCircle = null, regionCenter = null, regionRadius = 0, regionEditing = false;
                    var regionCenterHandle = null, regionEdgeHandle = null, regionEnabled = false;
                    var regionRouteKey = '', regionFitPending = false, regionFitResizeOnly = false;
                    var regionDrag = false, regionTouch = false;
                    var regionZoom = false, regionWheelTimer = null;
                    var maxDrawRadius = 20000000;
                    function flushRegionFit() {
                        if (!regionFitPending || !regionEnabled || !regionCircle || regionEditing ||
                            regionDrag || regionTouch || regionZoom || regionWheelTimer !== null || pickingDirectionPin) return;
                        regionFitPending = false;
                        if (regionFitResizeOnly && manualViewport) return;
                        if (!regionFitResizeOnly) manualViewport = false;
                        map.fitBounds(regionCircle.getBounds(), {padding: [40, 40], maxZoom: 18, animate: false});
                    }
                    function requestRegionFit(resizeOnly) {
                        if (resizeOnly && manualViewport) return;
                        // A resize may wait for a gesture; never downgrade an existing offer/region update.
                        regionFitResizeOnly = !!resizeOnly && (!regionFitPending || regionFitResizeOnly);
                        regionFitPending = true;
                        flushRegionFit();
                    }
                    map.on('dragstart', function() { manualViewport = true; regionDrag = true; });
                    map.on('dragend', function() { regionDrag = false; flushRegionFit(); });
                    map.on('zoomstart', function() { regionZoom = true; });
                    map.on('zoomend', function() { regionZoom = false; flushRegionFit(); });
                    surface.addEventListener('wheel', function() {
                        manualViewport = true;
                        if (regionWheelTimer !== null) clearTimeout(regionWheelTimer);
                        regionWheelTimer = setTimeout(function() { regionWheelTimer = null; flushRegionFit(); }, 120);
                    }, {passive:true});
                    surface.addEventListener('touchstart', function(event) {
                        if (event.touches.length > 1) { manualViewport = true; regionTouch = true; }
                    }, {passive:true});
                    function endRegionTouch(event) {
                        if (event.touches.length < 2) { regionTouch = false; flushRegionFit(); }
                    }
                    surface.addEventListener('touchend', endRegionTouch, {passive:true});
                    surface.addEventListener('touchcancel', endRegionTouch, {passive:true});
                    function edgeOfRegion(center, radius) {
                        var angle = Math.min(radius, maxDrawRadius) / 6371000;
                        var phi = center[0] * Math.PI / 180;
                        var lat = Math.asin(Math.max(-1, Math.min(1, Math.sin(phi) * Math.cos(angle))));
                        var lon = center[1] + Math.atan2(Math.sin(angle) * Math.cos(phi), Math.cos(angle) - Math.sin(phi) * Math.sin(lat)) * 180 / Math.PI;
                        return [lat * 180 / Math.PI, lon];
                    }
                    function refreshCircle() {
                        if (!regionCircle) {
                            regionCircle = L.circle(regionCenter, {radius:Math.min(regionRadius,maxDrawRadius),color:'#38BDF8',
                                weight:3,fillColor:'#38BDF8',fillOpacity:0.12,interactive:false}).addTo(map);
                        } else {
                            regionCircle.setLatLng(regionCenter);
                            regionCircle.setRadius(Math.min(regionRadius,maxDrawRadius));
                        }
                        regionCircle.bringToBack();
                    }
                    function clearRegionHandles() {
                        if (regionCenterHandle) map.removeLayer(regionCenterHandle);
                        if (regionEdgeHandle) map.removeLayer(regionEdgeHandle);
                        regionCenterHandle = regionEdgeHandle = null;
                    }
                    function makeRegionHandle(coords, label, symbol) {
                        var icon = L.divIcon({className:'', iconSize:[48,48],iconAnchor:[24,24],
                            html:'<div style="box-sizing:border-box;width:48px;height:48px;border-radius:50%;background:#075985;color:white;border:3px solid white;display:grid;place-items:center;font-size:23px">' + symbol + '</div>'});
                        return L.marker(coords, {icon:icon,draggable:true,autoPan:true,title:label,zIndexOffset:2200}).addTo(map);
                    }
                    function sendRegionPreview() {
                        if (AndroidBridge.onRegionPreview) AndroidBridge.onRegionPreview(regionCenter[0], regionCenter[1], regionRadius);
                    }
                    window.setRegionFilter = function(enabled, center, radiusMeters, editing) {
                        var wasEnabled = regionEnabled, wasEditing = regionEditing;
                        var oldCenter = regionCenter, oldRadius = regionRadius;
                        regionEnabled = !!enabled;
                        regionEditing = !!editing;
                        if (!Array.isArray(center) || !Number.isFinite(center[0]) || !Number.isFinite(center[1]) ||
                            Math.abs(center[0]) > 90 || Math.abs(center[1]) > 180 ||
                            !Number.isFinite(radiusMeters) || radiusMeters <= 0 || (!enabled && !editing)) {
                            clearRegionHandles();
                            if (regionCircle) map.removeLayer(regionCircle);
                            regionCircle = null;
                            regionCenter = null;
                            regionFitPending = false;
                            return;
                        }
                        regionCenter = center.slice();
                        regionRadius = radiusMeters;
                        refreshCircle();
                        if (editing) {
                            if (!regionCenterHandle) {
                                regionCenterHandle = makeRegionHandle(center, 'Mover centro da região', '⊕');
                                regionEdgeHandle = makeRegionHandle(edgeOfRegion(center,radiusMeters), 'Ajustar raio da região', '↔');
                                regionCenterHandle.on('drag', function() {
                                    var p = regionCenterHandle.getLatLng();
                                    regionCenter = [p.lat, ((p.lng + 180) % 360 + 360) % 360 - 180];
                                    refreshCircle();
                                    regionEdgeHandle.setLatLng(edgeOfRegion(regionCenter,regionRadius));
                                });
                                regionEdgeHandle.on('drag', function() {
                                    var p = regionEdgeHandle.getLatLng();
                                    var radius = map.distance(regionCenter, p);
                                    if (Number.isFinite(radius) && radius > 0) { regionRadius = radius; refreshCircle(); }
                                });
                                regionCenterHandle.on('dragend', sendRegionPreview);
                                regionEdgeHandle.on('dragend', function() {
                                    regionEdgeHandle.setLatLng(edgeOfRegion(regionCenter,regionRadius));
                                    sendRegionPreview();
                                });
                            } else {
                                regionCenterHandle.setLatLng(center);
                                regionEdgeHandle.setLatLng(edgeOfRegion(center,radiusMeters));
                            }
                        } else {
                            clearRegionHandles();
                            if (!wasEnabled || wasEditing || oldRadius !== radiusMeters || !oldCenter ||
                                oldCenter[0] !== center[0] || oldCenter[1] !== center[1]) requestRegionFit();
                        }
                    };
                    function updateRegionRouteKey(identities) {
                        var key = JSON.stringify(Array.from(new Set(identities)).sort());
                        if (key === regionRouteKey) return;
                        var hadKey = regionRouteKey !== '';
                        regionRouteKey = key;
                        if (regionEnabled && (hadKey || identities.length)) requestRegionFit();
                    }
                    function fitOverview() {
                        if (regionEnabled && regionCircle) return;
                        if (pickingDirectionPin || manualViewport) return;
                        var layers = routeLayers.slice();
                        if (driverLocationMarker) layers.push(driverLocationMarker);
                        if (directionPin) layers.push(directionPin);
                        if (!layers.length) return;
                        var bounds = new L.featureGroup(layers).getBounds();
                        if (bounds.isValid()) map.fitBounds(bounds, {padding: [45, 45], maxZoom: 16, animate: false});
                    }
                    window.setDirectionPin = function(picking, point) {
                        pickingDirectionPin = picking;
                        map.getContainer().style.cursor = picking ? 'crosshair' : '';
                        var nextKey = point ? JSON.stringify(point) : '';
                        if (nextKey !== directionPinKey) {
                            directionPinKey = nextKey;
                            manualViewport = false;
                            if (directionPin) { map.removeLayer(directionPin); directionPin = null; }
                            if (point) directionPin = L.marker(point, {interactive: false, zIndexOffset: 1900}).addTo(map);
                        }
                        if (!picking) flushRegionFit();
                        fitOverview();
                    };
                    map.on('click', function(event) {
                        if (!pickingDirectionPin || !event.latlng || !Number.isFinite(event.latlng.lat) ||
                            !Number.isFinite(event.latlng.lng) || !AndroidBridge.proposeDirectionPin) return;
                        pickingDirectionPin = false;
                        AndroidBridge.proposeDirectionPin(event.latlng.lat, event.latlng.lng);
                    });

                    function updateDriverLocation(lat, lng) {
                        if (!Number.isFinite(lat) || !Number.isFinite(lng) || (lat === 0 && lng === 0)) return;
                        var userIcon = L.divIcon({
                            className: '',
                            html: '<div style="display:flex;align-items:center;justify-content:center;box-sizing:border-box;width:30px;height:30px;background:#2563EB;border:2px solid #FFFFFF;border-radius:50%;box-shadow:0 2px 4px rgba(0,0,0,0.6);font-size:18px;">🚘</div>',
                            iconSize: [30, 30],
                            iconAnchor: [15, 15]
                        });
                        if (driverLocationMarker) {
                            driverLocationMarker.setLatLng([lat, lng]);
                        } else {
                            driverLocationMarker = L.marker([lat, lng], {icon: userIcon, zIndexOffset: 2000}).addTo(map)
                                .bindPopup('<b>🚘 Minha Localização Atual (Motorista)</b>');
                        }
                        if (directionPin) fitOverview();
                    }

                                function isRealAddressJS(addr) {
                                    if (!addr || typeof addr !== 'string') return false;
                                    var raw = addr.trim();
                                    if (raw.length < 3) return false;
                                    var lower = raw.toLowerCase();
                                    if (lower.indexOf('definir') !== -1 ||
                                        lower.indexOf('escolher no mapa') !== -1 ||
                                        lower.indexOf('no mapa') !== -1 ||
                                        lower.indexOf('informado no app') !== -1 ||
                                        lower.indexOf('não especificado') !== -1 ||
                                        lower.indexOf('nao especificado') !== -1 ||
                                        lower.indexOf('não capturado') !== -1 ||
                                        lower.indexOf('nao capturado') !== -1 ||
                                        lower.indexOf('não identificado') !== -1 ||
                                        lower.indexOf('nao identificado') !== -1 ||
                                        lower.indexOf('sem destino') !== -1 ||
                                        lower.indexOf('endereço de') !== -1) {
                                        return false;
                                    }
                                    return true;
                                }


                    var streetRequests = new Map();
                    // Keep resolved street geometry separately so a reorder can immediately
                    // repaint its color without replacing a completed line with an empty one.
                    var streetResults = new Map();
                    function streetGeometry(url) {
                        if (streetResults.has(url)) return Promise.resolve(streetResults.get(url));
                        if (streetRequests.has(url)) return streetRequests.get(url);
                        var controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
                        var timeout = controller ? setTimeout(function() { controller.abort(); }, 7000) : null;
                        var request = fetch(url, controller ? {signal: controller.signal} : undefined)
                            .then(function(res) { return res.json(); })
                            .then(function(data) {
                                if (timeout !== null) clearTimeout(timeout);
                                if (!data || !data.routes || !data.routes.length) {
                                    streetRequests.delete(url);
                                    return [];
                                }
                                var coords = data.routes[0].geometry.coordinates.map(function(c) { return [c[1], c[0]]; });
                                streetRequests.delete(url);
                                if (coords.length) {
                                    if (streetResults.size >= 48) streetResults.delete(streetResults.keys().next().value);
                                    streetResults.set(url, coords);
                                }
                                return coords;
                            }).catch(function() {
                                if (timeout !== null) clearTimeout(timeout);
                                streetRequests.delete(url);
                                return [];
                            });
                        if (streetRequests.size >= 48) streetRequests.delete(streetRequests.keys().next().value);
                        streetRequests.set(url, request);
                        return request;
                    }

                    var regionProofBatch = null;
                    function geometryUrl(r) {
                        return 'https://router.project-osrm.org/route/v1/driving/' + r.pLng + ',' + r.pLat + ';' + r.dLng + ',' + r.dLat + '?overview=full&geometries=geojson';
                    }
                    function reportRegionProof(batch) {
                        if (batch !== regionProofBatch || !AndroidBridge.onRegionGeometryVerdicts) return;
                        var ids = [], pending = false, retry = false;
                        batch.rows.forEach(function(row) {
                            var entry = batch.entries.get(row.regionId);
                            if (entry.coords) ids.push(row.regionId);
                            if (!entry.done) pending = true;
                            if (entry.retry) retry = true;
                        });
                        AndroidBridge.onRegionGeometryVerdicts(batch.token,JSON.stringify({inside:ids,pending:pending,retry:retry}));
                    }
                    window.verifyRegionGeometry = function(token, center, radiusMeters, json) {
                        var rows;
                        try { rows = JSON.parse(json); } catch(e) { return; }
                        var scope = JSON.stringify([center,radiusMeters]);
                        var batch = regionProofBatch;
                        if (!batch || batch.scope !== scope) batch = {scope:scope,entries:new Map()};
                        batch.token = token;
                        batch.rows = rows;
                        regionProofBatch = batch;
                        var wanted = new Set(rows.map(function(row) { return row.regionId; }));
                        batch.entries.forEach(function(entry,id) { if (!wanted.has(id)) batch.entries.delete(id); });
                        rows.forEach(function(row) {
                            var id = row.regionId;
                            var previous = batch.entries.get(id);
                            if (previous && (!previous.retry || Date.now() < previous.retryAt)) return;
                            var entry = {done:false,coords:null,retry:false,retryAt:0};
                            batch.entries.set(id,entry);
                            streetGeometry(geometryUrl(row)).then(function(coords) {
                                if (batch !== regionProofBatch || batch.entries.get(id) !== entry) return;
                                entry.retry = !coords || !coords.length;
                                entry.retryAt = Date.now() + 20000;
                                entry.done = true;
                                if (regionGeometryInside(center,radiusMeters,coords) &&
                                    map.distance([row.pLat,row.pLng],coords[0]) <= 100 &&
                                    map.distance([row.dLat,row.dLng],coords[coords.length-1]) <= 100 &&
                                    regionGeometryInside(center,radiusMeters,[[row.pLat,row.pLng],coords[0]]) &&
                                    regionGeometryInside(center,radiusMeters,[coords[coords.length-1],[row.dLat,row.dLng]])) entry.coords = coords;
                                reportRegionProof(batch);
                            }).catch(function() {
                                if (batch !== regionProofBatch || batch.entries.get(id) !== entry) return;
                                entry.done = entry.retry = true;
                                entry.retryAt = Date.now() + 20000;
                                reportRegionProof(batch);
                            });
                        });
                        reportRegionProof(batch);
                    };
                    function projectRegionGeometry(batch, ids) {
                        if (!batch) return;
                        var verified = new Map();
                        var rowById = new Map(batch.rows.map(function(r) { return [r.regionId,r]; }));
                        var rows = ids.map(function(id) {
                            var r = rowById.get(id), entry = batch.entries.get(id);
                            if (!r || !entry || !entry.coords) return null;
                            verified.set(id,entry.coords);
                            return r;
                        }).filter(Boolean);
                        var visibleKey = JSON.stringify(rows.map(function(r){return r.regionId;}));
                        if (visibleKey === batch.renderedKey) return;
                        batch.renderedKey = visibleKey;
                        updateMultiRouteMap(JSON.stringify(rows),verified);
                    }
                    // Drop obsolete layers in the latest card order without waiting for new geometry.
                    window.retainRegionGeometry = function(ids) {
                        projectRegionGeometry(regionProofBatch,ids);
                    };
                    window.commitRegionGeometry = function(token, ids) {
                        var batch = regionProofBatch;
                        if (!batch || batch.token !== token) return;
                        projectRegionGeometry(batch,ids);
                    };
                    var lastRouteJson = '[]';
                    var needsStreetRetry = false;
                    window.addEventListener('online', function() {
                        if (needsStreetRetry) updateMultiRouteMap(lastRouteJson);
                    });
                    function updateMultiRouteMap(routesJsonStr, approvedGeometry) {
                        lastRouteJson = approvedGeometry ? '[]' : routesJsonStr;
                        if (!approvedGeometry) regionProofBatch = null;
                        needsStreetRetry = false;
                        var routes = [];
                        try {
                            routes = JSON.parse(routesJsonStr);
                        } catch(e) {
                            console.error(e);
                            return;
                        }

                        if (!routes || routes.length === 0) {
                            routeLayers.forEach(function(layer) { map.removeLayer(layer); });
                            routeLayers = [];
                            routeEntries = [];
                            routeLinesMap = {};
                            allRoutesData = [];
                            updateRegionRouteKey([]);
                            fitOverview();
                            return;
                        }

                        var previousEntries = routeEntries;
                        var nextEntries = [];
                        var regionIdentities = [];
                        // Geometry belongs to a unique ride, not its current list slot.
                        // A real reorder changes rank/color and click index, not the
                        // completed geometry or already pending lookup of another ride.
                        var keys = routes.map(function(r) {
                            return JSON.stringify([r.pickup,r.dropoff,r.price,r.pLat,r.pLng,
                                r.dLat,r.dLng,r.pApprox,r.dApprox,r.pScope,r.dScope,r.regionUnverified,
                                approvedGeometry ? r.regionId : null]);
                        });
                        routeEntries = nextEntries;
                        for (var idx = 0; idx < routes.length; idx++) {
                            (function(idx) {
                                var r = routes[idx];
                                var color = ROUTE_COLORS[idx % ROUTE_COLORS.length];
                                var key = keys[idx];
                                var matches = previousEntries.filter(function(entry) { return entry.key === key; });
                                var previous = keys.filter(function(k) { return k === key; }).length === 1 && matches.length === 1
                                    ? matches[0] : null;
                                if (previous && !previous.failed) {
                                    previous.index = idx;
                                    nextEntries[idx] = previous;
                                    previous.recolor(color);
                                    if (previous.hasEndpoints) regionIdentities.push(JSON.stringify([r.pickup,r.dropoff,r.price]));
                                    return;
                                }
                                var identity = JSON.stringify([r.pickup,r.dropoff,r.price]);
                                var entry = {key:key,index:idx,color:color,layers:[],line:null,failed:false,hasEndpoints:false,lineReady:false,drawReported:false,
                                    identity:identity,uncertain:uncertainRideKeys.has(identity)};
                                function reportDrawn() {
                                    if (!entry.lineReady || entry.drawReported || routeEntries[entry.index] !== entry) return;
                                    entry.drawReported = true;
                                    var current = allRoutesData[entry.index];
                                    if (current && current.captureGeneration && AndroidBridge.onRouteDrawn)
                                        AndroidBridge.onRouteDrawn(current.captureGeneration, current.captureAt, entry.index);
                                }
                                entry.reportDrawn = reportDrawn;
                                nextEntries[idx] = entry;
                                var fare = Number(r.price).toLocaleString('pt-BR', {style: 'currency', currency: 'BRL'});
                                function selectOriginalRide(event) {
                                    if (event && event.originalEvent && event.originalEvent.preventDefault) {
                                        event.originalEvent.preventDefault();
                                    }
                                    if (routeEntries[entry.index] !== entry || entry.uncertain || r.regionUnverified || pickingDirectionPin || regionEditing) return;
                                    // Native validation uses ORIGINAL text identity and current list geometry.
                                    // Map coordinates (including approximation or a missing endpoint) cannot identify the offer.
                                    if (window.AndroidBridge && AndroidBridge.openRide) {
                                        AndroidBridge.openRide(JSON.stringify({pickup: r.pickup, dropoff: r.dropoff, price: r.price}));
                                    }
                                    window.focusRouteByIdx(entry.index);
                                }

                                var pickupArrow = r.pApprox ? '~' : '&#8593;';
                                var dropoffArrow = r.dApprox ? '~' : '&#8595;';

                                function pickupIconFor(newColor) {
                                    var nameHtml = '<div class="ride-price-pill" style="border-color: ' + newColor + ';">' +
                                        escapeHtml(fare) + (r.pApprox ? ' · aproximado' : '') + (r.regionUnverified ? ' · Não verificada' : '') + (entry.uncertain ? ' · Presença incerta' : '') + '</div>';
                                    var pickupHtml = '<div class="ride-marker-container">' + nameHtml +
                                        '<div class="origin-circle" style="background-color: #16A34A; border: 2px solid ' + newColor + ';">' + pickupArrow + '</div></div>';
                                    return L.divIcon({className:'',html:pickupHtml,iconSize:[32,32],iconAnchor:[16,16]});
                                }
                                function dropoffIconFor(newColor) {
                                    var dropoffHtml = '<div class="destination-circle" style="background-color: #DC2626; border: 2px solid ' +
                                        newColor + ';">' + dropoffArrow + '</div>' +
                                        (r.regionUnverified ? '<div class="ride-price-pill">Não verificada</div>' : '');
                                    return L.divIcon({className:'',html:dropoffHtml,iconSize:[32,32],iconAnchor:[16,16]});
                                }
                                var pMarker = null, dMarker = null;
                                entry.recolor = function(newColor) {
                                    if (entry.color === newColor) return;
                                    entry.color = newColor;
                                    if (pMarker) pMarker.setIcon(pickupIconFor(newColor));
                                    if (dMarker) dMarker.setIcon(dropoffIconFor(newColor));
                                    if (entry.line) entry.line.setStyle({color:newColor});
                                };

                                entry.setPresenceUncertain = function(uncertain) {
                                    if (entry.uncertain === uncertain) return;
                                    entry.uncertain = uncertain;
                                    if (pMarker) pMarker.setIcon(pickupIconFor(entry.color));
                                    if (entry.line) entry.line.setStyle({dashArray: uncertain ? '8 8' : null,opacity: uncertain ? 0.60 : 0.95});
                                };
                                var hasPickup = approvedGeometry || (r.pLat && r.pLng && Math.abs(r.pLat) > 0.001 && Math.abs(r.pLng) > 0.001 && isRealAddressJS(r.pickup));
                                var hasDropoff = approvedGeometry || (r.dLat && r.dLng && Math.abs(r.dLat) > 0.001 && Math.abs(r.dLng) > 0.001 && isRealAddressJS(r.dropoff));

                                entry.hasEndpoints = hasPickup || hasDropoff;
                                if (entry.hasEndpoints) regionIdentities.push(JSON.stringify([r.pickup,r.dropoff,r.price]));
                                if (hasPickup) {
                                    pMarker = L.marker([r.pLat, r.pLng], {icon: pickupIconFor(color)})
                                        .bindTooltip('<b>🟢 EMBARQUE • ' + escapeHtml(fare) + '</b><br>📍 ' + escapeHtml(r.pickup) + (r.pApprox ? (r.pScope === 'rua' ? '<br>Ponto na rua · aproximado, sem número' : '<br>Centro do bairro · aproximado') : ''), {sticky: true}).on('click', selectOriginalRide);
                                    entry.layers.push(pMarker);
                                }

                                if (hasDropoff) {
                                    dMarker = L.marker([r.dLat, r.dLng], {icon: dropoffIconFor(color)})
                                        .bindTooltip('<b>🔴 DESEMBARQUE • ' + escapeHtml(fare) + '</b><br>🏁 ' + escapeHtml(r.dropoff) + (r.dApprox ? (r.dScope === 'rua' ? '<br>Ponto na rua · aproximado, sem número' : '<br>Centro do bairro · aproximado') : ''), {sticky: true}).on('click', selectOriginalRide);
                                    entry.layers.push(dMarker);
                                }

                                // A neighborhood center is a hint, not an endpoint for a street route.
                                if (hasPickup && hasDropoff && !r.pApprox && !r.dApprox) {
                                    var osrmUrl = geometryUrl(r);
                                    // Keep a hit target available immediately, but do not draw a
                                    // misleading straight route while the street geometry is loading.
                                    var line = L.polyline([], {
                                        color: color,
                                        weight: 8,
                                        opacity: entry.uncertain ? 0.60 : 0.95,
                                        dashArray: entry.uncertain ? '8 8' : null,
                                        smoothFactor: 1
                                    });
                                    line.bindTooltip(escapeHtml(fare) + (r.regionUnverified ? ' · Não verificada' : ''), {permanent: false, sticky: true}).on('click', selectOriginalRide);
                                    entry.layers.push(line);
                                    entry.line = line;
                                    if (approvedGeometry) {
                                        var verifiedCoords = approvedGeometry.get(r.regionId);
                                        line.setLatLngs(verifiedCoords);
                                        entry.lineReady = !!(verifiedCoords && verifiedCoords.length);
                                        return;
                                    }
                                    if (streetResults.has(osrmUrl)) {
                                        var cachedCoords = streetResults.get(osrmUrl);
                                        line.setLatLngs(cachedCoords);
                                        entry.lineReady = !!cachedCoords.length;
                                        return;
                                    }
                                    streetGeometry(osrmUrl).then(function(latlngs) {
                                        // An unchanged slot remains valid across other route completions.
                                        // A removed/replaced slot cannot update its obsolete layer.
                                        if (routeEntries[entry.index] !== entry) return;
                                        line.setLatLngs(latlngs);
                                        if (!latlngs.length) { entry.failed = true; needsStreetRetry = true; }
                                        else {
                                            entry.lineReady = true;
                                            reportDrawn();
                                            if (directionPin) fitOverview();
                                        }
                                    });
                                }
                            })(idx);
                        }

                        previousEntries.forEach(function(entry,index) {
                            if (nextEntries.indexOf(entry)<0) entry.layers.forEach(function(layer) { map.removeLayer(layer); });
                        });
                        routeLayers = [];
                        routeLinesMap = {};
                        allRoutesData = routes;
                        nextEntries.forEach(function(entry,index) {
                            entry.layers.forEach(function(layer) {
                                routeLayers.push(layer);
                                if (previousEntries.indexOf(entry)<0) layer.addTo(map);
                            });
                            if (entry.line) routeLinesMap[index] = entry.line;
                            entry.reportDrawn();
                        });
                        if (regionCircle) regionCircle.bringToBack();
                        updateRegionRouteKey(regionIdentities);
                        fitOverview();
                    }

                    function focusRouteByIdx(idx) {
                        if (idx >= 0 && idx < allRoutesData.length) {
                            var r = allRoutesData[idx];
                            var hasPickup = r.pLat && r.pLng && Math.abs(r.pLat) > 0.001 && isRealAddressJS(r.pickup);
                            var hasDropoff = r.dLat && r.dLng && Math.abs(r.dLat) > 0.001 && isRealAddressJS(r.dropoff);
                            if (hasPickup || hasDropoff) manualViewport = true;
                            if (hasPickup && hasDropoff) {
                                map.flyTo([(r.pLat + r.dLat)/2, (r.pLng + r.dLng)/2], 14, {duration: 0.8});
                            } else if (hasPickup) {
                                map.flyTo([r.pLat, r.pLng], 15, {duration: 0.8});
                            } else if (hasDropoff) {
                                map.flyTo([r.dLat, r.dLng], 15, {duration: 0.8});
                            }
                            if (routeLinesMap[idx]) {
                                routeLinesMap[idx].setStyle({weight: 9, opacity: 1.0});
                                routeLinesMap[idx].bringToFront();
                            }
                        }
                    }
                    window.setMapProvider = setMapProvider;
                    window.updateDriverLocation = updateDriverLocation;
                    function updateInterestPoints(pointsJson, selectedAddress) {
                        var points = [];
                        try { points = JSON.parse(pointsJson) || []; } catch(e) { return; }
                        var selectedKey = (selectedAddress || '').trim().toLocaleLowerCase();
                        var generation = ++interestGeneration;
                        if (window.interestPointLayers) {
                            window.interestPointLayers.forEach(function(layer) { map.removeLayer(layer); });
                        }
                        window.interestPointLayers = [];
                        points.forEach(function(point) {
                            // The active destination uses the Android filter's coordinates, not a second search.
                            if (!point.visible || !point.address ||
                                String(point.address).trim().toLocaleLowerCase() === selectedKey) return;
                            var query = encodeURIComponent(point.address);
                            fetch('https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=' + query, {headers: {'Accept-Language': 'pt-BR'}})
                                .then(function(res) { return res.json(); })
                                .then(function(results) {
                                    if (generation !== interestGeneration || !results || !results.length) return;
                                    var lat = Number(results[0].lat), lng = Number(results[0].lon);
                                    if (!Number.isFinite(lat) || !Number.isFinite(lng)) return;
                                    var icon = L.divIcon({
                                        className: '',
                                        html: '<div style="width:38px;height:38px;border-radius:50%;background:#0F172A;border:2px solid #38BDF8;display:flex;align-items:center;justify-content:center;font-size:20px;box-shadow:0 2px 6px rgba(0,0,0,.55);">' + escapeHtml(point.icon || '📍') + '</div>',
                                        iconSize: [38,38], iconAnchor: [19,19]
                                    });
                                    var marker = L.marker([lat, lng], {icon: icon})
                                        .bindTooltip('<b>' + escapeHtml(point.name || 'Ponto de interesse') + '</b><br>' + escapeHtml(point.address), {sticky:true})
                                        .addTo(map);
                                    window.interestPointLayers.push(marker);
                                }).catch(function() {});
                        });
                    }
                    window.updateMultiRouteMap = updateMultiRouteMap;
                    window.updateInterestPoints = updateInterestPoints;
                    window.focusRouteByIdx = focusRouteByIdx;
                    window.addEventListener('resize', function() {
                        map.invalidateSize();
                        if (regionEnabled && regionCircle && !regionEditing) requestRegionFit(true);
                    });
                    AndroidBridge.onMapReady();
                    if (AndroidBridge.onInterestPointsReady) AndroidBridge.onInterestPointsReady();
                    }
                    var leafletAttempt = 0;
                    var mapInitialized = false;
                    function loadLeaflet() {
                        var hosts = ['https://unpkg.com/leaflet@1.9.4/dist/', 'https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/'];
                        if (leafletAttempt >= hosts.length) {
                            document.getElementById('map-status').textContent = 'Não foi possível carregar o mapa. Verifique a conexão e toque aqui para tentar novamente.';
                            document.getElementById('map-status').onclick = function() { leafletAttempt = 0; loadLeaflet(); };
                            return;
                        }
                        var host = hosts[leafletAttempt++];
                        var css = document.createElement('link'); css.rel = 'stylesheet'; css.href = host + 'leaflet.css';
                        document.head.appendChild(css);
                        var script = document.createElement('script');
                        script.src = host + 'leaflet.js';
                        var finished = false;
                        function failed() {
                            if (finished || mapInitialized) return;
                            finished = true;
                            loadLeaflet();
                        }
                        var timeout = setTimeout(failed, 10000);
                        script.onload = function() {
                            clearTimeout(timeout);
                            finished = true;
                            if (!mapInitialized) {
                                mapInitialized = true;
                                initializeMap();
                            }
                        };
                        script.onerror = function() { clearTimeout(timeout); failed(); };
                        document.head.appendChild(script);
                    }
                    loadLeaflet();
                </script>
            </body>
            </html>
        """.trimIndent()

        // getUrl() exposes the history URL, not the base URL for an inline document.
        webView.loadDataWithBaseURL(MAP_PAGE_URL, mapHtml, "text/html", "UTF-8", MAP_PAGE_URL)
    }

    private fun setupLocationTracking() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                LOCATION_PERMISSION_REQUEST_CODE
            )
            return
        }

        try {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val locationListener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val wasUsable = DirectionLocation.current(this@MainActivity, now) != null
                    DirectionLocation.observe(location)
                    if (!wasUsable && settingsManager.getDestinationDirectionFilterEnabled() &&
                        DirectionLocation.current(this@MainActivity, now) != null) {
                        UberAccessibilityService.triggerScan(this@MainActivity)
                    }
                    showLocatedDriver(location)
                }
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }

            if (locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                currentLocationListener = locationListener
                locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000L, 0f, locationListener)
                val lastGps = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                if (lastGps != null) {
                    DirectionLocation.observe(lastGps)
                    showLocatedDriver(lastGps)
                }
            }
            if (locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true) {
                currentLocationListener = locationListener
                locationManager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, locationListener)
                val lastNet = locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (lastNet != null) DirectionLocation.observe(lastNet)
                if (lastNet != null && userLat == null) showLocatedDriver(lastNet)
            }
        } catch (e: Exception) {
            Log.e("Location", "Error setting up location listener: ${e.message}")
        }
    }

    private fun showLocatedDriver(location: Location) {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val gps = location.provider == LocationManager.GPS_PROVIDER
        if (!gps && location.provider != LocationManager.NETWORK_PROVIDER) return
        val accuracy = location.accuracy.toDouble().takeIf { location.hasAccuracy() }
        val fix = RegionUiSafety.recordMarker(location.latitude, location.longitude, location.time,
            accuracy, gps, androidx.core.location.LocationCompat.isMock(location), fine) ?: return
        if (gps && !fix.approximate && location.elapsedRealtimeNanos in 1L..android.os.SystemClock.elapsedRealtimeNanos() &&
            location.elapsedRealtimeNanos >= (lastRegionGps?.elapsedRealtimeNanos ?: 0L)) {
            lastRegionGps = Location(location)
        }
        displayedRegionMarker = fix
        userLat = fix.point.latitude
        userLng = fix.point.longitude
        updateDriverLocationOnMap(fix.point.latitude, fix.point.longitude)

        // One private point, no route history; application backup is disabled.
        val previous = RegionUiSafety.decodeLastMarker(regionMarkerHistory.getString("last_fix", null))
        if (previous == null || (fix.timeMs >= previous.timeMs &&
                (fix.point != previous.point || fix.gps != previous.gps || fix.approximate != previous.approximate || fix.requiresFinePermission != previous.requiresFinePermission))) {
            regionMarkerHistory.edit().putString("last_fix", RegionUiSafety.encodeLastMarker(fix)).apply()
        }
    }

    private fun updateDriverLocationOnMap(lat: Double, lng: Double) {
        if (isMapLoaded) {
            runOnUiThread {
                webView.evaluateJavascript("updateDriverLocation($lat, $lng)", null)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                setupLocationTracking()
            }
        }
    }

    private data class MapPoint(
        val lat: Double, val lng: Double, val approximate: Boolean = false,
        val regionVerified: Boolean = false, val regionChecked: Boolean = false
    )
    private data class MapInput(val pickup: String, val dropoff: String, val price: Double)
    private val geocodeCache = ConcurrentHashMap<String, MapPoint>()
    private val mapGeocoder = java.util.concurrent.ThreadPoolExecutor(
        // Four configured rides, two independent endpoint lookups each.
        // Public geocoder access is still serialized by PublicGeocoderThrottle.
        8, 8, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>()
    )
    private data class MapLookupKey(val address: String, val verifyRegion: Boolean)
    private class MapLookup {
        var future: java.util.concurrent.Future<*>? = null
        val listeners = mutableListOf<(MapPoint?) -> Unit>()
    }
    // UI-thread ownership: a new capture replaces listeners, not a valid in-flight address lookup.
    private val mapLookups = mutableMapOf<MapLookupKey, MapLookup>()

    private fun retainMapLookups(wanted: Set<MapLookupKey>) {
        val retired = mapLookups.keys.filter { it !in wanted }
        retired.forEach { mapLookups.remove(it)?.future?.cancel(true) }
        mapLookups.values.forEach { it.listeners.clear() }
        mapGeocoder.purge()
    }

    private fun requestMapLookup(key: MapLookupKey, timingGeneration: Long, onResult: (MapPoint?) -> Unit) {
        val existing = mapLookups[key]
        if (existing != null) {
            existing.listeners.add(onResult)
            return
        }
        val pending = MapLookup()
        pending.listeners.add(onResult)
        mapLookups[key] = pending
        pending.future = mapGeocoder.submit {
            val started = android.os.SystemClock.elapsedRealtime()
            val point = runCatching { resolveCoordinates(key.address, verifyRegion = key.verifyRegion) }.getOrNull()
            Log.d("AnalyzerTiming", "gen=$timingGeneration phase=geocode elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started} success=${point != null}")
            runOnUiThread {
                if (mapLookups[key] !== pending || isDestroyed) return@runOnUiThread
                mapLookups.remove(key)
                pending.listeners.toList().forEach { it(point) }
            }
        }
    }

    private var lastMapInputs: List<MapInput>? = null
    private var nextMapRetryAt = Long.MAX_VALUE
    @Volatile private var routeRenderGeneration = 0L
    private var verifiedDirectionPoint: Pair<String, DirectionPoint>? = null

    private fun updateInterestPointsOnMap() {
        if (!::webView.isInitialized || !isMapLoaded) return
        val payload = JSONObject.quote(settingsManager.getMapInterestPoints())
        val activeFocus = settingsManager.getSelectedDestinationFilterAddress()
            .takeIf { settingsManager.getDestinationDirectionFilterEnabled() }
        val focusPayload = activeFocus?.takeIf { it.isNotBlank() && DirectionFilterPolicy.pointFromKey(it) == null }
            ?.let { JSONObject.quote(it) } ?: "null"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) webView.evaluateJavascript("updateInterestPoints($payload, $focusPayload)", null)
        else webView.loadUrl("javascript:updateInterestPoints($payload, $focusPayload);")
    }

    private fun showInterestPointsDialog() {
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val points = try { JSONArray(settingsManager.getMapInterestPoints()) } catch (_: Exception) { JSONArray() }
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(8)) }
        val name = EditText(this).apply { hint = "Nome do ponto (ex.: Área de trabalho)" }
        val address = EditText(this).apply { hint = "Endereço"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val icon = EditText(this).apply { hint = "Ícone (ex.: 🏠, ⭐, ⛽, 📍)"; setText("📍") }
        container.addView(TextView(this).apply { text = "📍 Pontos de interesse"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD })
        container.addView(name); container.addView(address); container.addView(icon)
        val visibility = androidx.appcompat.widget.SwitchCompat(this).apply { text = "Visível no mapa"; isChecked = true }
        container.addView(visibility)
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (i in 0 until points.length()) {
            val p = points.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val label = TextView(this).apply { text = (p.optString("icon","📍") + " " + p.optString("name","Ponto")); setTextColor(UiDesign.palette(this@MainActivity).text); layoutParams = LinearLayout.LayoutParams(0,-2,1f) }
            val toggle = androidx.appcompat.widget.SwitchCompat(this).apply { isChecked = p.optBoolean("visible", true) }
            val remove = Button(this).apply { text = "✕"; setOnClickListener { points.remove(i); settingsManager.setMapInterestPoints(points.toString()); dialog?.dismiss(); showInterestPointsDialog() } }
            toggle.setOnCheckedChangeListener { _, checked -> p.put("visible", checked); settingsManager.setMapInterestPoints(points.toString()); updateInterestPointsOnMap() }
            row.addView(label); row.addView(toggle); row.addView(remove); list.addView(row)
        }
        container.addView(list)
        dialog = androidx.appcompat.app.AlertDialog.Builder(this).setView(container).setNegativeButton("Fechar", null).setPositiveButton("Adicionar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (name.text.toString().trim().isBlank() || address.text.toString().trim().isBlank()) { Toast.makeText(this, "Informe o nome e o endereço.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                points.put(JSONObject().apply { put("name", name.text.toString().trim()); put("address", address.text.toString().trim()); put("icon", icon.text.toString().trim().ifBlank { "📍" }); put("visible", visibility.isChecked) })
                settingsManager.setMapInterestPoints(points.toString()); updateInterestPointsOnMap(); dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun updateDirectionPinUi() {
        if (!::webView.isInitialized || !isMapLoaded) return
        val key = settingsManager.getSelectedDestinationFilterAddress()
        val point = if (settingsManager.getDestinationDirectionFilterEnabled()) {
            DirectionFilterPolicy.pointFromKey(key) ?: verifiedDirectionPoint?.takeIf { it.first == key }?.second
        } else null
        val payload = point?.let { JSONArray().put(it.latitude).put(it.longitude).toString() } ?: "null"
        webView.evaluateJavascript("setDirectionPin($pickingDirectionPoint, $payload)", null)
    }

    private fun applyDirectionTarget(target: String) {
        if (DirectionFilterPolicy.pointFromKey(target) == null) settingsManager.saveDestinationFilterAddress(target)
        latestRoutesDirectionFilterAddress = null
        settingsManager.setSelectedDestinationFilterAddress(target)
        settingsManager.setDestinationDirectionFilterEnabled(true)
        updateInterestPointsOnMap()
        updateDirectionPinUi()
        displayRoutesOnMap(latestCapturedRoutes)
        UberAccessibilityService.triggerScan(this)
        Toast.makeText(this, "Filtro por direção ativado", Toast.LENGTH_SHORT).show()
    }

    private fun showDestinationDirectionFilterDialog() {
        val dp = { value: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt() }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        content.addView(TextView(this).apply {
            text = "Escolha um endereço ou marque um ponto no mapa. Ofertas que te deixam mais longe podem ser dispensadas."
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            textSize = 13f
            setPadding(0, 0, 0, dp(8))
        })

        val addressGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val savedAddresses = settingsManager.getDestinationFilterAddressHistory()
        val savedAddressButtons = mutableListOf<RadioButton>()
        savedAddresses.forEach { address ->
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = address
                setTextColor(UiDesign.palette(this@MainActivity).text)
                textSize = 14f
                isChecked = address.equals(settingsManager.getSelectedDestinationFilterAddress(), ignoreCase = true)
            }
            savedAddressButtons.add(option)
            addressGroup.addView(option)
        }
        if (savedAddresses.isEmpty()) {
            addressGroup.addView(TextView(this).apply {
                text = "Ainda não há endereços salvos. Cadastre o primeiro abaixo."
                setTextColor(UiDesign.palette(this@MainActivity).secondary)
                textSize = 13f
                setPadding(0, dp(4), 0, dp(8))
            })
        }
        content.addView(addressGroup)

        content.addView(TextView(this).apply {
            text = "Novo endereço"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(4))
        })
        val newAddressInput = EditText(this).apply {
            hint = "Digite o endereço de referência"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            setHintTextColor(UiDesign.palette(this@MainActivity).secondary)
            setBackgroundColor(UiDesign.palette(this@MainActivity).surface)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        content.addView(newAddressInput)

        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("📍 Filtro por direção")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Usar endereço", null)
            .setNeutralButton("Apontar no mapa", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnCancelListener {
            destinationDirectionFilterSwitch.isChecked = false
        }
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (!isMapLoaded) {
                    Toast.makeText(this, "Aguarde o mapa carregar.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                pickingDirectionPoint = true
                dialog.dismiss()
                updateDirectionPinUi()
                Toast.makeText(this, "Toque no mapa para escolher a direção.", Toast.LENGTH_LONG).show()
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                destinationDirectionFilterSwitch.isChecked = false
                dialog.dismiss()
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typedAddress = newAddressInput.text.toString().trim()
                val chosenAddress = if (typedAddress.isNotBlank()) {
                    typedAddress
                } else {
                    savedAddressButtons.firstOrNull { it.id == addressGroup.checkedRadioButtonId }
                        ?.text?.toString()?.trim().orEmpty()
                }
                if (chosenAddress.isBlank()) {
                    Toast.makeText(this, "Escolha ou digite um endereço.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                applyDirectionTarget(chosenAddress)
            }
        }
        dialog.show()
    }

    private fun regionPoint(latitude: Double, longitude: Double): RegionPoint? =
        if (latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0)
            RegionPoint(latitude, longitude) else null

    private fun readSavedRegion(): RegionSelection? {
        val latitude = regionPreferences.getString("latitude", null)?.toDoubleOrNull() ?: return null
        val longitude = regionPreferences.getString("longitude", null)?.toDoubleOrNull() ?: return null
        val radius = regionPreferences.getString("radius_km", null)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return regionPoint(latitude, longitude)?.let { RegionSelection(it, radius) }
    }

    private fun regionCenterForActivation(keepCenter: RegionPoint?): RegionUiSafety.RegionCenter? {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fresh = lastRegionGps?.takeIf { fix ->
            fine && locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true &&
                RegionUiSafety.usableActivationFix(
                    android.os.SystemClock.elapsedRealtime() - fix.elapsedRealtimeNanos / 1_000_000L,
                    fix.accuracy.toDouble().takeIf { fix.hasAccuracy() }
                )
        }?.let { RegionUiSafety.recordMarker(it.latitude, it.longitude, it.time, it.accuracy.toDouble(), gps = true, mock = false, finePermission = true) }
        val stored = if (fine || coarse) RegionUiSafety.decodeLastMarker(regionMarkerHistory.getString("last_fix", null)) else null
        return RegionUiSafety.pickRegionCenter(keepCenter, fresh, displayedRegionMarker, stored, fine, coarse)
    }

    private fun regionCenterMessage(source: RegionUiSafety.CenterSource?): String = when (source) {
        RegionUiSafety.CenterSource.SAVED -> "Alterar o raio sem mover o centro salvo."
        RegionUiSafety.CenterSource.CURRENT_GPS -> "Raio em quilômetros, em torno da sua posição atual."
        RegionUiSafety.CenterSource.LAST_KNOWN -> "Última posição conhecida. O raio ficará em torno da localização que o app registrou."
        RegionUiSafety.CenterSource.APPROXIMATE -> "Posição aproximada. O raio ficará em torno da localização que o app registrou."
        null -> "Nenhuma posição disponível. Confira a permissão de localização e aguarde o carrinho aparecer no mapa."
    }

    private fun syncFareSwitch() {
        if (!::autoHideSwitch.isInitialized) return
        syncingFareSwitch = true
        try {
            autoHideSwitch.isChecked = settingsManager.getAutoHideEnabled()
            configureCompactSwitch(autoHideSwitch, "Valor/km")
        } finally { syncingFareSwitch = false }
    }

    private fun refreshFareProjection() {
        syncFareSwitch()
        displayRoutesOnMap(latestCapturedRoutes)
        UberAccessibilityService.triggerScan(this)
    }

    private fun showFareMinimumDialog() {
        filterWheelDialog?.dismiss()
        filterWheelDialog = FilterWheelDialog(this, "Filtro de valor por km",
            "Escolha o mínimo por quilômetro.\nCorridas abaixo desse valor serão ocultadas.",
            FilterWheelState.forFare(settingsManager.getMinKmValue().toString().toDouble())) { value, _ ->
            val minimum = value.toFloat()
            if (!minimum.isFinite() || minimum < 0f) {
                Toast.makeText(this, "Informe um valor válido.", Toast.LENGTH_SHORT).show()
                false
            } else {
                settingsManager.setFareFilter(minimum)
                refreshFareProjection()
                true
            }
        }.also { it.show() }
    }

    private fun showRegionRadiusDialog(keepCenter: RegionPoint? = null) {
        var displayedSource = regionCenterForActivation(keepCenter)?.source
        filterWheelDialog?.dismiss()
        filterWheelDialog = FilterWheelDialog(this, "Região",
            regionCenterMessage(displayedSource),
            FilterWheelState.forRegion()) { radius, picker ->
            if (!radius.isFinite() || radius <= 0.0) {
                Toast.makeText(this, "Informe um raio positivo.", Toast.LENGTH_SHORT).show()
                false
            } else {
                val center = regionCenterForActivation(keepCenter)
                val sourceChanged = center?.source != displayedSource
                if (sourceChanged) {
                    displayedSource = center?.source
                    picker.setDescription(regionCenterMessage(displayedSource))
                }
                if (sourceChanged && displayedSource != RegionUiSafety.CenterSource.CURRENT_GPS) false
                else if (center == null) {
                    Toast.makeText(this, regionCenterMessage(null), Toast.LENGTH_LONG).show()
                    false
                } else {
                    commitRegion(RegionSelection(center.point, radius))
                    true
                }
            }
        }.also { it.show() }
    }

    private fun startRegionMapEdit() {
        val current = regionCommitted ?: return
        regionDraft = current
        syncRegionControls()
        updateRegionMap()
    }

    private fun cancelRegionDraft() {
        regionDraft = null
        syncRegionControls()
        updateRegionMap()
    }

    private fun commitRegion(selection: RegionSelection) {
        regionCommitted = selection
        regionDraft = null
        regionPreferences.edit().putBoolean("enabled", true)
            .putString("latitude", selection.center.latitude.toString())
            .putString("longitude", selection.center.longitude.toString())
            .putString("radius_km", selection.radiusKm.toString())
            .putInt("dismiss_confirm_revision", 1).apply()
        refreshRegion()
    }

    private fun configureCompactSwitch(control: androidx.appcompat.widget.SwitchCompat, label: String) {
        val visual = UiDesign.palette(this)
        control.thumbDrawable = null
        control.trackDrawable = null
        control.showText = false
        control.switchMinWidth = 0
        control.switchPadding = 0
        control.gravity = Gravity.CENTER
        control.minHeight = dp(48)
        control.setPadding(dp(4), dp(3), dp(4), dp(3))
        control.textSize = 11f
        control.text = if (control.isChecked) "✓ $label" else label
        control.setTextColor(if (control.isChecked) visual.accent else visual.text)
        control.background = UiDesign.rounded(this, visual.raisedSurface, 10, visual.outline)
    }

    private fun showActiveRegionActions() {
        val active = regionCommitted ?: return
        val radiusText = formatRegionRadius(active.radiusKm)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Região · $radiusText km")
            .setItems(arrayOf("Editar raio", "Mover centro no mapa", "Desligar filtro")) { _, action ->
                when (action) {
                    0 -> showRegionRadiusDialog(keepCenter = active.center)
                    1 -> startRegionMapEdit()
                    2 -> {
                        regionDraft = null
                        regionCommitted = null
                        regionPreferences.edit().putBoolean("enabled", false).remove("dismiss_confirm_revision").apply()
                        refreshRegion()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun formatRegionRadius(radiusKm: Double): String =
        java.text.NumberFormat.getNumberInstance(Locale("pt", "BR")).apply {
            isGroupingUsed = false
            maximumFractionDigits = 3
        }.format(radiusKm)

    private fun syncRegionControls() {
        if (!::regionFilterButton.isInitialized || !::regionEditBar.isInitialized) return
        val visual = UiDesign.palette(this)
        val active = regionCommitted
        regionFilterButton.text = active?.let { "Região · ${formatRegionRadius(it.radiusKm)} km" } ?: "Região"
        regionFilterButton.contentDescription = active?.let {
            "Filtro Região ativo, raio de ${formatRegionRadius(it.radiusKm)} quilômetros. Editar ou desligar."
        } ?: "Filtro Região desativado. Configurar região."
        regionFilterButton.setTextColor(if (active == null) visual.text else visual.accent)
        regionFilterButton.background = UiDesign.rounded(this, visual.raisedSurface, 10, visual.outline)
        val draft = regionDraft
        regionEditBar.visibility = if (draft != null) View.VISIBLE else View.GONE
        if (draft != null) regionEditLabel.text = "${formatRegionRadius(draft.radiusKm)} km"
    }

    private fun updateRegionMap() {
        syncRegionDismissSession()
        if (!::webView.isInitialized || !isMapLoaded) return
        val selection = regionDraft ?: regionCommitted
        val point = selection?.center?.let { JSONArray().put(it.latitude).put(it.longitude).toString() } ?: "null"
        val meters = selection?.let { (it.radiusKm * 1000.0).coerceIn(0.001, 20_015_114.5) } ?: 0.0
        webView.evaluateJavascript("if(window.setRegionFilter)window.setRegionFilter(${regionCommitted != null}, $point, $meters, ${regionDraft != null});", null)
    }

    private fun refreshRegion() {
        syncRegionControls()
        updateRegionMap()
        lastMapInputs = null
        displayRoutesOnMap(latestCapturedRoutes, allowCached = false)
    }

    private fun emitRegionEvidence(routes: List<RouteData>) {
        if (regionGestureCaptureAt <= 0L) return
        val session = RegionDismissSession.active?.takeIf { it.owner === regionGestureOwner } ?: return
        val service = UberAccessibilityService.instance ?: return
        fun exact(address: String) = geocodeCache[address]?.takeIf { it.regionVerified && !it.approximate }
            ?.let { RegionPoint(it.lat, it.lng) }
        val evidence = routes.mapNotNull { route ->
            val pickup = exact(route.pickup) ?: return@mapNotNull null
            val dropoff = exact(route.dropoff) ?: return@mapNotNull null
            if (!RegionDismissPolicy.canDismiss(session.geometry, pickup, dropoff)) return@mapNotNull null
            RegionDismissSession.Endpoints(RideSelection.Identity(route.pickup, route.dropoff, route.price), pickup, dropoff)
        }
        if (evidence.isNotEmpty()) service.requestRegionDismiss(session, regionGestureCaptureAt, evidence)
    }

    private fun reconcileVisibleRanks(routes: List<RouteData>) {
        val identities=routes.map { row ->
            com.uberanalyzer.overlay.BorderProjectionLedger.Identity(
                RideSelection.normalize(row.pickup),RideSelection.normalize(row.dropoff),kotlin.math.round(row.price*100).toLong())
        }
        com.uberanalyzer.overlay.RideBorderOverlay.reconcileRanks(identities,latestCaptureAt)
    }

    private fun displayRoutesOnMap(routes: List<RouteData>, allowCached: Boolean = true, authoritativeEmpty:Boolean=false) {
        if(regionGestureVisible)AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.OBSERVED,routes.size,currentActiveRoutes.size,
            generation=latestCaptureGeneration)
        val configuredMaximum = settingsManager.getMaxRoutes()
        val directionEnabled = settingsManager.getDestinationDirectionFilterEnabled()
        val suppressProvisional = latestCaptureVisualOnly && (directionEnabled || regionCommitted != null)
        if (suppressProvisional) {
            latestCapturedRoutes = emptyList()
            regionGestureCaptureAt = 0L
            regionLastOfferAt = 0L
        } else if (routes.isNotEmpty() || !allowCached) latestCapturedRoutes = routes.toList()
        val maxVisibleRoutes = if (directionEnabled) minOf(configuredMaximum, 3) else configuredMaximum
        val sourceRoutes = if (suppressProvisional) emptyList() else if (routes.isNotEmpty() || !allowCached) routes else latestCapturedRoutes
        val region = regionCommitted
        val limited = if (region == null) sourceRoutes.take(maxVisibleRoutes) else sourceRoutes
        val selectedAddress = settingsManager.getSelectedDestinationFilterAddress()
        val regionFresh = regionCommitted == null || (regionLastOfferAt > 0L &&
            android.os.SystemClock.elapsedRealtime() - regionLastOfferAt < 8_000L)
        regionProjectionHandler.removeCallbacks(expireRegionProjection)
        if (regionCommitted != null && regionFresh && limited.isNotEmpty()) {
            regionProjectionHandler.postAtTime(expireRegionProjection,
                android.os.SystemClock.uptimeMillis() + (8_000L - (android.os.SystemClock.elapsedRealtime() - regionLastOfferAt)).coerceAtLeast(0L))
        }
        val allowed = (regionFresh || limited.any{it.visualConfirmed}) && limited.isNotEmpty() && (!directionEnabled ||
            (selectedAddress.isNotBlank() && latestRoutesDirectionFilterAddress == selectedAddress))
        if (!allowed) {
            AnalyzerDiagnostics.session.event(TraceStage.MAP,when{
                suppressProvisional||directionEnabled->TraceReason.FILTER_EMPTY
                !regionFresh->TraceReason.EXPIRED
                else->TraceReason.VISUAL_EMPTY},0,currentActiveRoutes.size,generation=latestCaptureGeneration)
            routeRenderGeneration++
            retainMapLookups(emptySet())
            lastMapInputs = null
            lastRegionProjectionInputs = null
            pendingRoutes = null
            renderNoActiveRoutesState(showingAddressFilterResults = directionEnabled,authoritativeEmpty=authoritativeEmpty)
            updateReadingHealth()
            return
        }

        // Outside Region, keep cards independent of map/geocoding latency.
        updateReadingHealth()
        if (region == null) {
            regionProof = null
            regionProofSelection = null
            regionVisibleProofIds = emptySet()
            reconcileVisibleRanks(limited)
            currentActiveRoutes = limited.toMutableList()
            unverifiedRegionRoutes = emptySet()
            renderCardsUi(limited, notifyProfit = !latestCaptureVisualOnly && !latestCapturePreview && !fareProjectionPending, skipIfUnchanged = true)
        }
        // Evidence uses the capture list before visual Region filtering, never a rendered index.
        if (region != null) emitRegionEvidence(limited.take(maxVisibleRoutes))
        if (!isMapLoaded) {
            pendingRoutes = limited
            return
        }

        val inputs = limited.map { MapInput(it.pickup, it.dropoff, it.price) }
        val now = android.os.SystemClock.elapsedRealtime()
        val projectionInputs = if (region == null) null else inputs to maxVisibleRoutes
        if (inputs == lastMapInputs && projectionInputs == lastRegionProjectionInputs && now < nextMapRetryAt) {
            if (region != null) {
                refreshActiveRouteStatus()
                showRegionProjection(currentActiveRoutes)
            }
            return
        }
        lastMapInputs = inputs
        lastRegionProjectionInputs = projectionInputs
        nextMapRetryAt = Long.MAX_VALUE
        val generation = ++routeRenderGeneration
        val timingGeneration = latestCaptureGeneration
        val timingCaptureAt = latestCaptureAt
        val wanted = inputs.flatMap { item ->
            if (region != null && (item.pickup.isBlank() || item.dropoff.isBlank() ||
                    RideAddressParser.isApproximate(item.pickup) || RideAddressParser.isApproximate(item.dropoff))) emptyList()
            else listOf(item.pickup, item.dropoff).filter { it.isNotBlank() }.map { MapLookupKey(it, region != null) }
        }.toSet()
        retainMapLookups(wanted)
        val pickups = arrayOfNulls<MapPoint>(inputs.size)
        val dropoffs = arrayOfNulls<MapPoint>(inputs.size)
        var regionCandidateSignature: String? = null
        var regionPendingGeocodes = 0
        var regionHasPendingGeometry = false
        var regionEverAnnounced = false
        var displayedRegionStatus: Pair<List<RouteData>, Boolean>? = null
        fun renderRegionCards(verified: List<RouteData>, waiting: Boolean) {
            val confirmed=verified.map(::latestRouteState)
            if (displayedRegionStatus == (confirmed to waiting)) return
            displayedRegionStatus = confirmed to waiting
            if(confirmed.isNotEmpty() || !waiting) reconcileVisibleRanks(confirmed)
            currentActiveRoutes = confirmed.toMutableList()
            unverifiedRegionRoutes = emptySet()
            renderCardsUi(confirmed, notifyProfit = confirmed.isNotEmpty() && !regionEverAnnounced && !latestCapturePreview, skipIfUnchanged = confirmed.isNotEmpty())
            showRegionProjection(confirmed)
            Log.d("AnalyzerTiming", "region_projection_ms=${android.os.SystemClock.elapsedRealtime() - latestCaptureAt} visible=${confirmed.size}")
            if (confirmed.isNotEmpty()) regionEverAnnounced = true
            if (confirmed.isEmpty()) routesCardsContainer.addView(TextView(this@MainActivity).apply {
                text = if (waiting) "Verificando rotas…" else "Nenhuma corrida verificada dentro da região."
                setTextColor(UiDesign.palette(this@MainActivity).secondary)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        }
        fun showMap() {
            val payload = JSONArray()
            inputs.forEachIndexed { index, item ->
                val pickup = pickups[index]
                val dropoff = dropoffs[index]
                if (region != null) {
                    if (RideAddressParser.isApproximate(item.pickup) || RideAddressParser.isApproximate(item.dropoff)) return@forEachIndexed
                    fun exact(p: MapPoint?) = p?.takeIf { it.regionVerified && !it.approximate }?.let { RegionPoint(it.lat, it.lng) }
                    if (RegionRadiusPolicy.evaluate(region.center, region.radiusKm, exact(pickup), exact(dropoff)) != RegionMatch.INSIDE) return@forEachIndexed
                }
                payload.put(JSONObject().apply {
                    put("pickup", item.pickup)
                    put("dropoff", item.dropoff)
                    put("price", item.price)
                    put("captureGeneration", timingGeneration)
                    put("captureAt", timingCaptureAt)
                    if (region != null) put("regionId", JSONArray().put(item.pickup).put(item.dropoff).put(item.price)
                        .put(pickup?.lat).put(pickup?.lng).put(dropoff?.lat).put(dropoff?.lng).toString())
                    if (region != null) put("sourceIndex", index)
                    put("pLat", pickup?.lat ?: 0.0)
                    put("pLng", pickup?.lng ?: 0.0)
                    put("dLat", dropoff?.lat ?: 0.0)
                    put("dLng", dropoff?.lng ?: 0.0)
                    put("pApprox", pickup?.approximate == true || RideAddressParser.isApproximate(item.pickup))
                    put("pScope", if (RideAddressParser.isStreetWithoutNumber(item.pickup)) "rua" else "bairro")
                    put("dApprox", dropoff?.approximate == true || RideAddressParser.isApproximate(item.dropoff))
                    put("dScope", if (RideAddressParser.isStreetWithoutNumber(item.dropoff)) "rua" else "bairro")
                })
            }
            if (region == null) {
                pushMapRoutes(payload)
                return
            }
            val signature = payload.toString()
            val rows = (0 until payload.length()).map(payload::getJSONObject)
            // Exact identity and endpoints, in latest capture order; never interpret a proved index as another offer.
            val candidates = rows.associate { it.getString("regionId") to it.getInt("sourceIndex") }
            if (signature == regionCandidateSignature) {
                if (currentActiveRoutes.isEmpty()) renderRegionCards(emptyList(), regionHasPendingGeometry || regionPendingGeocodes > 0)
                return
            }
            regionCandidateSignature = signature
            if (regionProofSelection != region) {
                regionProofSelection = region
                regionVisibleProofIds = emptySet()
                pushMapRoutes(JSONArray())
            }
            regionVisibleProofIds = regionVisibleProofIds.intersect(candidates.keys)
            fun visibleEntries(verified: Set<String>) = candidates.entries.asSequence()
                .filter { it.key in verified }.take(maxVisibleRoutes).toList()
            val retainedEntries = visibleEntries(regionVisibleProofIds)
            val retained = retainedEntries.map { limited[it.value] }
            val retainedIds = JSONArray(retainedEntries.map { it.key })
            renderRegionCards(retained, candidates.keys.any { it !in regionVisibleProofIds } || regionPendingGeocodes > 0)
            webView.evaluateJavascript("window.retainRegionGeometry($retainedIds)", null)
            val token = java.util.UUID.randomUUID().toString()
            regionProof = token to proof@{ raw ->
                if (regionCommitted != region || routeRenderGeneration != generation) return@proof
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@proof
                val inside = json.optJSONArray("inside") ?: return@proof
                val ids = (0 until inside.length()).map { inside.optString(it) }.filter { it in candidates }.toSet()
                regionVisibleProofIds = ids
                if (json.optBoolean("retry")) {
                    nextMapRetryAt = minOf(nextMapRetryAt, android.os.SystemClock.elapsedRealtime() + 20_000L)
                }
                regionHasPendingGeometry = json.optBoolean("pending")
                val visible = visibleEntries(ids)
                renderRegionCards(visible.map { limited[it.value] },
                    regionHasPendingGeometry || regionPendingGeocodes > 0)
                val visibleIds = JSONArray(visible.map { it.key })
                webView.evaluateJavascript("window.commitRegionGeometry(${JSONObject.quote(token)}, $visibleIds)", null)
            }
            val center = JSONArray().put(region.center.latitude).put(region.center.longitude)
            val radiusMeters = region.radiusKm.coerceAtMost(21_000.0) * 1000
            webView.evaluateJavascript(
                "window.verifyRegionGeometry(${JSONObject.quote(token)}, $center, $radiusMeters, ${JSONObject.quote(signature)})",
                null
            )
        }
        inputs.forEachIndexed { index, item ->
            pickups[index] = geocodeCache[item.pickup]
            dropoffs[index] = geocodeCache[item.dropoff]
        }
        fun queue(index: Int, address: String, points: Array<MapPoint?>) {
            val cached = points[index]
            if (address.isBlank() || (cached != null && (region == null ||
                    cached.regionChecked || cached.regionVerified || cached.approximate))) return
            if (region != null) regionPendingGeocodes++
            requestMapLookup(MapLookupKey(address, region != null), timingGeneration) result@{ point ->
                if (generation != routeRenderGeneration || !isMapLoaded || isDestroyed) return@result
                if (region != null) regionPendingGeocodes--
                if (point == null) {
                    nextMapRetryAt = minOf(nextMapRetryAt, android.os.SystemClock.elapsedRealtime() + 20_000L)
                } else {
                    points[index] = point
                    if (region != null) emitRegionEvidence(limited.take(maxVisibleRoutes))
                }
                if (point != null || region != null) showMap()
            }
        }
        // Approximate endpoints can never pass Region verification. Avoid geocoding either
        // endpoint of these offers while Region is active.
        inputs.forEachIndexed { index, item ->
            if (region != null && (item.pickup.isBlank() || item.dropoff.isBlank() ||
                    RideAddressParser.isApproximate(item.pickup) || RideAddressParser.isApproximate(item.dropoff))) return@forEachIndexed
            queue(index, item.pickup, pickups)
            queue(index, item.dropoff, dropoffs)
        }
        showMap()
        if (latestCaptureAt > 0L) Log.d("AnalyzerTiming", "map_projection_ms=${android.os.SystemClock.elapsedRealtime() - latestCaptureAt} candidates=${limited.size}")
    }

    private fun showRegionProjection(routes: List<RouteData>) {
        if (latestCaptureAt <= 0L || latestCapturePreview) return
        UberAccessibilityService.instance?.showRegionProjection(latestCaptureAt,
            routes.map { RideSelection.Identity(it.pickup, it.dropoff, it.price) })
    }

    private fun renderNoActiveRoutesState(showingAddressFilterResults: Boolean,authoritativeEmpty:Boolean) {
        regionProof = null
        regionProofSelection = null
        regionVisibleProofIds = emptySet()
        if(authoritativeEmpty) reconcileVisibleRanks(emptyList())
        currentActiveRoutes = mutableListOf()
        lastRenderedCards = null
        unverifiedRegionRoutes = emptySet()
        if (regionCommitted != null) showRegionProjection(emptyList())
        routesCardsContainer.removeAllViews()
        if (fareProjectionPending && !showingAddressFilterResults && settingsManager.getAutoHideEnabled() && regionCommitted == null) {
            routesCardsContainer.addView(TextView(this).apply {
                text = "Atualizando lista de corridas…"
                setTextColor(UiDesign.palette(this@MainActivity).secondary)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        } else if (showingAddressFilterResults) {
            val hasFix = DirectionLocation.current(this, android.os.SystemClock.elapsedRealtime()) != null
            routesCardsContainer.addView(TextView(this).apply {
                text = if (directionProjectionPending) "Verificando direção das corridas…"
                    else if (settingsManager.getAutoHideEnabled() && latestCapturedRoutes.isEmpty())
                        "Nenhuma corrida confirmada pelos filtros ativos."
                    else if (hasFix) "Nenhuma corrida confirmada nessa direção." else "Aguardando GPS para filtrar por direção."
                setTextColor(UiDesign.palette(this@MainActivity).secondary)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        }
        refreshLayoutMetrics(emptyList())
        if (isMapLoaded) pushMapRoutes(JSONArray())
    }

    fun hideTopRideAndCascade(rideIndex: Int = 0) {
        // The visible Region order is not the same as the accessibility reader order.
        // Never send an index-only swipe inferred from the filtered map.
        if (latestCapturePreview || regionCommitted != null) {
            Toast.makeText(this, "Para ocultar, use a lista do inDrive.", Toast.LENGTH_SHORT).show()
            return
        }
        if (com.uberanalyzer.service.UberAccessibilityService.instance == null) {
            Toast.makeText(
                this,
                "⚠️ Serviço de Acessibilidade desativado! Ative-o em Configurações ➔ Acessibilidade para permitir a simulação do toque na tela.",
                Toast.LENGTH_LONG
            ).show()
            try {
                startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                e.printStackTrace()
            }
            return
        }

        val minKm = settingsManager.getMinKmValue().toDouble()
        val targetRide = currentActiveRoutes.getOrNull(rideIndex)?.let(::latestRouteState) ?: return
        if(com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(targetRide.visualConfirmed,
                targetRide.visualExpiresAt,android.os.SystemClock.elapsedRealtime())) {
            Toast.makeText(this,"Presença não reconfirmada. Aguarde a leitura da corrida.",Toast.LENGTH_SHORT).show()
            return
        }

        if (targetRide != null) {
            val valuePerKm = if (targetRide.earningsPerKm > 0) targetRide.earningsPerKm else (if (targetRide.distanceKm > 0) targetRide.price / targetRide.distanceKm else 0.0)
            val formattedKmVal = String.format(Locale.getDefault(), "R$ %.2f/km", valuePerKm)
            val formattedMinKm = String.format(Locale.getDefault(), "R$ %.2f/km", minKm)

            val tag = if (valuePerKm < minKm) "(Abaixo da Meta $formattedMinKm)" else "(Meta $formattedMinKm OK)"
            Toast.makeText(
                this,
                "🙈 Ocultando corrida ${rideIndex + 1}: $formattedKmVal $tag...",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Displayed indices can differ from the original list after filtering.
        val sent = UberAccessibilityService.instance?.requestHideRide(
            RideSelection.Identity(targetRide.pickup, targetRide.dropoff, targetRide.price)) == true
        if (!sent) Toast.makeText(this, "Oferta mudou ou não pôde ser confirmada. Atualize a lista.", Toast.LENGTH_SHORT).show()

        // A fresh service capture confirms removal and updates both cards and map.

    }

    private fun applyCardsDisplayMode() {
        val layout = mainLayoutRoot ?: return
        layout.findViewWithTag<View>("expanded_decision")?.visibility = if (cardsMinimized) View.GONE else View.VISIBLE
        layout.findViewWithTag<CompactQueueViewport>("route_queue_viewport")?.let { viewport ->
            viewport.compact = cardsMinimized
            if (uiLayoutMode == LayoutId.AURORA) {
                viewport.layoutParams = viewport.layoutParams.apply {
                    height = if (cardsMinimized) -2 else dp((resources.configuration.screenHeightDp / 3).coerceIn(110, 210))
                }
            } else {
                (viewport.layoutParams as? LinearLayout.LayoutParams)?.let {
                    it.height = if (cardsMinimized) -2 else 0
                    it.weight = if (cardsMinimized) 0f else 1f
                    viewport.layoutParams = it
                }
            }
            viewport.requestLayout()
        }
        layout.findViewWithTag<View>("route_queue_panel")?.let { panel ->
            (panel.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.height = if (cardsMinimized || uiLayoutMode == LayoutId.AURORA) -2 else 0
                it.weight = if (cardsMinimized || uiLayoutMode == LayoutId.AURORA) 0f else 1f
                panel.layoutParams = it
            }
        }
        layout.findViewWithTag<View>("route_map_strip")?.let { strip ->
            (strip.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.height = if (cardsMinimized) 0 else dp((resources.configuration.screenHeightDp / 5).coerceIn(65, 120))
                it.weight = if (cardsMinimized) 1f else 0f
                strip.layoutParams = it
            }
        }
        for (index in 0 until routesCardsContainer.childCount) {
            val card = routesCardsContainer.getChildAt(index) as? LinearLayout ?: continue
            if (card.tag != "ride_card") continue
            card.layoutParams = card.layoutParams.apply {
                width = if (uiLayoutMode == LayoutId.AURORA) dp(if (cardsMinimized) 152 else 230) else -1
                height = -2
            }
            card.minimumHeight = 0
            card.setPadding(dp(10), dp(if (cardsMinimized) 5 else 8), dp(10), dp(if (cardsMinimized) 5 else 8))
            for (childIndex in 0 until card.childCount) {
                val child = card.getChildAt(childIndex)
                child.visibility = if ((child.tag == "compact_ride_summary") == cardsMinimized) View.VISIBLE else View.GONE
            }
        }
    }

    private fun addCompactRideSummary(card: LinearLayout, route: RouteData, visual: UiDesign.Palette) {
        val rate = route.earningsPerKm.takeIf { it.isFinite() && it > 0.0 }
            ?: (route.price / route.distanceKm).takeIf { route.distanceKm > 0.0 && it.isFinite() && it > 0.0 }
        card.addView(LinearLayout(this).apply {
            tag = "compact_ride_summary"
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            addView(TextView(context).apply {
                text = String.format(Locale.getDefault(), "R$ %.2f", route.price)
                setTextColor(visual.text)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(context).apply {
                text = rate?.let { String.format(Locale.getDefault(), "R$ %.2f/km", it) } ?: "R$ —/km"
                setTextColor(visual.text)
                textSize = 13f
            })
            addUnverifiedRegionLabel(this, route, visual)
        })
    }

    private fun addUnverifiedRegionLabel(container: LinearLayout, route: RouteData, visual: UiDesign.Palette) {
        if (com.uberanalyzer.service.VisualPresenceRefresh.analysisPending(route.visualConfirmed,route.visualFresh)) container.addView(TextView(this).apply {
            text = "Leitura pendente"
            setTextColor(visual.warning)
            textSize = 11f
        })
        if (com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(route.visualConfirmed,route.visualExpiresAt,
                android.os.SystemClock.elapsedRealtime())) container.addView(TextView(this).apply {
            text = "Presença não reconfirmada"
            setTextColor(visual.warning)
            textSize = 11f
        })
        if (route !in unverifiedRegionRoutes) return
        container.addView(TextView(this).apply {
            text = "Região não verificada"
            setTextColor(visual.warning)
            textSize = 11f
        })
    }

    private fun renderCardsUi(limitedRoutes: List<RouteData>, notifyProfit: Boolean = true, skipIfUnchanged: Boolean = false) {
        val started = android.os.SystemClock.elapsedRealtime()
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val visual = UiDesign.palette(this@MainActivity)
        // Observation heartbeats are bookkeeping; they must not rebuild an
        // already analyzed card or reset its map geometry.
        val key = CardsRenderState(limitedRoutes.map{route ->
            val uncertain=com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(route.visualConfirmed,route.visualExpiresAt,started)
            route.copy(visualExpiresAt=if(uncertain) 0L else Long.MAX_VALUE,visualFresh=route.visualConfirmed || route.visualFresh)
        }, uiLayoutMode, visual, cardsMinimized,
            settingsManager.getShowPassengerPhoto(), settingsManager.getShowPassengerName(), settingsManager.getShowRouteMetrics(),
            settingsManager.getMinKmValue(), settingsManager.getHighProfitAlertKm())
        if (skipIfUnchanged && lastRenderedCards == key) {
            Log.d("AnalyzerTiming", "gen=$latestCaptureGeneration phase=cards_same offers=${limitedRoutes.size}")
            return
        }
        routesCardsContainer.removeAllViews()
        refreshLayoutMetrics(limitedRoutes)
        val minKm = settingsManager.getMinKmValue().toDouble()

        val highProfitKmThreshold = settingsManager.getHighProfitAlertKm().toDouble()
        val hasHighProfitRide = limitedRoutes.any { route -> route.earningsPerKm >= highProfitKmThreshold && route.earningsPerKm > 0.0 &&
            !com.uberanalyzer.service.VisualPresenceRefresh.presenceUncertain(route.visualConfirmed,route.visualExpiresAt,started) }
        if (notifyProfit && hasHighProfitRide) {
            com.uberanalyzer.audio.SoundManager(this).playHighProfitAlert()
        }

        limitedRoutes.forEachIndexed { index, route ->
            val colorHex = ROUTE_COLORS[index % ROUTE_COLORS.size]
            val colorInt = Color.parseColor(colorHex)

            if (uiLayoutMode == LayoutId.FLOW) {
                val perKm = route.earningsPerKm.takeIf { it > 0.0 && it.isFinite() }
                    ?: (route.price / route.distanceKm).takeIf { route.distanceKm > 0.0 && it.isFinite() } ?: 0.0
                val perHour = if (route.timeMin > 0) route.price * 60.0 / route.timeMin else 0.0
                val line = LinearLayout(this).apply {
                    tag = "ride_card"; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11), dp(8), dp(11), dp(8))
                    background = UiDesign.rounded(this@MainActivity, visual.surface, visual.radiusDp, visual.outline)
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(7)) }
                    minimumHeight = dp(78)
                }
                line.addView(TextView(this).apply {
                    text = "${index + 1}"; gravity = Gravity.CENTER; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(visual.background); background = UiDesign.rounded(this@MainActivity, colorInt, 18)
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(9) }
                })
                val routeInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
                routeInfo.addView(TextView(this).apply {
                    tag = "flow_price"
                    text = String.format(Locale.getDefault(), "R$ %.2f", route.price); setTextColor(visual.text)
                    textSize = 18f; typeface = Typeface.DEFAULT_BOLD
                })
                routeInfo.addView(TextView(this).apply {
                    tag = "flow_passenger"
                    text = if (settingsManager.getShowPassengerName()) route.passenger else "Corrida ${index + 1}"
                    setTextColor(visual.secondary); textSize = 10f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                routeInfo.addView(TextView(this).apply {
                    tag = "flow_pickup"
                    text = "Origem · ${placeDisplay(route.pickup, "Não identificada")}"
                    setTextColor(visual.text); textSize = 10f; setPadding(0, dp(3), 0, 0)
                })
                routeInfo.addView(TextView(this).apply {
                    tag = "flow_dropoff"
                    text = "Destino · ${placeDisplay(route.dropoff, "Não identificado")}"
                    setTextColor(visual.text); textSize = 10f
                })
                val metrics = TextView(this).apply {
                    tag = "flow_metrics"
                    text = String.format(Locale.getDefault(), "%.1f km · %d min\nR$ %.2f/km · R$ %.0f/h\nNota %.1f", route.distanceKm, route.timeMin, perKm, perHour, route.score)
                    setTextColor(visual.accent); textSize = 10f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END
                    setPadding(dp(8), 0, 0, 0)
                }
                addUnverifiedRegionLabel(routeInfo, route, visual)
                line.addView(routeInfo); line.addView(metrics)
                line.setOnClickListener { webView.evaluateJavascript("focusRouteByIdx($index)", null) }
                addCompactRideSummary(line, route, visual)
                routesCardsContainer.addView(line)
                return@forEachIndexed
            }

            if (uiLayoutMode == LayoutId.COCKPIT) {
                val valuePerKm = route.earningsPerKm.takeIf { it > 0 && it.isFinite() }
                    ?: (route.price / route.distanceKm).takeIf { route.distanceKm > 0 && it.isFinite() } ?: 0.0
                val card = LinearLayout(this).apply {
                    tag = "ride_card"; orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    background = UiDesign.rounded(this@MainActivity, visual.surface, 16, if (index == 0) visual.accent else visual.outline, if (index == 0) 2 else 1)
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) }
                }
                val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val offer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
                offer.addView(TextView(this).apply {
                    tag = "card_badge"; text = if (index == 0) "OFERTA EM FOCO" else "OPÇÃO ${index + 1}"
                    setTextColor(if (index == 0) visual.accent else visual.secondary); textSize = 10f; typeface = Typeface.DEFAULT_BOLD
                })
                offer.addView(TextView(this).apply {
                    text = String.format(Locale.getDefault(), "R$ %.2f", route.price)
                    setTextColor(visual.text); textSize = 23f; typeface = Typeface.DEFAULT_BOLD
                })
                header.addView(offer)
                header.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(12), dp(5), dp(12), dp(5))
                    background = UiDesign.rounded(this@MainActivity, visual.raisedSurface, 13)
                    addView(TextView(context).apply { text = String.format(Locale.getDefault(), "%.1f", route.score); setTextColor(visual.accent); textSize = 21f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER })
                    addView(TextView(context).apply { text = "NOTA"; setTextColor(visual.secondary); textSize = 9f; gravity = Gravity.CENTER })
                })
                card.addView(header)

                if (settingsManager.getShowRouteMetrics()) {
                    val metrics = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10), dp(7), dp(10), dp(7))
                        background = UiDesign.rounded(this@MainActivity, visual.raisedSurface, 10)
                        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
                    }
                    val perHour = if (route.timeMin > 0) route.price * 60.0 / route.timeMin else 0.0
                    listOf(
                        String.format(Locale.getDefault(), "%.1f km", route.distanceKm),
                        "${route.timeMin} min",
                        String.format(Locale.getDefault(), "R$ %.2f/km", valuePerKm),
                        String.format(Locale.getDefault(), "R$ %.0f/h", perHour)
                    ).forEachIndexed { metricIndex, value ->
                        metrics.addView(TextView(this).apply {
                            text = value; setTextColor(if (metricIndex == 2) if (valuePerKm >= minKm) visual.success else visual.warning else visual.text)
                            textSize = 11f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f)
                        })
                    }
                    card.addView(metrics)
                }

                val itinerary = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(5))
                    addView(TextView(context).apply {
                        text = "ORIGEM  ·  ${placeDisplay(route.pickup, "Não identificada")}"
                        setTextColor(visual.secondary); textSize = 11f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    addView(TextView(context).apply {
                        text = "DESTINO  ·  ${placeDisplay(route.dropoff, "Não identificado")}"
                        setTextColor(visual.text); textSize = 12f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
                itinerary.tag = "card_detail"
                card.addView(itinerary)

                val passengerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = "card_detail" }
                if (hasPassengerPhoto(route)) {
                    val image = android.widget.ImageView(this).apply {
                        visibility = View.GONE
                        contentDescription = "Foto do passageiro"; scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8) }
                    }
                    passengerRow.addView(image)
                    bindPassengerPhoto(image, route) { bitmap ->
                        image.setImageBitmap(bitmap)
                        image.visibility = View.VISIBLE
                    }
                }
                passengerRow.addView(TextView(this).apply {
                    text = if (route.passenger.isNotBlank()) route.passenger else "Passageiro inDrive"
                    setTextColor(visual.text); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                })
                card.addView(passengerRow)
                card.setOnClickListener { webView.evaluateJavascript("focusRouteByIdx($index)", null) }
                addUnverifiedRegionLabel(card, route, visual)
                addCompactRideSummary(card, route, visual)
                routesCardsContainer.addView(card)
                return@forEachIndexed
            }

            val card = LinearLayout(this).apply {
                tag = "ride_card"
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = UiDesign.rounded(this@MainActivity, if (uiLayoutMode == LayoutId.COCKPIT) visual.surface else visual.raisedSurface, visual.radiusDp, colorInt, if (uiLayoutMode == LayoutId.COCKPIT) 1 else 2)
                layoutParams = LinearLayout.LayoutParams(
                    if (uiLayoutMode == LayoutId.COCKPIT) -1 else dp(230),
                    -2
                ).apply {
                    if (uiLayoutMode == LayoutId.COCKPIT) setMargins(0, 0, 0, dp(7))
                    else setMargins(0, 0, dp(8), 0)
                }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val badge = TextView(this).apply {
                tag = "card_badge"
                text = if (index == 0) "TOPO" else "FILA"
                setTextColor(visual.background)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(2), dp(6), dp(2))
                background = GradientDrawable().apply {
                    setColor(colorInt)
                    cornerRadius = dp(12).toFloat()
                }
            }

            val priceTitle = TextView(this).apply {
                text = String.format(Locale.getDefault(), "R$ %.2f", route.price)
                setTextColor(visual.text)
                setPadding(dp(6), 0, 0, 0)
                textSize = 16f
                setSingleLine(true)
                setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1, TypedValue.COMPLEX_UNIT_SP)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }

            topRow.addView(badge)
            topRow.addView(priceTitle)
            card.addView(topRow)

            val perHour = if (route.timeMin > 0) route.price * 60.0 / route.timeMin else 0.0
            card.addView(TextView(this).apply {
                text = String.format(Locale.getDefault(), "%.1f km   ·   %d min   ·   R$ %.0f/h   ·   nota %.1f", route.distanceKm, route.timeMin, perHour, route.score)
                setTextColor(visual.secondary); textSize = if (uiLayoutMode == LayoutId.COCKPIT) 13f else 11f
                typeface = Typeface.DEFAULT_BOLD
            })

            val passRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }

            val passIcon = android.widget.ImageView(this).apply {
                setImageResource(android.R.drawable.ic_menu_myplaces)
                contentDescription = "Passageiro"
                setColorFilter(visual.secondary)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) }
            }

            val passName = TextView(this).apply {
                text = if (route.passenger.isNotBlank()) route.passenger else "Passageiro inDrive"
                setTextColor(visual.text)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }

            passRow.addView(passIcon)
            if (hasPassengerPhoto(route)) bindPassengerPhoto(passIcon, route) { bitmap ->
                passIcon.clearColorFilter()
                passIcon.setImageBitmap(bitmap)
                passIcon.contentDescription = "Foto do passageiro"
                passIcon.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                passIcon.layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(6) }
            }
            passRow.addView(passName)
            passRow.tag = "card_detail"
            card.addView(passRow)

            if (settingsManager.getShowRouteMetrics()) {
                val valuePerKm = if (route.earningsPerKm > 0) route.earningsPerKm else (if (route.distanceKm > 0) route.price / route.distanceKm else 0.0)
                val isBelowMin = valuePerKm < minKm
                val statusTag = if (isBelowMin) "Abaixo da meta" else "Meta atingida"
                val statusColor = if (isBelowMin) visual.negative else visual.success

                val infoText = TextView(this).apply {
                    text = String.format(Locale.getDefault(), "%.1f km • R$ %.2f/km (%s)", route.distanceKm, valuePerKm, statusTag)
                    setTextColor(statusColor)
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(2), 0, dp(3))
                }
                infoText.tag = "card_detail"
            card.addView(infoText)
            }

            val isRealPickup = com.uberanalyzer.parser.RideParser.isRealAddress(route.pickup)
            val pickupDisplay = placeDisplay(route.pickup, "Não identificada")
            val pickupText = TextView(this).apply {
                text = "Origem · $pickupDisplay"
                setTextColor(if (isRealPickup) getColor(R.color.app_success) else Color.parseColor("#64748B"))
                textSize = 12f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            pickupText.tag = "card_detail"
            card.addView(pickupText)

            val isRealDropoff = com.uberanalyzer.parser.RideParser.isRealAddress(route.dropoff)
            val dropoffDisplay = placeDisplay(route.dropoff, "Destino não capturado")
            val dropoffText = TextView(this).apply {
                text = "Destino · $dropoffDisplay"
                setTextColor(if (isRealDropoff) getColor(R.color.app_orange) else Color.parseColor("#64748B"))
                textSize = 12f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            dropoffText.tag = "card_detail"
            card.addView(dropoffText)

            card.setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    webView.evaluateJavascript("focusRouteByIdx($index)", null)
                } else {
                    webView.loadUrl("javascript:focusRouteByIdx($index);")
                }
            }

            addUnverifiedRegionLabel(card, route, visual)
            addCompactRideSummary(card, route, visual)
            routesCardsContainer.addView(card)
        }

        applyCardsDisplayMode()
        lastRenderedCards = key
        Log.d("AnalyzerTiming", "gen=$latestCaptureGeneration phase=cards_commit elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started} offers=${limitedRoutes.size}")
    }

    private fun pushMapRoutes(jsRoutesArray: JSONArray) {
        if(regionGestureVisible)AnalyzerDiagnostics.session.event(TraceStage.MAP,TraceReason.FULL,jsRoutesArray.length(),
            generation=latestCaptureGeneration)
        val jsonStr = JSONObject.quote(jsRoutesArray.toString())
        val jsCall = "javascript:updateMultiRouteMap($jsonStr);"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            val generation = latestCaptureGeneration
            val start = android.os.SystemClock.elapsedRealtime()
            webView.evaluateJavascript("updateMultiRouteMap($jsonStr)") {
                if (generation == latestCaptureGeneration)
                    Log.d("AnalyzerTiming", "gen=$generation phase=map_js_commit elapsed_ms=${android.os.SystemClock.elapsedRealtime() - start} offers=${jsRoutesArray.length()}")
            }
        } else {
            webView.loadUrl(jsCall)
        }

        // Trigger Auto-Hide evaluation on active routes if switch is ON
    }

    private fun placeDisplay(value: String, missing: String): String = when {
        value.isBlank() -> missing
        RideAddressParser.isArea(value) -> "$value (bairro aproximado)"
        RideAddressParser.isStreetWithoutNumber(value) -> "$value (sem número)"
        else -> value
    }

    private fun hasPassengerPhoto(route: RouteData): Boolean =
        settingsManager.getShowPassengerPhoto() && route.passengerPhoto.length <= 200_000 &&
            route.passengerPhoto.startsWith("data:image/") && route.passengerPhoto.contains(";base64,")

    private fun bindPassengerPhoto(view: android.widget.ImageView, route: RouteData,
        apply: (android.graphics.Bitmap) -> Unit) {
        if (!hasPassengerPhoto(route)) return
        val photo = route.passengerPhoto
        avatarCache.get(photo)?.let { apply(it); return }
        val binding = Any()
        view.tag = binding
        val capture = latestCaptureGeneration
        fun stillBound() = !isDestroyed && view.isAttachedToWindow && view.tag === binding &&
            settingsManager.getShowPassengerPhoto()
        fun schedule(attempt: Int) {
            try {
                photoDecoder.execute {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val decoded = avatarCache.get(photo) ?: decodePassengerPhoto(photo)?.also { avatarCache.put(photo, it) }
                    Log.d("AnalyzerTiming", "gen=$capture phase=photo_decode elapsed_ms=${android.os.SystemClock.elapsedRealtime() - started}")
                    if (decoded != null) runOnUiThread {
                        if (stillBound()) apply(decoded)
                        else if (!isDestroyed && view.tag === binding && settingsManager.getShowPassengerPhoto()) {
                            view.post { if (stillBound()) apply(decoded) }
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                Log.d("AnalyzerTiming", "gen=$capture phase=photo_queue_full")
                val delay = PhotoRetryPolicy.nextDelay(attempt)
                if (delay != null) view.postDelayed({ if (stillBound()) schedule(attempt + 1) }, delay)
                else if (!isDestroyed && view.tag === binding) lastRenderedCards = null
            }
        }
        schedule(0)
    }

    private fun decodePassengerPhoto(photo: String): android.graphics.Bitmap? {
        return try {
            val bytes = android.util.Base64.decode(photo.substringAfter(";base64,"), android.util.Base64.DEFAULT)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 128) sample *= 2
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: IllegalArgumentException) { null }
    }

    /** Keep the layout-specific decision summaries bound to the same filtered queue as cards and map. */
    private fun refreshLayoutMetrics(routes: List<RouteData>) {
        val root = mainLayoutRoot ?: return
        val first = routes.firstOrNull()
        val pkm = first?.let { route ->
            route.earningsPerKm.takeIf { it > 0 && it.isFinite() }
                ?: (route.price / route.distanceKm).takeIf { route.distanceKm > 0 && it.isFinite() }
        }
        val perHour = first?.let { if (it.timeMin > 0) it.price * 60.0 / it.timeMin else null }
        fun set(tag: String, value: String) { root.findViewWithTag<TextView>(tag)?.text = value }
        set("main_ride_count", if (routes.size == 1) "1 corrida" else "${routes.size} corridas")
        set("cockpit_ride_count", if (first == null) "AGUARDANDO OFERTA" else "DECISÃO ATUAL · 1 DE ${routes.size}")
        set("cockpit_price", first?.let { String.format(Locale.getDefault(), "R$ %.2f", it.price) } ?: "—")
        set("cockpit_per_km", pkm?.let { String.format(Locale.getDefault(), "R$ %.2f/km", it) } ?: "R$/km —")
        set("cockpit_distance", first?.let { String.format(Locale.getDefault(), "%.1f km", it.distanceKm) } ?: "— km")
        set("cockpit_duration", first?.let { "${it.timeMin} min" } ?: "— min")
        set("cockpit_per_hour", perHour?.let { String.format(Locale.getDefault(), "R$ %.0f/h", it) } ?: "R$/h —")
        set("cockpit_score", first?.let { String.format(Locale.getDefault(), "Nota %.1f", it.score) } ?: "Nota —")
        set("cockpit_destination", first?.dropoff?.ifBlank { "Destino ainda não identificado" } ?: "Destino ainda não identificado")
        set("flow_ride_count", routes.size.toString())
        set("flow_best_per_km", pkm?.let { String.format(Locale.getDefault(), "%.2f", it) } ?: "—")
        set("flow_best_price", first?.let { String.format(Locale.getDefault(), "R$ %.0f", it.price) } ?: "—")
    }

    private fun cleanAddressForGeocoding(rawAddress: String): String {
        if (!com.uberanalyzer.parser.RideParser.isRealAddress(rawAddress)) return ""
        var clean = rawAddress
        // Remove OCR noise, hashtags and inDrive internal codes like #8573311-!#
        clean = clean.replace(Regex("#[0-9A-Za-z\\-!#]+"), "")
        // Remove internal prefixes like "District of Freedom"
        clean = clean.replace(Regex("(?i)district\\s+of\\s+[a-zA-Z0-9\\s\\-!#]+"), "")
        // Convert parentheses and dashes to clean commas
        clean = clean.replace("(", ", ").replace(")", ", ").replace("-", ", ").replace("#", "")
        
        val parts = clean.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("R$") }
        var result = parts.distinct().joinToString(", ")

        if (result.isBlank()) return ""

        if (!result.contains("São Paulo", ignoreCase = true) && !Regex("""(?i)\bSP\b""").containsMatchIn(result)) {
            result += ", São Paulo, SP, Brasil"
        } else if (!result.contains("Brasil", ignoreCase = true)) {
            result += ", Brasil"
        }
        return result
    }

    private fun resolveCoordinates(rawAddress: String, verifyRegion: Boolean = false): MapPoint? {
        val prior = geocodeCache[rawAddress]
        if (prior != null && (!verifyRegion || prior.regionVerified || prior.regionChecked || prior.approximate)) return prior
        val area = RideAddressParser.isArea(rawAddress)
        val streetWithoutNumber = RideAddressParser.isStreetWithoutNumber(rawAddress)
        val clean = if (area) {
            if (rawAddress.contains(',')) "$rawAddress, Brasil" else "$rawAddress, São Paulo, SP, Brasil"
        } else cleanAddressForGeocoding(rawAddress)
        if (clean.isBlank()) return null
        val norm = com.uberanalyzer.service.RideSelection::normalize
        val addressTokens = norm(rawAddress)
        fun verifiedHouse(street: String?, number: String?, countryCode: String?, state: String?, places: List<String?>): Boolean {
            if (area || streetWithoutNumber || norm(countryCode.orEmpty()) != "br") return false
            val stateName = norm(state.orEmpty())
            val context = places.filterNotNull().map(norm).toMutableList()
            context.add("brasil")
            if (stateName.isNotBlank()) {
                context.add(stateName)
                context.add("estado de $stateName")
                if (stateName == "sao paulo" || stateName == "sp") {
                    context.add("sao paulo")
                    context.add("estado de sao paulo")
                    context.add("sp")
                }
            }
            return RegionUiSafety.matchesHouse(addressTokens, norm(street.orEmpty()), number?.let(norm), context)
        }
        fun result(lat: Double, lng: Double, verified: Boolean = false): MapPoint? {
            if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0 ||
                lat == 0.0 || lng == 0.0) return null
            if (Thread.currentThread().isInterrupted) return null
            return MapPoint(lat, lng, area || streetWithoutNumber, verified, verifyRegion).also {
                if (geocodeCache.size >= 160) geocodeCache.clear()
                geocodeCache[rawAddress] = it
            }
        }

        val expectedArea = com.uberanalyzer.service.RideSelection.normalize(rawAddress.substringBefore(','))
        val requestedCity = com.uberanalyzer.service.RideSelection.normalize(
            rawAddress.substringAfter(',', "São Paulo").trim().substringBefore(','))
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val addresses = Geocoder(this, Locale("pt", "BR")).getFromLocationName(clean, if (area || streetWithoutNumber || verifyRegion) 5 else 1).orEmpty()
                if (!area && !streetWithoutNumber) {
                    val candidates = addresses.filter { it.hasLatitude() && it.hasLongitude() &&
                        it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                        it.latitude != 0.0 && it.longitude != 0.0 }
                    val selected = RegionUiSafety.preferredCandidate(candidates, { it.latitude to it.longitude }) { item ->
                        verifiedHouse(item.thoroughfare, item.subThoroughfare, item.countryCode, item.adminArea,
                            listOf(item.subLocality, item.locality, item.subAdminArea, item.postalCode))
                    }
                    selected?.let { (place, verified) -> result(place.latitude, place.longitude, verified)?.let { return it } }
                }
                val approximate = if (area || streetWithoutNumber) addresses.filter { item ->
                    fun norm(value: String?) = com.uberanalyzer.service.RideSelection.normalize(value.orEmpty())
                    // Do not use a result labeled only by the city or a street in that neighborhood.
                    val correctKind = if (area) {
                        norm(item.locality ?: item.subAdminArea) == requestedCity &&
                            norm(item.subLocality) == expectedArea && item.thoroughfare.isNullOrBlank()
                    } else {
                        val originalStreet = rawAddress.substringBefore('(').substringBefore(',')
                        val actualStreet = item.thoroughfare.orEmpty()
                        norm(originalStreet) == norm(actualStreet) && item.subThoroughfare.isNullOrBlank()
                    }
                    norm(item.countryCode) == "br" && correctKind && item.hasLatitude() && item.hasLongitude()
                }.distinctBy { it.latitude to it.longitude }.singleOrNull() else null
                if (approximate != null) result(approximate.latitude, approximate.longitude)?.let { return it }
            }
        } catch (e: Exception) {
            Log.w("Geocoding", "Consulta do Android indisponível (${e.javaClass.simpleName}).")
        }
        // No new public geocoder requests for approximate areas. If the Android provider
        // cannot verify the neighborhood in the same city, keep the text and omit its pin.
        if (area || streetWithoutNumber || Thread.currentThread().isInterrupted) return null
        return synchronized(PublicGeocoderThrottle.lock) {
            // If the map already had a position, never share the address with a
            // second provider just to reclassify it for Region.
            geocodeCache[rawAddress]?.let { existing ->
                val checked = if (verifyRegion) existing.copy(regionChecked = true) else existing
                geocodeCache[rawAddress] = checked
                return@synchronized checked
            }
            var conn: HttpURLConnection? = null
            try {
                PublicGeocoderThrottle.awaitSlot()
                val query = URLEncoder.encode(clean, "UTF-8")
                val url = URL("https://nominatim.openstreetmap.org/search?format=json&q=$query&limit=1&countrycodes=br&addressdetails=1")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "inDriveAnalyzer1.0 (Android)")
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                if (conn.responseCode != 200) return@synchronized null
                val item = JSONArray(conn.inputStream.bufferedReader().use { it.readText() }).optJSONObject(0)
                item?.let {
                    val address = it.optJSONObject("address")
                    result(it.getDouble("lat"), it.getDouble("lon"),
                        verifiedHouse(address?.optString("road"), address?.optString("house_number"),
                            address?.optString("country_code"), address?.optString("state"),
                            listOf("neighbourhood", "suburb", "city_district", "city", "town", "municipality", "postcode")
                                .map { key -> address?.optString(key) }))
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (e: Exception) {
                Log.w("Geocoding", "Consulta do mapa indisponível (${e.javaClass.simpleName}).")
                null
            } finally { conn?.disconnect() }
        }
    }

    private fun loadInitialQueueRoutes() {
        displayRoutesOnMap(emptyList())
    }

    private fun applyMapProvider() {
        if (!isMapLoaded) return
        val provider = org.json.JSONObject.quote(settingsManager.getMapProvider())
        val key = org.json.JSONObject.quote(settingsManager.getCartoMapKey())
        val darkMode = android.graphics.Color.luminance(UiDesign.palette(this).background) < 0.5f
        val palette = UiDesign.palette(this)
        fun css(value: Int) = String.format(Locale.US, "#%06X", value and 0xFFFFFF)
        val paletteScript = listOf("--map-bg" to palette.background, "--map-surface" to palette.surface,
            "--map-text" to palette.text, "--map-accent" to palette.accent).joinToString(";") { (key, color) ->
            "document.documentElement.style.setProperty('$key', '${css(color)}')"
        }
        webView.evaluateJavascript("$paletteScript;setMapProvider($provider, $key, $darkMode)", null)
    }

    private fun showMapSettingsDialog() {
        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val visual = UiDesign.palette(this@MainActivity)
        var dialog: androidx.appcompat.app.AlertDialog? = null

        val scrollContainer = ScrollView(this).apply {
            setBackgroundColor(visual.background)
        }

        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        val title = TextView(this).apply {
            text = "⚙️ Configurações & Ferramentas"
            textSize = 18f
            setTextColor(visual.text)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(14))
        }
        dialogView.addView(title)
        dialogView.addView(TextView(this).apply {
            text = "Versão ${getAppVersionName()}"
            setTextColor(visual.secondary)
            textSize = 12f
        })
        dialogView.addView(Button(this).apply {
            text = "🎨 Comparar os 3 layouts completos"
            textSize = 15f
            setTextColor(visual.background)
            background = UiDesign.rounded(this@MainActivity, visual.accent, visual.radiusDp)
            layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) }
            setOnClickListener {
                dialog?.dismiss()
                showLayoutSelectionDialog()
            }
        })
        dialogView.addView(Button(this).apply {
            text = "⬇️ Atualizar aplicativo"
            setOnClickListener {
                AppUpdateActivity.open(this@MainActivity)
            }
        })

        dialogView.addView(Button(this).apply {
            text = "📍 Pontos de interesse do mapa"
            setOnClickListener { showInterestPointsDialog() }
        })

        dialogView.addView(TextView(this).apply {
            text = "🎨 Aparência do aplicativo e do mapa"
            setTextColor(visual.text)
            textSize = 16f
        })
        val themeGroup = RadioGroup(this)
        listOf(-1 to "📱 Seguir sistema", 1 to "☀️ Claro", 2 to "🌙 Escuro").forEach { (mode, label) ->
            themeGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = mode
                text = label
                setTextColor(visual.text)
                isChecked = settingsManager.getThemeMode() == mode
            })
        }
        themeGroup.setOnCheckedChangeListener { group, checkedId ->
            val selected = group.findViewById<RadioButton>(checkedId)?.tag as? Int ?: return@setOnCheckedChangeListener
            if (selected != settingsManager.getThemeMode()) {
                settingsManager.setThemeMode(selected)
                dialog?.dismiss()
                delegate.localNightMode = selected
            }
        }
        dialogView.addView(themeGroup)

        val mapProviders = listOf("osm", "openfreemap", "carto")
        val providerNames = listOf("OpenStreetMap — grátis, sem chave", "OpenFreeMap — grátis, sem chave", "CARTO — mapa claro/escuro")
        dialogView.addView(TextView(this).apply {
            text = "🗺️ Provedor do mapa"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 16f
        })
        val providerGroup = android.widget.RadioGroup(this)
        mapProviders.forEachIndexed { index, provider ->
            providerGroup.addView(android.widget.RadioButton(this).apply {
                id = android.view.View.generateViewId()
                tag = provider
                text = providerNames[index]
                setTextColor(UiDesign.palette(this@MainActivity).text)
                isChecked = settingsManager.getMapProvider() == provider
            })
        }
        dialogView.addView(providerGroup)
        dialogView.addView(TextView(this).apply {
            text = "Se o mapa atingir o limite ou ficar indisponível, escolha outro e toque em Aplicar. Serviços gratuitos têm políticas de uso e podem ficar indisponíveis."
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            textSize = 12f
        })
        dialogView.addView(Button(this).apply {
            text = "🗺️ Aplicar mapa"
            setOnClickListener {
                val selected = providerGroup.findViewById<android.widget.RadioButton>(providerGroup.checkedRadioButtonId)
                val provider = selected?.tag as? String ?: "osm"
                settingsManager.setMapProvider(provider)
                if (isMapLoaded) applyMapProvider() else setupWebView()

            }
        })

        // --- Seção: Ferramentas & Ações Rápida ---
        val toolsLabel = TextView(this).apply {
            text = "🛠️ FERRAMENTAS & ATALHOS"
            textSize = 12f
            setTextColor(UiDesign.palette(this@MainActivity).accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        }
        dialogView.addView(toolsLabel)

        val toolsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(UiDesign.palette(this@MainActivity).surface)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), visual.outline)
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(16)) }
        }

        val diagnosticsButton=Button(this).apply{
            text="🔎 Diagnóstico seguro"
            setOnClickListener{dialog?.dismiss();DiagnosticPanel.show(this@MainActivity,this@MainActivity::refreshDiagnosticBadge,this@MainActivity::launchDiagnosticExport)}
        }
        toolsContainer.addView(diagnosticsButton)
        val jsonBtn = Button(this).apply {
            text = "📜 Hierarquia bruta (local)"
            textSize = 13f
            setTextColor(visual.background)
            setBackgroundColor(visual.accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) }
            setOnClickListener {
                dialog?.dismiss()
                showDetectedJsonDialog()
            }
        }

        val permBtn = Button(this).apply {
            text = "📋 Checklist de Permissões"
            textSize = 13f
            setTextColor(visual.background)
            setBackgroundColor(visual.accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) }
            setOnClickListener {
                dialog?.dismiss()
                showPermissionChecklistDialog()
            }
        }

        val splitBtn = Button(this).apply {
            text = "📱 Dividir Tela com inDrive"
            textSize = 13f
            setTextColor(visual.background)
            setBackgroundColor(visual.accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) }
            setOnClickListener {
                dialog?.dismiss()
                requestManualSplitScreen()
            }
        }

        val advSettingsBtn = Button(this).apply {
            text = "🎨 Metas de Valores & Cores Avançadas"
            textSize = 12f
            setTextColor(visual.background)
            setBackgroundColor(visual.accent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setOnClickListener {
                dialog?.dismiss()
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }

        toolsContainer.addView(jsonBtn)
        toolsContainer.addView(permBtn)
        toolsContainer.addView(android.widget.Switch(this).apply {
            text = "Dividir tela com inDrive ao abrir"
            setTextColor(visual.text)
            isChecked = autoSplitEnabled()
            setOnCheckedChangeListener { _, enabled ->
                getSharedPreferences("split_screen", MODE_PRIVATE).edit().putBoolean("auto_open", enabled).apply()
            }
        })
        toolsContainer.addView(splitBtn)
        toolsContainer.addView(advSettingsBtn)
        toolsContainer.addView(Button(this).apply {
            text = "Editar região no mapa"
            isEnabled = regionCommitted != null
            setOnClickListener {
                dialog?.dismiss()
                startRegionMapEdit()
            }
        })
        dialogView.addView(toolsContainer)

        // --- Seção: Exibição do Mapa ---
        val mapLabel = TextView(this).apply {
            text = "🗺️ EXIBIÇÃO DO MAPA & CARDS"
            textSize = 12f
            setTextColor(UiDesign.palette(this@MainActivity).accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        }
        dialogView.addView(mapLabel)

        val maxRoutesText = TextView(this).apply {
            text = "Quantidade de Rotas no Mapa: ${settingsManager.getMaxRoutes()} (Máximo 4)"
            textSize = 13f
            setTextColor(UiDesign.palette(this@MainActivity).text)
            setPadding(0, dp(4), 0, dp(6))
        }
        dialogView.addView(maxRoutesText)

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        var currentMax = settingsManager.getMaxRoutes()
        listOf(1, 2, 3, 4).forEach { count ->
            val btn = Button(this).apply {
                text = "$count rotas"
                textSize = 11f
                setTextColor(if (currentMax == count) visual.background else visual.text)
                setBackgroundColor(if (currentMax == count) visual.accent else visual.outline)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(dp(3), 0, dp(3), 0)
                }
                setOnClickListener {
                    currentMax = count
                    maxRoutesText.text = "Quantidade de Rotas no Mapa: $currentMax (Máximo 4)"
                    for (i in 0 until buttonsRow.childCount) {
                        val b = buttonsRow.getChildAt(i) as? Button
                        val valStr = b?.text?.toString() ?: ""
                        val active = valStr.startsWith("$currentMax ")
                        b?.setBackgroundColor(if (active) visual.accent else visual.outline)
                        b?.setTextColor(if (active) visual.background else visual.text)
                    }
                }
            }
            buttonsRow.addView(btn)
        }
        dialogView.addView(buttonsRow)

        val showPhotoCheck = android.widget.CheckBox(this).apply {
            text = "📸 Exibir Foto do Usuário no Ponto A (Embarque)"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 13f
            isChecked = settingsManager.getShowPassengerPhoto()
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        dialogView.addView(showPhotoCheck)

        val showNameCheck = android.widget.CheckBox(this).apply {
            text = "👤 Exibir Nome do Usuário logo abaixo da Foto"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 13f
            isChecked = settingsManager.getShowPassengerName()
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        dialogView.addView(showNameCheck)

        val showMetricsCheck = android.widget.CheckBox(this).apply {
            text = "📊 Exibir Métricas e R$/km nos Cards"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 13f
            isChecked = settingsManager.getShowRouteMetrics()
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        dialogView.addView(showMetricsCheck)

        // --- Seção: Meta de Valor/KM e Confirmação ao Ocultar ---
        val kmLabel = TextView(this).apply {
            text = "💰 REGRAS DE VALOR MÍNIMO E OCULTAÇÃO"
            textSize = 12f
            setTextColor(UiDesign.palette(this@MainActivity).accent)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(6))
        }
        dialogView.addView(kmLabel)

        val confirmHideCheck = android.widget.CheckBox(this).apply {
            text = "⚠️ Pedir confirmação ao ocultar manualmente viagens com valor menor que a meta (R$/km)"
            setTextColor(UiDesign.palette(this@MainActivity).text)
            textSize = 13f
            isChecked = settingsManager.getConfirmHideBelowMinKm()
            setPadding(dp(8), dp(4), dp(8), dp(12))
        }
        dialogView.addView(confirmHideCheck)

        val highProfitLabel = TextView(this).apply {
            text = "🔔 Valor Mínimo R$/KM para Alerta Sonoro de Alta Lucratividade (ex: 4.00):"
            textSize = 13f
            setTextColor(UiDesign.palette(this@MainActivity).text)
            setPadding(0, dp(6), 0, dp(4))
        }
        dialogView.addView(highProfitLabel)

        val highProfitKmInput = EditText(this).apply {
            setText(String.format(Locale.US, "%.2f", settingsManager.getHighProfitAlertKm()))
            setTextColor(UiDesign.palette(this@MainActivity).text)
            setBackgroundColor(UiDesign.palette(this@MainActivity).surface)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
        }
        dialogView.addView(highProfitKmInput)

        scrollContainer.addView(dialogView)

        dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(scrollContainer)
            .setPositiveButton("Salvar e Atualizar") { _, _ ->
                settingsManager.setMaxRoutes(currentMax)
                settingsManager.setShowPassengerPhoto(showPhotoCheck.isChecked)
                settingsManager.setShowPassengerName(showNameCheck.isChecked)
                settingsManager.setShowRouteMetrics(showMetricsCheck.isChecked)
                val parsedHighProfit = highProfitKmInput.text.toString().replace(",", ".").toFloatOrNull() ?: 4.0f
                settingsManager.setHighProfitAlertKm(parsedHighProfit)
                settingsManager.setConfirmHideBelowMinKm(confirmHideCheck.isChecked)

                displayRoutesOnMap(pendingRoutes ?: latestCapturedRoutes)

                UberAccessibilityService.triggerScan(this@MainActivity)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun getAppVersionName(): String {
        return try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            "v" + pInfo.versionName
        } catch (e: Exception) {
            "v1.0"
        }
    }

    private fun isOverlayPermissionGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else true
    }

    private fun isLocationPermissionGranted(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
               ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        return flat.contains(packageName)
    }

    private var activePermissionDialog: androidx.appcompat.app.AlertDialog? = null

    private fun showPermissionChecklistDialog() {
        activePermissionDialog?.dismiss()

        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val visual = UiDesign.palette(this)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(UiDesign.palette(this@MainActivity).background)
        }

        // Title & Header
        val titleView = TextView(this).apply {
            text = "🛡️ Checklist de Permissões"
            textSize = 18f
            setTextColor(UiDesign.palette(this@MainActivity).text)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        }
        container.addView(titleView)

        val subtitleView = TextView(this).apply {
            text = "Siga o passo a passo com atalhos diretos para liberar as permissões no seu dispositivo:"
            textSize = 12f
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(subtitleView)

        // Calculate Status
        val accOk = isAccessibilityServiceEnabled()
        val overlayOk = isOverlayPermissionGranted()
        val locationOk = isLocationPermissionGranted()
        val notificationOk = isNotificationListenerEnabled()

        var countActive = 0
        if (accOk) countActive++
        if (overlayOk) countActive++
        if (locationOk) countActive++
        if (notificationOk) countActive++

        // Summary Card
        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(if (accOk && overlayOk) Color.parseColor("#065F46") else Color.parseColor("#78350F"))
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
        }

        val summaryText = TextView(this).apply {
            text = if (accOk && overlayOk) {
                "🎉 $countActive de 4 Permissões Ativas! O inDrive Analyzer está pronto para rodar."
            } else {
                "⚠️ Status: $countActive de 4 Permissões Concluídas. Complete as etapas abaixo:"
            }
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        summaryCard.addView(summaryText)
        container.addView(summaryCard)

        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(380))
        }

        val stepsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Helper to build a Step Card
        fun createStepCard(
            stepNumber: String,
            title: String,
            description: String,
            isGranted: Boolean,
            isOptional: Boolean = false,
            buttonText: String,
            onButtonClick: () -> Unit
        ): View {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = GradientDrawable().apply {
                    setColor(UiDesign.palette(this@MainActivity).surface)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), if (isGranted) Color.parseColor("#22C55E") else visual.outline)
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(10)) }
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val badgeText = TextView(this).apply {
                text = stepNumber
                textSize = 11f
                setTextColor(visual.background)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(2), dp(6), dp(2))
                background = GradientDrawable().apply {
                    setColor(visual.accent)
                    cornerRadius = dp(4).toFloat()
                }
            }
            headerRow.addView(badgeText)

            val stepTitle = TextView(this).apply {
                text = "  $title"
                textSize = 13f
                setTextColor(UiDesign.palette(this@MainActivity).text)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            headerRow.addView(stepTitle)

            val statusTag = TextView(this).apply {
                text = when {
                    isGranted -> "✅ ATIVO"
                    isOptional -> "⚠️ OPCIONAL"
                    else -> "❌ PENDENTE"
                }
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(
                    when {
                        isGranted -> getColor(R.color.app_success)
                        isOptional -> getColor(R.color.app_warning)
                        else -> getColor(R.color.app_error)
                    }
                )
            }
            headerRow.addView(statusTag)
            card.addView(headerRow)

            val descText = TextView(this).apply {
                text = description
                textSize = 12f
                setTextColor(UiDesign.palette(this@MainActivity).secondary)
                setPadding(0, dp(6), 0, dp(8))
            }
            card.addView(descText)

            val actionBtn = Button(this).apply {
                text = buttonText
                textSize = 11f
                setTextColor(if (isGranted) visual.text else visual.background)
                setBackgroundColor(if (isGranted) visual.outline else visual.accent)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { onButtonClick() }
            }
            card.addView(actionBtn)

            return card
        }

        // PASSO 1: Configuração Restrita (Android 13/14+)
        stepsLayout.addView(
            createStepCard(
                stepNumber = "1️⃣ PASSO 1",
                title = "Configuração Restrita (Android 13/14+)",
                description = "Se a opção nos 3 pontinhos (⋮) NÃO aparecer:\n1º Abra o PASSO 2 (Acessibilidade) PRIMEIRO e tente ativar o inDrive Analyzer para o Android gerar o aviso de 'Configuração Restrita'.\n2º Volte aqui e toque no botão abaixo para abrir 'Informações do App'.\n3º No canto superior direito da tela que abrir, toque nos 3 pontinhos (⋮) e selecione 'Permitir configurações restritas'.",
                isGranted = accOk,
                isOptional = false,
                buttonText = "⚙️ Abrir Informações do App (3 Pontinhos ⋮)",
                onButtonClick = {
                    try {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                        Toast.makeText(this, "No canto superior direito, toque nos 3 pontinhos (⋮) -> Permitir configurações restritas", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Abra Configurações do Celular -> Aplicativos -> inDrive Analyzer", Toast.LENGTH_LONG).show()
                    }
                }
            )
        )

        // PASSO 2: Leitura de Tela (Acessibilidade)
        stepsLayout.addView(
            createStepCard(
                stepNumber = "2️⃣ PASSO 2",
                title = "Leitura de Tela (Acessibilidade)",
                description = "Ative o 'inDrive Analyzer' para capturar valores, endereços e rotas em tempo real.",
                isGranted = accOk,
                isOptional = false,
                buttonText = if (accOk) "✅ Leitura de Tela Ativa" else "🔓 Ativar Leitura de Tela nas Configurações",
                onButtonClick = {
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Abra Configurações -> Acessibilidade -> inDrive Analyzer", Toast.LENGTH_LONG).show()
                    }
                }
            )
        )

        // PASSO 3: Janela Flutuante (Overlay)
        stepsLayout.addView(
            createStepCard(
                stepNumber = "3️⃣ PASSO 3",
                title = "Janela Flutuante (Sobreposição)",
                description = "Permite desenhar o mapa flutuante e cards sobre o app inDrive.",
                isGranted = overlayOk,
                isOptional = false,
                buttonText = if (overlayOk) "✅ Janela Flutuante Permitida" else "🪟 Autorizar Janela Flutuante",
                onButtonClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                            startActivity(intent)
                        } catch (e: Exception) {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }
                }
            )
        )

        // PASSO 4: Localização GPS
        stepsLayout.addView(
            createStepCard(
                stepNumber = "4️⃣ PASSO 4",
                title = "Localização GPS (Motorista)",
                description = "Exibe sua localização exata no mapa para calcular distâncias de embarque.",
                isGranted = locationOk,
                isOptional = false,
                buttonText = if (locationOk) "✅ GPS Ativo" else "📍 Autorizar Acesso ao GPS",
                onButtonClick = {
                    setupLocationTracking()
                    Toast.makeText(this, "Verificando permissão de GPS...", Toast.LENGTH_SHORT).show()
                }
            )
        )

        // PASSO 5: Notificações (Opcional)
        stepsLayout.addView(
            createStepCard(
                stepNumber = "5️⃣ PASSO 5",
                title = "Acesso a Notificações",
                description = "Opcional. Captura ofertas recebidas através de alertas do sistema.",
                isGranted = notificationOk,
                isOptional = true,
                buttonText = if (notificationOk) "✅ Notificações Ativas" else "🔔 Ativar Leitura de Notificações",
                onButtonClick = {
                    try {
                        startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Abra Configurações -> Acesso a Notificações", Toast.LENGTH_LONG).show()
                    }
                }
            )
        )

        scrollView.addView(stepsLayout)
        container.addView(scrollView)

        // Bottom Action Row
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }

        val recheckBtn = Button(this).apply {
            text = "🔄 Re-verificar"
            textSize = 11f
            setTextColor(visual.text)
            setBackgroundColor(visual.outline)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) }
            setOnClickListener {
                showPermissionChecklistDialog()
            }
        }

        val closeBtn = Button(this).apply {
            text = "Concluir e Fechar"
            textSize = 11f
            setTextColor(visual.background)
            setBackgroundColor(visual.accent)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener {
                activePermissionDialog?.dismiss()
                updateStatusView()
            }
        }

        bottomRow.addView(recheckBtn)
        bottomRow.addView(closeBtn)
        container.addView(bottomRow)

        activePermissionDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(true)
            .show()
    }

    private fun showDetectedJsonDialog() {
        activeJsonDialog?.dismiss()
        if (regionCommitted != null) {
            Toast.makeText(this, "Diagnóstico bruto indisponível com o filtro Região ligado.", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }

        val formattedJson: String
        var rideCount = 0

        if (!lastDetectedRidesJsonStr.isNullOrBlank()) {
            val raw = lastDetectedRidesJsonStr!!
            val parsed = try {
                val array = JSONArray(raw)
                rideCount = array.length()
                array.toString(2)
            } catch (e: Exception) {
                rideCount = 1
                raw
            }
            formattedJson = parsed
        } else if (currentActiveRoutes.isNotEmpty()) {
            rideCount = currentActiveRoutes.size
            val jsonArray = JSONArray()
            currentActiveRoutes.forEachIndexed { idx, r ->
                val obj = JSONObject().apply {
                    put("posicao", idx + 1)
                    put("passageiro", if (r.passenger.isNotBlank()) r.passenger else "Passageiro inDrive")
                    put("origem", r.pickup)
                    put("destino", r.dropoff)
                    put("valor_brl", r.price)
                    put("distancia_km", r.distanceKm)
                    put("tempo_min", r.timeMin)
                    put("ganho_por_km_brl", String.format(Locale.US, "%.2f", r.earningsPerKm).toDoubleOrNull() ?: r.earningsPerKm)
                    put("score", r.score)
                }
                jsonArray.put(obj)
            }
            formattedJson = jsonArray.toString(2)
        } else {
            rideCount = 0
            val emptyObj = JSONObject().apply {
                put("status", "Aguardando capturar corridas do inDrive")
                put("mensagem", "Abra o aplicativo inDrive lado a lado. O leitor de tela extrairá as corridas automaticamente e disponibilizará o JSON aqui.")
                put("timestamp", System.currentTimeMillis())
            }
            formattedJson = emptyObj.toString(2)
        }

        val formattedHierarchy = com.uberanalyzer.model.AccessibilityHierarchyFormatter.formatJsonToHierarchy(formattedJson)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(UiDesign.palette(this@MainActivity).background)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(2), UiDesign.palette(this@MainActivity).accent)
            }
        }

        // Header Title Bar
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val titleView = TextView(this).apply {
            text = "📜 Hierarquia de Nós de Acessibilidade [$rideCount]"
            textSize = 15f
            setTextColor(UiDesign.palette(this@MainActivity).text)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }

        val closeX = TextView(this).apply {
            text = " ✖ "
            textSize = 18f
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { activeJsonDialog?.dismiss() }
        }

        titleRow.addView(titleView)
        titleRow.addView(closeX)
        container.addView(titleRow)
        val historyLoss = HistoryDiagnostics.counts()
        container.addView(TextView(this).apply {
            text = "Histórico nesta sessão: ${historyLoss.first} leitura(s) não gravadas por fila cheia, ${historyLoss.second} por erro."
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            textSize = 11f
        })
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            container.addView(android.widget.CheckBox(this).apply {
                text = "Comparar parser experimental (diagnóstico local; pode deixar a leitura mais lenta)"
                setTextColor(UiDesign.palette(this@MainActivity).text)
                isChecked = settingsManager.getSpatialParserDiagnosticEnabled()
                setOnCheckedChangeListener { _, enabled -> settingsManager.setSpatialParserDiagnosticEnabled(enabled) }
            })
        }

        // Subtitle Info
        val subText = TextView(this).apply {
            text = if (rideCount > 0) "Estrutura hierárquica organizada dos nós de acessibilidade da tela:" else "Nenhum nó capturado no momento. A hierarquia será atualizada ao vigiar a tela do inDrive."
            textSize = 12f
            setTextColor(UiDesign.palette(this@MainActivity).secondary)
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(subText)

        // Hierarchy Scroll View
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(280))
            background = GradientDrawable().apply {
                setColor(UiDesign.palette(this@MainActivity).input)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), UiDesign.palette(this@MainActivity).surface)
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        val jsonTextView = TextView(this).apply {
            text = formattedHierarchy
            textSize = 11f
            setTextColor(UiDesign.palette(this@MainActivity).accent)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }

        scrollView.addView(jsonTextView)
        container.addView(scrollView)

        // Actions Bar
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }

        val copyBtn = Button(this).apply {
            text = "📋 Copiar Hierarquia"
            textSize = 11f
            setTextColor(UiDesign.palette(this@MainActivity).background)
            setBackgroundColor(UiDesign.palette(this@MainActivity).accent)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(6), 0) }
            setOnClickListener {
                val clipManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipManager.setPrimaryClip(ClipData.newPlainText("inDrive_Accessibility_Hierarchy", formattedHierarchy))
                Toast.makeText(this@MainActivity, "Hierarquia de acessibilidade copiada!", Toast.LENGTH_SHORT).show()
            }
        }

        val floatBtn = Button(this).apply {
            text = "🪟 Flutuar na Tela"
            textSize = 11f
            setTextColor(UiDesign.palette(this@MainActivity).background)
            setBackgroundColor(UiDesign.palette(this@MainActivity).accent)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(6), 0) }
            setOnClickListener {
                if (isOverlayPermissionGranted()) {
                    val intent = Intent(this@MainActivity, com.uberanalyzer.overlay.OverlayService::class.java).apply {
                        putExtra(com.uberanalyzer.overlay.OverlayService.EXTRA_JSON_PAYLOAD, formattedJson)
                        putExtra(com.uberanalyzer.overlay.OverlayService.EXTRA_RIDE_COUNT, rideCount)
                        if (currentActiveRoutes.isNotEmpty()) {
                            val first = currentActiveRoutes[0]
                            putExtra(com.uberanalyzer.overlay.OverlayService.EXTRA_PRICE, first.price)
                            putExtra(com.uberanalyzer.overlay.OverlayService.EXTRA_DISTANCE, first.distanceKm)
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(intent)
                    } else {
                        startService(intent)
                    }
                    Toast.makeText(this@MainActivity, "Modal flutuante de acessibilidade ativado na tela!", Toast.LENGTH_SHORT).show()
                    activeJsonDialog?.dismiss()
                } else {
                    Toast.makeText(this@MainActivity, "Autorize a permissão de Janela Flutuante no Checklist de Permissões!", Toast.LENGTH_LONG).show()
                    showPermissionChecklistDialog()
                }
            }
        }

        val closeBtn = Button(this).apply {
            text = "Fechar"
            textSize = 11f
            setTextColor(UiDesign.palette(this@MainActivity).text)
            setBackgroundColor(UiDesign.palette(this@MainActivity).outline)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { activeJsonDialog?.dismiss() }
        }

        actionRow.addView(copyBtn)
        actionRow.addView(floatBtn)
        actionRow.addView(closeBtn)
        container.addView(actionRow)

        activeJsonDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(true)
            .show()
    }
}
