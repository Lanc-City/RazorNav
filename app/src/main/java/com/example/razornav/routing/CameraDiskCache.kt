package com.example.razornav.routing

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the merged OpenStreetMap + DeFlock camera list on disk so camera
 * warnings still work offline and when Live Waze reports or Google services
 * are off. The codec is pure so unit tests can reload a file from disk.
 */
class CameraDiskCache(private val file: File) {
    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, FILE_NAME)
    )

    private val lock = Any()

    fun load(): List<SpeedCamera> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        runCatching { decode(file.readText()) }.getOrDefault(emptyList())
    }

    /**
     * Merges previously saved cameras with fresh OSM and DeFlock cameras by id,
     * writes the merged list back to disk and returns it.
     */
    fun merge(
        osmCameras: List<SpeedCamera>,
        deFlockCameras: List<SpeedCamera>
    ): List<SpeedCamera> = synchronized(lock) {
        val merged = LinkedHashMap<String, SpeedCamera>()
        for (camera in load()) merged[camera.id] = camera
        for (camera in osmCameras) merged[camera.id] = camera
        for (camera in deFlockCameras) merged[camera.id] = camera
        val trimmed = if (merged.size > MAX_CACHED_CAMERAS) {
            merged.values.toList().takeLast(MAX_CACHED_CAMERAS)
        } else {
            merged.values.toList()
        }
        save(trimmed)
        trimmed
    }

    fun save(cameras: List<SpeedCamera>) = synchronized(lock) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encode(cameras))
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    companion object {
        const val FILE_NAME = "razornav_road_cameras.json"
        const val MAX_CACHED_CAMERAS = 6_000

        fun encode(cameras: List<SpeedCamera>): String {
            val array = JSONArray()
            for (camera in cameras) {
                array.put(
                    JSONObject().apply {
                        put("id", camera.id)
                        put("lat", camera.location.latitude)
                        put("lng", camera.location.longitude)
                        put("kind", camera.kind.name)
                        camera.maxSpeedMph?.let { put("maxspeed_mph", it) }
                        camera.directionDegrees?.let { put("direction_deg", it) }
                        camera.operatorName?.let { put("operator", it) }
                    }
                )
            }
            return JSONObject().put("version", 1).put("cameras", array).toString()
        }

        fun decode(raw: String): List<SpeedCamera> {
            if (raw.isBlank()) return emptyList()
            val root = JSONObject(raw)
            val array = root.optJSONArray("cameras") ?: return emptyList()
            val out = ArrayList<SpeedCamera>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val lat = obj.optDouble("lat", Double.NaN)
                val lng = obj.optDouble("lng", Double.NaN)
                if (lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0) continue
                val kind = runCatching {
                    CameraKind.valueOf(obj.optString("kind", CameraKind.SPEED.name))
                }.getOrDefault(CameraKind.SPEED)
                out.add(
                    SpeedCamera(
                        id = id,
                        location = GeoPoint(lat, lng),
                        maxSpeedMph = if (obj.has("maxspeed_mph")) obj.optInt("maxspeed_mph") else null,
                        directionDegrees = if (obj.has("direction_deg")) {
                            obj.optDouble("direction_deg")
                        } else {
                            null
                        },
                        kind = kind,
                        operatorName = obj.optString("operator").takeIf { it.isNotBlank() }
                    )
                )
            }
            return out
        }
    }
}
