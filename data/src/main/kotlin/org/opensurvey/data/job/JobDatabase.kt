// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/** One job = one SQLite file. Copy it, email it, open it in any SQLite tool. */
@Database(
    entities = [
        JobMetaEntity::class,
        ObservationEntity::class,
        EpochEntity::class,
        PointEntity::class,
        PointHistoryEntity::class,
        SettingEntity::class,
        KeyedEntity::class,
        KeyedPointEntity::class,
    ],
    version = 3,
    exportSchema = true,
    autoMigrations = [
        // v2: keyed/computed points and check shots. Adds two tables and observation.role
        // (existing shots become NORMAL). Nothing is dropped or rewritten.
        AutoMigration(from = 1, to = 2),
        // v3: field corrections on point (code, attributes, antenna height), nullable columns.
        AutoMigration(from = 2, to = 3),
    ],
)
abstract class JobDatabase : RoomDatabase() {
    abstract fun dao(): JobDao

    companion object {
        fun open(context: Context, file: File): JobDatabase =
            Room.databaseBuilder(context.applicationContext, JobDatabase::class.java, file.absolutePath)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*MIGRATIONS)
                .addCallback(DurabilityCallback)
                .build()

        /**
         * Every schema change gets a migration (here, or an AutoMigration above for purely
         * additive changes) and a test against the exported schemas in data/schemas.
         * Destructive migration is never enabled: a job file holds field data that can't be
         * re-measured.
         */
        val MIGRATIONS: Array<Migration> = emptyArray()
    }
}

/**
 * Durability settings applied on every open:
 * - synchronous=FULL: a committed transaction survives power loss / battery death, not just
 *   an app crash. Costs a few ms per shot, which is nothing next to a lost point.
 * - foreign_keys=ON: epochs can never exist without their observation.
 */
internal object DurabilityCallback : RoomDatabase.Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
        db.query("PRAGMA synchronous = FULL").close()
        db.query("PRAGMA foreign_keys = ON").close()
    }
}
