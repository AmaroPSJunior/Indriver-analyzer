package com.uberanalyzer.service

/** In-process only; no power to dispatch a gesture and no stored passenger details. */
internal object RegionDismissSession {
    class Active(val owner: Any, val geometry: RegionDismissPolicy.Geometry)
    data class Endpoints(val identity: RideSelection.Identity, val pickup: RegionPoint?, val dropoff: RegionPoint?)

    @Volatile var active: Active? = null
        private set

    @Volatile private var visualOwner: Any? = null
    val needsVisualScan: Boolean get() = visualOwner != null

    fun setVisualWatch(owner: Any, enabled: Boolean) {
        if (enabled) visualOwner = owner
        else if (visualOwner === owner) visualOwner = null
    }

    fun set(owner: Any, geometry: RegionDismissPolicy.Geometry?) {
        if (geometry == null) {
            if (active?.owner === owner) active = null
        } else if (active?.owner !== owner || active?.geometry != geometry) {
            active = Active(owner, geometry)
        }
    }
}
