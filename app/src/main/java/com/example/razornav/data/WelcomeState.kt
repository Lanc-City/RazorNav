package com.example.razornav.data

/**
 * Pure persistence model for the first-run welcome screen and the
 * open-data-only switch. SettingsManager backs it with SharedPreferences;
 * unit tests can back it with a simple map.
 */
class WelcomeStateStore(
    private val read: (String, Boolean) -> Boolean,
    private val write: (String, Boolean) -> Unit
) {
    var completed: Boolean
        get() = read(KEY_WELCOME_COMPLETED, false)
        set(value) = write(KEY_WELCOME_COMPLETED, value)

    /** True when the user chose open data only ("Use without Google"). */
    var openDataOnly: Boolean
        get() = read(KEY_USE_WITHOUT_GOOGLE, false)
        set(value) = write(KEY_USE_WITHOUT_GOOGLE, value)

    var liveWazeReports: Boolean
        get() = read(KEY_LIVE_WAZE_REPORTS, true)
        set(value) = write(KEY_LIVE_WAZE_REPORTS, value)

    /** Stores both switches and marks the welcome screen as done. */
    fun complete(openDataOnly: Boolean, liveWazeReports: Boolean) {
        this.openDataOnly = openDataOnly
        this.liveWazeReports = liveWazeReports
        completed = true
    }

    companion object {
        const val KEY_WELCOME_COMPLETED = "welcome_completed"
        const val KEY_USE_WITHOUT_GOOGLE = "use_without_google"
        const val KEY_LIVE_WAZE_REPORTS = "live_waze_reports_enabled"
    }
}
