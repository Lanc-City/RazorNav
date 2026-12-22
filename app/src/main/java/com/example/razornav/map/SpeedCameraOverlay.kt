package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.CameraKind
import com.example.razornav.routing.SpeedCamera
import com.example.razornav.routing.SpeedCameraDedup
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** Draws fixed OSM speed and red-light cameras as a symbol layer on the map. */
class SpeedCameraOverlay {
    private var cameras: List<SpeedCamera> = emptyList()

    fun updateCameras(cameras: List<SpeedCamera>, style: Style?) {
        this.cameras = SpeedCameraDedup.dedupe(cameras)
        style?.let { installOrUpdate(it) }
    }

    fun clear(style: Style?) {
        cameras = emptyList()
        style?.let { installOrUpdate(it) }
    }

    fun installOrUpdate(style: Style) {
        if (style.getImage(ICON_ID) == null) {
            style.addImage(ICON_ID, createSpeedCameraBitmap())
        }
        if (style.getImage(RED_LIGHT_ICON_ID) == null) {
            style.addImage(RED_LIGHT_ICON_ID, createRedLightCameraBitmap())
        }

        val features = cameras.map { camera ->
            Feature.fromGeometry(
                Point.fromLngLat(camera.location.longitude, camera.location.latitude)
            ).apply {
                addStringProperty(PROP_ID, camera.id)
                addStringProperty(PROP_KIND, camera.kind.name)
                camera.maxSpeedMph?.let { addNumberProperty(PROP_MAXSPEED, it) }
            }
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }

        val iconExpression = Expression.match(
            Expression.get(PROP_KIND),
            Expression.literal(ICON_ID),
            Expression.stop(CameraKind.RED_LIGHT.name, RED_LIGHT_ICON_ID)
        )
        val existingLayer = style.getLayerAs<SymbolLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(0.90f),
                PropertyFactory.iconAnchor(org.maplibre.android.style.layers.Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(0.90f),
                PropertyFactory.iconAnchor(org.maplibre.android.style.layers.Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun createSpeedCameraBitmap(): Bitmap {
        val width = 64
        val height = 76
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val cx = width / 2f

        val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#D32F2F".toColorInt()
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val cameraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#D32F2F".toColorInt()
            style = Paint.Style.FILL
        }

        canvas.drawCircle(cx, 30f, 25f, pinPaint)
        canvas.drawCircle(cx, 30f, 25f, borderPaint)
        val pointer = android.graphics.Path().apply {
            moveTo(cx - 11f, 49f)
            lineTo(cx + 11f, 49f)
            lineTo(cx, 70f)
            close()
        }
        canvas.drawPath(pointer, pinPaint)

        canvas.drawRoundRect(RectF(16f, 22f, 48f, 40f), 4f, 4f, cameraPaint)
        canvas.drawRoundRect(RectF(25f, 16f, 39f, 25f), 3f, 3f, cameraPaint)
        canvas.drawCircle(cx, 31f, 7.5f, lensPaint)
        canvas.drawCircle(cx, 31f, 3.5f, cameraPaint)
        return bitmap
    }

    private fun createRedLightCameraBitmap(): Bitmap {
        val width = 64
        val height = 76
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val cx = width / 2f

        val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1E40AF".toColorInt()
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#EF4444".toColorInt()
            style = Paint.Style.FILL
        }
        val amberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#F59E0B".toColorInt()
            style = Paint.Style.FILL
        }
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#22C55E".toColorInt()
            style = Paint.Style.FILL
        }

        canvas.drawCircle(cx, 30f, 25f, pinPaint)
        canvas.drawCircle(cx, 30f, 25f, borderPaint)
        val pointer = android.graphics.Path().apply {
            moveTo(cx - 11f, 49f)
            lineTo(cx + 11f, 49f)
            lineTo(cx, 70f)
            close()
        }
        canvas.drawPath(pointer, pinPaint)

        canvas.drawRoundRect(RectF(24f, 12f, 40f, 48f), 4f, 4f, housingPaint)
        canvas.drawCircle(cx, 19f, 4.6f, redPaint)
        canvas.drawCircle(cx, 30f, 4.2f, amberPaint)
        canvas.drawCircle(cx, 41f, 4.2f, greenPaint)
        return bitmap
    }

    companion object {
        const val ICON_ID = "razornav-icon-speed-camera"
        const val RED_LIGHT_ICON_ID = "razornav-icon-red-light-camera"
        const val SOURCE_ID = "razornav-speed-cameras-source"
        const val LAYER_ID = "razornav-speed-cameras-layer"
        private const val PROP_ID = "id"
        private const val PROP_KIND = "kind"
        private const val PROP_MAXSPEED = "maxspeed_mph"
    }
}
