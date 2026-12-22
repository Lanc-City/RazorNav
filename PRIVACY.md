# RazorNav Privacy

Effective date: December 22, 2026

This document describes RazorNav version 0.1.0.

## Summary

RazorNav does not ask for an account. It has no RazorNav server, no ads, and no analytics or crash reporting SDK. RazorNav does not sell personal data.

Most data stays on the device. To provide maps, routes, search, and road reports, the app sends requests directly from the device to public third-party services.

## Data stored on the device

RazorNav keeps these items in private app storage:

- App settings, such as map style, alert toggles, voice, and units.
- Welcome choices, including **Use without Google** and **Live Waze reports**.
- Home, work, parked car, favorite, and recent places.
- Parked car pin location, only when the user saves it.
- Cached speed camera, traffic signal, and road feature data.
- Cached road data files used for offline reuse.

This data stays in the app's private storage. The user can remove it by clearing the app's storage or uninstalling the app. The app allows Android backup (`allowBackup=true`). The device backup settings may copy app preferences to the user's own backup account.

## Permissions

RazorNav requests these Android permissions:

- **Internet**: load map tiles, routes, search results, and road reports.
- **Fine and coarse location**: show the current position, guide the route, and find nearby road data. The app does not request background location.
- **Foreground service** and foreground service location/data sync: keep navigation and turn notifications active while driving.
- **Post notifications**: show turn and alert notifications when the user allows them.
- **Android Auto navigation templates and access surface**: draw the map on a supported car display.

RazorNav does not request contacts, camera, microphone, or storage permissions.

## Network requests

All request services below receive the device's IP address and standard connection details. Requests that need location or search text include that information as described.

| Service | Purpose | Data sent |
| --- | --- | --- |
| OpenFreeMap | Map tiles, sprites, fonts | Requested map area and style resources |
| AWS Terrain Tiles | Elevation data | Requested terrain tile coordinates |
| Overpass API mirrors | Roads, speed limits, cameras, ALPR cameras, signals, school zones, railroad crossings | Bounding box or route area in an OpenStreetMap query |
| Valhalla and OSRM | Route calculation | Start, destination, stops, route geometry, and routing options |
| Photon | Place search and reverse geocoding | Search text and location or map area |
| Google Maps web search | Optional place search fallback | Search text and approximate area. Skipped when **Use without Google** is on. |
| Open-Meteo | Weather effect | Latitude and longitude |
| Waze live feed | Alerts, traffic, and cameras, only when enabled | Bounding box, region shard, and alert type list |

## Waze live reports

**Live Waze reports** is on by default and can be turned off in Welcome or Settings. When it is off, or when **Use without Google** is on, RazorNav sends no Waze requests.

When it is on, RazorNav sends anonymous requests to Waze. It does not create a Waze account. It uses short-lived in-memory cookies and clears them when the request ends. If Waze requires a browser check, RazorNav may open an off-screen WebView on `waze.com`. After that request, it clears WebView cookies, WebView storage, and cache data.

## Google web search

When **Use without Google** is off, RazorNav may use keyless Google Maps web search for place results. It sends no Google account data and does not keep a cookie jar or session. Each request is independent. The only cookie header is a fixed consent preference.

## Data sharing

RazorNav does not share data with a RazorNav server because the app has none. Data goes only to the third-party services listed above to provide the requested feature. Those services have their own privacy policies.

RazorNav does not use location data for advertising and does not keep a location history on a server.

## User controls

- Turn off **Live Waze reports** in Welcome or Settings to stop Waze requests.
- Turn on **Use without Google** to skip Google-backed search.
- Turn off individual alert, camera, traffic, and Waze categories in Settings.
- Revoke location or notification permission in Android system settings.
- Clear app storage or uninstall the app to remove local data.

## Changes

This document describes the data practices in this repository. Update it when a feature adds a new permission, local data store, or network service. For questions about this project, open an issue in the project repository.
