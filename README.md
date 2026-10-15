# OpenSurvey Collector (working name)

[![CI](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml/badge.svg)](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml)

Free, open-source Android data collector for GNSS/RTK land surveying and pipeline integrity work.
Current state: Phase 1 through milestone 2. A crew can connect a receiver, run NTRIP, open a job and measure topo points that are stored crash-safe, then export them.

> Working name and package `org.opensurvey`. Rename once the product name is chosen
> (avoid vendor names and sound-alikes).

## Modules

| Module | What it does | Android? |
| --- | --- | --- |
| `:core-nmea` | Streaming NMEA 0183 framer, checksum, decoders for GGA, GST, GSA, RMC, GSV, and `GnssStateAggregator` (pairs precisions to positions by UTC epoch) | No, pure Kotlin |
| `:core-geodesy` | Transverse Mercator (Krüger series) and Lambert Conformal Conic, all 122 SPCS 83 State Plane zones and UTM, scale factor and convergence, elevation and combined factors, NGS geoid grid reader (GEOID18 format), and site calibration (2D similarity + inclined plane) with residuals. Matches PROJ to within 0.001 mm | No, pure Kotlin |
| `:core-cogo` | Coordinate geometry: inverse, bearing/distance, turned angle, intersections (bearing-bearing, bearing-distance, distance-distance, four-point), points from a baseline, projections to lines and arcs, bisectors, subdivision, rotate/scale/translate, areas with arcs, area subdivision (hinge and parallel), curve and triangle solutions, deflection tables, weighted point averaging, compass and transit traverse adjustment, point and line stakeout deltas | No, pure Kotlin |
| `:core-codes` | Feature libraries: point/line/polygon codes, typed attributes (text, number with range and decimals, pick list, date, photo) with validation and carried-forward defaults, code search, and automatic linework from control words (start, end, close, arc start/end, string numbers, several codes per point) | No, pure Kotlin |
| `:core-survey` | Survey styles (Topo, Rapid point, Observed control), per-epoch tolerance checks, `MeasureSession` (averaging, fix-loss restart, timeout, spread check), antenna setup, length units, point auto-naming, the `JobStore` contract with an in-memory reference, geodetic CSV export | No, pure Kotlin |
| `:platform-ntrip` | NTRIP v1/v2 client, source table, GGA uplink, RTCM 3 monitor | No, plain JVM |
| `:platform-gnss` | Bluetooth SPP transport, `GnssConnectionManager`, raw logger, foreground `GnssService` owning the receiver link and NTRIP, `GnssHub` | Yes |
| `:data` | Room implementation of `JobStore`: one SQLite file per job, WAL + `synchronous=FULL`, append-only observations and epochs, soft deletes with history, rolling backups | Yes |
| `:app` | Two tabs. **Receiver**: connect, live solution, NTRIP. **Measure**: jobs, point/code/antenna/style form, measure with live tolerance feedback, duplicate-name prompt, point list with soft delete, CSV export | Yes |

## Build and run

1. Open the folder in Android Studio (Ladybug or newer). It creates `local.properties` with your SDK path.
2. Let Gradle sync, then run `app` on a phone.
3. Pair the receiver in Android Bluetooth settings first, then pick it in the app.
4. Receiver setup: GGA, GST, GSA and RMC at 1 Hz; RTCM 3 accepted on its Bluetooth port; **antenna height set to 0 on the receiver** (the app applies the pole height itself and records it with every shot).

Without an Android SDK, only the JVM modules are included:

```
./gradlew :core-nmea:test :core-geodesy:test :core-cogo:test :core-codes:test :core-survey:test :platform-ntrip:test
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
7. **Export → PNEZD** and check it against a known control point.

### Exports

- **PNEZD (default):** `Point Number,Northing,Easting,Elevation,Attribute`, comma-separated, no header row, in the job's unit, 4 decimals. The attribute column is the feature code followed by any attributes (`VALVE Size=8in`). Foot-unit State Plane output uses the zones' EPSG foot definitions, so it matches Civil 3D, Carlson and other office software to 0.00001 ft. Points without geoid coverage carry ellipsoid heights and the app says which ones.
- **Latitude/longitude:** geodetic positions and ellipsoid heights in metres, with precisions and observation times.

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

159 JVM tests pass:

- `:core-nmea` (36): framing, binary interleave, checksums, hemispheres, precision, multi-constellation, epoch pairing.
- `:core-geodesy` (20): TM and LCC against PROJ, all State Plane zones in metres and EPSG feet, UTM, scale and convergence, geoid grids, site calibration.
- `:core-cogo` (28): angle formats, every intersection, arcs and polylines, areas and subdivision, curve and triangle solutions, averaging, traverse closure and adjustment, stakeout deltas.
- `:core-codes` (11): attribute validation, library rules, code parsing, linework (strings, start/end/close, arcs, polygons, custom control words).
- `:core-survey` (33): averaging and ground reduction, float rejection, fix-loss restart, precision waits, tolerances, timeout, spread limit, point naming, units, antenna offsets, grid conversion, PNEZD and geodetic CSV, the full `JobStore` contract.
- `:platform-ntrip` (27): protocol, chunked v2, source table, CRC-24Q, 1005/1006, and full sessions against a fake caster.
- `:platform-gnss` (4): connection manager with a fake transport.

CI also builds the debug APK and runs Android lint on every push. Written but not yet run (they need a device or emulator): 6 on-device tests in `:data` (persistence across reopen, duplicate handling, soft delete, backup on close, job list rebuild, junk files left untouched).

## Roadmap

The full capability plan, measured against the leading commercial collector and limited to what free software can do, is in [docs/feature-parity.md](docs/feature-parity.md). Next (Phase 2, field-complete GNSS): map view, stakeout screen, COGO screens, feature library and attribute forms in Measure, calibration screen, continuous and check points, DXF/KML/LandXML export, photos.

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
