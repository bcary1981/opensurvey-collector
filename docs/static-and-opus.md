# Survey styles, base stations, static data and OPUS

The **Base & OPUS** tab has four pages:

- **Survey styles:** say how you work.
- **Base:** set up your own base.
- **Static occupation:** time occupations on points.
- **Files & OPUS:** keep base and static data with the job and send it to NGS OPUS without leaving the app.

## Survey styles

A survey style combines the kind of survey, where corrections come from, the point acceptance rules, and any base, radio, logging and occupation settings. Built-in styles can't be changed; *Copy & edit* makes your own version.

| Built-in style | Type | Corrections | Notes |
| --- | --- | --- | --- |
| RTK network (VRS/NTRIP) | RTK | Internet: RTK network | VRS, MAC, FKP or nearest base send your position to the caster; a single-base stream doesn't. |
| RTK own base, radio | RTK | Radio | Base options and radio settings. |
| RTK own base, internet | RTK | Own base through a caster | Uses the Base station relay on the Receiver tab. |
| RTK & infill | RTK & infill | Radio | Raw data is logged, so points shot while RTK is down can be post-processed. |
| RTK & data logging | RTK & data logging | Internet: RTK network | Continuous raw logging for later checks. |
| FastStatic | FastStatic | None | Occupation times by satellite count: 20 min with 4, 15 with 5, 8 with 6 or more (editable). |
| PPK stop & go | PPK | None | One-minute occupations (editable). |
| Static base for OPUS | Static | None | 15 s logging, 10° mask, at least 2 hours. |

Each style lists what it still needs, such as "Set the radio frequency" or "Set the NGS antenna code".

### Radio settings

Radio settings are kept with the style and printed as a setup sheet on the Base page:
- protocol: TRIMTALK 450S, TRIMMARK 3, Transparent EOT/FST, Pacific Crest GMSK/4FSK/FST, SATEL 3AS/4FSK/8FSK, CHC, South, Hi-Target, LoRa, or other;
- frequency, channel spacing (12.5 or 25 kHz) and over-the-air link rate (4800, 9600 or 19200 bps);
- transmit power;
- forward error correction and scrambling;
- receiver-to-radio baud rate;
- station ID and FCC call sign.

The app checks the combination. For example, it flags a frequency outside the usual survey bands, 19200 bps on a 12.5 kHz channel with a protocol that can't carry it, or a missing call sign on licensed US UHF.

The app does not program radios: their configuration protocols aren't public. Set them with the radio's keypad or software, using the sheet.

## Your own base

On the **Base** page, enter the base antenna (NGS code) and the measured height, then send the setup to the connected receiver. Three makes are set up from the app, with commands from the makers' public documentation:

| Receiver | What the app sends |
| --- | --- |
| u-blox F9 / X20 (ArduSimple, SparkFun, Drotek…) | One UBX-CFG-VALSET. For a fixed base: `CFG-TMODE-MODE` = 2, lat/lon in 1e-7° plus the 1e-9° high-precision part, height in cm plus 0.1 mm. For survey-in: `SVIN_MIN_DUR` and `SVIN_ACC_LIMIT`. Also `CFG-MSGOUT-RTCM_3X` for 1005, MSM4 or MSM7 and 1230 on the chosen port. |
| Septentrio | `setAntennaOffset`, `setStaticPosGeodetic, Geodetic1, lat, lon, h`, `setPVTMode, Static, , Geodetic1` (or `auto`), `setRTCMv3Formatting, <id>`, `setRTCMv3Interval`, `setRTCMv3Output`, `setDataInOut, <port>, , +RTCMv3`, `eccf, Current, Boot` |
| Unicore UM980/UM982 | `MODE BASE <id> <X> <Y> <Z>` (ECEF, which leaves no doubt about the height) or `MODE BASE <id> TIME <s>`, `RTCMxxxx COMn <s>`, `SAVECONFIG` |

The coordinates sent are those of the antenna reference point (ARP): the mark plus the ARP height. For a known point, they come from the point in the job.

Other makes (Trimble, Leica, Topcon/Sokkia, NovAtel, Hemisphere, CHC, Emlid…) are set up in their own software, using the setup sheet.

For u-blox receivers, **Raw output** turns on UBX-RXM-RAWX and SFRBX. The app already keeps every byte the receiver sends, so those logs can become RINEX later.

## Static occupations

**Static occupation** times an occupation on a point.

- **While running:** it shows the minutes, the fewest satellites seen, and the time the style's rule needs.
- **When stopped:** it stores the point, start and stop times, satellites, antenna and ARP height in the job (`occupations.json`), so logged data can be matched to points when post-processing.

## Raw data and the job folder

Base and static files live with the job:

```
Android/data/<app>/files/gnss/<job>/raw/              RINEX, T02/T04, UBX logs
Android/data/<app>/files/gnss/<job>/occupations.json  timed occupations
Android/data/<app>/files/gnss/<job>/opus.json         every OPUS upload and its reply
Android/data/<app>/files/gnss/<job>/opus-reports/     solution reports read into the job
```

To bring in a file, copy it from the receiver to the phone (USB, the receiver's web page, a memory card) and use **Add a file**. A computer can also reach the folder over USB.

### Trimble T01/T02/T04 files

T0x files are Trimble's own format. The format isn't public, and OPUS accepts only RINEX. Trimble's online GNSS Processor converts them on Trimble's servers before passing them to OPUS.

OpenSurvey reads and writes only published formats, so it can't convert T0x files. When you pick one, the app explains the options:
- convert it with Trimble's free Convert to RINEX utility;
- use Trimble's online processor;
- or log or export RINEX from the receiver's web page, which many Trimble base receivers can do.

The RINEX file can then be sent from the app.

### u-blox raw logs to RINEX

**Convert receiver logs to RINEX** reads UBX-RXM-RAWX measurements from the logs the app kept and writes a RINEX 3.04 GPS observation file into the job's raw folder:
- **Observation codes:** C/L/D/S for L1 C/A and L2C;
- **Flags:** a loss-of-lock flag when lock time drops, and a half-cycle flag when the half-cycle isn't resolved;
- **Header:** antenna type and ARP height, plus the first and last epoch.

It is GPS only, because OPUS uses only GPS. The u-blox UBX format is published by u-blox.

## Sending to OPUS

**Files & OPUS → Send to OPUS** follows the same five steps as the OPUS upload page.

1. **File.** Choose a RINEX observation file: RINEX 2 or 3, plain, gzip, zip, `.Z` or Hatanaka. The app reads the header and counts the epochs.
2. **Antenna.** The NGS antenna code and the measured height:
   - the code comes from the file header; you can search NGS's calibration list after downloading it, or load an `.atx` file;
   - the height can be measured to the ARP, to a point with a known offset, or as a slant to the antenna edge. The app converts it to the vertical ARP height OPUS needs.
3. **Options.** The app picks OPUS-RS (15 minutes to 2 hours) or OPUS-Static (2 to 48 hours) from the file's length. You can also add an OPUS Projects ID.
4. **Email.** OPUS emails the solution. The address is remembered.
5. **Submit.** The app checks the file against OPUS's published rules before uploading:
   - 15 minutes to 48 hours of data, crossing UTC midnight at most once;
   - a 1, 2, 3, 5, 10, 15 or 30 s interval;
   - dual-frequency GPS carrier phase, plus P2 and L1 code for sessions under 2 hours;
   - a calibrated antenna and a sensible height.

   It then uploads and shows OPUS's reply word for word.

**How the upload works.** NGS publishes OPUS web services only for looking up shared solutions; there is no published submission API. The app posts to the same public upload form the OPUS web page uses: `Opusup.prl` for static and `Opus-rsup.prl` for rapid static. If NGS changes that form, the reply shown will say so, and the same file can always be uploaded at geodesy.noaa.gov/OPUS in a browser. Uploads are spaced at least 31 seconds apart, as NGS asks of automated uploaders.

### Using the solution

Paste the solution email into **OPUS solution**, or load it as a text file. The app:
- reads the NAD 83 and ITRF positions, the orthometric height and the run statistics;
- checks the usual quality guidelines: at least 90% of observations used, at least 50% of ambiguities fixed, RMS of 3 cm or less, and uncertainties of 5 cm or less;
- can store the position as a control point in the job, for example as the known point for your base.

Jobs that convert ITRF receiver positions use the ITRF column at the solution's epoch; other jobs use NAD 83.

## Sources

- [NGS OPUS: requirements and options](https://geodesy.noaa.gov/OPUS/about.jsp)
- [NGS OPUS web services (shared solution lookups)](https://geodesy.noaa.gov/web_services/opus-api.shtml)
- [iGage OPUS_Upload manual (upload form fields and pacing)](https://igage.com/out/OA_OU/OU/latest/OPUS_Upload_UM.pdf)
- [SparkFun u-blox GNSS library: configuration keys and survey-in/fixed-base units](https://github.com/sparkfun/SparkFun_u-blox_GNSS_v3)
- [Septentrio mosaic-X5 reference guide: static base, RTCM output, logging](https://www.ardusimple.com/wp-content/uploads/2024/10/mosaic-X5-Firmware-v4.14.10-Reference-Guide.pdf)
- [Unicore N4 commands manual: MODE BASE, RTCM output](https://docs.sparkfun.com/SparkFun_UM980_Triband_GNSS_RTK_Breakout/assets/component_documentation/Unicore_Reference_Commands_Manual_For_N4_High_Precision_Products_V2_EN_R1_1.pdf)
- [ArduSimple: configuring Unicore UM980 as a base](https://www.ardusimple.com/how-to-configure-unicore-um980-um981-um982/)
- [NGS antenna calibrations](https://geodesy.noaa.gov/ANTCAL/)
