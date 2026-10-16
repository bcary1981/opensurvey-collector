// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea.receivers

/**
 * The command language a receiver understands for turning on NMEA output. Only languages with
 * public documentation are spoken; for the rest the app shows where to switch NMEA on.
 */
public enum class CommandSet(public val label: String) {
    /** No public command set: NMEA is set up in the maker's software or web page. */
    NONE("Set up in the receiver's own software"),
    /** u-blox UBX binary (M8, F9, X20): UBX-CFG-VALSET plus the legacy CFG-MSG / CFG-RATE. */
    UBX("u-blox UBX"),
    /** Septentrio ASCII (sno, sdio, eccf). */
    SEPTENTRIO("Septentrio commands"),
    /** Unicore N4 ASCII (gngga 1, saveconfig). */
    UNICORE("Unicore commands"),
    /** NovAtel OEM ASCII (LOG GPGGA ONTIME 1, SAVECONFIG); also Tersus and ComNav/SinoGNSS. */
    NOVATEL("NovAtel-style LOG commands"),
    /** Hemisphere ($JASC, $JSAVE); also Juniper Geode and Geneq SXblue. */
    HEMISPHERE("Hemisphere \$J commands"),
    /** Topcon GRIL / JAVAD GREIS (em,/cur/term,...); also Sokkia GNSS receivers. */
    GREIS("Topcon GRIL / JAVAD GREIS"),
}

/**
 * A receiver maker or family as crews know it, with how to get NMEA out of it over the link
 * the app uses. [nameHints] match Bluetooth device names (case-insensitive substrings).
 */
public data class ReceiverMake(
    public val id: String,
    public val label: String,
    public val commands: CommandSet,
    public val links: String,
    /** What to do on the receiver so it sends NMEA (GGA, GST, GSA, GSV, RMC) to the app. */
    public val setup: String,
    public val nameHints: List<String> = emptyList(),
)

public object ReceiverMakes {
    public val ALL: List<ReceiverMake> = listOf(
        ReceiverMake(
            "auto", "Detect automatically", CommandSet.NONE, "Any",
            "Connect, then the app recognises the receiver from what it sends and offers the right setup.",
        ),
        ReceiverMake(
            "trimble", "Trimble (R2, R8s, R10, R12, R12i, R580, R750, Catalyst)", CommandSet.NONE, "Bluetooth, Wi-Fi (TCP), phone location (Trimble Mobile Manager)",
            "Trimble receivers send NMEA only once it is switched on for the port. In the receiver web page " +
                "(or Trimble software) open I/O Configuration, choose the Bluetooth port and enable GGA, GST, GSA, GSV and RMC " +
                "at 1–10 Hz; leave RTCM input on that port. R1/R2/Catalyst: run Trimble Mobile Manager, turn on " +
                "\"Mock location\" (or its NMEA output) and connect with \"Phone or vendor app location\".",
            listOf("trimble", "r10", "r12", "r8s", "r780", "r750", "r580", "r2 ", "catalyst", "da2"),
        ),
        ReceiverMake(
            "leica", "Leica (GS18, GS16, GS07, GS05/06, Zeno)", CommandSet.NONE, "Bluetooth, phone location (Zeno Connect)",
            "In Captivate: Settings → Connections → All other connections → NMEA Out: device Bluetooth, " +
                "messages GGA, GST, GSA, GSV, RMC, rate 1–20 Hz, then connect here. Corrections can come from this app's NTRIP. " +
                "Zeno/GG04/GS07 with Zeno Connect: enable mock location and use \"Phone or vendor app location\".",
            listOf("leica", "gs18", "gs16", "gs07", "gs05", "gs06", "gg04", "zeno"),
        ),
        ReceiverMake(
            "topcon", "Topcon / Sokkia (HiPer VR, HiPer SR, HiPer HR, GR-5, GRX3, GCX3)", CommandSet.GREIS, "Bluetooth, USB",
            "Topcon and Sokkia receivers speak GRIL: the app switches NMEA on for the Bluetooth port itself " +
                "(\"Set up NMEA output\"). The setting lasts until the receiver is switched off.",
            listOf("topcon", "hiper", "gr-5", "gr5", "sokkia", "grx", "gcx", "hpr", "net-g"),
        ),
        ReceiverMake(
            "javad", "JAVAD (TRIUMPH-LS, TRIUMPH-2, T-3)", CommandSet.GREIS, "Bluetooth, USB, Wi-Fi",
            "JAVAD receivers speak GREIS: the app switches NMEA on for the current port.",
            listOf("javad", "triumph"),
        ),
        ReceiverMake(
            "emlid", "Emlid (Reach RS3, RS2+, RS2, RX, RS+, M2)", CommandSet.NONE, "Bluetooth, Wi-Fi (TCP)",
            "In Emlid Flow: Settings → Position output → Output 1: Bluetooth, format NMEA (or TCP server " +
                "for Wi-Fi); Correction input: Bluetooth (or from this app's NTRIP over the same link). Reach RX works " +
                "with NMEA over Bluetooth out of the box.",
            listOf("reach", "emlid"),
        ),
        ReceiverMake(
            "ublox", "u-blox based (ArduSimple simpleRTK, SparkFun RTK, Drotek, Navspark, others)", CommandSet.UBX, "Bluetooth, BLE, USB",
            "The app sets NMEA on (GGA, GST, GSA, GSV, RMC, ZDA, high-precision NMEA) and RTCM in on UART1, UART2 and USB with u-blox's public UBX commands.",
            listOf("simplertk", "ardusimple", "sparkfun", "rtk express", "rtk facet", "rtk surveyor", "rtk postcard", "drotek", "f9p", "zed-", "ublox", "u-blox"),
        ),
        ReceiverMake(
            "unicore", "Unicore based (UM980/UM982: SparkFun RTK Torch, ArduSimple UM980, many low-cost receivers)", CommandSet.UNICORE, "Bluetooth, BLE, USB",
            "The app sends Unicore's public commands (gngga, gpgst, gnrmc…) to the port it's connected on.",
            listOf("torch", "um980", "um982", "um981", "unicore"),
        ),
        ReceiverMake(
            "septentrio", "Septentrio (Altus NR3, AsteRx, mosaic-X5 boards, Carlson BRx7)", CommandSet.SEPTENTRIO, "Bluetooth, USB, Wi-Fi (TCP)",
            "The app asks the receiver which port it is on and starts an NMEA stream there with Septentrio's public commands.",
            listOf("septentrio", "altus", "asterx", "mosaic", "nr3", "brx7"),
        ),
        ReceiverMake(
            "novatel", "NovAtel and compatibles (SMART7, Tersus Oscar/David, ComNav/SinoGNSS T300)", CommandSet.NOVATEL, "Bluetooth, USB, TCP",
            "The app sends LOG GPGGA ONTIME … to the port it's connected on.",
            listOf("novatel", "smart7", "smart6", "tersus", "oscar", "david", "comnav", "sinognss", "t300", "t30"),
        ),
        ReceiverMake(
            "hemisphere", "Hemisphere and compatibles (S631, Vector, Juniper Geode, Geneq SXblue)", CommandSet.HEMISPHERE, "Bluetooth, USB",
            "The app sends \$JASC commands for the port it's connected on.",
            listOf("hemisphere", "s631", "s321", "vector", "geode", "sxblue", "atlas"),
        ),
        ReceiverMake(
            "chc", "CHCNAV, South, Stonex, Hi-Target, Kolida, Spectra, Carlson, Geomax, Satlab, others", CommandSet.NONE, "Bluetooth",
            "In the maker's app (LandStar, SurvStar, Cube-a, Hi-Survey, Spectra Origin…) set the data link to Bluetooth and " +
                "enable NMEA output (GGA, GST, GSA, GSV, RMC). Many of these are built on Unicore or ComNav boards: try " +
                "\"Detect automatically\" first, then the Unicore or NovAtel-style setup.",
            listOf("chc", "i50", "i73", "i83", "i89", "i93", "south", "galaxy", "stonex", "s900", "s990", "hi-target", "hitarget", "v30", "v90", "kolida", "spectra", "sp60", "sp80", "sp85", "sp90", "geomax", "zenith", "satlab", "carlson", "brx"),
        ),
        ReceiverMake(
            "nmea", "NMEA receivers (Bad Elf, Garmin GLO, EOS Arrow, Juniper, Qstarz, others)", CommandSet.NONE, "Bluetooth, BLE, USB",
            "These send NMEA as soon as they connect. EOS Arrow: enable GST in EOS Tools Pro for precision values.",
            listOf("bad elf", "badelf", "garmin", "glo", "arrow", "eos", "qstarz", "dual xgps", "xgps", "holux"),
        ),
    )

    public fun byId(id: String): ReceiverMake = ALL.firstOrNull { it.id == id } ?: ALL[0]

    /** The make a Bluetooth name suggests, or null. */
    public fun fromName(name: String?): ReceiverMake? {
        val n = name?.lowercase() ?: return null
        return ALL.drop(1).firstOrNull { m -> m.nameHints.any { it in n } }
    }

    /** The make that speaks a detected command set. */
    public fun forCommands(c: CommandSet): ReceiverMake? = ALL.firstOrNull { it.commands == c && it.id != "auto" }
}
