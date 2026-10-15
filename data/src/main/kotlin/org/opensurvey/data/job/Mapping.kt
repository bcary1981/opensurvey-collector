// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import org.json.JSONObject
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.survey.AntennaSetup
import org.opensurvey.core.survey.KeyedCoordinate
import org.opensurvey.core.survey.ObservationRole
import org.opensurvey.core.survey.StoredKeyed
import org.opensurvey.core.survey.MeasureRequest
import org.opensurvey.core.survey.MeasuredPoint
import org.opensurvey.core.survey.ObservedEpoch
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.SurveyPoint
import org.opensurvey.core.survey.SurveyStyle
import java.time.Instant

internal fun Map<String, String>.toJson(): String = JSONObject(this as Map<*, *>).toString()

internal fun String.toAttributes(): Map<String, String> {
    if (isBlank()) return emptyMap()
    val o = JSONObject(this)
    return o.keys().asSequence().associateWith { o.optString(it) }
}

internal fun SurveyStyle.toJson(): String = JSONObject().apply {
    put("name", name)
    put("epochs", epochs)
    put("allowedFixes", allowedFixes.joinToString(",") { it.code.toString() })
    put("maxHorizontalSigma", maxHorizontalSigma ?: JSONObject.NULL)
    put("maxVerticalSigma", maxVerticalSigma ?: JSONObject.NULL)
    put("maxPdop", maxPdop ?: JSONObject.NULL)
    put("maxCorrectionAgeSeconds", maxCorrectionAgeSeconds ?: JSONObject.NULL)
    put("minSatellites", minSatellites ?: JSONObject.NULL)
    put("requirePrecision", requirePrecision)
    put("restartOnFixLoss", restartOnFixLoss)
    put("maxHorizontalSpreadMeters", maxHorizontalSpreadMeters ?: JSONObject.NULL)
    put("maxVerticalSpreadMeters", maxVerticalSpreadMeters ?: JSONObject.NULL)
    put("maxConsecutiveRejections", maxConsecutiveRejections)
}.toString()

internal fun String.toStyle(): SurveyStyle {
    val o = JSONObject(this)
    fun dbl(k: String) = if (o.isNull(k)) null else o.getDouble(k)
    return SurveyStyle(
        name = o.getString("name"),
        epochs = o.getInt("epochs"),
        allowedFixes = o.getString("allowedFixes").split(',').mapNotNull { it.toIntOrNull() }
            .map { FixQuality.of(it) }.toSet().ifEmpty { setOf(FixQuality.RTK_FIXED) },
        maxHorizontalSigma = dbl("maxHorizontalSigma"),
        maxVerticalSigma = dbl("maxVerticalSigma"),
        maxPdop = dbl("maxPdop"),
        maxCorrectionAgeSeconds = dbl("maxCorrectionAgeSeconds"),
        minSatellites = if (o.isNull("minSatellites")) null else o.getInt("minSatellites"),
        requirePrecision = o.getBoolean("requirePrecision"),
        restartOnFixLoss = o.getBoolean("restartOnFixLoss"),
        maxHorizontalSpreadMeters = dbl("maxHorizontalSpreadMeters"),
        maxVerticalSpreadMeters = dbl("maxVerticalSpreadMeters"),
        maxConsecutiveRejections = o.getInt("maxConsecutiveRejections"),
    )
}

internal fun MeasuredPoint.toEntity(id: String, storedAt: Long, role: ObservationRole = ObservationRole.NORMAL): ObservationEntity = ObservationEntity(
    role = role.name,
    id = id,
    pointName = request.pointName.trim(),
    storedAtMillis = storedAt,
    startMillis = startTime.toEpochMilli(),
    endMillis = endTime.toEpochMilli(),
    code = request.code,
    attributesJson = request.attributes.toJson(),
    latitude = latitude,
    longitude = longitude,
    antennaEllipsoidHeight = antennaEllipsoidHeight,
    groundEllipsoidHeight = groundEllipsoidHeight,
    horizontalSigma = horizontalSigma,
    verticalSigma = verticalSigma,
    horizontalScatterRms = horizontalScatterRms,
    verticalScatterRms = verticalScatterRms,
    maxHorizontalDeviation = maxHorizontalDeviation,
    maxVerticalDeviation = maxVerticalDeviation,
    pdopMax = pdopMax,
    satellitesMin = satellitesMin,
    worstFix = worstFix.code,
    correctionAgeMax = correctionAgeMax,
    baseStationId = baseStationId,
    restarts = restarts,
    rejectedEpochs = rejectedEpochs,
    epochCount = epochs.size,
    antennaHeightToArp = request.antenna.heightToArpMeters,
    phaseCenterOffset = request.antenna.phaseCenterOffsetMeters,
    antennaModel = request.antenna.antennaModel,
    styleName = request.style.name,
    styleJson = request.style.toJson(),
)

internal fun ObservedEpoch.toEntity(observationId: String, idx: Int) = EpochEntity(
    observationId = observationId,
    idx = idx,
    timeMillis = time.toEpochMilli(),
    latitude = latitude,
    longitude = longitude,
    ellipsoidHeight = ellipsoidHeight,
    horizontalSigma = horizontalSigma,
    verticalSigma = verticalSigma,
    pdop = pdop,
    satellites = satellites,
    fix = fix.code,
    correctionAge = correctionAgeSeconds,
)

internal fun EpochEntity.toDomain() = ObservedEpoch(
    time = Instant.ofEpochMilli(timeMillis),
    latitude = latitude,
    longitude = longitude,
    ellipsoidHeight = ellipsoidHeight,
    horizontalSigma = horizontalSigma,
    verticalSigma = verticalSigma,
    pdop = pdop,
    satellites = satellites,
    fix = FixQuality.of(fix),
    correctionAgeSeconds = correctionAge,
)

internal fun ObservationEntity.toDomain(epochs: List<ObservedEpoch>) = MeasuredPoint(
    request = MeasureRequest(
        pointName = pointName,
        code = code,
        attributes = attributesJson.toAttributes(),
        antenna = AntennaSetup(antennaHeightToArp, phaseCenterOffset, antennaModel),
        style = styleJson.toStyle(),
    ),
    epochs = epochs,
    latitude = latitude,
    longitude = longitude,
    antennaEllipsoidHeight = antennaEllipsoidHeight,
    groundEllipsoidHeight = groundEllipsoidHeight,
    horizontalSigma = horizontalSigma,
    verticalSigma = verticalSigma,
    horizontalScatterRms = horizontalScatterRms,
    verticalScatterRms = verticalScatterRms,
    maxHorizontalDeviation = maxHorizontalDeviation,
    maxVerticalDeviation = maxVerticalDeviation,
    pdopMax = pdopMax,
    satellitesMin = satellitesMin,
    worstFix = FixQuality.of(worstFix),
    correctionAgeMax = correctionAgeMax,
    baseStationId = baseStationId,
    restarts = restarts,
    rejectedEpochs = rejectedEpochs,
)

internal fun PointRow.toDomain() = SurveyPoint(
    name = name,
    code = code,
    attributes = attributesJson.toAttributes(),
    latitude = latitude,
    longitude = longitude,
    ellipsoidHeight = ellipsoidHeight,
    horizontalSigma = horizontalSigma,
    verticalSigma = verticalSigma,
    observationCount = observationCount,
    lastObservedAt = Instant.ofEpochMilli(storedAtMillis),
    source = runCatching { PointSource.valueOf(source) }.getOrDefault(PointSource.GNSS),
    antennaHeightMeters = antennaHeight,
)

internal fun ObservationEntity.roleOf(): ObservationRole =
    runCatching { ObservationRole.valueOf(role) }.getOrDefault(ObservationRole.NORMAL)

internal fun KeyedCoordinate.toEntity(id: String, storedAt: Long) = KeyedEntity(
    id = id,
    pointName = name.trim(),
    storedAtMillis = storedAt,
    northing = northing,
    easting = easting,
    elevation = elevation,
    coordinateSystem = coordinateSystem,
    code = code,
    attributesJson = attributes.toJson(),
    source = source.name,
    note = note,
    latitude = latitude,
    longitude = longitude,
    ellipsoidHeight = ellipsoidHeight,
)

internal fun KeyedEntity.toDomain() = StoredKeyed(
    id = id,
    storedAt = Instant.ofEpochMilli(storedAtMillis),
    value = KeyedCoordinate(
        name = pointName,
        northing = northing,
        easting = easting,
        elevation = elevation,
        coordinateSystem = coordinateSystem,
        code = code,
        attributes = attributesJson.toAttributes(),
        source = runCatching { PointSource.valueOf(source) }.getOrDefault(PointSource.KEYED)
            .let { if (it == PointSource.GNSS) PointSource.KEYED else it },
        note = note,
        latitude = latitude,
        longitude = longitude,
        ellipsoidHeight = ellipsoidHeight,
    ),
)
