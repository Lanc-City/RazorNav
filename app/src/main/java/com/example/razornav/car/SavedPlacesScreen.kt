package com.example.razornav.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.toColorInt
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate

private enum class SavedPlaceIconKind {
    HOME,
    WORK,
    FAVORITE,
    RECENT
}

@RequiresCarApi(7)
class SavedPlacesScreen(
    carContext: CarContext,
    private val settingsManager: SettingsManager = SettingsManager(carContext),
    private val currentLocationProvider: () -> GeoPoint,
    private val onPlaceSelected: (PlaceCandidate) -> Unit
) : Screen(carContext) {

    private fun createWazeBadgeIcon(kind: SavedPlaceIconKind): CarIcon {
        val size = 88
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val bgHex = when (kind) {
            SavedPlaceIconKind.HOME -> "#22C55E"
            SavedPlaceIconKind.WORK -> "#F97316"
            SavedPlaceIconKind.FAVORITE -> "#EAB308"
            SavedPlaceIconKind.RECENT -> "#38BDF8"
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgHex.toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(6f, 6f, size - 6f, size - 6f), 22f, 22f, bgPaint)

        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (kind) {
            SavedPlaceIconKind.HOME -> {
                val roof = Path().apply {
                    moveTo(cx, cy - 18f)
                    lineTo(cx + 18f, cy - 1f)
                    lineTo(cx - 18f, cy - 1f)
                    close()
                }
                canvas.drawPath(roof, whiteFill)
                canvas.drawRect(RectF(cx - 12f, cy - 1f, cx + 12f, cy + 16f), whiteFill)
            }
            SavedPlaceIconKind.WORK -> {
                canvas.drawRoundRect(RectF(cx - 16f, cy - 8f, cx + 16f, cy + 16f), 4f, 4f, whiteFill)
                canvas.drawRoundRect(RectF(cx - 7f, cy - 15f, cx + 7f, cy - 6f), 3f, 3f, whiteStroke)
            }
            SavedPlaceIconKind.FAVORITE -> {
                canvas.drawCircle(cx, cy, 11f, whiteFill)
            }
            SavedPlaceIconKind.RECENT -> {
                canvas.drawCircle(cx, cy, 16f, whiteStroke)
                canvas.drawLine(cx, cy, cx, cy - 8f, whiteStroke)
                canvas.drawLine(cx, cy, cx + 7f, cy + 3f, whiteStroke)
            }
        }

        return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()

        val home = settingsManager.homeLocation
        listBuilder.addItem(
            Row.Builder()
                .setTitle("Home")
                .addText(
                    home?.let { "${it.title} • ${it.subtitle.ifBlank { "Saved" }}" }
                        ?: "Set Home from current location"
                )
                .setImage(createWazeBadgeIcon(SavedPlaceIconKind.HOME))
                .setOnClickListener {
                    if (home != null) {
                        onPlaceSelected(home)
                        finish()
                    } else {
                        val here = currentLocationProvider()
                        settingsManager.homeLocation = PlaceCandidate(
                            id = "home",
                            title = "Home",
                            subtitle = "Saved location",
                            location = here
                        )
                        invalidate()
                    }
                }
                .build()
        )

        val work = settingsManager.workLocation
        listBuilder.addItem(
            Row.Builder()
                .setTitle("Work")
                .addText(
                    work?.let { "${it.title} • ${it.subtitle.ifBlank { "Saved" }}" }
                        ?: "Set Work from current location"
                )
                .setImage(createWazeBadgeIcon(SavedPlaceIconKind.WORK))
                .setOnClickListener {
                    if (work != null) {
                        onPlaceSelected(work)
                        finish()
                    } else {
                        val here = currentLocationProvider()
                        settingsManager.workLocation = PlaceCandidate(
                            id = "work",
                            title = "Work",
                            subtitle = "Saved location",
                            location = here
                        )
                        invalidate()
                    }
                }
                .build()
        )

        settingsManager.getFavorites().forEach { fav ->
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(fav.title)
                    .addText(fav.subtitle.ifBlank { "Saved favorite" })
                    .setImage(createWazeBadgeIcon(SavedPlaceIconKind.FAVORITE))
                    .addAction(
                        Action.Builder()
                            .setTitle("Unstar")
                            .setOnClickListener {
                                settingsManager.toggleFavorite(fav)
                                invalidate()
                            }
                            .build()
                    )
                    .setOnClickListener {
                        onPlaceSelected(fav)
                        finish()
                    }
                    .build()
            )
        }

        settingsManager.getRecentPlaces().forEach { recent ->
            val isFav = settingsManager.isFavorite(recent)
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(recent.title)
                    .addText(recent.subtitle.ifBlank { "Recent destination" })
                    .setImage(
                        createWazeBadgeIcon(
                            if (isFav) SavedPlaceIconKind.FAVORITE else SavedPlaceIconKind.RECENT
                        )
                    )
                    .addAction(
                        Action.Builder()
                            .setTitle(if (isFav) "Unstar" else "Save")
                            .setOnClickListener {
                                settingsManager.toggleFavorite(recent)
                                invalidate()
                            }
                            .build()
                    )
                    .setOnClickListener {
                        onPlaceSelected(recent)
                        finish()
                    }
                    .build()
            )
        }

        val header = Header.Builder()
            .setTitle("Saved & Recent")
            .setStartHeaderAction(Action.BACK)
            .build()

        return ListTemplate.Builder()
            .setSingleList(listBuilder.build())
            .setHeader(header)
            .build()
    }
}