# Connecting receivers

OpenSurvey talks to a receiver through NMEA 0183 (positions and precision) and RTCM 3
(corrections it forwards from NTRIP). Any receiver that sends NMEA over one of the links below works.
For makers that publish a command set, the app can also switch on the NMEA it needs with one tap.

It never uses a maker's private protocol, SDK or licence key. Where a maker documents nothing, the app
shows where to turn NMEA on in the maker's own software.

## Links

| Link | Use it for | Notes |
| --- | --- | --- |
| **Bluetooth** (Classic SPP) | Most survey receivers: Trimble, Leica, Topcon, Sokkia, Emlid, CHC, South, Stonex, Septentrio, NovAtel, Hemisphere, Bad Elf, Garmin GLO, EOS Arrow | Pair in Android settings first. The app tries a secure connection first, then an insecure one, then RFCOMM channel 1 for receivers with broken service records. |
| **Bluetooth LE** | Low-cost RTK units and boards with a BLE serial service (ArduSimple and SparkFun BLE, many Unicore- and u-blox-based units) | Scans for 10 s. Uses the Nordic UART service, u-blox SPS, Microchip/ISSC transparent UART or HM-10 style FFE0; any other service with a notify and a write characteristic is used as a fallback. Asks for a 247-byte MTU, and splits RTCM into MTU-sized writes. |
| **USB** (OTG cable) | Receivers and boards on a cable: u-blox, Septentrio and Unicore native USB (CDC-ACM), plus FTDI, Silicon Labs CP210x, WCH CH34x and Prolific PL2303 adapters | Uses [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) (MIT). Android asks once per device. Adapters need the receiver's baud rate; native USB ignores it. |
| **Wi-Fi / TCP** | Receivers that serve NMEA on a TCP port: Emlid Reach (Position output → TCP server), Septentrio IP servers, NovAtel and Unicore Ethernet/Wi-Fi boards, serial-to-Wi-Fi bridges | Join the receiver's hotspot (Emlid Reach hotspot: 192.168.42.1) or the same network, then enter the host and the port you set on the receiver. |
| **Phone / vendor app location** | The phone's own GNSS, or receivers whose maker ships a mock-location app instead of an open protocol (Trimble Mobile Manager, Leica Zeno Connect, Emlid Flow) | Android doesn't pass on RTK status, so these fixes count as autonomous and **RTK measurement styles refuse them**. Corrections go through the maker's app. Good for GIS-grade work and for checking. |

The link stays open in a foreground service, with the screen off, and reconnects on its own after
a dropout, a restart or the app being killed.

## Recognising the receiver

While connected, the Receiver tab shows what the stream gives away and what it lacks:

- **Who made it.** It's recognised from things only that maker sends:
  - u-blox: UBX frames, `$PUBX`, its `$GxTXT` banner
  - Septentrio: SBF blocks, `$R:` replies, the `COM1>` / `BT01>` prompt
  - NovAtel: `#…A` ASCII logs, `<OK` replies, binary sync `AA 44 12`
  - Unicore: its own log names, `$command,…,response` replies, binary sync `AA 44 B5`
  - Hemisphere: `$PSAT`
  - Topcon and JAVAD: `$PTPS`, `$PJPS`
  - Trimble: `$PTNL`
  - Leica: `$PLEI`
  - Spectra/Ashtech: `$PASH`
  - Emlid: `$PEMLID`

  The Bluetooth name also suggests a make before connecting.
- **Sentence counts and the position rate.**
- **What's missing, in words.**
  - No GGA means no positions.
  - No GST means precision is unknown, so styles that check σ won't accept shots.
  - No RMC/ZDA means no date.
  - No GSA means no PDOP.

## One-tap NMEA setup

**Receiver → Set up NMEA output** sends the maker's documented commands to *the port the app is
connected on*:

- GGA, GST and RMC at 1, 2, 5 or 10 Hz;
- GSA, GSV and ZDA at 1 Hz.

You can also choose to save the setup in the receiver. **Send a command** is a small terminal for anything else, and the replies are shown underneath.

| Command set | Receivers | What the app sends | Saved with |
| --- | --- | --- | --- |
| u-blox UBX | ArduSimple simpleRTK, SparkFun RTK (Facet, Express, Surveyor, Postcard), Drotek, other ZED-F9P/F9R/X20 units | UBX-CFG-VALSET: NMEA out and RTCM 3 in on UART1, UART2 and USB, the six messages on each, high-precision NMEA, measurement rate. Legacy UBX-CFG-RATE / CFG-MSG are sent too, for M8-generation receivers. | VALSET into RAM + BBR + flash, then UBX-CFG-CFG |
| Septentrio | Altus NR3, AsteRx, mosaic-X5 boards, Carlson BRx7 | Wakes the command line (`SSSSSSSSSS`), reads the port name from the prompt, then `sdio, <port>, auto, +NMEA` and `sno, Stream9/10, <port>, …` | `eccf, Current, Boot` |
| Unicore | UM980/UM982 receivers: SparkFun RTK Torch, ArduSimple UM980, many low-cost RTK units | `gngga 0.2`, `gpgst 0.2`, `gnrmc 0.2`, `gngsa 1`, `gngsv 1`, `gpzda 1` (no port means the current port; the number is the period in seconds) | `saveconfig` |
| NovAtel-style | NovAtel OEM6/OEM7/SMART7, Tersus, ComNav/SinoGNSS | `LOG GPGGA ONTIME 0.2`, … | `SAVECONFIG` |
| Hemisphere | Hemisphere, Juniper Geode, Geneq SXblue | `$JASC,GPGGA,5`, … (rate in Hz, current port) | `$JSAVE` |
| Topcon GRIL / JAVAD GREIS | Topcon HiPer, GR-5, Sokkia GRX/GCX, JAVAD TRIUMPH | `em,/cur/term,/msg/nmea/{GGA,GST,RMC}:0.2` and `{GSA,GSV,ZDA}:1` (`/cur/term` is the current port) | Until power-off (use the receiver's own software to make it permanent) |

## Makes without a public command set

These work, but NMEA is switched on in the maker's software. The app shows these steps when you pick the make.

- **Trimble** (R2, R8s, R10, R12, R12i, R580, R750, Catalyst): switch on GGA, GST, GSA, GSV and RMC for the Bluetooth port in the receiver's web page or Trimble software. Leave RTCM input on that port. For R1/R2/Catalyst you can instead use Trimble Mobile Manager's mock location, with **Phone / vendor app location**.
- **Leica** (GS18, GS16, GS07, GS05/06, Zeno): set NMEA Out to Bluetooth in Captivate. For Zeno Connect, use its mock location.
- **Emlid** (Reach RS3, RS2+, RS2, RX, RS+, M2): in Emlid Flow, go to **Position output**, choose Bluetooth (or TCP server), format NMEA. Reach RX sends NMEA over Bluetooth out of the box.
- **CHCNAV, South, Stonex, Hi-Target, Kolida, Spectra, Carlson, GeoMax, Satlab** and similar: enable NMEA output on Bluetooth in the maker's app. Many of these are built on Unicore or ComNav boards. Try **Detect automatically** first; if it recognises the board, the Unicore or NovAtel-style setup works.
- **Plain NMEA devices** (Bad Elf, Garmin GLO, EOS Arrow, Qstarz): they send NMEA as soon as they connect. For an EOS Arrow, enable GST in EOS Tools Pro.

## Sources

Command sets come from the makers' public documentation and open-source drivers:

- u-blox configuration keys: [SparkFun u-blox GNSS library key table](https://github.com/sparkfun/SparkFun_u-blox_GNSS_v3/blob/main/src/u-blox_config_keys.h) and the u-blox ZED-F9P interface description
- Septentrio command line: [Septentrio ROS driver](https://github.com/septentrio-gnss/septentrio_gnss_driver) and the mosaic/AsteRx reference guides
- Unicore UM980/UM982: [ArduSimple UM980 configuration guide](https://www.ardusimple.com/how-to-configure-unicore-um980-um981-um982/) and [Holybro UM982 documentation](https://docs.holybro.com/gps-and-rtk-system/unicore-um982-rtk-gps/um982-commands)
- NovAtel: OEM7 Commands and Logs Reference (`LOG`, `SAVECONFIG`)
- Hemisphere: [Juniper Geode command reference](https://junipersys.com/support/article/6614) (`$JASC`, `$JSAVE`)
- Topcon GRIL / JAVAD GREIS: [GREIS reference manual](https://manuals.plus/javad/greis-gnss-receiver-external-interface-specification-manual)
- Nordic UART service: [Nordic Semiconductor NUS documentation](https://docs.nordicsemi.com/bundle/ncs-latest/page/nrf/libraries/bluetooth/services/nus.html)
- USB serial: [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android) (MIT)

No vendor code, text or assets are used. Maker and product names identify compatible equipment only.
