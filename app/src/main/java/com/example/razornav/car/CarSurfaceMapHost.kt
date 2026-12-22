package com.example.razornav.car

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.widget.FrameLayout
import androidx.car.app.SurfaceContainer
import com.example.razornav.map.CarMapEngine

/**
 * Android Auto only. It creates the virtual display and the presentation for
 * the car surface, then puts the shared map engine view inside it.
 * The phone side does not use this class.
 */
class CarSurfaceMapHost(
    private val context: Context,
    private val mapEngine: CarMapEngine
) {
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapContainer: FrameLayout? = null

    fun attach(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        val width = surfaceContainer.width
        val height = surfaceContainer.height
        val densityDpi = if (surfaceContainer.dpi > 0) {
            surfaceContainer.dpi
        } else {
            context.resources.displayMetrics.densityDpi
        }
        if (width <= 0 || height <= 0) return

        detach()

        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        val vd = displayManager.createVirtualDisplay(
            "RazorNavCarDisplay",
            width,
            height,
            densityDpi,
            surface,
            flags
        )
        virtualDisplay = vd

        val displayContext = context.createDisplayContext(vd.display)
        val pres = Presentation(displayContext, vd.display)
        presentation = pres
        val container = FrameLayout(displayContext).apply {
            clipChildren = false
            clipToPadding = false
        }
        mapContainer = container
        pres.setContentView(container)
        try {
            pres.show()
        } catch (_: Exception) {
            detach()
            return
        }
        mapEngine.attachMapView(container, displayContext, width, height)
    }

    fun detach() {
        mapEngine.detachMapView()
        mapContainer?.removeAllViews()
        mapContainer = null
        try {
            presentation?.dismiss()
        } catch (_: Exception) {
        }
        presentation = null
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
    }
}
