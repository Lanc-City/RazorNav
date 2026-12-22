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

    /**
     * Short maneuver text for the top turn banner. It removes straight and
     * turn lead-in words, takes the target street after onto or toward, and
     * then shortens the street name like [shortName]. The maneuver icon shows
     * the turn direction.
     */
    fun formatManeuver(raw: String?): String? {
        val clean = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (clean.isBlank()) return null
        val lower = clean.lowercase(Locale.US)
        if (lower.contains("arrived") || lower.contains("destination")) {
            return shortName(clean)
        }
        val target = extractManeuverTarget(clean) ?: stripManeuverLeadIn(clean)
        val finalTarget = target?.trim()?.trimEnd('.', ',', ';')
            ?.takeIf { it.isNotBlank() } ?: clean
        return shortName(finalTarget)
    }

    private fun extractManeuverTarget(text: String): String? {
        for (keyword in listOf("onto", "toward")) {
            val match = Regex("(?i)\\b${keyword}\\s+(.+)$").find(text) ?: continue
            val value = match.groupValues[1]
                .split(Regex("(?i)\\s+(?:onto|toward)\\s+"))[0]
                .trim()
            if (value.isNotBlank()) return value
        }
        return null
    }

    private fun stripManeuverLeadIn(text: String): String? {
        val lower = text.lowercase(Locale.US)
        val prefixes = listOf(
            "continue straight onto ",
            "continue straight on ",
            "continue straight ",
            "continue onto ",
            "continue on ",
            "continue ",
            "turn sharp left on ",
            "turn sharp right on ",
            "turn slight left on ",
            "turn slight right on ",
            "turn straight on ",
            "turn left on ",
            "turn right on ",
            "turn sharp left onto ",
            "turn sharp right onto ",
            "turn slight left onto ",
            "turn slight right onto ",
            "turn straight onto ",
            "turn left onto ",
            "turn right onto "
        )
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                return text.substring(prefix.length).trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }
}
