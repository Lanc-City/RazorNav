package com.example.razornav.phone

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate

/**
 * Phone settings screen in a Material 3 dark style. It reads and writes the
 * same shared preferences as the Android Auto settings screen, so changes
 * show on both sides. Each category is a rounded card with an outlined icon,
 * a title and a short summary. Tap a card to open its rows. The search box
 * filters settings by name.
 */
class PhoneSettingsActivity : ComponentActivity() {

    companion object {
        const val EXTRA_LAT = "lat"
        const val EXTRA_LON = "lon"
    }

    private data class SettingsSection(
        val id: String,
        val title: String,
        val subtitle: String,
        val icon: PhoneSettingsIcon
    )

    private val sections = listOf(
        SettingsSection(
            "appearance",
            "Appearance",
            "Theme, map style, units",
            PhoneSettingsIcon.PALETTE
        ),
        SettingsSection(
            "map",
            "Map",
            "3D buildings, street lights, signals",
            PhoneSettingsIcon.MAP
        ),
        SettingsSection(
            "places",
            "Places",
            "Home, work, saved places",
            PhoneSettingsIcon.PLACES
        ),
        SettingsSection(
            "navigation",
            "Navigation",
            "Guidance, cameras, close-ups",
            PhoneSettingsIcon.NAVIGATION
        ),
        SettingsSection(
            "alerts",
            "Road alerts",
            "Live Waze reports, police, hazards, cameras, traffic",
            PhoneSettingsIcon.NAVIGATION
        ),
        SettingsSection(
            "voice",
            "Voice",
            "Spoken directions",
            PhoneSettingsIcon.VOICE
        ),
        SettingsSection(
            "car",
            "Android Auto",
            "Shared settings on your car screen",
            PhoneSettingsIcon.CAR
        ),
        SettingsSection(
            "about",
            "About and data",
            "Storage, privacy, app version",
            PhoneSettingsIcon.INFO
        )
    )

    private lateinit var settingsManager: SettingsManager
    private lateinit var listContainer: LinearLayout
    private var currentLat: Double = 40.0379
    private var currentLon: Double = -76.3055
    private val expandedSections = mutableSetOf<String>()
    private var searchQuery: String = ""

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager(applicationContext)
        currentLat = intent.getDoubleExtra(EXTRA_LAT, currentLat)
        currentLon = intent.getDoubleExtra(EXTRA_LON, currentLon)

        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PhoneUi.COLOR_BG.toColorInt())
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val backButton = PhoneSettingsIconView(
            this,
            PhoneSettingsIcon.BACK,
            sizeDp = 24,
            colorHex = PhoneUi.COLOR_TEXT
        ).apply {
            contentDescription = "Back"
            isClickable = true
            setPadding(dp(2), dp(2), dp(2), dp(2))
            setOnClickListener { finish() }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                leftMargin = dp(4)
                topMargin = dp(4)
            }
        }
        root.addView(backButton)

        val title = TextView(this).apply {
            text = "Settings"
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.SANS_SERIF,
                android.graphics.Typeface.BOLD
            )
            includeFontPadding = false
            setPadding(dp(20), dp(4), dp(20), dp(14))
        }
        root.addView(title)

        val searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSettingsActivity,
                PhoneUi.COLOR_CARD,
                28,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(18), 0, dp(18), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(56)
            ).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
            }
        }
        searchBar.addView(
            PhoneSettingsIconView(
                this,
                PhoneSettingsIcon.SEARCH,
                sizeDp = 22,
                colorHex = PhoneUi.COLOR_MUTED
            ).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    rightMargin = dp(12)
                }
            }
        )
        val searchInput = EditText(this).apply {
            hint = "Search settings"
            setHintTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = null
            isSingleLine = true
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { }
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    render()
                }
            })
        }
        searchBar.addView(searchInput)
        root.addView(searchBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            clipToPadding = false
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(28))
        }
        scroll.addView(listContainer)
        root.addView(scroll)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        settingsManager.registerChangeListener(prefsListener)
        render()
    }

    override fun onPause() {
        super.onPause()
        settingsManager.unregisterChangeListener(prefsListener)
    }

    private fun render() {
        listContainer.removeAllViews()
        val query = searchQuery.trim().lowercase()
        val searchActive = query.isNotBlank()

        for (section in sections) {
            val sectionMatches = !searchActive ||
                section.title.lowercase().contains(query) ||
                section.subtitle.lowercase().contains(query)

            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val rowFilter = if (sectionMatches) "" else query
            fillSection(section.id, body, rowFilter, showAll = sectionMatches)

            if (searchActive && !sectionMatches && body.childCount == 0) {
                continue
            }

            val expanded = searchActive || expandedSections.contains(section.id)
            listContainer.addView(buildSectionCard(section, body, expanded, searchActive))
        }
    }

    private fun buildSectionCard(
        section: SettingsSection,
        body: LinearLayout,
        expanded: Boolean,
        searchActive: Boolean
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PhoneUi.roundedBackground(
                this@PhoneSettingsActivity,
                PhoneUi.COLOR_CARD,
                28,
                if (expanded) PhoneUi.COLOR_BLUE_BRIGHT else PhoneUi.COLOR_STROKE
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(18), dp(16), dp(18))
            isClickable = true
            contentDescription = section.title
            setOnClickListener {
                if (searchActive) return@setOnClickListener
                if (expandedSections.contains(section.id)) {
                    expandedSections.remove(section.id)
                } else {
                    expandedSections.add(section.id)
                }
                render()
            }
        }
        header.addView(
            PhoneSettingsIconView(
                this,
                section.icon,
                sizeDp = 26,
                colorHex = if (expanded) PhoneUi.COLOR_BLUE_LIGHT else PhoneUi.COLOR_MUTED
            ).apply {
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    rightMargin = dp(18)
                    gravity = Gravity.CENTER_VERTICAL
                }
            }
        )
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(
            TextView(this).apply {
                text = section.title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
                typeface = android.graphics.Typeface.create(
                    android.graphics.Typeface.SANS_SERIF,
                    android.graphics.Typeface.BOLD
                )
                maxLines = 1
                includeFontPadding = false
            }
        )
        texts.addView(
            TextView(this).apply {
                text = section.subtitle
                setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, dp(4), 0, 0)
            }
        )
        header.addView(texts)
        card.addView(header)

        if (expanded) {
            card.addView(divider())
            if (body.childCount == 0) {
                card.addView(
                    TextView(this).apply {
                        text = "No matching settings"
                        setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        setPadding(dp(18), dp(12), dp(18), dp(16))
                    }
                )
            } else {
                val bodyWrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(6), dp(4), dp(6), dp(8))
                }
                bodyWrap.addView(body)
                card.addView(bodyWrap)
            }
        }
        return card
    }

    private fun divider(): View {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        return View(this).apply {
            setBackgroundColor(PhoneUi.COLOR_STROKE.toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                leftMargin = dp(18)
                rightMargin = dp(18)
            }
        }
    }

    private fun fillSection(
        sectionId: String,
        container: LinearLayout,
        query: String,
        showAll: Boolean
    ) {
        when (sectionId) {
            "appearance" -> {
                val isAutoStyle = settingsManager.isAutoMapStyleEnabled
                val manualMode = settingsManager.mapStyleMode
                val effectiveMode = settingsManager.resolveEffectiveMapStyleMode()

                addSwitchRow(
                    container = container,
                    title = "Automatic Map Style",
                    subtitle = if (isAutoStyle) {
                        "Auto switching by time of day (${effectiveMode.label} active)"
                    } else {
                        "Manual style selection (${manualMode.label})"
                    },
                    checked = isAutoStyle,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isAutoMapStyleEnabled = enabled
                    render()
                }

                addClickRow(
                    container = container,
                    title = "Map Style",
                    subtitle = if (isAutoStyle) {
                        "Active: ${effectiveMode.label} (Auto on — tap for manual Day / Dusk / Night)"
                    } else {
                        "Current: ${manualMode.label} — ${styleDescription(manualMode)} (Tap to switch)"
                    },
                    query = query,
                    showAll = showAll
                ) {
                    if (isAutoStyle) {
                        settingsManager.isAutoMapStyleEnabled = false
                        settingsManager.mapStyleMode = effectiveMode
                    } else {
                        settingsManager.cycleMapStyleMode()
                    }
                    render()
                }

                addInfoRow(
                    container = container,
                    title = "Units",
                    subtitle = "Imperial (mph, mi, ft)",
                    query = query,
                    showAll = showAll
                )
            }

            "map" -> {
                val buildings3D = settingsManager.isBuildings3DEnabled
                addSwitchRow(
                    container = container,
                    title = "3D Buildings",
                    subtitle = if (buildings3D) {
                        "3D buildings shown in 3D map mode"
                    } else {
                        "3D buildings hidden"
                    },
                    checked = buildings3D,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isBuildings3DEnabled = enabled
                    render()
                }

                val isDarkLights = settingsManager.isDarkModeLightsEnabled
                addSwitchRow(
                    container = container,
                    title = "Street Lights (Dusk & Night)",
                    subtitle = if (isDarkLights) {
                        "Warm road light glow active in dusk and dark styles"
                    } else {
                        "Dusk and night road lights hidden"
                    },
                    checked = isDarkLights,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isDarkModeLightsEnabled = enabled
                    render()
                }

                val signalsEnabled = settingsManager.isTrafficSignalsEnabled
                addSwitchRow(
                    container = container,
                    title = "Traffic Signals on Map",
                    subtitle = if (signalsEnabled) {
                        "Showing signal markers along route"
                    } else {
                        "Signal markers hidden"
                    },
                    checked = signalsEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isTrafficSignalsEnabled = enabled
                    render()
                }
            }

            "places" -> {
                val homeTitle = settingsManager.homeLocation?.title ?: "Not set"
                addClickRow(
                    container = container,
                    title = "Set Home (Current GPS)",
                    subtitle = "Current: $homeTitle",
                    query = query,
                    showAll = showAll
                ) {
                    settingsManager.homeLocation = PlaceCandidate(
                        id = "home",
                        title = "Home",
                        subtitle = "Saved GPS location",
                        location = GeoPoint(currentLat, currentLon)
                    )
                    render()
                }

                val workTitle = settingsManager.workLocation?.title ?: "Not set"
                addClickRow(
                    container = container,
                    title = "Set Work (Current GPS)",
                    subtitle = "Current: $workTitle",
                    query = query,
                    showAll = showAll
                ) {
                    settingsManager.workLocation = PlaceCandidate(
                        id = "work",
                        title = "Work",
                        subtitle = "Saved GPS location",
                        location = GeoPoint(currentLat, currentLon)
                    )
                    render()
                }

                addInfoRow(
                    container = container,
                    title = "Saved places",
                    subtitle = "${settingsManager.getFavorites().size} favorites • " +
                        "${settingsManager.getRecentPlaces().size} recent",
                    query = query,
                    showAll = showAll
                )
            }

            "navigation" -> {
                addSwitchRow(
                    container = container,
                    title = "Avoid tolls",
                    subtitle = "Prefer toll-free roads when routing.",
                    checked = settingsManager.avoidTollsEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.avoidTollsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Avoid highways",
                    subtitle = "Prefer local and secondary roads over interstates.",
                    checked = settingsManager.avoidHighwaysEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.avoidHighwaysEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Next-turn notification",
                    subtitle = "Show the next turn in a notification while you drive. Turned off, Android still shows one small silent line while RazorNav is guiding you.",
                    checked = settingsManager.turnNotificationEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.turnNotificationEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Lane guidance",
                    subtitle = "Highlight which lanes to use before turns, forks, and exits.",
                    checked = settingsManager.laneGuidanceEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.laneGuidanceEnabled = enabled
                    render()
                }

                val speedCamerasEnabled = settingsManager.speedCamerasEnabled
                addSwitchRow(
                    container = container,
                    title = "Speed cameras",
                    subtitle = "Show fixed speed cameras on the map and warn ahead.",
                    checked = speedCamerasEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.speedCamerasEnabled = enabled
                    render()
                }

                val redLightCamerasEnabled = settingsManager.redLightCamerasEnabled
                addSwitchRow(
                    container = container,
                    title = "Red-light cameras",
                    subtitle = "Show red-light cameras on the map and warn ahead.",
                    checked = redLightCamerasEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.redLightCamerasEnabled = enabled
                    render()
                }

                val alprCamerasEnabled = settingsManager.alprCamerasEnabled
                addSwitchRow(
                    container = container,
                    title = "License plate readers (DeFlock)",
                    subtitle = "Show DeFlock ALPR cameras on the map and warn ahead. OpenStreetMap data only.",
                    checked = alprCamerasEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.alprCamerasEnabled = enabled
                    render()
                }

                val anyCameraAlertsEnabled = speedCamerasEnabled || redLightCamerasEnabled || alprCamerasEnabled
                val speedCameraVoiceEnabled = settingsManager.speedCameraVoiceEnabled
                addSwitchRow(
                    container = container,
                    title = "Speed camera voice alerts",
                    subtitle = "Speak a warning when approaching a camera.",
                    checked = speedCameraVoiceEnabled && anyCameraAlertsEnabled,
                    enabled = anyCameraAlertsEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    if (settingsManager.speedCamerasEnabled || settingsManager.redLightCamerasEnabled || settingsManager.alprCamerasEnabled) {
                        settingsManager.speedCameraVoiceEnabled = enabled
                    }
                    render()
                }

                val junctionCloseUps = settingsManager.isJunctionCloseUpsEnabled
                addSwitchRow(
                    container = container,
                    title = "Exit & ramp close-ups",
                    subtitle = "Zoom in smoothly at highway exits, forks, and ramps.",
                    checked = junctionCloseUps,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isJunctionCloseUpsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Stop signs & traffic lights",
                    subtitle = "Show stop sign and traffic signal pins on the map.",
                    checked = settingsManager.intersectionIconsEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.intersectionIconsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Roundabout exit numbers",
                    subtitle = "Show exit numbers and roundabout icons on turns.",
                    checked = settingsManager.roundaboutDiagramsEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.roundaboutDiagramsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Parked car pin",
                    subtitle = "Show the parking spot you save on the map.",
                    checked = settingsManager.parkedCarPinEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.parkedCarPinEnabled = enabled
                    render()
                }

                val threshold = settingsManager.speedAlertThresholdMph
                val speedAlertEnabled = settingsManager.isSpeedAlertEnabled
                addSwitchRow(
                    container = container,
                    title = "Over-Speed Sound",
                    subtitle = if (speedAlertEnabled) {
                        "Chime when exceeding limit by +$threshold mph"
                    } else {
                        "Sound alert off"
                    },
                    checked = speedAlertEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isSpeedAlertEnabled = enabled
                    render()
                }

                addClickRow(
                    container = container,
                    title = "Speed Limit Buffer",
                    subtitle = "Current: +$threshold mph (Tap to cycle: 5 / 10 / 15 / 20)",
                    query = query,
                    showAll = showAll
                ) {
                    settingsManager.cycleSpeedAlertThresholdMph()
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "School Zone Alerts",
                    subtitle = if (settingsManager.isSchoolZoneAlertEnabled) {
                        "Alerting ahead of school zones"
                    } else {
                        "School zone alerts off"
                    },
                    checked = settingsManager.isSchoolZoneAlertEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isSchoolZoneAlertEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Railroad Crossing Alerts",
                    subtitle = if (settingsManager.isRailroadAlertEnabled) {
                        "Alerting ahead of rail crossings"
                    } else {
                        "Railroad crossing alerts off"
                    },
                    checked = settingsManager.isRailroadAlertEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isRailroadAlertEnabled = enabled
                    render()
                }

            }

            "alerts" -> {
                val openDataOnly = settingsManager.isOpenDataOnlyEnabled
                addSwitchRow(
                    container = container,
                    title = "Use without Google",
                    subtitle = "Skip Google-backed services. Use OpenFreeMap, Overpass and DeFlock only.",
                    checked = openDataOnly,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isOpenDataOnlyEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "License plate readers (DeFlock)",
                    subtitle = "Show DeFlock ALPR cameras on the map and warn ahead. OpenStreetMap data only.",
                    checked = settingsManager.alprCamerasEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.alprCamerasEnabled = enabled
                    render()
                }

                val wazeAllowed = !openDataOnly
                val liveEnabled = settingsManager.isLiveWazeReportsEnabled && wazeAllowed
                addSwitchRow(
                    container = container,
                    title = "Live Waze reports",
                    subtitle = if (!wazeAllowed) {
                        "Off while Use without Google is on. No Waze requests are sent."
                    } else if (liveEnabled) {
                        "Anonymous Waze road alerts and cameras. Off stops all Waze network requests."
                    } else {
                        "Off. No Waze network requests are sent."
                    },
                    checked = liveEnabled,
                    enabled = wazeAllowed,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isLiveWazeReportsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Live traffic (Waze)",
                    subtitle = "Show live Waze traffic lines on the map.",
                    checked = settingsManager.isWazeTrafficEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeTrafficEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Route traffic colors",
                    subtitle = if (liveEnabled) {
                        "Color matching route segments from live Waze traffic."
                    } else {
                        "Needs Live Waze reports. Route stays solid."
                    },
                    checked = settingsManager.isRouteTrafficColorsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isRouteTrafficColorsEnabled = enabled
                    render()
                }

                addSwitchRow(
                    container = container,
                    title = "Police",
                    subtitle = "Show police reports and warn ahead.",
                    checked = settingsManager.isWazePoliceAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazePoliceAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Crashes",
                    subtitle = "Show crash reports and warn ahead.",
                    checked = settingsManager.isWazeCrashAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeCrashAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Hazards",
                    subtitle = "Show road hazards and warn ahead.",
                    checked = settingsManager.isWazeHazardAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeHazardAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Weather",
                    subtitle = "Show weather hazards and warn ahead.",
                    checked = settingsManager.isWazeWeatherAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeWeatherAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Roadworks",
                    subtitle = "Show roadwork reports and warn ahead.",
                    checked = settingsManager.isWazeRoadworksAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeRoadworksAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Closures",
                    subtitle = "Show road closures and warn ahead.",
                    checked = settingsManager.isWazeClosureAlertsEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeClosureAlertsEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Speed cameras (Waze)",
                    subtitle = "Show Waze speed cameras and warn ahead.",
                    checked = settingsManager.isWazeSpeedCamerasEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeSpeedCamerasEnabled = enabled
                    render()
                }
                addSwitchRow(
                    container = container,
                    title = "Red-light cameras (Waze)",
                    subtitle = "Show Waze red-light cameras and warn ahead.",
                    checked = settingsManager.isWazeRedLightCamerasEnabled,
                    enabled = liveEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazeRedLightCamerasEnabled = enabled
                    render()
                }
            }

            "voice" -> {
                val voiceEnabled = settingsManager.isVoiceGuidanceEnabled
                addSwitchRow(
                    container = container,
                    title = "Voice Guidance",
                    subtitle = if (voiceEnabled) "Spoken turn alerts enabled" else "Muted",
                    checked = voiceEnabled,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isVoiceGuidanceEnabled = enabled
                    render()
                }
            }

            "car" -> {
                val wazePuckOnCar = settingsManager.isWazePuckOnAndroidAutoEnabled
                addSwitchRow(
                    container = container,
                    title = "Waze Puck on Android Auto",
                    subtitle = if (wazePuckOnCar) {
                        "Teal Waze arrow puck on the car screen"
                    } else {
                        "Default blue arrow puck on the car screen"
                    },
                    checked = wazePuckOnCar,
                    query = query,
                    showAll = showAll
                ) { enabled ->
                    settingsManager.isWazePuckOnAndroidAutoEnabled = enabled
                    render()
                }

                addInfoRow(
                    container = container,
                    title = "Shared with Android Auto",
                    subtitle = "Phone and car read the same settings store; changes sync both ways",
                    query = query,
                    showAll = showAll
                )
                addInfoRow(
                    container = container,
                    title = "Phone and Android Auto",
                    subtitle = "One map engine and one settings store for both screens",
                    query = query,
                    showAll = showAll
                )
            }

            "about" -> {
                addInfoRow(
                    container = container,
                    title = "On-device storage",
                    subtitle = "Saved places, recent places and preferences stay on this phone",
                    query = query,
                    showAll = showAll
                )
                addInfoRow(
                    container = container,
                    title = "No Google sign-in",
                    subtitle = "RazorNav does not ask for an account",
                    query = query,
                    showAll = showAll
                )
                addInfoRow(
                    container = container,
                    title = "RazorNav",
                    subtitle = "Version ${appVersionName()}",
                    query = query,
                    showAll = showAll
                )
            }
        }
    }

    private fun appVersionName(): String {
        return runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0.1.0"
    }

    private fun styleDescription(mode: SettingsManager.MapStyleMode): String = when (mode) {
        SettingsManager.MapStyleMode.DAY -> "Bright daytime style active"
        SettingsManager.MapStyleMode.DUSK -> "Warm dusk 3D style active"
        SettingsManager.MapStyleMode.NIGHT -> "Dark vector style active"
    }

    private fun matches(query: String, title: String, subtitle: String): Boolean {
        if (query.isBlank()) return true
        return title.lowercase().contains(query) || subtitle.lowercase().contains(query)
    }

    private fun addRowDivider(container: LinearLayout) {
        if (container.childCount > 0) {
            container.addView(divider())
        }
    }

    private fun addInfoRow(
        container: LinearLayout,
        title: String,
        subtitle: String,
        query: String,
        showAll: Boolean
    ) {
        if (!showAll && !matches(query, title, subtitle)) return
        addRowDivider(container)
        container.addView(
            rowShell(title, subtitle, clickable = false)
        )
    }

    private fun addClickRow(
        container: LinearLayout,
        title: String,
        subtitle: String,
        query: String,
        showAll: Boolean,
        onClick: () -> Unit
    ) {
        if (!showAll && !matches(query, title, subtitle)) return
        addRowDivider(container)
        container.addView(
            rowShell(title, subtitle, clickable = true, onClick = onClick)
        )
    }

    private fun addSwitchRow(
        container: LinearLayout,
        title: String,
        subtitle: String,
        checked: Boolean,
        enabled: Boolean = true,
        query: String,
        showAll: Boolean,
        onChanged: (Boolean) -> Unit
    ) {
        if (!showAll && !matches(query, title, subtitle)) return
        addRowDivider(container)
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val row = rowShell(title, subtitle, clickable = false)
        row.alpha = if (enabled) 1f else 0.45f
        val toggle = Switch(this).apply {
            isEnabled = enabled
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked))
            thumbTintList = ColorStateList(
                states,
                intArrayOf("#FFFFFF".toColorInt(), "#94A3B8".toColorInt())
            )
            trackTintList = ColorStateList(
                states,
                intArrayOf(PhoneUi.COLOR_BLUE_BRIGHT.toColorInt(), "#2A2A2A".toColorInt())
            )
            setOnCheckedChangeListener { _: CompoundButton, value: Boolean -> onChanged(value) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(10) }
        }
        row.addView(toggle)
        container.addView(row)
    }

    private fun rowShell(
        title: String,
        subtitle: String,
        clickable: Boolean,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(this, value) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(13), dp(12), dp(13))
            if (clickable) {
                isClickable = true
                if (onClick != null) setOnClickListener { onClick() }
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(
            TextView(this).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = android.graphics.Typeface.create(
                    android.graphics.Typeface.SANS_SERIF,
                    android.graphics.Typeface.NORMAL
                )
                includeFontPadding = false
            }
        )
        texts.addView(
            TextView(this).apply {
                text = subtitle
                setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                includeFontPadding = false
                setPadding(0, dp(3), 0, 0)
            }
        )
        row.addView(texts)
        return row
    }
}
