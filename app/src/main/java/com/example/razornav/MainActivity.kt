package com.example.razornav

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.example.razornav.data.SettingsManager
import com.example.razornav.phone.PhoneNavigationActivity
import com.example.razornav.ui.WelcomeActivity

/** Phone entry point. It opens the real phone navigation screen. */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!SettingsManager(this).isWelcomeCompleted) {
            startActivity(Intent(this, WelcomeActivity::class.java))
            finish()
            return
        }
        startActivity(buildLaunchIntent(intent))
        finish()
    }

    private fun buildLaunchIntent(source: Intent?): Intent {
        val launch = Intent(this, PhoneNavigationActivity::class.java)
        val data = source?.data ?: return launch
        val scheme = data.scheme?.lowercase()
        if (scheme != "geo" && scheme != "google.navigation") return launch

        val queryParam = data.getQueryParameter("q")
        val ssp = data.schemeSpecificPart.orEmpty()
        val sspCoords = parseCoords(ssp)
        val queryCoords = parseCoords(queryParam)
        val coords = when {
            sspCoords != null && !(sspCoords.first == 0.0 && sspCoords.second == 0.0) -> sspCoords
            queryCoords != null -> queryCoords
            else -> null
        } ?: return launch

        val label = parseLabel(queryParam)
            ?: parseLabel(ssp)
            ?: "Destination"
        launch.putExtra(PhoneNavigationActivity.EXTRA_DEST_LAT, coords.first)
        launch.putExtra(PhoneNavigationActivity.EXTRA_DEST_LON, coords.second)
        launch.putExtra(PhoneNavigationActivity.EXTRA_DEST_TITLE, label)
        return launch
    }

    private fun parseCoords(text: String?): Pair<Double, Double>? {
        if (text.isNullOrBlank()) return null
        val match = COORD_PATTERN.find(text) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return null
        return lat to lon
    }

    private fun parseLabel(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return LABEL_PATTERN.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    companion object {
        private val COORD_PATTERN = Regex("""(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)""")
        private val LABEL_PATTERN = Regex("""\(([^)]+)\)""")
    }
}
