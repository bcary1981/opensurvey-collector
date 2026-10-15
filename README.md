# OpenSurvey Collector (working name)

[![CI](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml/badge.svg)](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml)

Free, open-source Android data collector for GNSS/RTK land surveying and pipeline integrity work.
Current state: Phase 2 (field-complete GNSS) done. A crew can connect a receiver and a utility locator, run NTRIP, open a job, calibrate to local control, load a feature library, measure coded topo with attributes and photos (static, continuous or check shots), key in, import or compute points with COGO, edit points with a recorded reason, stake points and lines, see everything on a map (with saved offline areas), and export PNEZD, DXF, LandXML, KML, GeoJSON and survey and stakeout reports.

> Working name and package `org.opensurvey`. Rename once the product name is chosen
> (avoid vendor names and sound-alikes).

## Modules

| Module | What it does | Android? |
| --- | --- | --- |
| `:core-nmea` | Streaming NMEA 0183 framer, checksum, decoders for GGA, GST, GSA, RMC, GSV, and `GnssStateAggregator` (pairs precisions to positions by UTC epoch) | No, pure Kotlin |
| `:core-geodesy` | Transverse Mercator (Krüger series) and Lambert Conformal Conic, all 122 SPCS 83 State Plane zones and UTM, scale factor and convergence, elevation and combined factors, NGS geoid grid reader (GEOID18 format), and site calibration (2D similarity + inclined plane) with residuals. Matches PROJ to within 0.001 mm | No, pure Kotlin |
| `:core-cogo` | Coordinate geometry: inverse, bearing/distance, turned angle, intersections (bearing-bearing, bearing-distance, distance-distance, four-point), points from a baseline, projections to lines and arcs, bisectors, subdivision, rotate/scale/translate, areas with arcs, area subdivision (hinge and parallel), curve and triangle solutions, deflection tables, weighted point averaging, compass and transit traverse adjustment, point and line stakeout deltas | No, pure Kotlin |
| `:core-codes` | Feature libraries: point/line/polygon codes, typed attributes (text, number with range and decimals, pick list, date, photo) with validation and carried-forward defaults, code search, and automatic linework from control words (start, end, close, arc start/end, string numbers, several codes per point). Library files: our JSON format, CSV code lists, and FXL import (best effort, every skipped item reported) | No, pure Kotlin |
| `:core-survey` | Survey styles (Topo, Rapid point, Observed control), per-epoch tolerance checks, `MeasureSession` (averaging, fix-loss restart, timeout, spread check), antenna setup, length units, point auto-naming, grid conversion both ways, keyed/computed/imported points stored in grid as entered, check shots, continuous-topo trigger, the `JobStore` contract with an in-memory reference, PNEZD and geodetic CSV export | No, pure Kotlin |
| `:core-io` | Exchange formats: DXF R12 (a layer per code, 3D polylines, true arcs), LandXML 1.2 (CgPoints, lines, curves), KML, GeoJSON, and CSV point import in the common column orders | No, pure Kotlin |
| `:platform-ntrip` | NTRIP v1/v2 client, source table, GGA uplink, RTCM 3 monitor | No, plain JVM |
| `:platform-gnss` | Bluetooth SPP transport, `GnssConnectionManager`, raw logger, foreground `GnssService` owning the receiver link and NTRIP, `GnssHub` | Yes |
| `:data` | Room implementation of `JobStore`: one SQLite file per job, WAL + `synchronous=FULL`, append-only observations, epochs and keyed coordinates, soft deletes with history, rolling backups. Schema v2 (keyed points, check shots) migrates v1 files automatically | Yes |
| `:app` | **Receiver**: connect, live solution, NTRIP, utility locator. **Map**: MapLibre with streets (OpenFreeMap) or USGS imagery/topo, job points, linework and rover; tap a point to stake it; save areas for offline use. **Measure**: jobs, coordinate system, feature library, code suggestions, attribute forms with photos, topo / check / continuous, locator readings, point actions (stake, edit, photo, delete), import, export and reports. **Stake**: point and line stakeout with bullseye and as-staked records. **COGO**: key in, inverse, bearing–distance, intersections, from-line, area, site calibration | Yes |

## Build and run

1. Open the folder in Android Studio (Ladybug or newer). It creates `local.properties` with your SDK path.
2. Let Gradle sync, then run `app` on a phone.
3. Pair the receiver in Android Bluetooth settings first, then pick it in the app.
4. Receiver setup: GGA, GST, GSA and RMC at 1 Hz; RTCM 3 accepted on its Bluetooth port; **antenna height set to 0 on the receiver** (the app applies the pole height itself and records it with every shot).

Without an Android SDK, only the JVM modules are included:

```
./gradlew :core-nmea:test :core-geodesy:test :core-cogo:test :core-codes:test :core-survey:test :core-io:test :platform-ntrip:test
```

With a phone or emulator attached, the Room store's on-device tests:

```
./gradlew :data:connectedAndroidTest
```

## Field checklists

**Week-4 "Float" demo (Receiver tab)**
1. Receiver connects over SPP; live position and DOPs show.
2. Enter caster details, **Find mountpoints**, pick the nearest, **Start**.
3. Base ID, baseline and RTCM types appear; fix goes float, then fixed.
4. Lock the phone 10 minutes, and walk out of Bluetooth range and back: everything recovers on its own.

**First topo shots (Measure tab)**
1. Create a job. Set point name, code, pole height (tap the unit button to switch m / ift / sft) and style.
2. **Measure**: the card shows epochs collected and, if it's waiting, exactly why (float, precision, PDOP, old corrections).
3. The beep and "Stored" message come only after the shot is committed to disk. The next point name is filled in.
4. Re-measure an existing name: you're asked to add an observation, use the next free name, or discard.
5. Kill the app mid-job and reopen: the job, the next point name, pole height and style come back.
6. Set the job's **coordinate system** (zones at your position are suggested; pick US ft, international ft or metres) and load a GEOID18 `.bin` file for elevations.
7. **Files → PNEZD** and check it against a known control point.

**Codes, linework and stakeout**
1. **Library → Load from file** (our JSON, an FXL library, or a CSV code list). Type a code: suggestions appear; its attributes appear below and are checked before the shot.
2. Shoot a curb as `BC`, `BC PC`, `BC`, `BC PT`, `BC` and a building as `BLDG` ×3. The **Map** draws both; **Files → DXF** gives a true arc on the curb's layer and a closed building.
3. **Files → Import points** with the office's PNEZD file. Tap an imported point (map or list), **Stake**: walk it in with forward/right directions and the bullseye, then **Measure as-staked**. The record carries the design point, ΔN/ΔE and cut/fill.
4. **Check** mode on a control point reports ΔN/ΔE/ΔZ without changing the point. **Continuous** stores a point every set distance while walking a ditch line.
5. **COGO**: intersect two bearings, store the result, stake it.

**Calibration, edits, photos, reports, offline, locator**
1. Import local control (Files → Import points), measure the same marks with GNSS, then **COGO → Calibrate**: pair them, **Solve**, read the residuals, **Apply**. The coordinate-system row says "calibrated"; stake a control point to check.
2. Tap a measured point → **Edit**: change the antenna height and give a reason; its elevation changes by the difference and the job history keeps both.
3. Tap a point → **Add photo**. The JPEG is geotagged and saved under `Android/data/<app>/files/media/<job>/`.
4. **Files → Stakeout report** after staking: misses over tolerance are marked OUT. Open it in a browser and print to PDF.
5. On the map, **Offline → Save this view** over the site before driving out of coverage.
6. **Receiver → Utility locator**: connect, look at "What it sends", choose labelled values or column numbers. Depth and current then go into each shot's attributes.

### Exports

- **PNEZD (default):** `Point Number,Northing,Easting,Elevation,Attribute`, comma-separated, no header row, in the job's unit, 4 decimals, measured and keyed points in the order stored. The attribute column is the feature code followed by any attributes (`VALVE Size=8in`). Foot-unit State Plane output uses the zones' EPSG foot definitions, so it matches Civil 3D, Carlson and other office software to 0.00001 ft. Points without geoid coverage carry ellipsoid heights and the app says which ones.
- **DXF (R12):** points with name and elevation text, linework from the codes; one layer per code (the library's layer name and colour). Curves are true arcs.
- **LandXML 1.2:** CgPoints plus linework as PlanFeatures (lines and curves referencing the points), with units and the EPSG code.
- **KML / GeoJSON:** points and linework in latitude/longitude for Google Earth and GIS.
- **Latitude/longitude CSV:** geodetic positions and ellipsoid heights in metres, with precisions and observation times.

## Design rules worth keeping

- `:core-*` modules never import Android: testable on a plain JVM, ready for Kotlin Multiplatform.
- Nothing is rounded in parsing; heights are ellipsoid heights; the receiver's own geoid is display-only.
- A disconnect clears the published position, and a receiver dropout ends any measurement in progress.
- Precisions are trusted only when GST and GGA carry the same UTC time.
- Losing the fix mid-measurement discards the epochs collected so far (a new initialisation can be a different solution).
- Raw observations are the source of truth: every accepted epoch is stored, plus the antenna setup and the full style in force.
- Observations are never updated or deleted; points are soft-deleted with a reason in `point_history`.
- A shot is confirmed only after its transaction commits with `synchronous=FULL`.
- The caster only gets a GGA under 5 s old with a valid position.
- Bad NTRIP login or unknown mountpoint stops with a message instead of retrying.

## Test status

193 JVM tests pass:

- `:core-nmea` (36): framing, binary interleave, checksums, hemispheres, precision, multi-constellation, epoch pairing.
- `:core-geodesy` (20): TM and LCC against PROJ, all State Plane zones in metres and EPSG feet, UTM, scale and convergence, geoid grids, site calibration.
- `:core-cogo` (28): angle formats, every intersection, arcs and polylines, areas and subdivision, curve and triangle solutions, averaging, traverse closure and adjustment, stakeout deltas.
- `:core-codes` (16): attribute validation, library rules, code parsing, linework, JSON round trip, CSV code lists, FXL import, DTDs refused.
- `:core-survey` (45): measurement sessions and tolerances, units, antenna offsets, grid conversion both ways, site calibration (known rotation, scale, shift and tilt recovered; round trip; pair problems), point edits, keyed points in one name space with measured ones, check shots, continuous trigger, PNEZD and geodetic CSV, the full `JobStore` contract.
- `:core-io` (10): arcs as exact bulges, DXF, LandXML, KML, GeoJSON, CSV import, survey and stakeout reports, locator parsing.
- `:platform-ntrip` (27): protocol, chunked v2, source table, CRC-24Q, 1005/1006, and full sessions against a fake caster.
- `:platform-gnss` (4): connection manager with a fake transport.

CI also builds the debug APK and runs Android lint on every push. Written but not yet run (they need a device or emulator): 9 on-device tests in `:data` (persistence across reopen, duplicate handling, soft delete, backup on close, job list rebuild, junk files left untouched, keyed points and check shots, point edits, v1→v3 migration).

## Roadmap

The full capability plan, measured against the leading commercial collector and limited to what free software can do, is in [docs/feature-parity.md](docs/feature-parity.md). Phase 2 (field-complete GNSS) is complete; next is Phase 3 (alignments, surfaces, more datums via PROJ, Leica total stations, base relay, CAD).

## Third-party code and contributions

- `THIRD_PARTY_NOTICES.md`: what we use, what we owe, and the component plan benchmarked against Trimble Access's published open-source credits.
- `CONTRIBUTING.md`: the clean-room rules (public knowledge only, nothing from any vendor's software) and DCO sign-off.
- The build fails if a shipped library has an unapproved license; the app's **About** tab lists every library and its license.

## License

Copyright © 2026 Brandon Cary.

| Part | License | Why |
| --- | --- | --- |
| `:core-nmea`, `:core-geodesy`, `:core-cogo`, `:core-codes`, `:core-survey`, `:platform-ntrip`, `tools/` | [Apache-2.0](LICENSES/Apache-2.0.txt) | Reusable building blocks: any tool, open or commercial, can adopt our parsers and survey maths |
| `:platform-gnss`, `:data`, `:app`, project files | [GPL-3.0-or-later](LICENSES/GPL-3.0-or-later.txt) | The collector itself stays free: anyone who ships a modified version must share its source |

Every file carries an SPDX header or is covered by `REUSE.toml`; `reuse lint` passes. Apache-2.0 code can be
used inside the GPL app, not the other way round, so code only moves from GPL modules into Apache modules
with every author's agreement.
