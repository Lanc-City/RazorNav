package com.example.razornav.map

import java.util.Locale

/**
 * Short street names for banners, like Waze. "West College Avenue" becomes
 * "W College Ave". Unknown words stay as they are.
 */
object StreetNameFormatter {
    fun shortName(raw: String?): String? {
        val clean = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (clean.isBlank()) return null
        val words = clean.split(" ").toMutableList()
        if (words.isEmpty()) return null
        when (words[0].lowercase(Locale.US)) {
            "north" -> words[0] = "N"
            "south" -> words[0] = "S"
            "east" -> words[0] = "E"
            "west" -> words[0] = "W"
            "northeast" -> words[0] = "NE"
            "northwest" -> words[0] = "NW"
            "southeast" -> words[0] = "SE"
            "southwest" -> words[0] = "SW"
        }
        val lastIdx = words.lastIndex
        val shortLast = when (words[lastIdx].lowercase(Locale.US)) {
            "street", "street." -> "St"
            "avenue", "avenue." -> "Ave"
            "road", "road." -> "Rd"
            "boulevard", "boulevard." -> "Blvd"
            "drive", "drive." -> "Dr"
            "lane", "lane." -> "Ln"
            "court", "court." -> "Ct"
            "place", "place." -> "Pl"
            "parkway", "parkway." -> "Pkwy"
            "highway", "highway." -> "Hwy"
            "trail", "trail." -> "Trl"
            "circle", "circle." -> "Cir"
            "terrace", "terrace." -> "Ter"
            else -> null
        }
        if (shortLast != null) words[lastIdx] = shortLast
        return words.joinToString(" ")
    }
}
