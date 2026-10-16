<!--
SPDX-FileCopyrightText: 2026 Brandon Cary
SPDX-License-Identifier: GPL-3.0-or-later
-->

# Build and launch the OpenSurvey Collector website

You are the lead web developer for the launch website of **OpenSurvey Collector**, a free, open-source GNSS/RTK survey data collector for Android. Design, build, test and launch a fast, search-optimized lead-generation website on the owner's own domain, hosted with GitHub Pages and deployed from the project's GitHub repository.

Work through the phases in order. Finish each phase's checks before starting the next. Wherever this brief marks something **[OWNER]**, stop and ask the owner for it. Do not guess it.

---

## 0. Inputs and placeholders

| Placeholder | Meaning | Status |
| --- | --- | --- |
| `[DOMAIN]` | The site's domain, e.g. `example.com` (bare domain is canonical, `www` redirects to it) | **[OWNER]** to supply |
| `[APPS_SCRIPT_URL]` | Web app URL of the sign-up Google Apps Script (`https://script.google.com/macros/s/…/exec`) | Created in Phase 5; **[OWNER]** deploys it |
| Contact email | `bcary1981@gmail.com` (use on legal pages and the footer) | Confirmed |
| Copyright | `© 2026 Brandon Cary` | Confirmed |
| Repository | `https://github.com/bcary1981/opensurvey-collector` (currently **private**; must be made public before launch) | Confirmed |
| Latest release | `https://github.com/bcary1981/opensurvey-collector/releases/latest` | Works once the repo is public and a release exists |

A reference implementation of this site already exists in the repository under `website/`:
- `website/src/*.html`: the pages
- `website/site.css` and `website/site.js`
- `website/build.py`: writes `website/public/`, plus canonical URLs, Open Graph tags, the sitemap, robots.txt and FAQ structured data
- `website/forms/signups-sheet.gs`
- `.github/workflows/website.yml`: deploys to Pages

If you can read the repo, start from it, and improve the design and copy freely. Every requirement below still applies. If you can't read it, this brief has everything you need.

---

## 1. The product: facts to use (do not invent others)

**One-line pitch:** a free, open-source GNSS RTK data collector for Android that works with the receiver you already own: NTRIP corrections, coded topo, stakeout, COGO and pipeline as-builts to centimeter level, with no license fee, no subscription and no account.

**Status:** early access, under active development. Say "early access" near the download, and never imply it is a finished commercial product.

**Platform:** Android 8.0 or later (phones, tablets, rugged Android data collectors). Works fully offline. NTRIP corrections need a data connection, or the receiver can take corrections by radio from the user's own base.

**Licenses:**
- the app is GPL-3.0-or-later;
- the survey libraries and the bundled feature libraries are Apache-2.0;
- the project's build only accepts dependencies licensed Apache-2.0, MIT, BSD-2-Clause or BSD-3-Clause.

**Features (use these exact capabilities):**

- **GNSS / RTK:**
  - NTRIP v1 and v2 client, with source table and GGA upload for VRS networks;
  - RTCM 3 forwarded to the receiver;
  - fix-quality and precision checks on every epoch, so shots outside the user's tolerances are refused;
  - averaged, check and continuous (topo) shots;
  - relays a base receiver's corrections to any NTRIP caster.
- **Feature codes / GIS field data:**
  - feature libraries with typed attributes (text, number with range, pick list, date, photo);
  - FXL and CSV code-list import;
  - linework control codes (start, end, close, curves: ST, END, CLO, POC, MP, PI, PT, POL);
  - two libraries ship with the app: the OpenSurvey Standard library (266 codes) and the OpenSurvey Pipeline library (94 codes).
- **Stakeout:**
  - points, lines and LandXML alignments by station and offset;
  - cut and fill to a design surface (TIN);
  - bullseye guidance;
  - as-staked records and reports.
- **COGO:**
  - inverse, intersections, offsets, areas and area subdivision, curve solutions;
  - compass and transit traverse adjustment;
  - site calibration with residuals.
- **Coordinate systems:**
  - all 122 SPCS 83 State Plane zones plus UTM, in meters or US survey feet, with combined factors;
  - GEOID18 heights;
  - ITRF2014/2020 to NAD83(2011);
  - custom projections;
  - projection math agrees with PROJ to within 0.001 mm.
- **Map:**
  - MapLibre with OpenStreetMap (via OpenFreeMap) or USGS imagery/topo;
  - offline areas;
  - tap a point to stake it.
- **Exports:**
  - CSV and PNEZD point files;
  - DXF with a layer per code, and LandXML 1.2;
  - KML and GeoJSON;
  - survey and stakeout reports.
- **Pipe Ledger (pipeline as-builts):**
  - joint tally with mill data and manifest checks;
  - weld map with Joint # Ahead/Back, Heat # Ahead/Back, welder initials, date and X-ray number;
  - cut pipe and PUP joints named with -A/-B/-C (e.g. joint 220 cut from 40 ft to 30 ft leaves PUP 220-A at 10 ft);
  - joints laid out of tally order;
  - depth-of-cover checks, crew merges and reports.
- **Instruments:**
  - Leica GeoCOM total stations (setup, measure, stake);
  - laser rangefinder offsets;
  - utility locator readings stored as point attributes.
- **Data integrity:**
  - one SQLite file per job with documented tables;
  - every accepted epoch, its precision and the antenna height are stored;
  - point edits record when and why and keep the original;
  - rolling backups;
  - no telemetry and no cloud account.
- **Quality:** 248 automated tests run on every build.

**Receivers and connection types:**

- **Connections:**
  - Bluetooth Classic (SPP), which most survey receivers use;
  - Bluetooth LE serial (Nordic UART, u-blox SPS, Microchip, FFE0);
  - USB OTG (native USB, or FTDI, CP210x, CH34x and PL2303 adapters);
  - Wi-Fi/TCP (e.g. Emlid Reach hotspot);
  - phone or vendor-app location (the maker's mock-location app). Android doesn't pass on RTK status, so these fixes count as autonomous and RTK styles refuse them.
- **One-tap NMEA setup from the app** (uses the makers' public command sets):
  - u-blox (ArduSimple, SparkFun RTK);
  - Unicore UM980/UM982;
  - Septentrio;
  - NovAtel, Tersus and ComNav;
  - Hemisphere, Juniper Geode and SXblue;
  - Topcon and Sokkia (GRIL);
  - JAVAD (GREIS).
- **Guided setup in the maker's software** (no public command set):
  - Trimble, Leica, Emlid;
  - CHCNAV, South, Stonex, Hi-Target, Spectra, Carlson, GeoMax;
  - plain NMEA devices: Bad Elf, Garmin GLO, EOS Arrow.
- **Recognition:** the app recognizes most makes from the data they send.

**Honest limits (state them where relevant):**
- Tilt/IMU compensation and vendor services (e.g. RTX, xFill) are planned only where receivers publicly document them.
- Support is community-based, through GitHub issues. There is no dealer network.
- Accuracy comes from the receiver and corrections. With a survey-grade receiver on an RTK fixed solution, horizontal precision is typically 1–2 cm.

---

## 2. Audience and goals

**Who it's for:**
- licensed land surveyors and party chiefs;
- survey technicians;
- GIS field data collectors;
- pipeline as-built and integrity crews;
- construction and engineering crews;
- precision-ag users;
- students and educators.

**What they need to see first:** they distrust hype. Show concrete specifics first: real units, coordinates, NTRIP and fix status.

**Site goals, in order:**
1. Capture leads: name, email, type of work, main receiver, and opt-in to update emails.
2. Deliver the Android download (APK) and the source code link.
3. Rank for the searches in section 4.
4. Build trust: open source, honest comparison, clear legal pages.

---

## 3. Pages (all required)

Use directory URLs with a trailing slash. Each page has its own canonical URL.

| URL | Page | Purpose |
| --- | --- | --- |
| `/` | Home (landing page) | Lead capture, features, receivers, comparison, FAQ |
| `/get-started/` | Get started | Install the APK, connect a receiver, set up NTRIP, first job (SEO for how-to searches) |
| `/receivers/` | Supported receivers | Brand-by-brand compatibility and setup (long-tail SEO: "Emlid Reach NTRIP Android", "ArduSimple app"…) |
| `/terms/` | Terms of Use | Legal |
| `/privacy/` | Privacy Policy | Legal |
| `/licenses/` | Licenses | Project licenses, third-party components, data attributions |
| `/trademarks/` | Trademarks & attributions | Non-affiliation and trademark notices |
| `/404.html` | Not found | `noindex`. Links resolve from the site root (use `<base href="https://[DOMAIN]/">` or absolute paths) |

**Shared header on every page:**
- logo, linking home;
- links to Features, Receivers, Get started and FAQ;
- a primary "Get the app" button, linking to `/#get`.

The header is sticky.

**Shared footer on every page:**
- a short product description;
- a Product column: Features, Supported receivers, Pipe Ledger, Get started, Download, Source code (GitHub);
- a Legal column: Terms, Privacy, Licenses, Trademarks;
- contact: `bcary1981@gmail.com`, shown as visible text as well as a link;
- `© <current year> Brandon Cary`, with the licensing line: the app is GPL-3.0-or-later, its survey libraries Apache-2.0;
- the trademark line: "Trimble, Leica, Topcon, Sokkia, Emlid and other names are trademarks of their respective owners, used only to describe compatibility. OpenSurvey is not affiliated with or endorsed by them."

### 3.1 Home page sections, in this order

1. **Hero.**
   - H1: *"The free, open-source GNSS RTK data collector for surveyors"*.
   - Eyebrow: "Free / Open source / Android 8.0+".
   - Lede paragraph using the one-line pitch.
   - Three short trust badges: Works offline · Trimble, Leica, Topcon, Emlid, u-blox and more · Your data in open files.
   - The **sign-up form, visible in the first screen** (section 5).
   - Beside the form, a realistic mock of the app's Measure screen, built in HTML/CSS (not an image of someone else's product). It shows:
     - an "RTK FIXED" status pill;
     - σH 0.028 ft, σV 0.046 ft, 31 sats, PDOP 1.2, NTRIP age 1.0 s;
     - N 1,704,215.384, E 3,142,887.912, Elev 5,281.406;
     - "CO Central 0502 · US ft · NAVD88 (GEOID18)";
     - feature code "EP edge of pavement", PT 1042;
     - Measure and Stake buttons.

     Label it as the app's Measure screen.
2. **Proof strip:** $0 license, subscription or seat fee · 122 SPCS 83 zones plus UTM · 0.001 mm agreement with PROJ · 248 automated tests.
3. **Features** (`#features`, H2 "Everything a survey crew uses in a day"): nine cards for GNSS/RTK + NTRIP, Feature codes & attributes, Stakeout, COGO & calibration, Coordinate systems, Map & offline, Exports, Pipe Ledger, Instruments. Each card has an H3 and three bullets drawn from section 1.
4. **Receivers** (`#receivers`, H2 "Works with the GNSS receiver you already own"):
   - brand chips, distinguishing one-tap setup from guided setup with a legend;
   - the five connection types, each with one line of explanation;
   - a link to `/receivers/`.
5. **Comparison** (`#compare`, eyebrow "Trimble Access alternative", H2 "An open-source alternative to commercial survey controllers"). Compare against **"Typical commercial data collector software"**, never against a named product's feature list. Rows (OpenSurvey | typical commercial):
   - Cost: free for every crew and device | per-device license or yearly subscription
   - Source code: open (GPL-3.0 app, Apache-2.0 libraries) | closed
   - Receivers: any NMEA receiver from many makers | usually the vendor's own receivers
   - Job data: one open SQLite file per job, documented tables | proprietary job formats
   - Hardware: any Android 8.0+ phone, tablet or rugged collector | supported controllers and tablets
   - Account: none, works fully offline | often needed to activate licenses
   - Tilt/IMU and vendor services: planned where receivers document them | yes, on the vendor's receivers
   - Support: community and GitHub issues | dealer support and training

   Below the table: "Comparison of typical licensing and openness, not of any one product's feature list. Trimble Access is a trademark of Trimble Inc. OpenSurvey Collector is an independent project and is not affiliated with Trimble."
6. **Pipe Ledger** (`#pipe-ledger`): a short pitch beside a small tally table (Joint, Heat, Length ft, Status). Rows:
   - 219 / H58812 / 40.12 / Welded W-218
   - 220 / H58812 / 30.00 / Cut from 40.00
   - 220-A / H58812 / 10.00 / PUP, in stock (highlighted)
   - 247 / H59034 / 39.87 / Laid out of order

   Caption: "JOINT 220 cut 10.00 ft to fit at a tie-in; the remainder becomes PUP 220-A."
7. **Defensible data:** three points (raw epochs are kept; edits leave a trail; nothing is sent to us) beside a monospace "field book" record of point 1042 with its coordinates, RTK fixed, 30 epochs, σH/σV, rod 6.562 ft, PDOP, sats, and NTRIP mountpoint and time.
8. **FAQ** (`#faq`), using `<details>`/`<summary>` with the first one open. Cover at least:
   - Is it really free?
   - Is it an open-source alternative to Trimble Access? (Answer honestly: core workflow yes, independent, vendor-specific features depend on public documentation.)
   - Which receivers does it work with?
   - Does it include an NTRIP client?
   - What accuracy can I expect?
   - Does it work without cell service?
   - Which Android devices are supported?
   - Where do I get the source code?
9. **Closing call to action:** "Put a free RTK data collector on your next job", with a button linking to `#get`.

### 3.2 Get started (`/get-started/`)

Write numbered steps with short paragraphs and an anchor per step:
1. Download the APK from the latest GitHub release.
2. Install it (allow installs from the browser when Android asks).
3. Grant Nearby devices / Bluetooth and Notifications permissions.
4. Pair the receiver in Android Bluetooth settings, or connect by BLE, USB or Wi-Fi.
5. On the Receiver tab, pick the make and connect.
6. Tap **Set up NMEA output** if offered, or follow the shown steps in the maker's software.
7. Set the receiver's antenna height to 0 (the app applies the pole height itself).
8. Enter NTRIP caster, mountpoint and credentials, and start corrections.
9. Create a job, choose the coordinate system and geoid, load a feature library.
10. Measure and export.

Add a troubleshooting list:
- No GST: enable it so precision is known.
- No positions: enable GGA.
- Stays float: check corrections age and mountpoint.

Link to `/receivers/` and to GitHub issues for help.

### 3.3 Supported receivers (`/receivers/`)

- **Table:** make, typical models, connection types, and setup type (one-tap command set / guided in maker's software / plain NMEA).
- **Brand sections:** one short section per brand family with setup steps, using the facts in section 1.
- **Sources:** the public documentation the setup is based on:
  - u-blox interface description;
  - Septentrio reference guides;
  - Unicore guides from ArduSimple and Holybro;
  - NovAtel OEM7 commands;
  - Juniper Geode commands;
  - JAVAD GREIS manual;
  - Nordic UART service docs.
- **Compatibility note:** "works with" means standard NMEA in and RTCM 3 out over that link, based on public documentation, not certification by the maker.

### 3.4 Legal pages: required content

Write these in plain English. Give each a "Last updated / Effective October 15, 2026" date, an "In short" summary box and an on-page table of contents.

**Terms of Use:**
- **Who offers the site:** Brandon Cary, the author and maintainer.
- **Licenses come first:** the software licenses govern the software, and nothing in the terms limits them.
- **Professional use:** check results against control; the user is responsible for coordinate system, geoid, units, heights and tolerances, for board rules and specifications, and for crew safety.
- **No warranty:** the software is provided as is, matching GPL-3.0 sections 15–16 and Apache-2.0 sections 7–8.
- **Limitation of liability.**
- **Third-party services:** NTRIP casters, map tiles and receivers have their own terms.
- **Sign-ups and emails:** opt-in, about once a month, with unsubscribe.
- **Acceptable use of the site.**
- **Trademarks.**
- **Changes:** the terms can be updated.
- **Governing law:** State of Colorado, USA.
- **Contact:** the email above.

**Privacy Policy:**
- **Website:**
  - collects only the form fields plus the sign-up time and the page;
  - used for the download, opted-in emails and aggregate planning;
  - never sold or shared for advertising;
  - stored in a Google Sheet in the owner's Google account (Google processes it);
  - no cookies of our own and no analytics or ad trackers;
  - GitHub (host) and Google Fonts see IP addresses (or self-host the fonts and drop this line);
  - download links go to GitHub.
- **The app:**
  - no account, analytics, ads or crash reporting;
  - jobs stay on the device as SQLite files until exported;
  - photos are taken with the system camera app;
  - NTRIP passwords are encrypted with AES-256-GCM using a key in the Android Keystore;
  - raw receiver logs stay on the device and are removed on uninstall.
- **Network connections table:**

  | Feature | Connects to | What is sent |
  | --- | --- | --- |
  | NTRIP corrections | The caster the user configures | Credentials and, for VRS networks, the approximate position (a GGA sentence) |
  | Base relay | The caster the user configures | Credentials and the base receiver's correction data |
  | Street map | OpenFreeMap | Tile requests |
  | Imagery and topo | USGS The National Map | Tile requests |
  | Wi-Fi receivers | The receiver's local address | Receiver commands and corrections |
  | OPUS upload | NOAA National Geodetic Survey | The chosen data file, the email for the solution, antenna type and height |
  | Antenna list | NOAA National Geodetic Survey | A request for the public antenna calibration list |

- **Permissions:**
  - Nearby devices / Bluetooth;
  - Location (only for the phone/vendor-app link, and for BLE scans on Android 11 and earlier);
  - Notifications;
  - USB (asked per device);
  - Internet.
- **Your rights:**
  - unsubscribe in any email;
  - access, correct or delete within 30 days;
  - GDPR and California rights;
  - no sale or sharing as those laws define it.
- **Retention:** while on the list, or up to 24 months if not opted in.
- **Security.**
- **Children:** not directed to anyone under 16.
- **Changes; contact.**

**Licenses:**
- **Project licenses table:**
  - the app, its Android layers and the docs are GPL-3.0-or-later;
  - the NMEA, geodesy, COGO, codes, survey, design, I/O, instruments, pipeline and NTRIP libraries are Apache-2.0;
  - the feature libraries are Apache-2.0.
- **REUSE:** the repository is REUSE-compliant.
- **Source offer:** complete corresponding source for every release is on GitHub.
- **Third-party components:**
  - Kotlin stdlib, kotlinx.coroutines, AndroidX and Jetpack Compose, Room, ExifInterface (all Apache-2.0);
  - MapLibre Native Android (BSD-2-Clause);
  - usb-serial-for-android (MIT).
- **Data attributions:**
  - "© OpenStreetMap contributors", ODbL;
  - OpenFreeMap / OpenMapTiles;
  - USGS The National Map (public domain);
  - NGS geoid models (public domain).
- **Website fonts:** listed with their license (SIL OFL 1.1 for Google Fonts families).
- **License policy:** the app build only accepts Apache-2.0, MIT and BSD dependencies, and receiver support is written from public documentation only.

**Trademarks & attributions:**
- **Independence:** an independent project, not affiliated with or endorsed by any maker.
- **Names used:** Trimble, Trimble Access, Leica, Captivate, Topcon, Sokkia, Emlid, Reach, Septentrio, NovAtel, Hemisphere, JAVAD, CHCNAV, South, Stonex, Hi-Target, Spectra, Carlson, GeoMax, Juniper, Geode, SXblue, Bad Elf, EOS Arrow, Garmin, u-blox, Unicore, ArduSimple and SparkFun are trademarks of their respective owners. Android is a trademark of Google LLC. The Bluetooth word mark is owned by Bluetooth SIG, Inc.
- **How names are used:** only to describe compatibility, without logos.
- **What "works with" means:** see the compatibility note in 3.3.
- **Clean-room statement:** no vendor code, text, images or assets are used; FXL is read for interoperability.
- **The OpenSurvey name and logo:** fine for referring to the project, but not for implying an official modified version.

---

## 4. SEO requirements

**Searches to target.** Each must map to an H1/H2/H3 or FAQ question, and to body copy that answers it:

| Search | Primary page and section |
| --- | --- |
| "open source" field data collection / land surveying software free | Home: H1, Features H2 eyebrow "Land surveying software, free" |
| "Trimble Access" open source alternative GNSS RTK | Home: Comparison section + FAQ |
| free GIS mobile field data collector open source | Home: Feature codes card; `/get-started/` |
| open source Android app for GNSS RTK surveying | Home: H1, title, description |
| NTRIP client open source survey data collector | Home: GNSS/RTK card + FAQ; `/get-started/` step 8 |
| centimeter-level RTK positioning open source mobile app | Home: lede, GNSS/RTK card title, FAQ on accuracy |

**On every page:**
- a unique `<title>` of at most about 60 characters and a meta description of at most about 155;
- `<link rel="canonical" href="https://[DOMAIN]/…/">`;
- `meta robots`: index,follow, except the 404;
- `theme-color`;
- Open Graph and Twitter `summary_large_image` tags with a 1200×630 image (`og-image.png`) whose alt text names the product;
- an SVG favicon plus a 180×180 apple-touch-icon;
- `lang="en"`;
- one H1 per page;
- a logical H2/H3 order.

**Home page title:** "Free Open-Source GNSS RTK Survey App for Android | OpenSurvey".

**Home page meta description:** "Free, open-source Android data collector for RTK GNSS surveying and GIS: built-in NTRIP client, coded topo, stakeout and COGO. A Trimble Access alternative."

**Structured data (JSON-LD):**
- **Home:**
  - `SoftwareApplication`: name, `operatingSystem` "Android 8.0 or later", `applicationCategory` "BusinessApplication", `isAccessibleForFree` true, `offers` price 0 USD, license URL, author Brandon Cary, `featureList`;
  - `WebSite`;
  - `FAQPage`, generated from the visible FAQ text so the two always match.
- **Get started:** `HowTo`, generated from the visible steps.
- **All sub-pages:** `BreadcrumbList`.
- **Never add** `aggregateRating`, reviews, testimonials or download counts. There are none, and inventing them violates Google's guidelines.

**Crawl files:**
- `sitemap.xml` with every indexable page and its `lastmod`; excludes the 404.
- `robots.txt` at the domain root: `Allow: /` plus a `Sitemap:` line.

**Internal links:**
- every page links home and to the legal pages;
- Home links to `/get-started/` and `/receivers/`;
- link anchor text uses the target keywords naturally.

**Performance budget:**
- **Lighthouse:** 95 or more for Performance, Accessibility, Best Practices and SEO, on mobile and desktop.
- **Core Web Vitals:** LCP under 2.0 s, CLS under 0.05, INP under 200 ms.
- **Page weight:** no JS framework needed; under 150 KB of transferred JS and CSS combined; images sized with explicit width and height, WebP/PNG.
- **Fonts:** at most 3 families, `font-display: swap`. Self-hosting is preferred: it removes the Google Fonts line from the privacy policy and a third-party request.
- **Scripts:** no third-party scripts besides fonts. No analytics unless the owner asks; if added later, it must be cookieless and the privacy policy must be updated.

**Accessibility (WCAG 2.2 AA):**
- labels on every input;
- visible focus states;
- 4.5:1 text contrast in both themes;
- a skip link;
- `prefers-reduced-motion` respected;
- the mock screen has an accessible description.

---

## 5. Lead form and download flow

**Location:** in the Home hero, with `id="get"`.

**Fields:**
- **Name:** required, max 80.
- **Work email:** required, `type=email`, max 120.
- **Your work:** required select with these options:
  - Licensed land surveyor
  - Party chief / field crew
  - Survey technician / CAD
  - GIS / field data collection
  - Pipeline as-built / integrity
  - Construction / engineering
  - Agriculture / precision ag
  - Student / educator
  - Other
- **Main receiver:** optional select with these options:
  - Trimble
  - Leica
  - Topcon / Sokkia
  - Emlid Reach
  - u-blox (ArduSimple, SparkFun)
  - Unicore (UM980/UM982)
  - Septentrio
  - NovAtel / Tersus / ComNav
  - Hemisphere / Geode / SXblue
  - CHCNAV / South / Stonex
  - JAVAD
  - Other or none yet
- **Opt-in checkbox:** **unticked by default**, labelled "Email me release notes and updates, about once a month. Unsubscribe anytime." (`updates_opt_in=yes`).
- **Honeypot:** a hidden text field `company_website`, off-screen, `tabindex=-1`, `autocomplete=off`. If it's filled, drop the submission silently.
- **Fine print under the button:** "Free forever under GPL-3.0. By signing up you agree to the Terms of Use and Privacy Policy. We never sell your details." Link both.
- **Button:** "Get the download".

**Submission:**
- Validate in the browser first.
- POST `application/x-www-form-urlencoded` to `[APPS_SCRIPT_URL]` with `mode: "no-cors"` (Apps Script answers through a redirect the page can't read).
- Fields sent: `name`, `email`, `role`, `receiver`, `updates_opt_in`, `submitted_at` (ISO time), `page` (URL without hash).
- Keep the endpoint URL in one clearly marked setting.

**After submit:** replace the form with a success panel. Show the download either way; never hold it hostage to the mailing list. The panel contains:
- "You're on the list";
- **Download for Android** linking to `https://github.com/bcary1981/opensurvey-collector/releases/latest`;
- **Source code** linking to `https://github.com/bcary1981/opensurvey-collector`;
- three install steps: open the .apk, allow installs from the browser, then open the Receiver tab and connect;
- a link to `/get-started/`.

If the network request throws, still show the download, plus a small note: "We couldn't record your sign-up just now, so you may not get update emails."

**Backend: a Google Sheet through Apps Script.** Put this in the repo as `website/forms/signups-sheet.gs`, with a README of the owner's steps:
1. Create a Sheet called "OpenSurvey sign-ups".
2. Open Extensions → Apps Script and paste the script.
3. Deploy → New deployment → Web app, Execute as **Me**, access **Anyone**.
4. Copy the `/exec` URL.

```javascript
const SHEET_NAME = "Sign-ups";
const FIELDS = ["submitted_at", "name", "email", "role", "receiver", "updates_opt_in", "page"];
function doPost(e) {
  const p = (e && e.parameter) || {};
  if (p.company_website) return ok_();
  const email = String(p.email || "").trim();
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email) || email.length > 120) return ok_();
  const lock = LockService.getScriptLock();
  lock.waitLock(10000);
  try {
    const sheet = sheet_();
    const row = FIELDS.map((f) => clean_(f === "submitted_at" ? (p[f] || new Date().toISOString()) : p[f]));
    row.push(new Date());
    sheet.appendRow(row);
  } finally { lock.releaseLock(); }
  return ok_();
}
function sheet_() {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  let sheet = book.getSheetByName(SHEET_NAME);
  if (!sheet) { sheet = book.insertSheet(SHEET_NAME); sheet.appendRow(FIELDS.concat(["received"])); sheet.setFrozenRows(1); }
  return sheet;
}
function clean_(v) { const s = String(v == null ? "" : v).slice(0, 200); return /^[=+\-@]/.test(s) ? "'" + s : s; }
function ok_() { return ContentService.createTextOutput(JSON.stringify({ ok: true })).setMimeType(ContentService.MimeType.JSON); }
```

`clean_` stops spreadsheet formula injection. Keep it.

---

## 6. Brand and design direction

**Logo:**
- An "OPEN SURVEY" wordmark: "OPEN" in near-black `#14202B`, "SURVEY" in survey blue `#0B5FC5`, in squared, wide letterforms.
- Files: `logo-light.png` and `logo-dark.png`, both transparent; in the dark version "OPEN" is near-white `#ECF1F6` and "SURVEY" is `#58A0FF`.
- Show the right version for each theme, at about 22 px tall in the header.
- Do not redraw or restyle the logo.

**Palette:**
- paper `#F3F5F8`, surface `#FFFFFF`, ink `#14202B`, muted `#536171`, line `#D6DDE6`;
- survey blue `#0B5FC5`;
- one flagging-tape orange accent `#E8590C`, used sparingly (the PUP row, the stake dot);
- semantic green `#1D8A3C` for RTK fixed only;
- a full dark theme through `prefers-color-scheme`, with the blue lightened to about `#5AA2FF` for contrast.

**Type:**
- a squared technical display face (Saira or similar) for headings;
- a clean humanist sans (Barlow or similar) for body text;
- a monospace (IBM Plex Mono or similar) for coordinates, labels and data, with tabular numerals.
- Avoid Inter and Space Grotesk.

**Motif:**
- faint topographic contour lines behind the hero, drawn with a lightweight canvas or a generated SVG;
- coordinates set like a field book.
- No stock photos of people, no emoji, no gradient blobs. One tasteful hero moment, quiet everywhere else.

**Layout:**
- mobile first; works at 360 px wide with no horizontal scroll;
- wide tables scroll inside their own container;
- the hero is two columns on desktop (copy and form; device mock) and stacks on mobile with the form first.

**Copy rules:**
- plain American English ("license", "center");
- active voice; short sentences; specific over clever;
- no fake urgency, no superlatives you can't prove, no testimonials or ratings;
- never say or imply affiliation with Trimble or any other maker.

---

## 7. Hosting, repository and deployment

**Hosting:** GitHub Pages from the repository `bcary1981/opensurvey-collector`, deployed by GitHub Actions, on the custom domain `[DOMAIN]`.

**Source layout in the repository:**
- page sources and assets live in `website/`;
- the build output goes to `website/public/`, which is git-ignored;
- the build is reproducible with one command and no network access, e.g. `python3 website/build.py --site https://[DOMAIN]/`. Python standard library only, or an equivalent zero-dependency static build.

**Workflow `.github/workflows/website.yml`:**
- **Triggers:** pushes to `main` that touch `website/**`, plus `workflow_dispatch`.
- **Permissions:** `contents: read`, `pages: write`, `id-token: write`.
- **Build job:**
  1. check out the repo;
  2. build with `--site ${{ vars.SITE_URL }}`;
  3. check that every local `href`/`src` resolves, failing the job on a broken link;
  4. validate the JSON-LD parses;
  5. run `actions/upload-pages-artifact` on `website/public`.
- **Deploy job:** `actions/deploy-pages`, in environment `github-pages`, skipped while the repository is private.

**Repository hygiene:**
- every new file carries `SPDX-FileCopyrightText: 2026 Brandon Cary` and `SPDX-License-Identifier: GPL-3.0-or-later`, or is covered by `REUSE.toml` (the existing CI runs the REUSE check);
- the website must not pull in any dependency licensed outside Apache-2.0, MIT, BSD or OFL (for fonts);
- never commit secrets, signing keys, customer files or any vendor's files (including any Trimble FXL).

**Download (APK release).** The site's download button points to the latest GitHub release.

Add `.github/workflows/release.yml`:
- it runs on tags `v*` (e.g. `v0.1.0`);
- it builds `:app:assembleRelease`;
- it signs the APK with a keystore decoded from repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`;
- it creates the GitHub release with `opensurvey-collector-<version>.apk` and its SHA-256 checksum attached;
- it marks the release "pre-release / early access".

The app has no release signing config yet. Add one in `app/build.gradle.kts` that reads those four values from environment variables, so debug builds and the existing CI stay unchanged. Then confirm the existing CI workflow still passes (tests, license gate, lint, debug APK).

**[OWNER]** creates the keystore and adds the secrets. Never print or commit them. The website and Get started page should show the checksum, or link to it.

---

## 8. Launch runbook

**Owner steps (one time, about 20 minutes).** **[OWNER]** does these; you give them exact values and verify each:
1. **Buy the domain** at any registrar (Cloudflare Registrar or Porkbun sell at cost), and tell you the domain.
2. **Make the repository public:** Settings → General → Change visibility. The history has already been checked for secrets and customer files.
3. **Turn on Pages:** Settings → Pages → Source: **GitHub Actions**. Set Custom domain to `[DOMAIN]`. Tick **Enforce HTTPS** once the certificate is issued.
4. **Set the site address:** Settings → Secrets and variables → Actions → Variables → `SITE_URL` = `https://[DOMAIN]/`.
5. **Add DNS records at the registrar:**
   - `A` records for `@`: `185.199.108.153`, `185.199.109.153`, `185.199.110.153`, `185.199.111.153`
   - `AAAA` records for `@`: `2606:50c0:8000::153`, `2606:50c0:8001::153`, `2606:50c0:8002::153`, `2606:50c0:8003::153`
   - `CNAME` for `www` pointing to `bcary1981.github.io`
   - Optionally, verify the domain in GitHub (Settings → Pages → verified domains) to prevent takeover.
6. **Create the sign-up Sheet** and Apps Script web app (section 5), and send you the `/exec` URL.
7. **Create the APK signing keystore** and add the four secrets (section 7). Then push a tag `v0.1.0` to publish the first release.
8. **Google Search Console:**
   - add a **Domain** property for `[DOMAIN]`;
   - verify it with the DNS TXT record Google shows;
   - submit `https://[DOMAIN]/sitemap.xml`;
   - use URL Inspection → Request indexing for `/`, `/get-started/` and `/receivers/`.
9. **Bing Webmaster Tools:** import the site from Google Search Console.
10. **Repository About settings:** set Website = `https://[DOMAIN]/`; add topics `gnss`, `rtk`, `ntrip`, `surveying`, `land-surveying`, `gis`, `android`, `open-source`, `data-collector`, `pipeline`; link the site from the README.

**Your pre-launch checks.** Report each one as passed or failed:
- [ ] Every page in section 3 exists, with a unique title, description, canonical URL, OG tags and one H1.
- [ ] Every link resolves; the Download link goes to the latest release and the APK installs on an Android 8+ device.
- [ ] A test sign-up appears as a new row in the Sheet; the honeypot submission doesn't; the success panel shows the download.
- [ ] `https://[DOMAIN]/robots.txt` and `/sitemap.xml` load; `http://` and `www.` redirect to `https://[DOMAIN]/`; the old `github.io` address redirects too.
- [ ] Google's Rich Results Test passes for SoftwareApplication, FAQPage, HowTo and BreadcrumbList, with no errors.
- [ ] Lighthouse on mobile and desktop scores 95 or more in all four categories; LCP, CLS and INP are within budget.
- [ ] Light and dark themes are both readable; nothing overflows at 360 px; keyboard-only navigation works.
- [ ] The legal pages carry the right dates, the contact email and the facts in section 3.4.
- [ ] Nothing claims affiliation, ratings, reviews or features not listed in section 1.

**After launch:**
- Within 7 days, check Search Console coverage and fix any "Discovered – not indexed" pages.
- Suggest three launch posts the owner can make: r/Surveying, a land-surveying forum, and an open-source GIS community. Each should be honest, mention early access, and link the site, not just the APK.
- Report the first sign-up count from the Sheet.

---

## 9. What to hand back

1. The repository changes (pages, assets, build script, workflows, forms README), each committed with a clear message.
2. A short launch report: what's live, the results of the checks above (Lighthouse scores, Rich Results), and anything still waiting on the owner.
3. A one-paragraph guide for future edits: where each page's source lives, how to change the form endpoint or download link, and how a push to `main` deploys.
