# Contributing

Thanks for helping. Two rules protect the project and everyone who uses it.

## 1. Clean room: build from public knowledge only

This project competes with commercial collectors, so its code must be provably our own.

**Allowed**
- Public standards and specifications: NMEA 0183, RTCM 3, NTRIP, LandXML, DXF reference, NGS publications, published geodesy textbooks.
- Vendors' **public** documentation and help pages, to understand what a workflow does and how a format is laid out. Describe it in your own words.
- Sample files you created yourself or have the right to share, used to build and test importers.
- Open-source libraries under licenses approved in `THIRD_PARTY_NOTICES.md`.

**Not allowed**
- Code, binaries, decompiled or disassembled output, or extracted resources from any vendor's software.
- Material under NDA, vendor SDKs whose terms forbid this use, or anything from a current or former employer you don't have rights to.
- Copying vendor help text, screenshots, icons, stylesheets, templates or UI layouts.
- Vendor trademarks in the product name, app icon or store listing. Naming a product to describe compatibility ("imports FXL files") is fine.

If you're unsure whether something is clean, ask before you write the code.

## 2. Licensing

- New dependencies must use an approved license (Apache-2.0, MIT, BSD-2/3). The build fails otherwise.
- Anything else (MPL, LGPL, GPL, data licenses, custom terms) needs a project decision recorded in
  `THIRD_PARTY_NOTICES.md` before the change merges, including how its obligations are met.
- MIT and BSD licenses require their copyright notice to ship with the app. If a new library doesn't
  carry its LICENSE file inside its package, add the project's LICENSE as
  `app/src/main/assets/notices/licenses/<groupId>__<artifactId>.txt` (or `<groupId>.txt` for a whole
  group). `./gradlew :app:verifyThirdPartyNotices` (run by CI) fails until every such library is covered.
- Native libraries, data grids and fonts aren't seen by the build check: add them to
  `app/src/main/assets/notices/third_party_extra.txt` in the same change.

## Your contribution's license

Contributions are licensed under the license of the module they go into (inbound = outbound):
Apache-2.0 for `:core-nmea`, `:core-geodesy`, `:core-cogo`, `:core-codes`, `:core-survey`, `:core-io`, `:core-design`,
`:core-instruments`, `:core-pipeline`, `:platform-ntrip`, `:platform-opus` and `tools/`; GPL-3.0-or-later for everything else
(see `REUSE.toml`).
New source files start with the SPDX header used in that module, and `reuse lint` must pass.

## Sign-off

Sign every commit (`git commit -s`) to certify the [Developer Certificate of Origin](https://developercertificate.org/):
you wrote the change, or have the right to submit it under the project's license.

## Code

- `:core-*` modules never import Android.
- New behaviour comes with tests; core logic tests run on a plain JVM.
- Survey-critical changes (geodesy, measurement acceptance, storage) need a second reviewer.
