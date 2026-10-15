// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss

import android.content.Context
import org.opensurvey.platform.ntrip.NtripConfig
import org.opensurvey.platform.ntrip.NtripVersion

/**
 * Saved caster settings, plus whether corrections should resume after a restart.
 *
 * Stored in app-private SharedPreferences (not readable by other apps, excluded from
 * backup by allowBackup=false). The password is encrypted with a key in the Android
 * Keystore ([SecretBox]); a plaintext password saved by an earlier version is encrypted the
 * first time it is read.
 */
class NtripSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ntrip", Context.MODE_PRIVATE)

    fun load(): NtripConfig? {
        val host = prefs.getString(HOST, null) ?: return null
        return runCatching {
            NtripConfig(
                host = host,
                port = prefs.getInt(PORT, 2101),
                mountpoint = prefs.getString(MOUNT, "").orEmpty(),
                username = prefs.getString(USER, "").orEmpty(),
                password = readPassword(),
                useTls = prefs.getBoolean(TLS, false),
                version = if (prefs.getString(VERSION, "V2") == "V1") NtripVersion.V1 else NtripVersion.V2,
                sendGga = prefs.getBoolean(SEND_GGA, true),
            )
        }.getOrNull()
    }

    fun save(config: NtripConfig) {
        prefs.edit()
            .putString(HOST, config.host)
            .putInt(PORT, config.port)
            .putString(MOUNT, config.mountpoint)
            .putString(USER, config.username)
            .putString(PASS, if (config.password.isEmpty()) "" else SecretBox.encrypt(config.password))
            .putBoolean(TLS, config.useTls)
            .putString(VERSION, config.version.name)
            .putBoolean(SEND_GGA, config.sendGga)
            .apply()
    }

    private fun readPassword(): String {
        val stored = prefs.getString(PASS, "").orEmpty()
        if (stored.isEmpty()) return ""
        if (SecretBox.isEncrypted(stored)) return SecretBox.decrypt(stored).orEmpty() // key lost: re-enter
        // Saved in plaintext by an earlier version: encrypt it now.
        prefs.edit().putString(PASS, SecretBox.encrypt(stored)).apply()
        return stored
    }

    var enabled: Boolean
        get() = prefs.getBoolean(ENABLED, false)
        set(value) = prefs.edit().putBoolean(ENABLED, value).apply()

    private companion object {
        const val HOST = "host"
        const val PORT = "port"
        const val MOUNT = "mount"
        const val USER = "user"
        const val PASS = "pass"
        const val TLS = "tls"
        const val VERSION = "version"
        const val SEND_GGA = "send_gga"
        const val ENABLED = "enabled"
    }
}
