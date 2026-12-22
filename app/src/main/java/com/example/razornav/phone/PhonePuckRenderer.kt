package com.example.razornav.phone

import android.graphics.Bitmap
import com.example.razornav.map.WazePuckRenderer

/**
 * Phone 3D navigation puck bitmap. It uses the shared Waze-style puck so the
 * phone and the car can show the same arrow and house badge.
 */
object PhonePuckRenderer {
    fun createPuckBitmap(): Bitmap = WazePuckRenderer.createPuckBitmap()
}
