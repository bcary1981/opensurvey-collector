# Feature parity plan

How OpenSurvey Collector reaches, and in places goes beyond, the capabilities of the leading commercial
field software, using only open-source and free resources. The benchmark is Trimble Access General Survey
(public user guide, version 2024.10, and the public help portal), read to understand *what* field crews
expect, never copied. See `CONTRIBUTING.md` for the clean-room rules.

**Legend:** ✅ done · 🔨 this release · 🗓️ planned (phase) · ➕ we do more · ⛔ not possible without a vendor's
proprietary protocol, service or licence

## Where a free, open collector can win

- **No licences, subscriptions or sign-in.** Works on any Android phone or tablet, fully offline.
- **Any receiver.** NMEA + RTCM over Bluetooth, Bluetooth LE, USB, Wi-Fi or a maker's mock-location app, so
  Trimble, Leica, Topcon, Sokkia, Emlid, Septentrio, NovAtel, Hemisphere, CHC, South, Stonex and low-cost
  u-blox/Unicore units all work without per-brand certification ([receivers.md](receivers.md)).
- **Open data.** A job is one SQLite file with documented tables; every accepted epoch, antenna height and
  tolerance in force is kept. No proprietary job format to escape from.
- **Verifiable maths.** Geodesy is tested against PROJ on every build (sub-micron); every COGO routine has
  published test cases. Results are reproducible by anyone.
- **Pipeline and utility work first.** Attribute forms, ILI-style point data and PNEZD exports are the default,
  not an add-on app.
- **Community formats.** Import/export stylesheets and feature libraries can be shared like code.

## Capability matrix

### 1. Platform, licensing, equipment

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Android controllers | ✅ | Kotlin + Jetpack Compose |
| Windows controllers | 🗓️ P5 | Compose Multiplatform desktop on the same `:core-*` modules |
| Licences, subscriptions, sign-in | ➕ | None: GPL-3.0 app, Apache-2.0 libraries |
| Any GNSS receiver over Bluetooth SPP | ✅ | `:platform-gnss` |
| Bluetooth LE, USB (OTG) and Wi-Fi/TCP receivers | ✅ ➕ | BLE serial services (Nordic UART, u-blox SPS, Microchip, FFE0, generic); usb-serial-for-android (MIT); TCP client |
| Receivers through the maker's app (mock location) | ✅ | Phone or vendor-app location as NMEA; autonomous only, so RTK styles refuse it |
| Receiver recognition and NMEA output setup | ✅ ➕ | Make recognised from the stream; one-tap NMEA setup with the public command sets of u-blox, Septentrio, Unicore, NovAtel, Hemisphere and Topcon/JAVAD; command terminal |
| Receiver emulator / simulated connection | 🗓️ P2 | Replay recorded raw NMEA logs as a transport (logs are already kept) |
| Proprietary receiver functions (tilt/IMU, xFill, RTX, radio config) | ⛔ / 🗓️ | Only where a receiver documents its protocol (e.g. u-blox UBX, Septentrio SBF); otherwise use the receiver's web UI |
| Total stations (conventional, robotic) | ✅ Leica GeoCOM · 🗓️ others | Backsight and resection setups, measure, turn-to-point stakeout; other makes as protocols are documented |
| Laser rangefinders | ✅ | `$PLTIT,HV` output; offset points from the rod with declination and grid convergence |
| Echo sounders | 🗓️ P4 | NMEA depth sentences (DBT/DPT) |
| Utility locators | ✅ generic · 🗓️ model presets | Bluetooth locator output read by labels or columns into point attributes (depth, current, frequency, signal); presets per model from real sample output |

### 2. Projects, jobs, transfer

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Local jobs, open/close, resume after crash | ✅ | One SQLite file per job, WAL + synchronous FULL |
| Job list repair, USB job import | ✅ ➕ | Index rebuilt from job files; damaged files never touched |
| Projects (folders of jobs + linked files) | 🗓️ P2 | Project folder with shared CSV/DXF/LandXML/geoid files |
| Job templates (default properties) | 🗓️ P2 | Copy settings from an existing job |
| Cloud sync and team roles | 🗓️ P5 ➕ | Optional, self-hostable: any WebDAV/Nextcloud/S3 folder; no vendor cloud |
| Job tags, notes, descriptions | 🗓️ P2 | Extra columns in the job file |

### 3. Job properties

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Coordinate system: State Plane, UTM | ✅ | `:core-geodesy`, all 122 SPCS 83 zones, PROJ-verified |
| Other national/regional projections and datums | ✅ custom TM/LCC · 🗓️ PROJ | Any Transverse Mercator or Lambert zone by its parameters (low-distortion, county, national grids); PROJ via NDK for the rest |
| Datum transformations (time-dependent, grid shifts) | ✅ ITRF2014→NAD83(2011) · 🗓️ grid shifts | 14-parameter Helmert at the epoch of each observation, matches PROJ to 0.1 mm; NADCON/grid shifts via PROJ later |
| Geoid models | ✅ | NGS GEOID18 `.bin` import; other geoids via PROJ GTX later |
| Ground coordinate systems (project height, scale) | 🗓️ P2 | Combined factor already computed; add ground scaling about a project origin |
| Scale factor only / no projection jobs | 🗓️ P2 | Local assumed coordinates |
| Site calibration (horizontal + vertical) | ✅ | COGO → Calibrate: pairs, residuals, warnings, apply; stored in the job's coordinate system |
| Units (length, angle, grade, temperature, pressure) | ✅ length · 🗓️ P2 others | `LengthUnit`, angle formats in `:core-cogo` |
| Feature library (codes, attributes, control codes, symbology) | ✅ | `:core-codes`: neutral library, typed attributes, configurable control codes. Ships with OpenSurvey Standard (266 codes, 16 groups) |
| Import FXL libraries, CSV code lists | ✅ | FXL reader: codes, descriptions, groups, layers, colours, attributes, start/end/close/arc codes; anything it can't carry over is listed. Carlson/Topcon formats from sample files | Importers built from sample files users share |
| Cogo settings (ground/grid/ellipsoid distances, azimuth display, declination) | 🔨 | `CogoSettings`; distance mode uses the combined factor |
| Averaging (weighted / unweighted) | 🔨 | Weighted by observation precisions, default sigmas for keyed points |
| Next point name, name ranges, descriptions | ✅ next name · 🗓️ P2 rest | |

### 4. Maps and models

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Map of job points and rover | ✅ | MapLibre Native (BSD-2), plan view for local grids |
| Background maps (street, imagery) | ✅ online and saved areas · 🗓️ P3 own files | OpenFreeMap streets, USGS imagery and topo, saved for offline use by area; user PMTiles/WMS/WMTS next |
| Linked CSV, DXF, Shapefile, LandXML, KML | 🗓️ P2 | Own DXF/LandXML parsers; Shapefile via a permissive reader |
| Web feature services (WFS) | 🗓️ P4 | Standard OGC requests |
| Layer manager, filters, limit box | 🗓️ P2–P3 | |
| BIM/IFC models, point clouds, scans, AR | 🗓️ P5 / ⛔ | IFC via web-ifc (MPL) later; scanning needs instrument support |
| Key in points, lines, arcs, notes | ✅ points · 🗓️ P2 rest | |
| CAD drawing toolbar, snap-to | 🗓️ P3 | |
| Create surface (TIN) and volumes | ✅ | `:core-design`: Delaunay TIN, exact volumes against an elevation, gridded against another surface |

### 5. COGO

| Capability | Status | Notes |
| --- | --- | --- |
| Inverse (point–point, point–line, point–arc) | ✅ | Azimuth, HD, ΔN/ΔE/ΔZ, slope distance, grade |
| Compute point: bearing–distance (radial, sequential), turned angle + distance | ✅ | |
| Intersections: bearing–bearing, bearing–distance, distance–distance, four-point | ✅ | Both solutions returned where two exist |
| From a baseline, project point to line, project point to arc | ✅ | |
| Compute azimuth: bisected azimuths, bisected corner, azimuth + angle, azimuth to line offset | 🔨 | |
| Compute average with residuals and standard errors | 🔨 | |
| Area and perimeter (points, lines, arcs) | ✅ | Arc segments included |
| Area subdivision (hinge, parallel) | 🔨 | |
| Arc solutions (all curve elements, deflections) | 🔨 | Arc and chord definitions of degree of curve ➕ |
| Triangle solutions (SSS, SAS, ASA, SSA with both cases) | 🔨 | |
| Subdivide line and arc | 🔨 | |
| Transformations: rotate/scale/translate, Helmert | ✅ Helmert · 🔨 RST | |
| Seven-parameter transformation | ✅ engine · 🗓️ UI for local points | Helmert (7 or 14 parameters) in `:core-geodesy` |
| Traverse closure and adjustment (compass/Bowditch, transit) | 🔨 | Angular then linear adjustment, precision ratio |
| Taped distances (structure sides) | ✅ | COGO → Taped sides, with misclosure |
| Calculator | 🗓️ P2 | Survey calculator with DMS and RPN |

### 6. Surveys and measure methods (GNSS)

| Capability | Status | Open-source approach |
| --- | --- | --- |
| RTK over NTRIP v1/v2, network RTK (VRS) | ✅ | `:platform-ntrip` |
| Survey styles: tolerances, occupation, auto-store | ✅ | `SurveyStyle` |
| Topo, rapid, observed control points | ✅ | `MeasureSession` |
| Continuous topo (time / distance / stop-and-go) | ✅ time, distance | Stream epochs into points by interval |
| Check point (compare against stored) | ✅ | Uses Inverse + tolerance |
| Duplicate point tolerance and auto-average | 🔨 engine · 🗓️ P2 UI | |
| Horizontal tilt offset / tilt-compensated points | ⛔ / 🗓️ | Needs IMU data the receiver publishes; supported where documented |
| FastStatic / post-processed logging | ✅ styles · 🗓️ processing | FastStatic, PPK, RTK & infill and static styles with occupation timing; u-blox raw logs to RINEX in the app; process with OPUS or RTKLIB (BSD-2) |
| OPUS submission from the field | ✅ ➕ | RINEX checked against OPUS rules, uploaded to OPUS-Static or OPUS-RS, solution email read back into a control point |
| Survey styles (RTK radio / network / own base, infill, static) | ✅ | Editable styles with base options, radio settings sheet, logging and occupation rules |
| Base station setup and own-base corrections | ✅ ➕ | Phone relays the base receiver's RTCM to any NTRIP caster (v1 or v2) |
| NMEA output, mock location for other apps | 🗓️ P2 | |
| Data quality graph | 🗓️ P3 | Precision / satellites over time from stored epochs |
| Cadastral tolerance checks | 🗓️ P4 | Configurable classes |

### 7. Feature codes

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Code entry with auto-complete and attribute prompt | ✅ | |
| Attribute types: text, number (range), list, date, photo | ✅ · 🗓️ P2 photo capture | Required fields enforced before storing |
| Measure codes button grid, code groups | 🗓️ P2 | |
| Control codes: start, end, close, arcs, smooth curves | ✅ (not smooth curves) | User-defined control-code words |
| Rectangles and circles from control codes | 🗓️ P3 | |
| Multiple codes per point, string numbers (EP1, EP2) | ✅ | |

### 8. Stakeout

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Point stakeout deltas (N/S, E/W, left/right, forward/back, cut/fill) | ✅ | Relative to direction of travel or a reference |
| Stakeout bullseye and big-number display | ✅ | |
| Line, arc, polyline: to the item, station, station/offset, skew | ✅ line UI · 🗓️ P2 arc/polyline/skew UI | |
| Alignments (LandXML horizontal + vertical) | ✅ | Lines, arcs, clothoid spirals, parabolic vertical curves; station/offset stakeout with profile cut/fill |
| Surfaces / DTM cut-fill | ✅ | Stake → Surface mode |
| As-staked points and stakeout reports | ✅ as-staked · 🗓️ P2 reports | |

### 9. Job data

| Capability | Status | Open-source approach |
| --- | --- | --- |
| Point list with search, soft delete with reasons | ✅ | |
| Edit codes, attributes, antenna heights (recomputes) | ✅ ➕ | Raw observations untouched; edits recorded with a reason; keyed coordinates replaced with history |
| Import CSV (custom column order) | ✅ PNEZD, PENZD, PNEZ, PNE, NEZP | |
| Export PNEZD CSV (default), lat/long CSV | ✅ | |
| Export DXF, KML, LandXML, Shapefile | ✅ DXF, KML, LandXML, GeoJSON · 🗓️ Shapefile | |
| Custom export formats | 🗓️ P2 ➕ | XSLT over an open XML job export (Android XSLT) — shareable stylesheets |
| Survey, stakeout and traverse reports | ✅ survey, stakeout · 🗓️ traverse | Self-contained HTML (print or save as PDF): points, check shots, calibration residuals, staked deltas against tolerance |
| Photos and media linked to points/attributes | ✅ | Camera into the job's media folder, EXIF geotag, linked by attribute |

### Not possible as free software

- Vendor clouds (Trimble Connect/Sync Manager), vendor correction services (RTX, xFill, OmniSTAR, IBSS) and
  vendor-only instrument or receiver protocols. We offer open equivalents where they exist (self-hosted
  sync, any NTRIP caster, published protocols).
- Proprietary file formats with no public specification (e.g. DWG without LibreDWG, Leica DBX).

## Phases

| Phase | Theme | Highlights |
| --- | --- | --- |
| P1 (done) | GNSS foundation | NMEA, NTRIP, Bluetooth, jobs, Measure Topo, PNEZD, State Plane, geoid |
| P2 | Field-complete GNSS collector | Done: map with offline areas, stakeout UI, COGO UI, site calibration, feature library + attribute forms, continuous/check points, point editing, photos, utility locators, CSV import, DXF/KML/LandXML/GeoJSON, survey and stakeout reports |
| P3 | Design and instruments | Done: alignments, surfaces and volumes, ITRF→NAD83 and custom projections, Leica total stations, laser offsets, base relay, taped sides. Carried forward: CAD toolbar, layer manager, data quality graph, PROJ grids, own map files |
| P3b | Pipeline as-built (Pipe Ledger) | Done: tally with manifest checks and PUPs, weld map, X-ray number fills joints and heats, joint-length/cover/corridor checks, deflection and crossing COGO, crew merges, tally/weld map/as-built reports, OpenSurvey Pipeline library (JSON + FXL). Carried forward: exclusion/inclusion zone polygons from files, joint label printing |
| P4 | Specialist | Post-processing (RTKLIB), echo sounders, cadastral checks, WFS |
| P5 | Ecosystem | Self-hosted sync, desktop app, BIM/IFC |
