# OpenSurvey Collector (working name)

[![CI](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml/badge.svg)](https://github.com/bcary1981/opensurvey-collector/actions/workflows/ci.yml)

Free, open-source Android data collector for GNSS/RTK land surveying and pipeline integrity work.
Current state: Phase 3 (design data and instruments) done. A crew can connect a receiver and a utility locator, run NTRIP, open a job, calibrate to local control, load a feature library, measure coded topo with attributes and photos (static, continuous or check shots), key in, import or compute points with COGO, edit points with a recorded reason, stake points and lines, see everything on a map (with saved offline areas), and export PNEZD, DXF, LandXML, KML, GeoJSON and survey and stakeout reports. Phase 3 adds road alignments and surfaces from LandXML (stake to station/offset and to a DTM, volumes), ITRF-to-NAD83 and custom projections, Leica total stations, laser offsets and a base station relay to any NTRIP caster.

> Working name and package `org.opensurvey`. Rename once the product name is chosen
> (avoid vendor names and sound-alikes).

## Download

Get **OpenSurvey-Collector.apk** from the [latest release](https://github.com/bcary1981/opensurvey-collector/releases/latest) and open it on an Android 8.0+ device. Pushing a tag such as `v0.2.0` (with notes in `docs/releases/v0.2.0.md`) builds, signs and publishes a new release ([release.yml](.github/workflows/release.yml)).

## Modules

| Module | What it does | Android? |
| --- | --- | --- |
| `:core-nmea` | Streaming NMEA 0183 framer, checksum, decoders for GGA, GST, GSA, RMC, GSV, and `GnssStateAggregator` (pairs precisions to positions by UTC epoch) | No, pure Kotlin |
| `:core-geodesy` | Transverse Mercator (Krüger series) and Lambert Conformal Conic, all 122 SPCS 83 State Plane zones and UTM, scale factor and convergence, elevation and combined factors, NGS geoid grid reader (GEOID18 format), and site calibration (2D similarity + inclined plane) with residuals. Matches PROJ to within 0.001 mm | No, pure Kotlin |
| `:core-cogo` | Coordinate geometry: inverse, bearing/distance, turned angle, intersections (bearing-bearing, bearing-distance, distance-distance, four-point), points from a baseline, projections to lines and arcs, bisectors, subdivision, rotate/scale/translate, areas with arcs, area subdivision (hinge and parallel), curve and triangle solutions, deflection tables, weighted point averaging, compass and transit traverse adjustment, point and line stakeout deltas | No, pure Kotlin |
| `:core-codes` | Feature libraries: point/line/polygon codes, typed attributes (text, number with range and decimals, pick list, date, photo) with validation and carried-forward defaults, code search, and automatic linework from control words that work on every line code: ST, END, CLO, POC, MP, PI, PT, POL (see [docs/linework-codes.md](docs/linework-codes.md)), string numbers, several codes per point. Library files: our JSON format, CSV code lists, and FXL import (codes, groups, attributes, control codes; every skipped item reported) | No, pure Kotlin |
| `:core-survey` | Survey styles (Topo, Rapid point, Observed control), per-epoch tolerance checks, `MeasureSession` (averaging, fix-loss restart, timeout, spread check), antenna setup, length units, point auto-naming, grid conversion both ways, keyed/computed/imported points stored in grid as entered, check shots, continuous-topo trigger, the `JobStore` contract with an in-memory reference, PNEZD and geodetic CSV export | No, pure Kotlin |
| `:core-design` | Alignments (lines, arcs, clothoid spirals, station/offset both ways, vertical profiles with parabolic curves), TIN surfaces (Delaunay, elevation lookup, exact and gridded volumes), LandXML import of alignments, profiles and surfaces | No, pure Kotlin |
| `:core-pipeline` | **Pipe Ledger**: joint tally (mill data, manifest checks, PUPs, renames), weld map (welds, bends, loose ends, cut-outs, direction-aware defaults, pipeline order), as-built links (X-ray number → joints, heats, welder) and store checks (joint length, depth of cover, station/offset, corridor), pipeline COGO (deflection, crossing angle and clearance, averaged laser, corridor surface points), crew merges and HTML reports | No, pure Kotlin |
| `:core-instruments` | Leica GeoCOM client (measure, orientation, turn to, ATR) and laser rangefinder parsing | No, pure Kotlin |
| `:core-io` | Exchange formats: DXF R12 (a layer per code, 3D polylines, true arcs), LandXML 1.2 (CgPoints, lines, curves), KML, GeoJSON, and CSV point import in the common column orders | No, pure Kotlin |
| `:platform-ntrip` | NTRIP v1/v2 client, source table, GGA uplink, RTCM 3 monitor; NTRIP server (base relay) and RTCM frame extraction | No, plain JVM |
| `:platform-opus` | Uploads RINEX to NGS OPUS (static and rapid static) and reads its replies | No, plain JVM |
| `:platform-gnss` | Receiver links (Bluetooth SPP, Bluetooth LE, USB, Wi-Fi/TCP, phone or vendor-app location), receiver recognition and one-tap NMEA setup, `GnssConnectionManager`, raw logger, foreground `GnssService` owning the receiver link and NTRIP, `GnssHub` | Yes |
| `:data` | Room implementation of `JobStore`: one SQLite file per job, WAL + `synchronous=FULL`, append-only observations, epochs and keyed coordinates, soft deletes with history, rolling backups. Schema v2 (keyed points, check shots) migrates v1 files automatically | Yes |
| `:app` | **Receiver**: connect by any link, recognise the make, switch its NMEA on, live solution, NTRIP, utility locator. **Map**: MapLibre with streets (OpenFreeMap) or USGS imagery/topo, job points, linework and rover; tap a point to stake it; save areas for offline use. **Measure**: jobs, coordinate system, feature library, code suggestions, attribute forms with photos, topo / check / continuous, locator readings, point actions (stake, edit, photo, delete), import, export and reports. **Stake**: point and line stakeout with bullseye and as-staked records. **COGO**: key in, inverse, bearing–distance, intersections, from-line, area, taped sides, volumes, site calibration. **Pipe Ledger**: tally, weld map, pipeline COGO, crew merges and reports ([docs/pipeline.md](docs/pipeline.md)). **Base & OPUS**: survey styles (RTK network, own base by radio or internet, RTK & infill, FastStatic, PPK, static), base setup and radio settings, static occupations, raw data per job, u-blox raw to RINEX, upload to OPUS and import of the solution ([docs/static-and-opus.md](docs/static-and-opus.md)). **Total station**: Leica GeoCOM setup, measure, stake. Receiver tab also holds the locator, laser and base relay | Yes |

## Build and run

1. Open the folder in Android Studio Quail 4 (2026.1.4) or newer, which supports Android Gradle plugin 9.4. It creates `local.properties` with your SDK path.
2. Let Gradle sync, then run `app` on a phone.
3. Pick the receiver's make and how it's linked (Bluetooth, Bluetooth LE, USB, Wi-Fi or phone/vendor-app location). For Bluetooth, pair it in Android settings first. Brand-by-brand setup: [docs/receivers.md](docs/receivers.md).
4. Receiver setup: GGA, GST, GSA and RMC at 1 Hz (for u-blox, Septentrio, Unicore, NovAtel, Hemisphere, Topcon/Sokkia and JAVAD receivers, **Receiver → Set up NMEA output** does this); RTCM 3 accepted on its Bluetooth port; **antenna height set to 0 on the receiver** (the app applies the pole height itself and records it with every shot).

Without an Android SDK, only the JVM modules are included:

```
./gradlew :core-nmea:test :core-geodesy:test :core-cogo:test :core-codes:test :core-survey:test :core-io:test :core-design:test :core-instruments:test :core-pipeline:test :platform-ntrip:test :platform-opus:test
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
1. Jobs start with the built-in **OpenSurvey Standard** library (266 codes for topo, boundary, roads, hydrology, utilities and pipeline integrity). **Library → Load from file** takes our JSON, an FXL library, or a CSV code list. Type a code: suggestions appear; its attributes appear below and are checked before the shot. After a line code, chips add control words (ST, POC, MP, PI, PT, POL, END, CLO); see [docs/linework-codes.md](docs/linework-codes.md).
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

**Design, datums and instruments**
1. **Files → Import design** with the project's LandXML (alignment with profile, and a surface). The alignment shows on the map. **Stake → Alignment**: walk the centreline and read station, offset and cut/fill; enter a station and offset to stake it. **Stake → Surface** gives cut/fill to the DTM anywhere on it.
2. **COGO → Volumes**: the surface against a pad elevation; **Taped sides**: two shot building corners and the taped lengths.
3. If corrections come from a PPP/RTX service, set **Receiver positions are in → ITRF2014/2020** in the coordinate system; check a NAD83 control point.
4. **Pipeline as-built** ([docs/pipeline.md](docs/pipeline.md)): in **Pipe Ledger**, import the tally (or mill data), check joints and map welds as the string goes together; then in Measure, with the **OpenSurvey Pipeline** library, choose WELD: the next weld's joints, heats and welder fill in, and joint length, cover and corridor are checked on store.
5. **Total station**: connect a Leica instrument, set up on a known point with a backsight (check the distance and height errors) or by resection, measure and store, then stake a point with **Turn to point** and the in/out, left/right display.
6. **Receiver → Laser rangefinder**, then Measure → **Laser offset**: each shot stores a point offset from the rod.
7. **Receiver → Base station relay**: with a base receiver connected and sending RTCM 3, relay it to a caster mountpoint; connect a rover to that mountpoint.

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

265 JVM tests pass:

- `:core-nmea` (48): framing, binary interleave, checksums, hemispheres, precision, multi-constellation, epoch pairing; receiver setup commands for every documented command set (UBX frames and VALSET checked byte by byte), make detection from the stream and Bluetooth names, phone locations as NMEA; base setup for u-blox (fixed and survey-in VALSET checked key by key), Septentrio and Unicore.
- `:core-geodesy` (23): TM and LCC against PROJ, all State Plane zones in metres and EPSG feet, UTM, scale and convergence, geoid grids, site calibration, ITRF2014→NAD83(2011) against PROJ, custom projections.
- `:core-cogo` (31): angle formats, every intersection, arcs and polylines, areas and subdivision, curve and triangle solutions, averaging, traverse adjustment, stakeout deltas, total station setup and reduction, resection (with and without distances), taped sides.
- `:core-codes` (20): attribute validation, library rules, code parsing, linework and every control word, JSON round trip, CSV code lists, FXL import, DTDs refused, the shipped standard and pipeline libraries.
- `:core-pipeline` (20): tally CSV round trip, search by last digits, cut pipe and -A/-B/-C PUPs, joints laid out of tally order, manifest differences, renames; weld-map defaults both directions, validation, pipeline order, cut-outs; linked attributes by name, weld fill, joint length, cover (ground shot, surface, minimum by station), corridor; crew merges; reports; deflection, crossing, averaged laser, corridor points.
- `:core-survey` (51): measurement sessions and tolerances, units, antenna offsets, grid conversion both ways, receiver datum, site calibration, point edits, keyed points, check shots, continuous trigger, PNEZD and geodetic CSV, the full `JobStore` contract; GNSS survey styles, radio and base checks, occupation times, ARP heights.
- `:core-io` (21): arcs as exact bulges, curves from POC/PI/MP/PT, linework checks (POL straightness, PI tangency, shots off the curve), DXF, LandXML, KML, GeoJSON, CSV import, survey and stakeout reports, locator parsing; RINEX 2/3 inspection (gzip, zip), OPUS rules, ANTEX antenna lists, OPUS solution reports, u-blox raw to RINEX 3.
- `:core-design` (7): line–arc–line stationing, station/offset off every element and the ends, clothoid against the series solution, vertical curves, TIN elevations and exact volumes, surface against surface, LandXML import with spirals, pntRef and faces.
- `:core-instruments` (5): GeoCOM requests, units, errors and warnings; laser sentences with and without checksum.
- `:platform-ntrip` (31): protocol, chunked v2, source table, CRC-24Q, 1005/1006, full client sessions against a fake caster, NTRIP server (v1 and v2) and RTCM frame extraction.
- `:platform-opus` (3): OPUS upload form, rapid static, rejections, redirects and pacing against a local server.
- `:platform-gnss` (5): connection manager with a fake transport, including recognising a Septentrio receiver, configuring it on the port its prompt names, and the command terminal.

CI also builds the debug APK and runs Android lint on every push. Written but not yet run (they need a device or emulator): 9 on-device tests in `:data` (persistence across reopen, duplicate handling, soft delete, backup on close, job list rebuild, junk files left untouched, keyed points and check shots, point edits, v1→v3 migration).

## Roadmap

The full capability plan, measured against the leading commercial collector and limited to what free software can do, is in [docs/feature-parity.md](docs/feature-parity.md). Phases 2 and 3 are complete. Next is Phase 4 (RTKLIB post-processing, echo sounders, cadastral checks, WFS), with the Phase 3 carry-overs: CAD toolbar, layer manager, data quality graph, PROJ grid shifts and offline map files.

## Third-party code and contributions

- `THIRD_PARTY_NOTICES.md`: what we use, what we owe, and the component plan benchmarked against Trimble Access's published open-source credits.
- `CONTRIBUTING.md`: the clean-room rules (public knowledge only, nothing from any vendor's software) and DCO sign-off.
- The build fails if a shipped library has an unapproved license; the app's **About** tab lists every library and its license.

## License

Copyright © 2026 Brandon Cary.

| Part | License | Why |
| --- | --- | --- |
| `:core-nmea`, `:core-geodesy`, `:core-cogo`, `:core-codes`, `:core-survey`, `:core-io`, `:core-design`, `:core-instruments`, `:core-pipeline`, `:platform-ntrip`, `:platform-opus`, `tools/`, the bundled feature libraries | [Apache-2.0](LICENSES/Apache-2.0.txt) | Reusable building blocks: any tool, open or commercial, can adopt our parsers and survey maths |
| `:platform-gnss`, `:data`, `:app`, project files | [GPL-3.0-or-later](LICENSES/GPL-3.0-or-later.txt) | The collector itself stays free: anyone who ships a modified version must share its source |

Every file carries an SPDX header or is covered by `REUSE.toml`; `reuse lint` passes. Apache-2.0 code can be
used inside the GPL app, not the other way round, so code only moves from GPL modules into Apache modules
with every author's agreement.

Third-party libraries and what the project owes them are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The app carries
every library's license text and copyright notices on its About tab, and the build fails if a library whose
license needs its notice shipped (MIT, BSD) has none.
