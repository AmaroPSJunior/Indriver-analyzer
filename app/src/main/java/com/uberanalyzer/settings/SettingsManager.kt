package com.uberanalyzer.settings

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

class SettingsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("uber_analyzer_prefs", Context.MODE_PRIVATE)
    private val interestPointDatabase = InterestPointDatabase(context.applicationContext)

    companion object {
        // Thresholds
        const val KEY_MIN_KM_VALUE = "min_km_value"
        const val KEY_MIN_HOUR_VALUE = "min_hour_value"
        const val KEY_HIGH_PROFIT_ALERT_KM_VALUE = "high_profit_alert_km_value"
        const val KEY_CONFIRM_HIDE_BELOW_MIN_KM = "confirm_hide_below_min_km"
        const val KEY_AUTO_HIDE_ENABLED = "auto_hide_enabled"
        const val KEY_PROTECT_HIGH_PROFIT_ENABLED = "protect_high_profit_enabled"
        const val KEY_PROTECT_HIGH_PROFIT_RATE = "protect_high_profit_rate"
        const val KEY_DESTINATION_DIRECTION_FILTER_ENABLED = "destination_direction_filter_enabled"
        const val KEY_SELECTED_DESTINATION_FILTER_ADDRESS = "selected_destination_filter_address"
        
        // Category Colors
        const val KEY_COLOR_UBER_X = "color_uber_x"
        const val KEY_COLOR_COMFORT = "color_comfort"
        const val KEY_COLOR_BLACK = "color_black"
        const val KEY_COLOR_FLASH = "color_flash"
        
        // Rating Colors
        const val KEY_COLOR_EXCELLENT = "color_excellent"
        const val KEY_COLOR_GOOD = "color_good"
        const val KEY_COLOR_AVERAGE = "color_average"
        const val KEY_COLOR_BAD = "color_bad"

        // Map & Card Display Settings
        const val KEY_MAX_ROUTES_VALUE = "max_routes_value"
        const val KEY_SHOW_PASSENGER_PHOTO = "show_passenger_photo"
        const val KEY_SHOW_PASSENGER_NAME = "show_passenger_name"
        const val KEY_SHOW_ROUTE_METRICS = "show_route_metrics"
        const val KEY_MAP_INTEREST_POINTS = "map_interest_points"

        // Defaults
        const val DEFAULT_MIN_KM = 2.0f
        const val DEFAULT_MIN_HOUR = 45.0f
        const val DEFAULT_HIGH_PROFIT_ALERT_KM = 4.0f
        const val DEFAULT_MAX_ROUTES = 3
        
        const val DEFAULT_UBER_X_COLOR = "#F2121212"
        const val DEFAULT_COMFORT_COLOR = "#F21A237E"
        const val DEFAULT_BLACK_COLOR = "#F2000000"
        const val DEFAULT_FLASH_COLOR = "#F2E65100"
        
        const val DEFAULT_EXCELLENT_COLOR = "#4CAF50"
        const val DEFAULT_GOOD_COLOR = "#8BC34A"
        const val DEFAULT_AVERAGE_COLOR = "#FFC107"
        const val DEFAULT_BAD_COLOR = "#F44336"
    }

    fun getThemeMode(): Int = prefs.getInt("theme_mode", -1).takeIf { it in listOf(-1, 1, 2) } ?: -1
    fun setThemeMode(mode: Int) = prefs.edit().putInt("theme_mode", mode.takeIf { it in listOf(-1, 1, 2) } ?: -1).apply()

    fun getDarkMapEnabled(): Boolean = prefs.getBoolean("dark_map_enabled", true)
    fun setDarkMapEnabled(value: Boolean) = prefs.edit().putBoolean("dark_map_enabled", value).apply()

    fun getMapProvider(): String = prefs.getString("map_provider", "osm")
        ?.takeIf { it in listOf("osm", "openfreemap", "carto") } ?: "osm"
    fun setMapProvider(value: String) = prefs.edit().putString("map_provider", value).apply()
    fun getCartoMapKey(): String = prefs.getString("carto_map_key", "") ?: ""
    fun setCartoMapKey(value: String) = prefs.edit().putString("carto_map_key", value.trim()).apply()

    fun getMinKmValue(): Float = prefs.getFloat(KEY_MIN_KM_VALUE, DEFAULT_MIN_KM)
    fun setMinKmValue(value: Float) = prefs.edit().putFloat(KEY_MIN_KM_VALUE, value).apply()

    fun getHighProfitAlertKm(): Float = prefs.getFloat(KEY_HIGH_PROFIT_ALERT_KM_VALUE, DEFAULT_HIGH_PROFIT_ALERT_KM)
    fun setHighProfitAlertKm(value: Float) = prefs.edit().putFloat(KEY_HIGH_PROFIT_ALERT_KM_VALUE, value).apply()

    fun getConfirmHideBelowMinKm(): Boolean = prefs.getBoolean(KEY_CONFIRM_HIDE_BELOW_MIN_KM, true)
    fun setConfirmHideBelowMinKm(value: Boolean) = prefs.edit().putBoolean(KEY_CONFIRM_HIDE_BELOW_MIN_KM, value).apply()

    fun getProtectHighProfitEnabled(): Boolean = prefs.getBoolean(KEY_PROTECT_HIGH_PROFIT_ENABLED, false)
    fun setProtectHighProfitEnabled(value: Boolean) = prefs.edit().putBoolean(KEY_PROTECT_HIGH_PROFIT_ENABLED, value).apply()
    fun getProtectHighProfitRate(): Float = prefs.getFloat(KEY_PROTECT_HIGH_PROFIT_RATE, 4.0f).takeIf { it.isFinite() && it > 0 } ?: 4.0f
    fun setProtectHighProfitRate(value: Float) = prefs.edit().putFloat(KEY_PROTECT_HIGH_PROFIT_RATE, value.takeIf { it.isFinite() && it > 0 } ?: 4.0f).apply()

    fun getAutoHideEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_HIDE_ENABLED, false)
    fun setAutoHideEnabled(value: Boolean) = prefs.edit().putBoolean(KEY_AUTO_HIDE_ENABLED, value).apply()

    fun getDestinationDirectionFilterEnabled(): Boolean = prefs.getBoolean(KEY_DESTINATION_DIRECTION_FILTER_ENABLED, false)
    fun setDestinationDirectionFilterEnabled(value: Boolean) = prefs.edit().putBoolean(KEY_DESTINATION_DIRECTION_FILTER_ENABLED, value).apply()
    fun getDirectionRoadComparisonEnabled(): Boolean = prefs.getBoolean("direction_compare_road", false)
    fun setDirectionRoadComparisonEnabled(value: Boolean) = prefs.edit().putBoolean("direction_compare_road", value).apply()
    fun getDirectionAlternativeSeconds(): Int = prefs.getInt("direction_alternative_seconds", 20).coerceIn(5, 120)
    fun setDirectionAlternativeSeconds(value: Int) = prefs.edit().putInt("direction_alternative_seconds", value.coerceIn(5, 120)).apply()
    fun getSelectedDestinationFilterAddress(): String = prefs.getString(KEY_SELECTED_DESTINATION_FILTER_ADDRESS, "") ?: ""
    fun setSelectedDestinationFilterAddress(value: String) = prefs.edit().putString(KEY_SELECTED_DESTINATION_FILTER_ADDRESS, value.trim()).apply()
    fun saveDestinationFilterAddress(value: String) = interestPointDatabase.saveDestinationFilterAddress(value)
    fun getDestinationFilterAddressHistory(): List<String> = interestPointDatabase.getDestinationFilterAddresses()

    fun getMinHourValue(): Float = prefs.getFloat(KEY_MIN_HOUR_VALUE, DEFAULT_MIN_HOUR)
    fun setMinHourValue(value: Float) = prefs.edit().putFloat(KEY_MIN_HOUR_VALUE, value).apply()

    fun getMaxRoutes(): Int = prefs.getInt(KEY_MAX_ROUTES_VALUE, DEFAULT_MAX_ROUTES).coerceIn(1, 4)
    fun setMaxRoutes(value: Int) = prefs.edit().putInt(KEY_MAX_ROUTES_VALUE, value.coerceIn(1, 4)).apply()

    fun getShowPassengerPhoto(): Boolean = prefs.getBoolean(KEY_SHOW_PASSENGER_PHOTO, true)
    fun setShowPassengerPhoto(value: Boolean) = prefs.edit().putBoolean(KEY_SHOW_PASSENGER_PHOTO, value).apply()

    fun getShowPassengerName(): Boolean = prefs.getBoolean(KEY_SHOW_PASSENGER_NAME, true)
    fun setShowPassengerName(value: Boolean) = prefs.edit().putBoolean(KEY_SHOW_PASSENGER_NAME, value).apply()

    fun getShowRouteMetrics(): Boolean = prefs.getBoolean(KEY_SHOW_ROUTE_METRICS, true)
    fun setShowRouteMetrics(value: Boolean) = prefs.edit().putBoolean(KEY_SHOW_ROUTE_METRICS, value).apply()

    fun syncMapInterestPoints() = interestPointDatabase.syncAddressRegistries()

    fun getMapInterestPoints(): String = interestPointDatabase.read()
    fun setMapInterestPoints(value: String) = interestPointDatabase.write(value)

    fun getCategoryColor(categoryKey: String, default: String): String = prefs.getString(categoryKey, default) ?: default
    fun setCategoryColor(categoryKey: String, color: String) = prefs.edit().putString(categoryKey, color).apply()

    fun getRatingColor(ratingKey: String, default: String): String = prefs.getString(ratingKey, default) ?: default
    fun setRatingColor(ratingKey: String, color: String) = prefs.edit().putString(ratingKey, color).apply()
}
