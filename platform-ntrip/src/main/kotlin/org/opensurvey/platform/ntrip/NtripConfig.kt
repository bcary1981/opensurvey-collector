// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

enum class NtripVersion { V1, V2 }

/**
 * One caster account + mountpoint. Saved per job or per equipment profile.
 *
 * Defaults suit most state DOT networks: NTRIP v2, GGA every 10 s, port 2101.
 * Use [NtripVersion.V1] for older casters and many single-base setups.
 */
data class NtripConfig(
    val host: String,
    val port: Int = 2101,
    val mountpoint: String,
    val username: String = "",
    val password: String = "",
    val useTls: Boolean = false,
    val version: NtripVersion = NtripVersion.V2,
    /** Send the rover's GGA to the caster. Required for VRS and nearest-base mountpoints. */
    val sendGga: Boolean = true,
    val ggaIntervalSeconds: Int = 10,
    /** Rewrite `$GNGGA` to `$GPGGA`; several older casters reject the GN talker. */
    val forceGpTalker: Boolean = true,
    val connectTimeoutMillis: Int = 10_000,
    /** Reconnect when no correction bytes arrive for this long. */
    val staleTimeoutMillis: Long = 30_000,
    val userAgent: String = "NTRIP OpenSurveyCollector/0.1",
) {
    init {
        require(host.isNotBlank()) { "Caster host is required" }
        require(port in 1..65535) { "Port must be 1-65535" }
        require(ggaIntervalSeconds >= 1) { "GGA interval must be at least 1 s" }
    }

    /** Never log the password. */
    override fun toString(): String =
        "NtripConfig(${if (useTls) "https" else "http"}://$host:$port/$mountpoint, user=$username, $version)"
}
