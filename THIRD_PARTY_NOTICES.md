# Third-party components

How this project uses other people's code, and what it owes them.

## Shipped today

Every Maven library in the APK is listed, with its license, in the app's **About** tab. That list is
generated at build time by the license gate (`app/build.gradle.kts`, `licensee { … }`), so it can't
drift from what actually ships. The build fails if a library brings a license that isn't approved.

Approved without discussion: **Apache-2.0, MIT, BSD-2-Clause, BSD-3-Clause.**

Main runtime dependencies today: Kotlin standard library, kotlinx.coroutines, AndroidX (Core,
Activity, Lifecycle, Room), Jetpack Compose and Material 3 (all Apache-2.0); **MapLibre Native for
Android** (BSD-2-Clause, includes native code) with its GeoJSON, Turf and gestures libraries (MIT /
BSD), OkHttp and Timber (Apache-2.0); **usb-serial-for-android** (MIT, © 2011-2013 Google Inc.,
© 2013 Mike Wakerly) for receivers on a USB cable, from JitPack.

### How the notices ship

MIT and BSD licenses, and Apache-2.0 NOTICE files, must travel with the app. The About tab shows:

- the Apache License 2.0 text, which covers every Apache-2.0 library;
- each MIT/BSD library's license with its copyright lines, kept in `app/src/main/assets/notices/licenses/`.
  These include MapLibre Native for Android's own notice file, which covers the native C++ components
  built into it (earcut, protozero, RapidJSON, Boost, geojson-vt and others) under BSD, ISC, MIT and
  Boost licenses;
- the LICENSE and NOTICE files that libraries ship inside their packages, copied into the APK at build
  time.

`./gradlew :app:verifyThirdPartyNotices`, run by CI, fails the build if a library licensed other than
Apache-2.0 has no license text in the app.

Map data is fetched at run time, never bundled, and each source's attribution is shown on the map:

| Basemap | Source | Terms |
| --- | --- | --- |
| Streets | [OpenFreeMap](https://openfreemap.org) vector tiles and fonts, built from OpenStreetMap by OpenMapTiles | Free, no key. Attribution: © OpenFreeMap © OpenMapTiles, data © OpenStreetMap contributors (ODbL) |
| Imagery (US), Topo (US) | [USGS The National Map](https://basemap.nationalmap.gov) | U.S. Government work, public domain. Credit USGS |
| Plain | none | Works offline |

Development-time only (not shipped): **PROJ** (MIT), through pyproj, generates the SPCS 83 zone table
(`tools/gen_spcs83.py`) and the reference values the geodesy tests compare against. The zone parameters
themselves are defined by the U.S. National Geodetic Survey (NOAA Manual NOS NGS 5), a U.S. Government work.
GEOID18 grids (also NGS, public domain) will be downloaded by users per area; none are bundled.

Non-Maven components (native libraries, data grids, fonts) go in
`app/src/main/assets/notices/third_party_extra.txt`. None yet (MapLibre's native code arrives through Maven and its notices are shipped as above).

## Component plan, benchmarked against Trimble Access's open-source credits

Trimble publishes the open-source components inside Trimble Access
([credits page](https://help.fieldsystems.trimble.com/trimble-access/latest/en/open-source-credits.htm)).
They show what a mature collector needs underneath. Those libraries are licensed to everyone,
so where one fits, we use it or its Android-native equivalent. Nothing of Trimble's own is used.

| Their component (license) | Role in a collector | Our choice | When |
| --- | --- | --- | --- |
| libxml2, libxslt, libexslt (MIT) | XML job files and **XSLT-driven custom exports and reports** | Same approach: an open XML job export plus user-editable XSLT stylesheets. Android's built-in `javax.xml.transform` first; libxslt via NDK (MIT) or Saxon-HE (MPL-2.0) if EXSLT is needed | Phase 2 |
| newmat (permissive) | Matrix maths for least squares: calibration, resection, adjustment | EJML (Apache-2.0), same role in pure Kotlin/Java | Phase 1, calibration |
| libExif (LGPL-2.1) | Photo metadata for geotagged feature photos | AndroidX ExifInterface (Apache-2.0): same job, no LGPL obligations | Phase 2 |
| libtiff, libjpeg, libpng, zlib (permissive) | Raster backgrounds (GeoTIFF orthophotos), image I/O, compression | JPEG/PNG/zlib are built into Android. GeoTIFF through GDAL (MIT) + libgeotiff (MIT) via NDK | Phase 2 |
| OpenCV 4.x (Apache-2.0) | Image processing for camera-based features | Optional module later; heavy (tens of MB per ABI). Barcode/QR scanning of asset tags with ZXing (Apache-2.0) first | Phase 3+ |
| OpenCascade OCCT (LGPL-2.1 + exception) | 3D/BIM kernel: IFC, STEP, IGES models for stakeout | Deferred. Evaluate web-ifc (MPL-2.0) and IfcOpenShell (LGPL-3.0). Any LGPL library needs the obligations below | Phase 3+ |
| Apache Avro (Apache-2.0) | Compact binary data exchange, likely sync | Not needed: SQLite job files and JSON. Revisit for cloud sync | Later |
| curl, Mbed TLS, OpenSSL | HTTP and TLS | Built into Android (HttpURLConnection, Conscrypt/BoringSSL) | Covered |
| Boost, JsonCpp, gzstream | C++ utilities, JSON, gzip streams | Kotlin standard library, org.json, java.util.zip | Covered |
| libunwindstack (Apache-2.0) | Native crash stack traces | Only matters once we ship native code; Android's own tombstones first | Later |

Components not on their list: MapLibre Native (BSD-2-Clause, in use since Phase 2); GEOID18 grids (US Government
work, downloaded per area). Map projections are our own pure-Kotlin code (`:core-geodesy`), verified
against PROJ. PROJ itself (MIT) with PROJ-data grids (licenses vary per grid, check each one) is still
planned via the NDK, but only for time-dependent datum transformations between frames.

## Obligations by license type

- **Apache-2.0:** ship the license text and any NOTICE file; keep copyright notices.
- **MIT / BSD / zlib / libpng / IJG:** keep copyright and license notices. IJG (libjpeg) also needs the
  sentence "this software is based in part on the work of the Independent JPEG Group" in the docs.
- **MPL-2.0:** changes to MPL files must be published under MPL; the rest of the app is unaffected.
- **LGPL-2.1 / 3.0:** state in the app that the library is used and under the LGPL; provide its
  source (and our changes); let users run the app with a modified version of the library. For an
  app-store APK that means dynamic linking and a published way to rebuild. Approved case by case only.
- **GPL-3.0 (e.g. LibreDWG):** compatible with the app, which is GPL-3.0-or-later. Never allowed in the
  Apache-2.0 modules (`:core-*`, `:platform-ntrip`).
