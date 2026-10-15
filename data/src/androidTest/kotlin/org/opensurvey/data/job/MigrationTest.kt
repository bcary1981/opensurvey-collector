// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A job file written by v1 of the app opens in the current version with every shot intact. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val name = "migration-test.job"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        JobDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test fun v1ToV3KeepsShotsAndMarksThemNormal() {
        helper.createDatabase(name, 1).use { db ->
            db.execSQL(
                """INSERT INTO observation (id, pointName, storedAtMillis, startMillis, endMillis, code, attributesJson,
                    latitude, longitude, antennaEllipsoidHeight, groundEllipsoidHeight, horizontalSigma, verticalSigma,
                    horizontalScatterRms, verticalScatterRms, maxHorizontalDeviation, maxVerticalDeviation, pdopMax,
                    satellitesMin, worstFix, correctionAgeMax, baseStationId, restarts, rejectedEpochs, epochCount,
                    antennaHeightToArp, phaseCenterOffset, antennaModel, styleName, styleJson)
                   VALUES ('o1', '100', 1, 1, 2, 'EP', '{}', 39.7, -104.9, 1609.3, 1607.3, 0.01, 0.02,
                    0, 0, 0, 0, 1.4, 18, 4, 1.0, '0001', 0, 0, 3, 2.0, 0.0, '', 'Topo', '{}')""",
            )
            db.execSQL("INSERT INTO point (name, currentObservationId, deleted, source, createdAtMillis, updatedAtMillis) VALUES ('100', 'o1', 0, 'GNSS', 1, 1)")
        }
        helper.runMigrationsAndValidate(name, 3, true).use { db ->
            db.query("SELECT role, groundEllipsoidHeight FROM observation WHERE id = 'o1'").use { c ->
                c.moveToFirst()
                assertEquals("NORMAL", c.getString(0))
                assertEquals(1607.3, c.getDouble(1), 1e-9)
            }
            db.query("SELECT COUNT(*) FROM keyed_point").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
            db.query("SELECT codeOverride FROM point WHERE name = '100'").use { c -> c.moveToFirst(); assertEquals(true, c.isNull(0)) }
        }
    }
}
