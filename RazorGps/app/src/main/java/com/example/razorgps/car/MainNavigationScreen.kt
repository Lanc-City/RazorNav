package com.example.razorgps.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.razorgps.data.SettingsManager
import com.example.razorgps.data.TokenManager
import com.mapbox.api.directions.v5.models.RouteOptions
import com.mapbox.bindgen.Value
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraBoundsOptions
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.ContextMode
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapOptions
import com.mapbox.maps.MapboxMap
import com.mapbox.maps.Style
import com.mapbox.maps.applyDefaultParams
import com.mapbox.maps.extension.androidauto.MapboxCarMap
import com.mapbox.maps.extension.androidauto.MapboxCarMapObserver
import com.mapbox.maps.extension.androidauto.MapboxCarMapSurface
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.navigation.base.ExperimentalPreviewMapboxNavigationAPI
import com.mapbox.navigation.base.route.NavigationRoute
import com.mapbox.navigation.base.route.NavigationRouterCallback
import com.mapbox.navigation.base.route.RouterFailure
import com.mapbox.navigation.core.lifecycle.MapboxNavigationApp
import com.mapbox.navigation.core.trip.session.TripSessionState
import com.mapbox.navigation.core.trip.session.TripSessionStateObserver
import com.mapbox.navigation.core.trip.session.RouteProgressObserver
import com.mapbox.navigation.ui.androidauto.navigation.CarNavigationInfoProvider
import com.mapbox.navigation.ui.androidauto.navigation.CarNavigationCamera
import com.mapbox.navigation.ui.androidauto.navigation.CarCameraMode
import com.mapbox.navigation.ui.androidauto.navigation.audioguidance.CarAudioGuidanceAction
import com.mapbox.navigation.ui.androidauto.preview.CarRouteLineRenderer
import com.mapbox.navigation.ui.androidauto.map.logo.CarLogoRenderer
import com.mapbox.navigation.ui.androidauto.navigation.speedlimit.CarSpeedLimitRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@RequiresCarApi(7)
@OptIn(ExperimentalPreviewMapboxNavigationAPI::class, ExperimentalCoroutinesApi::class)
class MainNavigationScreen(
    carContext: CarContext,
    private val mapboxCarMap: MapboxCarMap
) : Screen(carContext) {

    private val settingsManager = SettingsManager(carContext)

    private val navigationInfo = CarNavigationInfoProvider().invalidateOnChange(this)
    private val routeLineRenderer = CarRouteLineRenderer()
    private val logoRenderer = CarLogoRenderer()
    private val speedLimitRenderer = CarSpeedLimitRenderer()

    private val carNavigationCamera = CarNavigationCamera(
        initialCarCameraMode = CarCameraMode.FOLLOWING,
        alternativeCarCameraMode = CarCameraMode.OVERVIEW,
        initialCameraOptions = CameraOptions.Builder()
            .zoom(19.0)
            .pitch(40.0)
            .build()
    )

    private var activeMapboxMap: MapboxMap? = null

    private val scope = CoroutineScope(Dispatchers.Main)
    private val navigationManager: NavigationManager = carContext.getCarService(NavigationManager::class.java)

    private val tripSessionStateObserver = TripSessionStateObserver { state ->
        if (state == TripSessionState.STARTED) {
            Handler(Looper.getMainLooper()).postDelayed({
                carNavigationCamera.zoomUpdatesAllowed(true)
                carNavigationCamera.updateCameraMode(CarCameraMode.FOLLOWING)
            }, 300)
        }
    }

    private val routeProgressObserver = RouteProgressObserver { routeProgress ->
        routeProgress.bannerInstructions?.primary()?.let { banner ->
            val instructionText = banner.text()
            val isHazardAlert = instructionText.contains("railroad", ignoreCase = true) ||
                    instructionText.contains("school", ignoreCase = true)

            if (isHazardAlert) {
                android.util.Log.w("RazorNav", "Hazard Alert detected: $instructionText")
            }
        }
    }

    private val mapObservers: List<MapboxCarMapObserver>
        get() {
            val observers = mutableListOf(
                navigationInfo,
                routeLineRenderer,
                logoRenderer,
                speedLimitRenderer,
                carNavigationCamera
            )

            observers.add(object : MapboxCarMapObserver {
                override fun onAttached(mapboxCarMapSurface: MapboxCarMapSurface) {
                    val map = mapboxCarMapSurface.mapSurface.mapboxMap
                    activeMapboxMap = map
                    val is3DEnabled = settingsManager.is3DMapEnabled

                    map.setBounds(CameraBoundsOptions.Builder().minPitch(0.0).maxPitch(if (is3DEnabled) 60.0 else 0.0).build())

                    map.getStyle { style ->
                        val lightPresetValue = if (settingsManager.isDarkMode) "night" else "day"
                        style.setStyleImportConfigProperty(
                            "basemap",
                            "lightPreset",
                            Value.valueOf(lightPresetValue)
                        )
                    }

                    val hasFine = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    val hasCoarse = ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

                    if (hasFine || hasCoarse) {
                        try {
                            @SuppressLint("MissingPermission")
                            val locationPlugin = mapboxCarMapSurface.mapSurface.location
                            locationPlugin.updateSettings {
                                enabled = true
                                pulsingEnabled = true
                            }
                        } catch (_: SecurityException) {}
                    }
                }
            })
            return observers
        }

    init {
        mapboxCarMap.setGestureHandler(carNavigationCamera.gestureHandler)

        val styleUri = Style.STANDARD

        mapboxCarMap.setup(
            carContext,
            MapInitOptions(
                context = carContext,
                styleUri = styleUri,
                mapOptions = MapOptions.Builder()
                    .applyDefaultParams(carContext)
                    .contextMode(ContextMode.SHARED)
                    .build()
            )
        )

        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                mapObservers.forEach(mapboxCarMap::registerObserver)
                try {
                    MapboxNavigationApp.current()?.registerTripSessionStateObserver(tripSessionStateObserver)
                    MapboxNavigationApp.current()?.registerRouteProgressObserver(routeProgressObserver)
                    if (MapboxNavigationApp.current()?.getTripSessionState() != TripSessionState.STARTED) {
                        MapboxNavigationApp.current()?.startTripSession()
                    }
                    Handler(Looper.getMainLooper()).postDelayed({
                        carNavigationCamera.zoomUpdatesAllowed(true)
                        carNavigationCamera.updateCameraMode(CarCameraMode.FOLLOWING)
                    }, 300)
                } catch (_: Exception) {}

                navigationManager.setNavigationManagerCallback(object : NavigationManagerCallback {
                    @SuppressLint("MissingPermission")
                    override fun onStopNavigation() {
                        MapboxNavigationApp.current()?.stopTripSession()
                        MapboxNavigationApp.current()?.setNavigationRoutes(emptyList())
                        navigationManager.navigationEnded()

                        screenManager.push(SettingsScreen(carContext))
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (screenManager.screenStack.size > 1) {
                                screenManager.pop()
                            }
                        }, 150)
                    }
                })
            }

            override fun onPause(owner: androidx.lifecycle.LifecycleOwner) {
                activeMapboxMap = null
                mapboxCarMap.setGestureHandler(null)
                mapObservers.forEach(mapboxCarMap::unregisterObserver)
                try {
                    MapboxNavigationApp.current()?.unregisterTripSessionStateObserver(tripSessionStateObserver)
                    MapboxNavigationApp.current()?.unregisterRouteProgressObserver(routeProgressObserver)
                } catch (_: Exception) {}
            }
        })
    }

    private suspend fun com.google.android.gms.tasks.Task<Location>.await(): Location? =
        suspendCancellableCoroutine { continuation ->
            try {
                addOnSuccessListener { continuation.resume(it) }
                addOnFailureListener { continuation.resume(null) }
            } catch (_: SecurityException) {
                continuation.resume(null)
            }
        }

    override fun onGetTemplate(): Template {
        val tokenManager = TokenManager(carContext)
        val tomTomApiKey = tokenManager.tomtomToken.ifBlank { "" }
        val searchClient = HybridSearchClient(tomTomApiKey)

        val searchAction = Action.Builder()
            .setTitle("Search")
            .setOnClickListener {
                scope.launch {
                    var currentLat = 40.0379
                    var currentLon = -76.3055

                    val hasFineLocation = ContextCompat.checkSelfPermission(
                        carContext,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED

                    val hasCoarseLocation = ContextCompat.checkSelfPermission(
                        carContext,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED

                    if (hasFineLocation || hasCoarseLocation) {
                        try {
                            val fusedLocationClient = com.google.android.gms.location.LocationServices
                                .getFusedLocationProviderClient(carContext)

                            @SuppressLint("MissingPermission")
                            val location = try {
                                fusedLocationClient.lastLocation.await()
                            } catch (_: SecurityException) {
                                null
                            }

                            if (location != null) {
                                currentLat = location.latitude
                                currentLon = location.longitude
                            }
                        } catch (_: Exception) {}
                    }

                    screenManager.push(
                        DestinationSearchScreen(
                            carContext = carContext,
                            searchClient = searchClient,
                            currentLat = currentLat,
                            currentLon = currentLon,
                            onRouteSelected = { destLat: Double, destLon: Double, destName: String, destAddress: String ->
                                val originPoint = Point.fromLngLat(currentLon, currentLat)
                                val destPoint = Point.fromLngLat(destLon, destLat)

                                val routeOptionsBuilder = RouteOptions.builder()
                                    .profile(com.mapbox.api.directions.v5.DirectionsCriteria.PROFILE_DRIVING)
                                    .coordinatesList(listOf(originPoint, destPoint))
                                    .alternatives(false)
                                    .steps(true)
                                    .voiceInstructions(true)
                                    .bannerInstructions(true)

                                if (settingsManager.avoidTolls) {
                                    routeOptionsBuilder.exclude("toll")
                                }
                                if (settingsManager.avoidMotorways) {
                                    routeOptionsBuilder.exclude("motorway")
                                }

                                MapboxNavigationApp.current()?.let { navApp ->
                                    navApp.requestRoutes(
                                        routeOptionsBuilder.build(),
                                        object : NavigationRouterCallback {
                                            override fun onRoutesReady(routes: List<NavigationRoute>, routerOrigin: String) {
                                                if (routes.isNotEmpty()) {
                                                    val selectedRoute = routes.first()
                                                    val realDistance = selectedRoute.directionsRoute.distance()
                                                    val realDuration = selectedRoute.directionsRoute.duration().toInt()

                                                    navApp.setNavigationRoutes(routes)

                                                    scope.launch(Dispatchers.Main) {
                                                        screenManager.pop()

                                                        screenManager.push(
                                                            RoutePreviewScreen(
                                                                carContext = carContext,
                                                                destName = destName,
                                                                address = destAddress,
                                                                distanceMeters = realDistance,
                                                                durationSeconds = realDuration,
                                                                onStartNavigation = {
                                                                    navigationManager.navigationStarted()
                                                                    navApp.setNavigationRoutes(routes)
                                                                    try {
                                                                        navApp.startTripSession()
                                                                        Handler(Looper.getMainLooper()).postDelayed({
                                                                            carNavigationCamera.zoomUpdatesAllowed(true)
                                                                            carNavigationCamera.updateCameraMode(CarCameraMode.FOLLOWING)
                                                                        }, 300)
                                                                    } catch (e: Exception) {
                                                                        android.util.Log.e("RazorNav", "Trip session error", e)
                                                                    }
                                                                    screenManager.pop()
                                                                    invalidate()
                                                                }
                                                            )
                                                        )
                                                    }
                                                }
                                            }

                                            override fun onFailure(reasons: List<RouterFailure>, routeOptions: RouteOptions) {}

                                            override fun onCanceled(routeOptions: RouteOptions, routerOrigin: String) {}
                                        }
                                    )
                                }
                            }
                        )
                    )
                }
            }
            .build()

        val settingsAction = Action.Builder()
            .setTitle("Settings")
            .setOnClickListener {
                screenManager.push(SettingsScreen(carContext))
            }
            .build()

        val audioGuidanceAction = CarAudioGuidanceAction().getAction(this)

        val actionStripBuilder = ActionStrip.Builder()
            .addAction(audioGuidanceAction)
            .addAction(searchAction)
            .addAction(settingsAction)

        val zoomInAction = Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, android.R.drawable.ic_input_add)).build())
            .setOnClickListener {
                activeMapboxMap?.let { map ->
                    carNavigationCamera.zoomUpdatesAllowed(false)
                    val currentZoom = map.cameraState.zoom
                    map.easeTo(
                        CameraOptions.Builder().zoom(currentZoom + 1.0).build(),
                        MapAnimationOptions.Builder().duration(200L).build()
                    )
                }
            }
            .build()

        val zoomOutAction = Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, android.R.drawable.ic_delete)).build())
            .setOnClickListener {
                activeMapboxMap?.let { map ->
                    carNavigationCamera.zoomUpdatesAllowed(false)
                    val currentZoom = map.cameraState.zoom
                    map.easeTo(
                        CameraOptions.Builder().zoom(currentZoom - 1.0).build(),
                        MapAnimationOptions.Builder().duration(200L).build()
                    )
                }
            }
            .build()

        val recenterAction = Action.Builder()
            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, android.R.drawable.ic_menu_mylocation)).build())
            .setOnClickListener {
                carNavigationCamera.zoomUpdatesAllowed(true)
                carNavigationCamera.updateCameraMode(CarCameraMode.FOLLOWING)
            }
            .build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(zoomInAction)
            .addAction(zoomOutAction)
            .addAction(recenterAction)
            .build()

        val templateBuilder = NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())
            .setMapActionStrip(mapActionStrip)

        if (settingsManager.showStreetNames) {
            navigationInfo.carNavigationInfo.value.navigationInfo?.let { info ->
                templateBuilder.setNavigationInfo(info)
            }
        }

        navigationInfo.carNavigationInfo.value.destinationTravelEstimate?.let { estimate ->
            templateBuilder.setDestinationTravelEstimate(estimate)
        }

        return templateBuilder.build()
    }
}