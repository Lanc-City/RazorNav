# RazorNav

RazorNav is an Android navigation app for phones and Android Auto. It uses open map data, public routing services, and live road reports. It does not ask for an account, and it has no ads or analytics.

## Features

- 3D vector maps with day, dusk, and night styles.
- Turn-by-turn navigation on the phone and Android Auto.
- Route preview, alternative routes, stops, and avoid toll or highway options.
- Lane guidance, junction close-ups, roundabout diagrams, and street name callouts.
- Speed readout, speed limit sign, and speed threshold alerts.
- Speed cameras, red-light cameras, and DeFlock license-plate readers.
- Waze live alerts, traffic jams, and route traffic colors. These are optional.
- Traffic signals, school zones, railroad crossings, and intersection icons.
- Place search, nearby places, saved home and work, favorites, and recent places.
- Parked car pin that stays on the phone.
- Phone and Android Auto settings share one local store.

See [FEATURES.md](FEATURES.md) for the full list.

## Privacy

RazorNav has no account and no RazorNav server. Settings, saved places, and caches stay on the device. Map and road data requests go directly from the app to public third-party services.

- **Use without Google** skips Google-backed services.
- **Live Waze reports** is on by default and can be turned off. Turning it off sends no Waze requests.

See [PRIVACY.md](PRIVACY.md) for details about permissions, local data, and third-party services.

## Map and road data

- Map tiles, sprites, glyphs: [OpenFreeMap](https://openfreemap.org/)
- Map data: © OpenStreetMap contributors
- Elevation tiles: AWS Terrain Tiles
- Roads, cameras, signals, and DeFlock ALPR data: Overpass API mirrors
- Routing: Valhalla and OSRM
- Place search and reverse geocoding: Photon
- Weather: Open-Meteo
- Live road reports: Waze, only when enabled
- Place search fallback: Google Maps web search, skipped in **Use without Google** mode

RazorNav is not affiliated with Waze, Google, or OpenStreetMap.

## Build

Requirements:

- Android Studio or the Android SDK command line tools
- Android SDK platform 37
- Java 17

Build the debug APK:

```bash
./gradlew :app:assembleDebug
```

The APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Run the unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

The app uses `applicationId` and namespace `com.example.razornav`, with `minSdk` 26 and `targetSdk` 37. The version is 0.1.0.

## Project layout

```text
app/src/main/java/com/example/razornav/
  alerts/      Alert engines
  car/         Android Auto screens and services
  data/        Settings and welcome state
  map/         Map layers, camera control, callouts, and overlays
  phone/       Phone screens and UI parts
  routing/     Routing, search, cameras, signals, Waze, and weather
  ui/          Phone welcome screen
app/src/main/assets/   Day, dusk, and night map styles
app/src/test/          JVM unit tests
```

## License

RazorNav is licensed under the MIT License. See [LICENSE](LICENSE).
