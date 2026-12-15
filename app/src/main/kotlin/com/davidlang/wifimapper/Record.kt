package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject

data class Clocks(val utcMs: Long, val monoUs: Long, val gpsUtcOffsetS: Int? = null)

data class RunInfo(
    val sdk: Int? = null,
    val model: String? = null,
    val manufacturer: String? = null,
    val wifi: Boolean? = null,
    val wifi6ghz: Boolean? = null,
    val rtt: Boolean? = null,
    val uwb: Boolean? = null,
    val bleScan: Boolean? = null,
    val gnssMeasurements: Boolean? = null,
    val barometer: Boolean? = null,
    val stepCounter: Boolean? = null,
    val rotationVector: Boolean? = null,
    val arcore: String? = null,
    val locationServices: Boolean? = null,
    val deviceLabel: String? = null,
    val versionName: String? = null,
    val automaticTime: Boolean? = null,
    val scanTimeoutMs: Long? = null,
    val rttTimeoutMs: Long? = null,
    val pauseMs: Long? = null,
    val bleWindowMs: Long? = null,
    val bleExtended: Boolean? = null,
    val gpsOff: Boolean? = null,
    val arcoreOff: Boolean? = null,
    val stepsOff: Boolean? = null,
    val uwbRanging: Boolean? = null,
    val bleRecord: Boolean? = null,
    val bleAllow: List<String>? = null,
    val bleReason: String? = null,
    val stepDriftM: Double? = null,
    val moveNoticeM: Double? = null,
    val arcoreScaleMin: Double? = null,
    val arcoreScaleMax: Double? = null,
    val gpsPairFactor: Double? = null,
    val directionDisagreeDeg: Double? = null,
    val wifiIface: String? = null,
    val wifiMac: String? = null,
    val wifiMacSource: String? = null,
    val wifiMacFactory: String? = null,
    val wifiMacUnavailable: Boolean? = null,
    val dhcpHostname: String? = null,
    val dhcpHostnameUnavailable: Boolean? = null,
    val netHostname: String? = null,
    val scanThrottle: Boolean? = null,
    val scanThrottleToggle: Boolean? = null,
    val atApConfirm: Boolean? = null,
    val atApSsidFilter: Boolean? = null,
    val atApBands: String? = null,
    val rttAtApM: Double? = null,
    val atApMoveM: Double? = null,
    val lldpListen: Boolean? = null,
    val lldpTimeoutMs: Long? = null,
    val outlierSigma: Double? = null,
    val unknownZM: Double? = null,
    val venueMaxM: Double? = null,
    val rttMaxStddevM: Double? = null,
    val rttMinSuccesses: Int? = null,
    val rttMaxM: Double? = null,
    val fitStrongM: Double? = null,
    val fitWeakM: Double? = null,
    val residualSolidM: Double? = null,
    val residualStrongM: Double? = null,
    val residualWeakM: Double? = null,
    val uwbMaxErrorM: Double? = null,
    val uwbMinCount: Int? = null,
    val uwbOffAxisDeg: Double? = null,
    val uwbAngleWeight: Double? = null,
    val uwbModuleOffsetM: Double? = null,
    val uwbModuleOffsetSigmaM: Double? = null,
    val uwbPhoneOffsetM: Double? = null,
    val uwbPhoneOffsetSigmaM: Double? = null,
    val rttOffsetM: Double? = null,
    val rttOffsetSigmaM: Double? = null,
    val phoneHeightM: Double? = null,
    val phoneHeightSigmaM: Double? = null,
    val triDegenErrM: Double? = null,
    val uwbAngleSigmaDeg: Double? = null,
    val rttNoiseFloorM: Double? = null,
    val uwbPhoneNoiseFloorM: Double? = null,
    val uwbModuleNoiseFloorM: Double? = null,
    val triDriftSlopeSigma: Double? = null,
    val tri3dMinRanges: Int? = null,
    val tri3dMinZSpreadM: Double? = null,
    val triMirrorMotionMaxM: Double? = null,
    val rssiMinAps: Int? = null,
    val rssiMinDbm: Int? = null,
    val rssiAgreeDb: Double? = null,
    val fieldUtMin: Double? = null,
    val fieldUtMax: Double? = null,
    val ntripHost: String? = null,
    val ntripMount: String? = null,
    val ntripIntervalMs: Long? = null,
    val ntripMinIntervalMs: Long? = null,
    val checks: StartupChecks? = null,
    val venueId: String? = null,
    val venueName: String? = null,
    val venueSavedMs: Long? = null,
    val venueSource: String? = null,
    val venueNone: Boolean? = null,
    val uwbAzimuth: Boolean? = null,
    val uwbElevation: Boolean? = null,
    val gpsResidualRms: Double? = null,
    val placeWriteM: Double? = null,
    val placeWriteYawDeg: Double? = null,
    val placeWriteScale: Double? = null,
    val stopCorrSource: String? = null,
    val gpsCorrTimeS: Double? = null,
    val stopCorrMinFixes: Int? = null,
    val channelPlan: String? = null,
    val channelPlanCountry: String? = null,
    val channelPlanDfs: Boolean? = null,
    val channelPlanNonstandard: Boolean? = null,
    val channelPlanCellularIso: String? = null,
    val channelPlanSimIso: String? = null,
    val channelPlanCountryIe: String? = null,
    val channelPlanCountryIeCount: Int? = null,
    val channelPlanAllowed: String? = null,
    val channelPlanLocale: String? = null,
    val dwellMs: Long? = null,
    val rttRetryMs: Long? = null,
    val uwbTimeoutMs: Long? = null,
    val regdbVersion: String? = null,
    val bleActive: Boolean? = null,
    val mapId: String? = null,
    val title: String? = null,
    val appCreated: Boolean? = null,
) {
    companion object
}

data class IpAddress(val address: String, val prefixLength: Int, val scope: String) {
    companion object
}

data class DhcpOption(
    val side: String,
    val id: Int,
    val hex: String,
    val text: String? = null,
)

data class Association(
    val associated: Boolean,
    val ssidUnreadable: Boolean? = null,
    val ssid: String? = null,
    val bssid: String? = null,
    val rssi: Int? = null,
    val freqMhz: Int? = null,
    val addresses: List<IpAddress>? = null,
    val ptr: String? = null,
    val ptrOutcome: String? = null,
    val ptrReason: String? = null,
    val domains: String? = null,
    val dhcpOutcome: String? = null,
    val dhcp: List<DhcpOption>? = null,
    val dhcpHostname: String? = null,
    val dhcpHostnameUnavailable: Boolean? = null,
) {
    companion object
}

/** Link facts only. A PTR or DHCP result does not by itself count as a new association. */
fun Association.linkFacts(): Association = copy(
    ptr = null,
    ptrOutcome = null,
    ptrReason = null,
    domains = null,
    dhcpOutcome = null,
    dhcp = null,
    dhcpHostname = null,
    dhcpHostnameUnavailable = null,
)

/** Chassis id, port id, and system name. A missing part is omitted. */
data class LldpId(
    val chassis: String? = null,
    val port: String? = null,
    val system: String? = null,
)

fun LldpId.stored(): LldpId? {
    val chassis = chassis?.trim()?.takeIf { it.isNotEmpty() }
    val port = port?.trim()?.takeIf { it.isNotEmpty() }
    val system = system?.trim()?.takeIf { it.isNotEmpty() }
    if (chassis == null && port == null && system == null) return null
    return LldpId(chassis, port, system)
}

data class ChainRssi(val id: Int, val rssi: Int)

data class RttFix(
    val status: String,
    val distanceM: Double? = null,
    val distanceStddevM: Double? = null,
    val attempts: Int? = null,
    val successes: Int? = null,
    val mc: Boolean? = null,
    val az: Boolean? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeM: Double? = null,
    val viaBssid: String? = null,
) {
    companion object
}

/**
 * A filled range distance. "success" is the live radio status.
 * "1" is the range-blank code reloaded from the file, including a fix at zero.
 * "2" was attempted and has no distance.
 */
internal fun rttFilled(status: String?): Boolean = status == "success" || status == "1"

/** Map and live summary copy. Information elements stay in the walk file. */
internal fun retainedForMap(line: RecordedLine): RecordedLine {
    if (line.type != "scan") return line
    return line.copy(
        bssids = line.bssids?.map { obs ->
            obs.copy(capabilities = null, chains = null, rnr = null, mbssid = null, vendor = null, ies = null)
        },
        location = line.location?.copy(gnss = null),
    )
}

data class BssidObs(
    val bssid: String,
    val rssi: Int,
    val freqMhz: Int,
    val heardUs: Long,
    val ssid: String? = null,
    val channelWidth: String? = null,
    val centerFreq0Mhz: Int? = null,
    val centerFreq1Mhz: Int? = null,
    val standard: String? = null,
    val capabilities: String? = null,
    val chains: List<ChainRssi>? = null,
    val rnr: List<RnrNeighbor>? = null,
    val mbssid: List<MbssidProfile>? = null,
    val mld: String? = null,
    val rtt: RttFix? = null,
    val rangeUwb: RangeUwb? = null,
    val vendor: List<VendorIe>? = null,
    val ies: List<VendorIe>? = null,
    val apName: String? = null,
    val apNameSource: String? = null,
    val beaconRadio: String? = null,
    val beaconLabel: String? = null,
    val beaconX: Double? = null,
    val beaconY: Double? = null,
    val beaconFloor: String? = null,
    val beaconVersion: String? = null,
    val beaconPosition: String? = null,
    val beaconPositionReason: String? = null,
    val outOfPlan: Boolean? = null,
    val punctBitmap: Int? = null,
) {
    companion object
}

data class Fix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Double? = null,
    val altitudeM: Double? = null,
    val speedMps: Double? = null,
    val bearingDeg: Double? = null,
    val timeMs: Long? = null,
    val verticalAccuracyM: Double? = null,
    val speedAccuracyMps: Double? = null,
    val bearingAccuracyDeg: Double? = null,
    val mock: Boolean? = null,
    val source: String? = null,
    val elapsedRealtimeMs: Long? = null,
    val rtcmShiftEastM: Double? = null,
    val rtcmShiftNorthM: Double? = null,
    val rtcmShiftUpM: Double? = null,
) {
    companion object
}

data class GnssSat(
    val svid: Int,
    val signalDbhz: Double,
    val pseudorangeM: Double,
    val pseudorangeRateMps: Double,
    val receivedSvTimeNs: Long,
    val receivedSvTimeUncertaintyNs: Long,
    val state: Int,
    val timeOffsetNs: Double,
    val used: Boolean? = null,
    val adrM: Double? = null,
    val adrUncertaintyM: Double? = null,
    val carrierHz: Double? = null,
    val azimuthDeg: Double? = null,
    val elevationDeg: Double? = null,
) {
    companion object
}

data class GnssFix(
    val timeNanos: Long,
    val fullBiasNanos: Long? = null,
    val biasNanos: Double? = null,
    val byConstellation: Map<String, List<GnssSat>>,
) {
    companion object
}

data class ArPose(
    val tx: Double,
    val ty: Double,
    val tz: Double,
    val qx: Double,
    val qy: Double,
    val qz: Double,
    val qw: Double,
    val mapQx: Double? = null,
    val mapQy: Double? = null,
    val mapQz: Double? = null,
    val mapQw: Double? = null,
)

data class ArFix(
    val tracking: String,
    val generation: Int,
    val pose: ArPose,
    val trackingFailure: String? = null,
    val phoneTopYaw: Double? = null,
    val phoneTopUp: Double? = null,
) {
    companion object
}

/**
 * Magnetic north offset of one ARCore generation: phone-top heading minus that axis's yaw in the session.
 * Consumers use this value as the yaw offset and do not negate it again. Declination is not baked in.
 */
data class NorthAlignment(
    val generation: Int,
    val heading: Double?,
    val headingFrame: String,
    val source: String,
    val headingAccuracyRad: Double?,
    val fieldUt: Double? = null,
    val fieldSpreadRad: Double? = null,
) {
    companion object
}

data class UwbSighting(
    val address: String,
    val distanceM: Double? = null,
    val rssi: Int? = null,
    val azimuthDeg: Double? = null,
    val elevationDeg: Double? = null,
    val heading: Double? = null,
    val mapAzimuthDeg: Double? = null,
    val orientQx: Double? = null,
    val orientQy: Double? = null,
    val orientQz: Double? = null,
    val orientQw: Double? = null,
    val orientFrame: String? = null,
) {
    companion object
}

/**
 * Degrees from `RangingPosition.azimuth`.
 * androidx.core.uwb:uwb:1.0.0 documents that value in degrees, so a degree reading is not scaled.
 * A radian reading from that property is converted here. Elevation is left to its own field.
 */
internal fun uwbAzimuthToDegrees(raw: Float): Double {
    val value = raw.toDouble()
    return if (UWB_AZIMUTH_IN_RADIANS) Math.toDegrees(value) else value
}

/** `RangingPosition.azimuth` in uwb 1.0.0 is degrees, positive to the right of the boresight. */
private const val UWB_AZIMUTH_IN_RADIANS = false

data class NanSighting(val address: String, val distanceM: Double? = null, val rssi: Int? = null)

/**
 * Compass in a location block. It has no position.
 * [heading] is the phone-top magnetic heading minus the ARCore phone-top yaw.
 * A missing number stays absent. A stored 0 is a known zero.
 */
data class CompassReading(
    val heading: Double? = null,
    val accuracyRad: Double? = null,
    val generation: Int? = null,
    val fieldUt: Double? = null,
    val spreadRad: Double? = null,
) {
    fun isEmpty(): Boolean =
        heading == null && accuracyRad == null && generation == null && fieldUt == null && spreadRad == null

    fun write(o: JSONObject) {
        if (isEmpty()) return
        val body = JSONObject()
        body.putValue("heading", heading)
        body.putValue("accuracy_rad", accuracyRad)
        body.putValue("generation", generation)
        body.putValue("field_ut", fieldUt)
        body.putValue("spread_rad", spreadRad)
        o.put("compass", body)
    }

    companion object {
        fun parse(o: JSONObject): CompassReading? {
            val body = o.optJSONObject("compass") ?: return null
            val reading = CompassReading(
                heading = body.optDoubleOrNull("heading"),
                accuracyRad = body.optDoubleOrNull("accuracy_rad"),
                generation = body.optIntOrNull("generation"),
                fieldUt = body.optDoubleOrNull("field_ut"),
                spreadRad = body.optDoubleOrNull("spread_rad"),
            )
            return reading.takeUnless { it.isEmpty() }
        }
    }
}

/** Net change since the previous record. A position line stays an absolute pose. */
data class Breadcrumb(
    val dxM: Double,
    val dyM: Double,
    val dzM: Double,
    val headingChangeRad: Double,
    val elapsedNs: Long,
    val uncertaintyM: Double,
) {
    fun write(o: JSONObject) {
        o.put("dx_m", dxM)
        o.put("dy_m", dyM)
        o.put("dz_m", dzM)
        o.put("heading_change_rad", headingChangeRad)
        o.put("elapsed_ns", elapsedNs)
        o.put("uncertainty_m", uncertaintyM)
    }

    companion object {
        fun parse(o: JSONObject): Breadcrumb = Breadcrumb(
            dxM = o.optDouble("dx_m", 0.0),
            dyM = o.optDouble("dy_m", 0.0),
            dzM = o.optDouble("dz_m", 0.0),
            headingChangeRad = o.optDouble("heading_change_rad", 0.0),
            elapsedNs = o.optLong("elapsed_ns", 0L),
            uncertaintyM = o.optDouble("uncertainty_m", 0.0),
        )
    }
}

data class LocationSnapshot(
    val gps: Fix? = null,
    val network: Fix? = null,
    val fused: Fix? = null,
    val gnss: GnssFix? = null,
    val arcore: ArFix? = null,
    val steps: StepSample? = null,
    val baroHpa: Double? = null,
    val uwb: List<UwbSighting>? = null,
    val ble: List<BleSighting>? = null,
    val nan: List<NanSighting>? = null,
    val gpsUpdating: Boolean? = null,
    val arcoreUpdating: Boolean? = null,
    val stepsUpdating: Boolean? = null,
    val heading: Double? = null,
    val headingFrame: String? = null,
    val headingAccuracyRad: Double? = null,
    val declinationDeg: Double? = null,
    val declinationLat: Double? = null,
    val declinationLon: Double? = null,
    val declinationAltM: Double? = null,
    val declinationTimeMs: Long? = null,
    val declinationSource: String? = null,
    val declinationAccuracyM: Double? = null,
    val declinationUnknown: Boolean = false,
    val goodSource: String? = null,
    val stepDriftM: Double? = null,
    val gpsEastM: Double? = null,
    val gpsNorthM: Double? = null,
    val anchorErrorM: Double? = null,
    val arBacktrackM: Double? = null,
    val compass: CompassReading? = null,
) {
    companion object
}

/** A UWB range stored in one BSSID's fixed blank. Absent angles stay absent. */
data class RangeUwb(
    val distanceM: Double? = null,
    val accuracyM: Double? = null,
    val azimuthDeg: Double? = null,
    val azimuthAccuracyDeg: Double? = null,
    val elevationDeg: Double? = null,
    val elevationAccuracyDeg: Double? = null,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.putValue("distance_m", distanceM)
        o.putValue("accuracy_m", accuracyM)
        o.putValue("azimuth_deg", azimuthDeg)
        o.putValue("azimuth_accuracy_deg", azimuthAccuracyDeg)
        o.putValue("elevation_deg", elevationDeg)
        o.putValue("elevation_accuracy_deg", elevationAccuracyDeg)
        return o
    }

    companion object {
        fun parse(o: JSONObject): RangeUwb = RangeUwb(
            distanceM = o.optDoubleOrNull("distance_m"),
            accuracyM = o.optDoubleOrNull("accuracy_m"),
            azimuthDeg = o.optDoubleOrNull("azimuth_deg"),
            azimuthAccuracyDeg = o.optDoubleOrNull("azimuth_accuracy_deg"),
            elevationDeg = o.optDoubleOrNull("elevation_deg"),
            elevationAccuracyDeg = o.optDoubleOrNull("elevation_accuracy_deg"),
        )
    }
}

/**
 * One item in the rest of a sample: a phone range, a module range, a BLE advert, or NAN.
 * [name] is the hello hash, the module address, or the advertiser. A missing number is omitted.
 */
data class SampleRest(
    val kind: String,
    val name: String,
    val distanceM: Double? = null,
    val accuracyM: Double? = null,
    val azimuthDeg: Double? = null,
    val azimuthAccuracyDeg: Double? = null,
    val elevationDeg: Double? = null,
    val elevationAccuracyDeg: Double? = null,
    val compassHeadingRad: Double? = null,
    val orientQx: Double? = null,
    val orientQy: Double? = null,
    val orientQz: Double? = null,
    val orientQw: Double? = null,
    val orientFrame: String? = null,
    val rssi: Int? = null,
    val adv: String? = null,
    val monoUs: Long? = null,
    val txPower: Int? = null,
    val placement: BlePlacement? = null,
    val connectable: Boolean? = null,
    val primaryPhy: Int? = null,
    val secondaryPhy: Int? = null,
    val advertisingSid: Int? = null,
    val scanTxPower: Int? = null,
    val periodicInterval: Int? = null,
    val dataStatus: Int? = null,
    val duringPause: Boolean? = null,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("kind", kind)
        o.put("name", name)
        o.putValue("distance_m", distanceM)
        o.putValue("accuracy_m", accuracyM)
        o.putValue("azimuth_deg", azimuthDeg)
        o.putValue("azimuth_accuracy_deg", azimuthAccuracyDeg)
        o.putValue("elevation_deg", elevationDeg)
        o.putValue("elevation_accuracy_deg", elevationAccuracyDeg)
        o.putValue("compass_heading_rad", compassHeadingRad)
        o.putValue("orient_qx", orientQx)
        o.putValue("orient_qy", orientQy)
        o.putValue("orient_qz", orientQz)
        o.putValue("orient_qw", orientQw)
        o.putValue("orient_frame", orientFrame)
        o.putValue("rssi", rssi)
        o.putValue("adv", adv)
        o.putValue("mono_us", monoUs)
        o.putValue("tx_power", txPower)
        if (placement != null) o.put("placement", placement.toJson())
        o.putValue("is_connectable", connectable)
        o.putValue("primary_phy", primaryPhy)
        o.putValue("secondary_phy", secondaryPhy)
        o.putValue("advertising_sid", advertisingSid)
        o.putValue("scan_tx_power", scanTxPower)
        o.putValue("periodic_advertising_interval", periodicInterval)
        o.putValue("data_status", dataStatus)
        if (duringPause == true) o.put("during_pause", true)
        return o
    }

    companion object {
        fun parse(o: JSONObject): SampleRest? {
            val kind = o.optStringOrNull("kind") ?: return null
            val name = o.optStringOrNull("name") ?: return null
            return SampleRest(
                kind = kind,
                name = name,
                distanceM = o.optDoubleOrNull("distance_m"),
                accuracyM = o.optDoubleOrNull("accuracy_m"),
                azimuthDeg = o.optDoubleOrNull("azimuth_deg"),
                azimuthAccuracyDeg = o.optDoubleOrNull("azimuth_accuracy_deg"),
                elevationDeg = o.optDoubleOrNull("elevation_deg"),
                elevationAccuracyDeg = o.optDoubleOrNull("elevation_accuracy_deg"),
                compassHeadingRad = o.optDoubleOrNull("compass_heading_rad"),
                orientQx = o.optDoubleOrNull("orient_qx"),
                orientQy = o.optDoubleOrNull("orient_qy"),
                orientQz = o.optDoubleOrNull("orient_qz"),
                orientQw = o.optDoubleOrNull("orient_qw"),
                orientFrame = o.optStringOrNull("orient_frame"),
                rssi = o.optIntOrNull("rssi"),
                adv = o.optStringOrNull("adv"),
                monoUs = o.optLongOrNull("mono_us"),
                txPower = o.optIntOrNull("tx_power"),
                placement = if (o.has("placement")) BlePlacement.parse(o.getJSONObject("placement")) else null,
                connectable = o.optBoolOrNull("is_connectable"),
                primaryPhy = o.optIntOrNull("primary_phy"),
                secondaryPhy = o.optIntOrNull("secondary_phy"),
                advertisingSid = o.optIntOrNull("advertising_sid"),
                scanTxPower = o.optIntOrNull("scan_tx_power"),
                periodicInterval = o.optIntOrNull("periodic_advertising_interval"),
                dataStatus = o.optIntOrNull("data_status"),
                duringPause = if (o.optBoolOrNull("during_pause") == true) true else null,
            )
        }
    }
}

/** One fixed entry in a segment-start block. A null number was never filled. A stored 0 is a real zero. */
data class SegmentEntry(
    val kind: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val x: Double? = null,
    val y: Double? = null,
    val z: Double? = null,
    val accuracy: Double? = null,
    val azimuth: Double? = null,
    val azimuthAccuracy: Double? = null,
    val elevation: Double? = null,
    val elevationAccuracy: Double? = null,
    val timeUs: Long? = null,
    val arX: Double? = null,
    val arY: Double? = null,
    val arZ: Double? = null,
    val arQx: Double? = null,
    val arQy: Double? = null,
    val arQz: Double? = null,
    val arQw: Double? = null,
    val arError: Double? = null,
    val generation: Int? = null,
    val fieldUt: Double? = null,
    val headingSpread: Double? = null,
    val rtcmShiftEastM: Double? = null,
    val rtcmShiftNorthM: Double? = null,
    val rtcmShiftUpM: Double? = null,
    val heading: Double? = null,
    val flags: Int? = null,
    val source: Int? = null,
    val errEast: Double? = null,
    val errNorth: Double? = null,
    val errUp: Double? = null,
    val projectionErr: Double? = null,
) {
    fun hasPosition(): Boolean = when (kind) {
        "gps" -> lat != null && lon != null
        "direction", "bridge", null -> x != null || y != null || z != null
        else -> x != null || y != null || z != null
    }
}

data class ModuleReport(val address: String, val distanceM: Double) {
    fun toJson(): JSONObject = JSONObject().put("address", address).put("distance_m", distanceM)

    companion object {
        fun parse(o: JSONObject): ModuleReport? {
            val address = o.optStringOrNull("address") ?: return null
            val distance = o.optDoubleOrNull("distance_m") ?: return null
            return ModuleReport(address, distance)
        }
    }
}

data class CalculatedPosition(
    val x: Double,
    val y: Double,
    val z: Double? = null,
    val errEast: Double,
    val errNorth: Double,
    val errUp: Double? = null,
    val errHorizontal: Double,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("x", x)
        o.put("y", y)
        o.putValue("z", z)
        o.put("err_east", errEast)
        o.put("err_north", errNorth)
        o.putValue("err_up", errUp)
        o.put("err_horizontal", errHorizontal)
        return o
    }

    companion object {
        fun parse(o: JSONObject): CalculatedPosition? {
            val x = o.optDoubleOrNull("x") ?: return null
            val y = o.optDoubleOrNull("y") ?: return null
            val ee = o.optDoubleOrNull("err_east") ?: Double.NaN
            val en = o.optDoubleOrNull("err_north") ?: Double.NaN
            val eh = o.optDoubleOrNull("err_horizontal") ?: Double.NaN
            return CalculatedPosition(
                x = x,
                y = y,
                z = o.optDoubleOrNull("z"),
                errEast = ee,
                errNorth = en,
                errUp = o.optDoubleOrNull("err_up"),
                errHorizontal = eh,
            )
        }
    }
}

data class RecordedLine(
    val seq: Int,
    val type: String,
    val device: String,
    val run: String,
    val level: String,
    val clocks: Clocks,
    val levelPrompt: Boolean? = null,
    val runInfo: RunInfo? = null,
    val levelLabel: String? = null,
    val markLabel: String? = null,
    val markBssid: String? = null,
    val markSource: String? = null,
    val nfcUid: String? = null,
    val bssids: List<BssidObs>? = null,
    val location: LocationSnapshot? = null,
    val association: Association? = null,
    val cached: Boolean? = null,
    val resultsUpdated: Boolean? = null,
    val outcome: String? = null,
    val throttled: Boolean? = null,
    val scanTimeoutMs: Long? = null,
    val scanSeq: Int? = null,
    val rttBssid: String? = null,
    val rtt: RttFix? = null,
    val uwbResult: UwbSighting? = null,
    val uwbRanging: Boolean? = null,
    val moduleRange: ModuleRange? = null,
    val moduleNote: ModuleNote? = null,
    val mapX: Double? = null,
    val mapY: Double? = null,
    val sourceRun: String? = null,
    val lldpChassis: String? = null,
    val lldpPort: String? = null,
    val lldpSystem: String? = null,
    val lldpIface: String? = null,
    val lldpSrc: String? = null,
    val lldpSsid: String? = null,
    val markSeq: Int? = null,
    val requestedUs: Long? = null,
    val bleSighting: BleSighting? = null,
    val bleAds: List<BleSighting>? = null,
    val bleReason: String? = null,
    val bleError: Int? = null,
    val bleAllow: List<String>? = null,
    val unplaced: Boolean? = null,
    val northAlignment: NorthAlignment? = null,
    val placement: StretchPlacement? = null,
    val scanAgeMs: Long? = null,
    val proposedBssid: String? = null,
    val rank: String? = null,
    val chosenBssid: String? = null,
    val markOverride: Boolean? = null,
    val identityMethod: String? = null,
    val moved: Boolean? = null,
    val bssidMismatch: Boolean? = null,
    val candidates: List<AtApCandidate>? = null,
    val posStart: LocationSnapshot? = null,
    val rtcmReceivedMs: Long? = null,
    val rtcmAgeMs: Long? = null,
    val payloadHex: String? = null,
    val rtcmError: String? = null,
    val rtcmGga: String? = null,
    val venueId: String? = null,
    val venueName: String? = null,
    val venueSavedMs: Long? = null,
    val venueSource: String? = null,
    val venueNone: Boolean? = null,
    val gpsOriginLat: Double? = null,
    val gpsOriginLon: Double? = null,
    val levelBleRecord: Boolean? = null,
    val rdns: String? = null,
    val rdnsOutcome: String? = null,
    val rdnsReason: String? = null,
    val errorClass: String? = null,
    val errorText: String? = null,
    val placeSave: PlaceSettings? = null,
    val stretchGrade: String? = null,
    val stretchYaw: Double? = null,
    val stopN: Int? = null,
    val stopNEff: Double? = null,
    val stopRho: Double? = null,
    val stopSource: String? = null,
    val stopSpanS: Double? = null,
    val how: String? = null,
    val durationUs: Long? = null,
    val dropped: Int? = null,
    val mapId: String? = null,
    val breadcrumb: Breadcrumb? = null,
    val segmentId: Int? = null,
    val uncertaintyM: Double? = null,
    val compassHeadingRad: Double? = null,
    val compassUncertaintyRad: Double? = null,
    val moduleReports: List<ModuleReport>? = null,
    val ranging: Boolean? = null,
    val rest: List<SampleRest>? = null,
    val calculated: CalculatedPosition? = null,
    val blockBytes: Int? = null,
    val segmentEntries: List<SegmentEntry>? = null,
) {
    /** Field values for the native writer. This does not go through [toJson]. */
    fun toWalkMap(): LinkedHashMap<String, Any?> {
        val o = JSONObject()
        o.put("v", WalkConstants.VERSION)
        o.put("seq", seq)
        o.put("type", type)
        o.put("device", device)
        o.put("run", run)
        o.put("level", level)
        o.put("utc_ms", clocks.utcMs)
        o.put("mono_us", clocks.monoUs)
        o.putValue("gps_utc_offset_s", clocks.gpsUtcOffsetS)
        if (levelPrompt == true) o.put("level_prompt", true)
        runInfo?.write(o)
        o.putValue("level_label", levelLabel)
        o.putValue("mark_label", markLabel)
        o.putValue("mark_bssid", markBssid)
        o.putValue("mark_source", markSource)
        o.putValue("nfc_uid", nfcUid)
        if (bssids != null) o.put("bssids", JSONArray().apply { bssids.forEach { put(it.toJson()) } })
        location?.write(o)
        association?.write(o)
        if (cached == true) o.put("cached", true)
        if (resultsUpdated != null) o.put("results_updated", resultsUpdated)
        if (type == "scan") o.putValue("error", errorText)
        if (type == "placement_error") {
            o.putValue("error_class", errorClass)
            o.putValue("error", errorText)
        } else {
            o.putValue("outcome", outcome)
        }
        if (throttled != null) o.put("throttled", throttled)
        o.putValue("scan_timeout_ms", scanTimeoutMs)
        o.putValue("scan_seq", scanSeq)
        o.putValue("bssid", rttBssid)
        rtt?.let { o.put("rtt", it.toJson()) }
        if (type == "uwb" && uwbResult != null) uwbResult.writeResult(o)
        if (type == "uwb_range" && moduleRange != null) moduleRange.write(o)
        if (type == "uwb_module" && moduleNote != null) moduleNote.write(o)
        if (uwbRanging != null) o.put("uwb_ranging", uwbRanging)
        o.putValue("map_x", mapX)
        o.putValue("map_y", mapY)
        o.putValue("source_run", sourceRun)
        o.putValue("lldp_chassis", lldpChassis)
        o.putValue("lldp_port", lldpPort)
        o.putValue("lldp_system", lldpSystem)
        o.putValue("lldp_iface", lldpIface)
        o.putValue("lldp_src", lldpSrc)
        o.putValue("lldp_ssid", lldpSsid)
        o.putValue("mark_seq", markSeq)
        o.putValue("requested_us", requestedUs)
        if (type == "ble" && bleSighting != null) {
            val body = bleSighting.toJson()
            val keys = body.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                o.put(key, body.get(key))
            }
        }
        if (type == "ble" && bleAds != null) {
            o.put("ads", JSONArray().apply { bleAds.forEach { put(it.toJson()) } })
        }
        if (type == "ble_state") {
            o.putValue("reason", bleReason)
            o.putValue("error", bleError)
        }
        if (type == "scan" || type == "scan_fill") {
            if (type == "scan") {
                o.putValue("how", how)
                o.putValue("duration_us", durationUs)
                o.putValue("dropped", dropped)
                o.putValue("grade", stretchGrade)
                o.putValue("yaw_rad", stretchYaw)
            }
            o.putValue("compass_heading_rad", compassHeadingRad)
            o.putValue("compass_uncertainty_rad", compassUncertaintyRad)
            if (ranging == true) o.put("ranging", true)
            if (!rest.isNullOrEmpty()) {
                o.put("rest", JSONArray().apply { rest.forEach { put(it.toJson()) } })
            }
            if (type == "scan" && calculated != null) {
                o.put("calculated", calculated.toJson())
            }
        }
        if (type == "level") {
            if (venueNone == true) {
                o.put("venue_none", true)
            } else {
                o.putValue("venue_id", venueId)
                o.putValue("venue_name", venueName)
                o.putValue("venue_saved_ms", venueSavedMs)
                o.putValue("venue_source", venueSource)
            }
            o.putValue("gps_origin_lat", gpsOriginLat)
            o.putValue("gps_origin_lon", gpsOriginLon)
            o.putValue("map_id", mapId)
        }
        if (unplaced == true) o.put("unplaced", true)
        if (type == "north_align" && northAlignment != null) northAlignment.write(o)
        if (type == "placement" && placement != null) placement.write(o)
        if (type == "placement_save" && placeSave != null) placeSave.writeOnto(o)
        o.putValue("scan_age_ms", scanAgeMs)
        o.putValue("proposed_bssid", proposedBssid)
        o.putValue("rank", rank)
        o.putValue("chosen_bssid", chosenBssid)
        if (markOverride != null) o.put("override", markOverride)
        o.putValue("identity_method", identityMethod)
        o.putValue("rdns", rdns)
        o.putValue("rdns_outcome", rdnsOutcome)
        o.putValue("rdns_reason", rdnsReason)
        if (moved != null) o.put("moved", moved)
        if (bssidMismatch != null) o.put("bssid_mismatch", bssidMismatch)
        if (candidates != null) {
            o.put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
        }
        if (posStart != null) {
            val child = JSONObject()
            posStart.write(child)
            o.put("pos_start", child)
        }
        if (type == "rtcm" || type == "gps" || type == "gnss") {
            o.putValue("received_ms", rtcmReceivedMs)
            o.putValue("age_ms", rtcmAgeMs)
            o.putValue("payload_hex", payloadHex)
            o.putValue("error", rtcmError)
            o.putValue("gga", rtcmGga)
        }
        if ((type == "breadcrumb" || type == "position") && breadcrumb != null) breadcrumb.write(o)
        o.putValue("segment_id", segmentId)
        o.putValue("uncertainty_m", uncertaintyM)
        if (type == "segment" && segmentEntries != null) {
            val rows = JSONArray()
            for (entry in segmentEntries) {
                val e = JSONObject()
                e.putValue("kind", entry.kind)
                e.putValue("lat", entry.lat)
                e.putValue("lon", entry.lon)
                e.putValue("x", entry.x)
                e.putValue("y", entry.y)
                e.putValue("z", entry.z)
                e.putValue("accuracy", entry.accuracy)
                e.putValue("err_east", entry.errEast)
                e.putValue("err_north", entry.errNorth)
                e.putValue("err_up", entry.errUp)
                e.putValue("projection_err", entry.projectionErr)
                e.putValue("azimuth", entry.azimuth)
                e.putValue("heading", entry.heading)
                e.putValue("flags", entry.flags)
                e.putValue("source", entry.source)
                e.putValue("azimuth_accuracy", entry.azimuthAccuracy)
                e.putValue("elevation", entry.elevation)
                e.putValue("elevation_accuracy", entry.elevationAccuracy)
                e.putValue("time_us", entry.timeUs)
                e.putValue("ar_x", entry.arX)
                e.putValue("ar_y", entry.arY)
                e.putValue("ar_z", entry.arZ)
                e.putValue("ar_qx", entry.arQx)
                e.putValue("ar_qy", entry.arQy)
                e.putValue("ar_qz", entry.arQz)
                e.putValue("ar_qw", entry.arQw)
                e.putValue("ar_error", entry.arError)
                e.putValue("generation", entry.generation)
                e.putValue("field_ut", entry.fieldUt)
                e.putValue("heading_spread", entry.headingSpread)
                e.putValue("rtcm_shift_east_m", entry.rtcmShiftEastM)
                e.putValue("rtcm_shift_north_m", entry.rtcmShiftNorthM)
                e.putValue("rtcm_shift_up_m", entry.rtcmShiftUpM)
                rows.put(e)
            }
            o.put("entries", rows)
        }
        return jsonToMap(o)
    }

    fun toJson(): JSONObject = mapToJson(toWalkMap())

    fun text(): String = toJson().toString()

    companion object {
        fun parse(text: String): RecordedLine = parse(JSONObject(text))

        fun parse(o: JSONObject): RecordedLine {
            val type = o.getString("type")
            val bssids = if (o.has("bssids")) {
                val arr = o.getJSONArray("bssids")
                (0 until arr.length()).map { BssidObs.parse(arr.getJSONObject(it)) }
            } else {
                null
            }
            return RecordedLine(
                seq = o.getInt("seq"),
                type = type,
                device = o.getString("device"),
                run = o.getString("run"),
                level = o.getString("level"),
                clocks = Clocks(o.getLong("utc_ms"), o.getLong("mono_us"), o.optIntOrNull("gps_utc_offset_s")),
                levelPrompt = if (o.optBoolOrNull("level_prompt") == true) true else null,
                runInfo = if (type == "run") RunInfo.parse(o) else null,
                levelLabel = o.optStringOrNull("level_label"),
                markLabel = o.optStringOrNull("mark_label"),
                markBssid = o.optStringOrNull("mark_bssid"),
                markSource = o.optStringOrNull("mark_source"),
                nfcUid = o.optStringOrNull("nfc_uid"),
                bssids = bssids,
                location = LocationSnapshot.parse(
                    o,
                    type != "north_align" && type != "run" && type != "placement" && type != "placement_save",
                ),
                association = if (o.has("association")) Association.parse(o.getJSONObject("association")) else null,
                cached = if (o.optBoolOrNull("cached") == true) true else null,
                resultsUpdated = o.optBoolOrNull("results_updated"),
                outcome = o.optStringOrNull("outcome"),
                throttled = o.optBoolOrNull("throttled"),
                scanTimeoutMs = if (type == "run") null else o.optLongOrNull("scan_timeout_ms"),
                scanSeq = o.optIntOrNull("scan_seq"),
                rttBssid = if (type == "rtt" || type == "rtt_attempt") o.optStringOrNull("bssid") else null,
                rtt = if ((type == "rtt" || type == "rtt_attempt") && o.has("rtt")) RttFix.parse(o.getJSONObject("rtt")) else null,
                uwbResult = if (type == "uwb" && o.has("address")) UwbSighting.parseResult(o) else null,
                uwbRanging = if (type == "run") null else o.optBoolOrNull("uwb_ranging"),
                moduleRange = if (type == "uwb_range") ModuleRange.parse(o) else null,
                moduleNote = if (type == "uwb_module") ModuleNote.parse(o) else null,
                mapX = o.optDoubleOrNull("map_x"),
                mapY = o.optDoubleOrNull("map_y"),
                sourceRun = o.optStringOrNull("source_run"),
                lldpChassis = o.optStringOrNull("lldp_chassis"),
                lldpPort = o.optStringOrNull("lldp_port"),
                lldpSystem = o.optStringOrNull("lldp_system"),
                lldpIface = o.optStringOrNull("lldp_iface"),
                lldpSrc = o.optStringOrNull("lldp_src"),
                lldpSsid = o.optStringOrNull("lldp_ssid"),
                markSeq = o.optIntOrNull("mark_seq"),
                requestedUs = o.optLongOrNull("requested_us"),
                bleSighting = if (type == "ble" && o.has("address") && !o.has("ads")) BleSighting.parse(o) else null,
                bleAds = if (type == "ble" && o.has("ads")) parseBleAds(o.getJSONArray("ads")) else null,
                bleReason = when (type) {
                    "ble_state" -> o.optStringOrNull("reason")
                    "level" -> o.optStringOrNull("ble_reason")
                    else -> null
                },
                bleError = if (type == "ble_state") o.optIntOrNull("error") else null,
                bleAllow = if (type == "level" && o.has("ble_allow")) readStrings(o.getJSONArray("ble_allow")) else null,
                unplaced = if (o.optBoolOrNull("unplaced") == true) true else null,
                northAlignment = if (type == "north_align") NorthAlignment.parse(o) else null,
                placement = if (type == "placement") StretchPlacement.parse(o) else null,
                scanAgeMs = o.optLongOrNull("scan_age_ms"),
                proposedBssid = o.optStringOrNull("proposed_bssid"),
                rank = o.optStringOrNull("rank"),
                chosenBssid = o.optStringOrNull("chosen_bssid"),
                markOverride = o.optBoolOrNull("override"),
                identityMethod = o.optStringOrNull("identity_method"),
                rdns = o.optStringOrNull("rdns"),
                rdnsOutcome = o.optStringOrNull("rdns_outcome"),
                rdnsReason = o.optStringOrNull("rdns_reason"),
                moved = o.optBoolOrNull("moved"),
                bssidMismatch = o.optBoolOrNull("bssid_mismatch"),
                candidates = if (o.has("candidates")) {
                    val arr = o.getJSONArray("candidates")
                    (0 until arr.length()).map { AtApCandidate.parse(arr.getJSONObject(it)) }
                } else {
                    null
                },
                posStart = if (o.has("pos_start")) LocationSnapshot.parse(o.getJSONObject("pos_start"), true) else null,
                rtcmReceivedMs = if (type == "rtcm" || type == "gps" || type == "gnss") o.optLongOrNull("received_ms") else null,
                rtcmAgeMs = if (type == "rtcm" || type == "gps" || type == "gnss") o.optLongOrNull("age_ms") else null,
                payloadHex = if (type == "rtcm" || type == "gps" || type == "gnss") o.optStringOrNull("payload_hex") else null,
                rtcmError = if (type == "rtcm" || type == "gps" || type == "gnss") o.optStringOrNull("error") else null,
                rtcmGga = if (type == "rtcm" || type == "gps" || type == "gnss") o.optStringOrNull("gga") else null,
                venueId = if (type == "level" && o.optBoolOrNull("venue_none") != true) o.optStringOrNull("venue_id") else null,
                venueName = if (type == "level" && o.optBoolOrNull("venue_none") != true) o.optStringOrNull("venue_name") else null,
                venueSavedMs = if (type == "level" && o.optBoolOrNull("venue_none") != true) o.optLongOrNull("venue_saved_ms") else null,
                venueSource = if (type == "level" && o.optBoolOrNull("venue_none") != true) o.optStringOrNull("venue_source") else null,
                venueNone = if (type == "level" && o.optBoolOrNull("venue_none") == true) true else null,
                gpsOriginLat = if (type == "level") o.optDoubleOrNull("gps_origin_lat") else null,
                gpsOriginLon = if (type == "level") o.optDoubleOrNull("gps_origin_lon") else null,
                mapId = if (type == "level" || type == "run") o.optStringOrNull("map_id") else null,
                levelBleRecord = if (type == "level") o.optBoolOrNull("ble_record") else null,
                errorClass = if (type == "placement_error") o.optStringOrNull("error_class") else null,
                errorText = if (type == "placement_error" || type == "scan") o.optStringOrNull("error") else null,
                placeSave = if (type == "placement_save") placeSettingsFromSave(o) else null,
                stretchGrade = if (type == "scan") o.optStringOrNull("grade") else null,
                stretchYaw = if (type == "scan") o.optDoubleOrNull("yaw_rad") else null,
                stopN = if (type == "scan") o.optIntOrNull("stop_n") else null,
                stopNEff = if (type == "scan") o.optDoubleOrNull("stop_n_eff") else null,
                stopRho = if (type == "scan") o.optDoubleOrNull("stop_rho") else null,
                stopSource = if (type == "scan") o.optStringOrNull("stop_source") else null,
                stopSpanS = if (type == "scan") o.optDoubleOrNull("stop_span_s") else null,
                how = if (type == "scan") o.optStringOrNull("how") else null,
                durationUs = if (type == "scan") o.optLongOrNull("duration_us") else null,
                dropped = if (type == "scan") o.optIntOrNull("dropped") else null,
                breadcrumb = if (type == "breadcrumb" || (type == "position" && o.has("dx_m"))) Breadcrumb.parse(o) else null,
                segmentId = o.optIntOrNull("segment_id"),
                uncertaintyM = o.optDoubleOrNull("uncertainty_m"),
                compassHeadingRad = if (type == "scan" || type == "scan_fill") o.optDoubleOrNull("compass_heading_rad") else null,
                compassUncertaintyRad = if (type == "scan" || type == "scan_fill") o.optDoubleOrNull("compass_uncertainty_rad") else null,
                ranging = if (type == "scan" && o.optBoolOrNull("ranging") == true) true else null,
                rest = if (type == "scan" && o.has("rest")) {
                    val arr = o.getJSONArray("rest")
                    (0 until arr.length()).mapNotNull { SampleRest.parse(arr.getJSONObject(it)) }
                } else {
                    null
                },
                calculated = if (type == "scan" && o.has("calculated")) {
                    CalculatedPosition.parse(o.getJSONObject("calculated"))
                } else {
                    null
                },
                blockBytes = if (type == "segment") o.optIntOrNull("block_bytes") else null,
                segmentEntries = if (type == "segment" && o.has("entries")) {
                    val arr = o.getJSONArray("entries")
                    (0 until arr.length()).map { row ->
                        val e = arr.getJSONObject(row)
                        SegmentEntry(
                            kind = e.optStringOrNull("kind"),
                            lat = e.optDoubleOrNull("lat"),
                            lon = e.optDoubleOrNull("lon"),
                            x = e.optDoubleOrNull("x"),
                            y = e.optDoubleOrNull("y"),
                            z = e.optDoubleOrNull("z") ?: e.optDoubleOrNull("alt"),
                            accuracy = e.optDoubleOrNull("accuracy") ?: e.optDoubleOrNull("err_horizontal"),
                            azimuth = e.optDoubleOrNull("azimuth"),
                            heading = e.optDoubleOrNull("heading"),
                            azimuthAccuracy = e.optDoubleOrNull("azimuth_accuracy") ?: e.optDoubleOrNull("err"),
                            generation = e.optIntOrNull("generation")
                                ?: if (e.optString("kind") == "direction" && e.has("azimuth")) o.optIntOrNull("segment_id") else null,
                            elevation = e.optDoubleOrNull("elevation"),
                            elevationAccuracy = e.optDoubleOrNull("elevation_accuracy"),
                            timeUs = e.optLongOrNull("time_us"),
                            arX = e.optDoubleOrNull("ar_x"),
                            arY = e.optDoubleOrNull("ar_y"),
                            arZ = e.optDoubleOrNull("ar_z"),
                            arQx = e.optDoubleOrNull("ar_qx"),
                            arQy = e.optDoubleOrNull("ar_qy"),
                            arQz = e.optDoubleOrNull("ar_qz"),
                            arQw = e.optDoubleOrNull("ar_qw"),
                            arError = e.optDoubleOrNull("ar_error"),
                            fieldUt = e.optDoubleOrNull("field_ut"),
                            headingSpread = e.optDoubleOrNull("heading_spread"),
                            rtcmShiftEastM = e.optDoubleOrNull("rtcm_shift_east_m") ?: e.optDoubleOrNull("shift_east"),
                            rtcmShiftNorthM = e.optDoubleOrNull("rtcm_shift_north_m") ?: e.optDoubleOrNull("shift_north"),
                            rtcmShiftUpM = e.optDoubleOrNull("rtcm_shift_up_m") ?: e.optDoubleOrNull("shift_up"),
                            flags = e.optIntOrNull("flags"),
                            source = e.optIntOrNull("source"),
                            errEast = e.optDoubleOrNull("err_east"),
                            errNorth = e.optDoubleOrNull("err_north"),
                            errUp = e.optDoubleOrNull("err_up"),
                            projectionErr = e.optDoubleOrNull("projection_err"),
                        )
                    }
                } else {
                    null
                },
                moduleReports = if ((type == "scan" || type == "scan_fill") && o.has("module_report")) {
                    val arr = o.getJSONArray("module_report")
                    (0 until arr.length()).mapNotNull { ModuleReport.parse(arr.getJSONObject(it)) }
                } else {
                    null
                },
            )
        }
    }
}

private fun RunInfo.write(o: JSONObject) {
    o.putValue("sdk", sdk)
    o.putValue("model", model)
    o.putValue("manufacturer", manufacturer)
    o.putValue("wifi", wifi)
    o.putValue("wifi_6ghz", wifi6ghz)
    o.putValue("rtt", rtt)
    o.putValue("uwb", uwb)
    o.putValue("uwb_azimuth", uwbAzimuth)
    o.putValue("uwb_elevation", uwbElevation)
    o.putValue("ble_scan", bleScan)
    o.putValue("gnss_measurements", gnssMeasurements)
    o.putValue("barometer", barometer)
    o.putValue("step_counter", stepCounter)
    o.putValue("rotation_vector", rotationVector)
    o.putValue("arcore", arcore)
    o.putValue("location_services", locationServices)
    o.putValue("device_label", deviceLabel)
    o.putValue("version_name", versionName)
    if (automaticTime != null) o.put("automatic_time", automaticTime)
    o.putValue("scan_timeout_ms", scanTimeoutMs)
    o.putValue("rtt_timeout_ms", rttTimeoutMs)
    o.putValue("pause_ms", pauseMs)
    o.putValue("ble_window_ms", bleWindowMs)
    o.putValue("ble_extended", bleExtended)
    if (gpsOff == true) o.put("gps_off", true)
    if (arcoreOff == true) o.put("arcore_off", true)
    if (stepsOff == true) o.put("steps_off", true)
    if (uwbRanging != null) o.put("uwb_ranging", uwbRanging)
    if (bleRecord != null) o.put("ble_record", bleRecord)
    if (bleRecord == true) o.put("ble_allow", jsonStrings(bleAllow.orEmpty()))
    o.putValue("ble_reason", bleNoListReason(bleRecord == true, if (bleRecord == true) bleAllow.orEmpty() else emptyList()))
    o.putValue("step_drift_m", stepDriftM)
    o.putValue("move_notice_m", moveNoticeM)
    o.putValue("arcore_scale_min", arcoreScaleMin)
    o.putValue("arcore_scale_max", arcoreScaleMax)
    o.putValue("gps_pair_factor", gpsPairFactor)
    o.putValue("direction_disagree_deg", directionDisagreeDeg)
    o.putValue("wifi_iface", wifiIface)
    o.putValue("wifi_mac", wifiMac)
    o.putValue("wifi_mac_source", wifiMacSource)
    o.putValue("wifi_mac_factory", wifiMacFactory)
    if (wifiMacUnavailable == true) o.put("wifi_mac_unavailable", true)
    o.putValue("dhcp_hostname", dhcpHostname)
    if (dhcpHostnameUnavailable == true) o.put("dhcp_hostname_unavailable", true)
    o.putValue("net_hostname", netHostname)
    if (scanThrottle != null) o.put("scan_throttle", scanThrottle)
    if (scanThrottleToggle != null) o.put("scan_throttle_toggle", scanThrottleToggle)
    if (atApConfirm != null) o.put("at_ap_confirm", atApConfirm)
    if (atApSsidFilter != null) o.put("at_ap_ssid_filter", atApSsidFilter)
    o.putValue("at_ap_bands", atApBands)
    o.putValue("rtt_at_ap_m", rttAtApM)
    o.putValue("at_ap_move_m", atApMoveM)
    if (lldpListen != null) o.put("lldp_listen", lldpListen)
    o.putValue("lldp_timeout_ms", lldpTimeoutMs)
    o.putValue("outlier_sigma", outlierSigma)
    o.putValue("unknown_z_m", unknownZM)
    o.putValue("venue_max_m", venueMaxM)
    if (venueNone == true) {
        o.put("venue_none", true)
    } else {
        o.putValue("venue_id", venueId)
        o.putValue("venue_name", venueName)
        o.putValue("venue_saved_ms", venueSavedMs)
        o.putValue("venue_source", venueSource)
    }
    o.putValue("map_id", mapId)
    o.putValue("rtt_max_stddev_m", rttMaxStddevM)
    o.putValue("rtt_min_successes", rttMinSuccesses)
    o.putValue("rtt_max_m", rttMaxM)
    o.putValue("fit_strong_m", fitStrongM)
    o.putValue("fit_weak_m", fitWeakM)
    o.putValue("residual_solid_m", residualSolidM)
    o.putValue("residual_strong_m", residualStrongM)
    o.putValue("residual_weak_m", residualWeakM)
    o.putValue("gps_residual_rms", gpsResidualRms)
    o.putValue("place_write_m", placeWriteM)
    o.putValue("place_write_yaw_deg", placeWriteYawDeg)
    o.putValue("place_write_scale", placeWriteScale)
    o.putValue("stop_corr_source", stopCorrSource)
    o.putValue("gps_corr_time_s", gpsCorrTimeS)
    o.putValue("stop_corr_min_fixes", stopCorrMinFixes)
    o.putValue("channel_plan", channelPlan)
    o.putValue("channel_plan_country", channelPlanCountry)
    if (channelPlanDfs != null) o.put("channel_plan_dfs", channelPlanDfs)
    if (channelPlanNonstandard != null) o.put("channel_plan_nonstandard", channelPlanNonstandard)
    o.putValue("channel_plan_cellular_iso", channelPlanCellularIso)
    o.putValue("channel_plan_sim_iso", channelPlanSimIso)
    o.putValue("channel_plan_country_ie", channelPlanCountryIe)
    o.putValue("channel_plan_country_ie_count", channelPlanCountryIeCount)
    o.putValue("channel_plan_allowed", channelPlanAllowed)
    o.putValue("channel_plan_locale", channelPlanLocale)
    o.putValue("dwell_ms", dwellMs)
    o.putValue("rtt_retry_ms", rttRetryMs)
    o.putValue("uwb_timeout_ms", uwbTimeoutMs)
    o.putValue("regdb_version", regdbVersion)
    if (bleActive != null) o.put("ble_active", bleActive)
    o.putValue("uwb_max_error_m", uwbMaxErrorM)
    o.putValue("uwb_min_count", uwbMinCount)
    o.putValue("uwb_off_axis_deg", uwbOffAxisDeg)
    o.putValue("uwb_angle_weight", uwbAngleWeight)
    o.putValue("uwb_module_offset_m", uwbModuleOffsetM)
    o.putValue("uwb_module_offset_sigma_m", uwbModuleOffsetSigmaM)
    o.putValue("uwb_phone_offset_m", uwbPhoneOffsetM)
    o.putValue("uwb_phone_offset_sigma_m", uwbPhoneOffsetSigmaM)
    o.putValue("rtt_offset_m", rttOffsetM)
    o.putValue("rtt_offset_sigma_m", rttOffsetSigmaM)
    o.putValue("phone_height_m", phoneHeightM)
    o.putValue("phone_height_sigma_m", phoneHeightSigmaM)
    o.putValue("tri_degen_err_m", triDegenErrM)
    o.putValue("uwb_angle_sigma_deg", uwbAngleSigmaDeg)
    o.putValue("rtt_noise_floor_m", rttNoiseFloorM)
    o.putValue("uwb_phone_noise_floor_m", uwbPhoneNoiseFloorM)
    o.putValue("uwb_module_noise_floor_m", uwbModuleNoiseFloorM)
    o.putValue("tri_drift_slope_sigma", triDriftSlopeSigma)
    o.putValue("tri_3d_min_ranges", tri3dMinRanges)
    o.putValue("tri_3d_min_z_spread_m", tri3dMinZSpreadM)
    o.putValue("tri_mirror_motion_max_m", triMirrorMotionMaxM)
    o.putValue("rssi_min_aps", rssiMinAps)
    o.putValue("rssi_min_dbm", rssiMinDbm)
    o.putValue("rssi_agree_db", rssiAgreeDb)
    o.putValue("field_ut_min", fieldUtMin)
    o.putValue("field_ut_max", fieldUtMax)
    o.putValue("ntrip_host", ntripHost)
    o.putValue("ntrip_mount", ntripMount)
    o.putValue("ntrip_interval_ms", ntripIntervalMs)
    o.putValue("ntrip_min_interval_ms", ntripMinIntervalMs)
    checks?.writeInto(o)
    o.putValue("title", title?.takeIf { it.isNotBlank() })
    if (appCreated == true) o.put("app_created", true)
}

private fun RunInfo.Companion.parse(o: JSONObject): RunInfo = RunInfo(
    sdk = o.optIntOrNull("sdk"),
    model = o.optStringOrNull("model"),
    manufacturer = o.optStringOrNull("manufacturer"),
    wifi = o.optBoolOrNull("wifi"),
    wifi6ghz = o.optBoolOrNull("wifi_6ghz"),
    rtt = o.optBoolOrNull("rtt"),
    uwb = o.optBoolOrNull("uwb"),
    uwbAzimuth = o.optBoolOrNull("uwb_azimuth"),
    uwbElevation = o.optBoolOrNull("uwb_elevation"),
    bleScan = o.optBoolOrNull("ble_scan"),
    gnssMeasurements = o.optBoolOrNull("gnss_measurements"),
    barometer = o.optBoolOrNull("barometer"),
    stepCounter = o.optBoolOrNull("step_counter"),
    rotationVector = o.optBoolOrNull("rotation_vector"),
    arcore = o.optStringOrNull("arcore"),
    locationServices = o.optBoolOrNull("location_services"),
    deviceLabel = o.optStringOrNull("device_label"),
    versionName = o.optStringOrNull("version_name"),
    automaticTime = o.optBoolOrNull("automatic_time"),
    scanTimeoutMs = o.optLongOrNull("scan_timeout_ms"),
    rttTimeoutMs = o.optLongOrNull("rtt_timeout_ms"),
    pauseMs = o.optLongOrNull("pause_ms"),
    bleWindowMs = o.optLongOrNull("ble_window_ms"),
    bleExtended = o.optBoolOrNull("ble_extended"),
    gpsOff = if (o.optBoolOrNull("gps_off") == true) true else null,
    arcoreOff = if (o.optBoolOrNull("arcore_off") == true) true else null,
    stepsOff = if (o.optBoolOrNull("steps_off") == true) true else null,
    uwbRanging = o.optBoolOrNull("uwb_ranging"),
    bleRecord = o.optBoolOrNull("ble_record"),
    bleAllow = if (o.has("ble_allow")) readStrings(o.getJSONArray("ble_allow")) else null,
    bleReason = o.optStringOrNull("ble_reason"),
    stepDriftM = o.optDoubleOrNull("step_drift_m"),
    moveNoticeM = o.optDoubleOrNull("move_notice_m"),
    arcoreScaleMin = o.optDoubleOrNull("arcore_scale_min"),
    arcoreScaleMax = o.optDoubleOrNull("arcore_scale_max"),
    gpsPairFactor = o.optDoubleOrNull("gps_pair_factor"),
    directionDisagreeDeg = o.optDoubleOrNull("direction_disagree_deg"),
    wifiIface = o.optStringOrNull("wifi_iface"),
    wifiMac = o.optStringOrNull("wifi_mac"),
    wifiMacSource = o.optStringOrNull("wifi_mac_source"),
    wifiMacFactory = o.optStringOrNull("wifi_mac_factory"),
    wifiMacUnavailable = if (o.optBoolOrNull("wifi_mac_unavailable") == true) true else null,
    dhcpHostname = o.optStringOrNull("dhcp_hostname"),
    dhcpHostnameUnavailable = if (o.optBoolOrNull("dhcp_hostname_unavailable") == true) true else null,
    netHostname = o.optStringOrNull("net_hostname"),
    scanThrottle = o.optBoolOrNull("scan_throttle"),
    scanThrottleToggle = o.optBoolOrNull("scan_throttle_toggle"),
    atApConfirm = o.optBoolOrNull("at_ap_confirm"),
    atApSsidFilter = o.optBoolOrNull("at_ap_ssid_filter"),
    atApBands = o.optStringOrNull("at_ap_bands"),
    rttAtApM = o.optDoubleOrNull("rtt_at_ap_m"),
    atApMoveM = o.optDoubleOrNull("at_ap_move_m"),
    lldpListen = o.optBoolOrNull("lldp_listen"),
    lldpTimeoutMs = o.optLongOrNull("lldp_timeout_ms"),
    outlierSigma = o.optDoubleOrNull("outlier_sigma"),
    unknownZM = o.optDoubleOrNull("unknown_z_m"),
    venueMaxM = o.optDoubleOrNull("venue_max_m"),
    venueId = if (o.optBoolOrNull("venue_none") == true) null else o.optStringOrNull("venue_id"),
    venueName = if (o.optBoolOrNull("venue_none") == true) null else o.optStringOrNull("venue_name"),
    venueSavedMs = if (o.optBoolOrNull("venue_none") == true) null else o.optLongOrNull("venue_saved_ms"),
    venueSource = if (o.optBoolOrNull("venue_none") == true) null else o.optStringOrNull("venue_source"),
    venueNone = if (o.optBoolOrNull("venue_none") == true) true else null,
    mapId = o.optStringOrNull("map_id"),
    rttMaxStddevM = o.optDoubleOrNull("rtt_max_stddev_m"),
    rttMinSuccesses = o.optIntOrNull("rtt_min_successes"),
    rttMaxM = o.optDoubleOrNull("rtt_max_m"),
    fitStrongM = o.optDoubleOrNull("fit_strong_m"),
    fitWeakM = o.optDoubleOrNull("fit_weak_m"),
    residualSolidM = o.optDoubleOrNull("residual_solid_m"),
    residualStrongM = o.optDoubleOrNull("residual_strong_m"),
    residualWeakM = o.optDoubleOrNull("residual_weak_m"),
    gpsResidualRms = o.optDoubleOrNull("gps_residual_rms"),
    placeWriteM = o.optDoubleOrNull("place_write_m"),
    placeWriteYawDeg = o.optDoubleOrNull("place_write_yaw_deg"),
    placeWriteScale = o.optDoubleOrNull("place_write_scale"),
    stopCorrSource = o.optStringOrNull("stop_corr_source"),
    gpsCorrTimeS = o.optDoubleOrNull("gps_corr_time_s"),
    stopCorrMinFixes = o.optIntOrNull("stop_corr_min_fixes"),
    channelPlan = o.optStringOrNull("channel_plan"),
    channelPlanCountry = o.optStringOrNull("channel_plan_country"),
    channelPlanDfs = o.optBoolOrNull("channel_plan_dfs"),
    channelPlanNonstandard = o.optBoolOrNull("channel_plan_nonstandard"),
    channelPlanCellularIso = o.optStringOrNull("channel_plan_cellular_iso"),
    channelPlanSimIso = o.optStringOrNull("channel_plan_sim_iso"),
    channelPlanCountryIe = o.optStringOrNull("channel_plan_country_ie"),
    channelPlanCountryIeCount = o.optIntOrNull("channel_plan_country_ie_count"),
    channelPlanAllowed = o.optStringOrNull("channel_plan_allowed"),
    channelPlanLocale = o.optStringOrNull("channel_plan_locale"),
    dwellMs = o.optLongOrNull("dwell_ms"),
    rttRetryMs = o.optLongOrNull("rtt_retry_ms"),
    uwbTimeoutMs = o.optLongOrNull("uwb_timeout_ms"),
    regdbVersion = o.optStringOrNull("regdb_version"),
    bleActive = o.optBoolOrNull("ble_active"),
    uwbMaxErrorM = o.optDoubleOrNull("uwb_max_error_m"),
    uwbMinCount = o.optIntOrNull("uwb_min_count"),
    uwbOffAxisDeg = o.optDoubleOrNull("uwb_off_axis_deg"),
    uwbAngleWeight = o.optDoubleOrNull("uwb_angle_weight"),
    uwbModuleOffsetM = o.optDoubleOrNull("uwb_module_offset_m"),
    uwbModuleOffsetSigmaM = o.optDoubleOrNull("uwb_module_offset_sigma_m"),
    uwbPhoneOffsetM = o.optDoubleOrNull("uwb_phone_offset_m"),
    uwbPhoneOffsetSigmaM = o.optDoubleOrNull("uwb_phone_offset_sigma_m"),
    rttOffsetM = o.optDoubleOrNull("rtt_offset_m"),
    rttOffsetSigmaM = o.optDoubleOrNull("rtt_offset_sigma_m"),
    phoneHeightM = o.optDoubleOrNull("phone_height_m"),
    phoneHeightSigmaM = o.optDoubleOrNull("phone_height_sigma_m"),
    triDegenErrM = o.optDoubleOrNull("tri_degen_err_m"),
    uwbAngleSigmaDeg = o.optDoubleOrNull("uwb_angle_sigma_deg"),
    rttNoiseFloorM = o.optDoubleOrNull("rtt_noise_floor_m"),
    uwbPhoneNoiseFloorM = o.optDoubleOrNull("uwb_phone_noise_floor_m"),
    uwbModuleNoiseFloorM = o.optDoubleOrNull("uwb_module_noise_floor_m"),
    triDriftSlopeSigma = o.optDoubleOrNull("tri_drift_slope_sigma"),
    tri3dMinRanges = o.optIntOrNull("tri_3d_min_ranges"),
    tri3dMinZSpreadM = o.optDoubleOrNull("tri_3d_min_z_spread_m"),
    triMirrorMotionMaxM = o.optDoubleOrNull("tri_mirror_motion_max_m"),
    rssiMinAps = o.optIntOrNull("rssi_min_aps"),
    rssiMinDbm = o.optIntOrNull("rssi_min_dbm"),
    rssiAgreeDb = o.optDoubleOrNull("rssi_agree_db"),
    fieldUtMin = o.optDoubleOrNull("field_ut_min"),
    fieldUtMax = o.optDoubleOrNull("field_ut_max"),
    ntripHost = o.optStringOrNull("ntrip_host"),
    ntripMount = o.optStringOrNull("ntrip_mount"),
    ntripIntervalMs = o.optLongOrNull("ntrip_interval_ms"),
    ntripMinIntervalMs = o.optLongOrNull("ntrip_min_interval_ms"),
    checks = if (o.has("checks")) StartupChecks.parse(o.getJSONObject("checks")) else null,
    title = o.optStringOrNull("title")?.takeIf { it.isNotBlank() },
    appCreated = if (o.optBoolOrNull("app_created") == true) true else null,
)

private fun jsonStrings(values: List<String>): JSONArray {
    val arr = JSONArray()
    for (value in values) arr.put(value)
    return arr
}

private fun readStrings(arr: JSONArray): List<String> {
    val out = ArrayList<String>(arr.length())
    for (i in 0 until arr.length()) out += arr.optString(i, "")
    return out
}

private fun BssidObs.toJson(): JSONObject {
    val o = JSONObject()
    o.put("bssid", bssid)
    o.put("rssi", rssi)
    o.put("freq_mhz", freqMhz)
    o.put("heard_us", heardUs)
    o.putValue("ssid", ssid)
    o.putValue("channel_width", channelWidth)
    o.putValue("center_freq0_mhz", centerFreq0Mhz)
    o.putValue("center_freq1_mhz", centerFreq1Mhz)
    o.putValue("standard", standard)
    o.putValue("capabilities", capabilities)
    if (chains != null) {
        o.put("chains", JSONArray().apply {
            chains.forEach { put(JSONObject().put("id", it.id).put("rssi", it.rssi)) }
        })
    }
    if (rnr != null) {
        o.put("rnr", JSONArray().apply { rnr.forEach { put(it.toJson()) } })
    }
    if (mbssid != null) {
        o.put("mbssid", JSONArray().apply {
            mbssid.forEach {
                put(JSONObject().put("bssid", it.bssid).putValue("ssid", it.ssid))
            }
        })
    }
    o.putValue("mld", mld)
    rtt?.let { o.put("rtt", it.toJson()) }
    rangeUwb?.let { o.put("range_uwb", it.toJson()) }
    if (!vendor.isNullOrEmpty()) {
        o.put("vendor", JSONArray().apply {
            vendor.forEach { put(JSONObject().put("id", it.id).put("hex", it.hex)) }
        })
    }
    if (!ies.isNullOrEmpty()) {
        o.put("ies", JSONArray().apply {
            ies.forEach { put(JSONObject().put("id", it.id).put("hex", it.hex)) }
        })
    }
    o.putValue("ap_name", apName)
    o.putValue("ap_name_source", apNameSource)
    o.putValue("beacon_radio", beaconRadio)
    o.putValue("beacon_label", beaconLabel)
    o.putValue("beacon_x", beaconX)
    o.putValue("beacon_y", beaconY)
    o.putValue("beacon_floor", beaconFloor)
    o.putValue("beacon_version", beaconVersion)
    o.putValue("beacon_position", beaconPosition)
    o.putValue("beacon_position_reason", beaconPositionReason)
    o.putValue("punct_bitmap", punctBitmap)
    return o
}

private fun BssidObs.Companion.parse(o: JSONObject): BssidObs {
    val chains = if (o.has("chains")) {
        val arr = o.getJSONArray("chains")
        (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            ChainRssi(c.getInt("id"), c.getInt("rssi"))
        }
    } else {
        null
    }
    val rnr = if (o.has("rnr")) {
        val arr = o.getJSONArray("rnr")
        (0 until arr.length()).map { RnrNeighbor.parse(arr.getJSONObject(it)) }
    } else {
        null
    }
    val mbssid = if (o.has("mbssid")) {
        val arr = o.getJSONArray("mbssid")
        (0 until arr.length()).map {
            val m = arr.getJSONObject(it)
            MbssidProfile(m.getString("bssid"), m.optStringOrNull("ssid"))
        }
    } else {
        null
    }
    return BssidObs(
        bssid = o.getString("bssid"),
        rssi = o.getInt("rssi"),
        freqMhz = o.getInt("freq_mhz"),
        heardUs = o.getLong("heard_us"),
        ssid = o.optStringOrNull("ssid"),
        channelWidth = o.optStringOrNull("channel_width"),
        centerFreq0Mhz = o.optIntOrNull("center_freq0_mhz"),
        centerFreq1Mhz = o.optIntOrNull("center_freq1_mhz"),
        standard = o.optStringOrNull("standard"),
        capabilities = o.optStringOrNull("capabilities"),
        chains = chains,
        rnr = rnr,
        mbssid = mbssid,
        mld = o.optStringOrNull("mld"),
        rtt = if (o.has("rtt")) RttFix.parse(o.getJSONObject("rtt")) else null,
        rangeUwb = if (o.has("range_uwb")) RangeUwb.parse(o.getJSONObject("range_uwb")) else null,
        vendor = if (o.has("vendor")) {
            val arr = o.getJSONArray("vendor")
            (0 until arr.length()).map {
                val v = arr.getJSONObject(it)
                VendorIe(v.getInt("id"), v.getString("hex"))
            }.takeIf { it.isNotEmpty() }
        } else {
            null
        },
        ies = if (o.has("ies")) {
            val arr = o.getJSONArray("ies")
            (0 until arr.length()).map {
                val v = arr.getJSONObject(it)
                VendorIe(v.getInt("id"), v.getString("hex"))
            }.takeIf { it.isNotEmpty() }
        } else {
            null
        },
        apName = o.optStringOrNull("ap_name"),
        apNameSource = o.optStringOrNull("ap_name_source"),
        beaconRadio = o.optStringOrNull("beacon_radio"),
        beaconLabel = o.optStringOrNull("beacon_label"),
        beaconX = o.optDoubleOrNull("beacon_x"),
        beaconY = o.optDoubleOrNull("beacon_y"),
        beaconFloor = o.optStringOrNull("beacon_floor"),
        beaconVersion = o.optStringOrNull("beacon_version"),
        beaconPosition = o.optStringOrNull("beacon_position"),
        beaconPositionReason = o.optStringOrNull("beacon_position_reason"),
        outOfPlan = if (o.optBoolOrNull("out_of_plan") == true) true else null,
        punctBitmap = o.optIntOrNull("punct_bitmap"),
    )
}

private fun RnrNeighbor.toJson(): JSONObject {
    val o = JSONObject()
    o.putValue("bssid", bssid)
    o.putValue("short_ssid", shortSsid)
    o.put("op_class", opClass)
    o.put("channel", channel)
    o.putValue("colocated", colocated)
    o.putValue("same_ssid", sameSsid)
    o.putValue("ess_colocated", essColocated)
    return o
}

private fun RnrNeighbor.Companion.parse(o: JSONObject) = RnrNeighbor(
    bssid = o.optStringOrNull("bssid"),
    shortSsid = o.optLongOrNull("short_ssid"),
    opClass = o.getInt("op_class"),
    channel = o.getInt("channel"),
    colocated = o.optBoolOrNull("colocated"),
    sameSsid = o.optBoolOrNull("same_ssid"),
    essColocated = o.optBoolOrNull("ess_colocated"),
)

private fun RttFix.toJson(): JSONObject {
    val o = JSONObject()
    o.put("status", status)
    o.putValue("distance_m", distanceM)
    o.putValue("distance_stddev_m", distanceStddevM)
    o.putValue("attempts", attempts)
    o.putValue("successes", successes)
    o.putValue("11mc", mc)
    o.putValue("11az", az)
    o.putValue("via_bssid", viaBssid)
    if (latitude != null && longitude != null) {
        val loc = JSONObject().put("latitude", latitude).put("longitude", longitude)
        loc.putValue("altitude_m", altitudeM)
        o.put("responder_location", loc)
    }
    return o
}

private fun RttFix.Companion.parse(o: JSONObject): RttFix {
    val loc = if (o.has("responder_location")) o.getJSONObject("responder_location") else null
    return RttFix(
        status = o.getString("status"),
        distanceM = o.optDoubleOrNull("distance_m"),
        distanceStddevM = o.optDoubleOrNull("distance_stddev_m"),
        attempts = o.optIntOrNull("attempts"),
        successes = o.optIntOrNull("successes"),
        mc = o.optBoolOrNull("11mc"),
        az = o.optBoolOrNull("11az"),
        latitude = loc?.optDoubleOrNull("latitude"),
        longitude = loc?.optDoubleOrNull("longitude"),
        altitudeM = loc?.optDoubleOrNull("altitude_m"),
        viaBssid = o.optStringOrNull("via_bssid"),
    )
}

private fun Fix.toJson(): JSONObject {
    val o = JSONObject()
    o.put("lat", lat)
    o.put("lon", lon)
    o.putValue("accuracy_m", accuracyM)
    o.putValue("altitude_m", altitudeM)
    o.putValue("speed_mps", speedMps)
    o.putValue("bearing_deg", bearingDeg)
    if (bearingDeg != null) o.put("bearing_frame", "true_north")
    o.putValue("time_ms", timeMs)
    o.putValue("vertical_accuracy_m", verticalAccuracyM)
    o.putValue("speed_accuracy_mps", speedAccuracyMps)
    o.putValue("bearing_accuracy_deg", bearingAccuracyDeg)
    if (mock != null) o.put("mock", mock)
    o.putValue("source", source)
    o.putValue("elapsed_realtime_ms", elapsedRealtimeMs)
    o.putValue("rtcm_shift_east_m", rtcmShiftEastM)
    o.putValue("rtcm_shift_north_m", rtcmShiftNorthM)
    o.putValue("rtcm_shift_up_m", rtcmShiftUpM)
    return o
}

private fun Fix.Companion.parse(o: JSONObject) = Fix(
    lat = o.getDouble("lat"),
    lon = o.getDouble("lon"),
    accuracyM = o.optDoubleOrNull("accuracy_m"),
    altitudeM = o.optDoubleOrNull("altitude_m"),
    speedMps = o.optDoubleOrNull("speed_mps"),
    bearingDeg = o.optDoubleOrNull("bearing_deg"),
    timeMs = o.optLongOrNull("time_ms"),
    verticalAccuracyM = o.optDoubleOrNull("vertical_accuracy_m"),
    speedAccuracyMps = o.optDoubleOrNull("speed_accuracy_mps"),
    bearingAccuracyDeg = o.optDoubleOrNull("bearing_accuracy_deg"),
    mock = o.optBoolOrNull("mock"),
    source = o.optStringOrNull("source"),
    elapsedRealtimeMs = o.optLongOrNull("elapsed_realtime_ms"),
    rtcmShiftEastM = o.optDoubleOrNull("rtcm_shift_east_m"),
    rtcmShiftNorthM = o.optDoubleOrNull("rtcm_shift_north_m"),
    rtcmShiftUpM = o.optDoubleOrNull("rtcm_shift_up_m"),
)

private fun GnssFix.toJson(): JSONObject {
    val o = JSONObject()
    o.put("time_nanos", timeNanos)
    o.putValue("full_bias_nanos", fullBiasNanos)
    o.putValue("bias_nanos", biasNanos)
    for ((name, sats) in byConstellation) {
        o.put(name, JSONArray().apply { sats.forEach { put(it.toJson()) } })
    }
    return o
}

private fun GnssSat.toJson(): JSONObject {
    val o = JSONObject()
    o.put("svid", svid)
    o.put("signal_dbhz", signalDbhz)
    o.put("pseudorange_m", pseudorangeM)
    o.put("pseudorange_rate_mps", pseudorangeRateMps)
    o.put("received_sv_time_ns", receivedSvTimeNs)
    o.put("received_sv_time_uncertainty_ns", receivedSvTimeUncertaintyNs)
    o.put("state", state)
    o.put("time_offset_ns", timeOffsetNs)
    o.putValue("used", used)
    o.putValue("adr_m", adrM)
    o.putValue("adr_uncertainty_m", adrUncertaintyM)
    o.putValue("carrier_hz", carrierHz)
    o.putValue("azimuth_deg", azimuthDeg)
    o.putValue("elevation_deg", elevationDeg)
    return o
}

private val CONSTELLATIONS = listOf("gps", "glonass", "galileo", "beidou", "qzss", "sbas", "irnss")

private fun GnssFix.Companion.parse(o: JSONObject): GnssFix {
    val map = linkedMapOf<String, List<GnssSat>>()
    for (name in CONSTELLATIONS) {
        if (!o.has(name)) continue
        val arr = o.getJSONArray(name)
        map[name] = (0 until arr.length()).map { GnssSat.parse(arr.getJSONObject(it)) }
    }
    return GnssFix(
        timeNanos = o.getLong("time_nanos"),
        fullBiasNanos = o.optLongOrNull("full_bias_nanos"),
        biasNanos = o.optDoubleOrNull("bias_nanos"),
        byConstellation = map,
    )
}

private fun GnssSat.Companion.parse(o: JSONObject) = GnssSat(
    svid = o.getInt("svid"),
    signalDbhz = o.getDouble("signal_dbhz"),
    pseudorangeM = o.getDouble("pseudorange_m"),
    pseudorangeRateMps = o.getDouble("pseudorange_rate_mps"),
    receivedSvTimeNs = o.getLong("received_sv_time_ns"),
    receivedSvTimeUncertaintyNs = o.getLong("received_sv_time_uncertainty_ns"),
    state = o.getInt("state"),
    timeOffsetNs = o.getDouble("time_offset_ns"),
    used = o.optBoolOrNull("used"),
    adrM = o.optDoubleOrNull("adr_m"),
    adrUncertaintyM = o.optDoubleOrNull("adr_uncertainty_m"),
    carrierHz = o.optDoubleOrNull("carrier_hz"),
    azimuthDeg = o.optDoubleOrNull("azimuth_deg"),
    elevationDeg = o.optDoubleOrNull("elevation_deg"),
)

private fun ArFix.toJson(): JSONObject {
    val poseJson = JSONObject()
        .put("tx", pose.tx).put("ty", pose.ty).put("tz", pose.tz)
        .put("qx", pose.qx).put("qy", pose.qy).put("qz", pose.qz).put("qw", pose.qw)
    poseJson.putValue("map_qx", pose.mapQx)
    poseJson.putValue("map_qy", pose.mapQy)
    poseJson.putValue("map_qz", pose.mapQz)
    poseJson.putValue("map_qw", pose.mapQw)
    val o = JSONObject().put("tracking", tracking).put("generation", generation).put("pose", poseJson)
    o.put("pose_frame", "arcore")
    o.putValue("tracking_failure", trackingFailure)
    return o
}

private fun ArFix.Companion.parse(o: JSONObject): ArFix {
    val p = o.getJSONObject("pose")
    return ArFix(
        o.getString("tracking"),
        o.getInt("generation"),
        ArPose(
            p.getDouble("tx"), p.getDouble("ty"), p.getDouble("tz"),
            p.getDouble("qx"), p.getDouble("qy"), p.getDouble("qz"), p.getDouble("qw"),
            mapQx = p.optDoubleOrNull("map_qx"),
            mapQy = p.optDoubleOrNull("map_qy"),
            mapQz = p.optDoubleOrNull("map_qz"),
            mapQw = p.optDoubleOrNull("map_qw"),
        ),
        trackingFailure = o.optStringOrNull("tracking_failure"),
    )
}

private fun NorthAlignment.write(o: JSONObject) {
    o.put("generation", generation)
    o.putValue("heading", heading)
    o.put("heading_frame", headingFrame)
    o.put("source", source)
    o.putValue("heading_accuracy_rad", headingAccuracyRad)
    o.putValue("field_ut", fieldUt)
    o.putValue("field_spread_rad", fieldSpreadRad)
}

private fun StretchPlacement.write(o: JSONObject) {
    o.put("version", version)
    o.put("frame", frame)
    o.put("grade", grade)
    o.put("tx", tx)
    o.put("ty", ty)
    o.put("scale", scale)
    o.put("seqs", JSONArray().apply { seqs.forEach { put(it) } })
    o.putValue("yaw_rad", yawRad)
    o.putValue("residual_m", residualM)
    o.putValue("rejected_scale", rejectedScale)
    o.putValue("field_ut", fieldUt)
    o.putValue("heading_spread_rad", headingSpreadRad)
    o.putValue("fix_count", fixCount)
    o.putValue("span_ms", spanMs)
    o.putValue("spread_m", spreadM)
    o.putValue("accuracy_m", accuracyM)
    if (compassRejected == true) o.put("compass_rejected", true)
    o.putValue("reject_reason", rejectReason)
    if (rejected.isNotEmpty()) {
        o.put("rejected_seq", JSONArray().apply {
            rejected.forEach {
                put(JSONObject().put("seq", it.seq).put("residual_m", it.residualM).putValue("reason", it.reason))
            }
        })
    }
    if (nodes.isNotEmpty()) {
        o.put("nodes", JSONArray().apply {
            nodes.forEach { node ->
                val row = JSONObject().put("x", node.x).put("y", node.y).put("offset_m", node.offsetM)
                row.putValue("bssid", node.bssid)
                row.putValue("address", node.address)
                put(row)
            }
        })
    }
    o.putValue("rssi_offset_db", rssiOffsetDb)
    o.putValue("near_label", nearLabel)
    if (bridge == true) o.put("bridge", true)
    o.putValue("into", into)
    o.putValue("geometry", geometry)
    o.putValue("heading_drift_rad_per_m", headingDriftRadPerM)
    o.putValue("moving_count", movingCount)
    o.putValue("vertical_accuracy_m", verticalAccuracyM)
    o.putValue("stop_n_eff", stopNEff)
    o.putValue("stop_rho", stopRho)
    o.putValue("stop_source", stopSource)
}

private fun StretchPlacement.Companion.parse(o: JSONObject): StretchPlacement {
    val seqs = if (o.has("seqs")) {
        val arr = o.getJSONArray("seqs")
        (0 until arr.length()).map { arr.getInt(it) }
    } else {
        emptyList()
    }
    return StretchPlacement(
        version = o.optInt("version", 1),
        frame = o.optString("frame"),
        grade = o.optString("grade", GRADE_UNPLACED),
        tx = o.optDouble("tx", 0.0),
        ty = o.optDouble("ty", 0.0),
        scale = o.optDouble("scale", 1.0),
        seqs = seqs,
        yawRad = o.optDoubleOrNull("yaw_rad"),
        residualM = o.optDoubleOrNull("residual_m"),
        rejectedScale = o.optDoubleOrNull("rejected_scale"),
        fieldUt = o.optDoubleOrNull("field_ut"),
        headingSpreadRad = o.optDoubleOrNull("heading_spread_rad"),
        fixCount = o.optIntOrNull("fix_count"),
        spanMs = o.optLongOrNull("span_ms"),
        spreadM = o.optDoubleOrNull("spread_m"),
        accuracyM = o.optDoubleOrNull("accuracy_m"),
        compassRejected = if (o.optBoolOrNull("compass_rejected") == true) true else null,
        rejectReason = o.optStringOrNull("reject_reason"),
        rejected = if (o.has("rejected_seq")) {
            val arr = o.getJSONArray("rejected_seq")
            (0 until arr.length()).map { index ->
                val row = arr.getJSONObject(index)
                RejectedFix(row.getInt("seq"), row.optDouble("residual_m", 0.0), row.optStringOrNull("reason"))
            }
        } else {
            emptyList()
        },
        nodes = if (o.has("nodes")) {
            val arr = o.getJSONArray("nodes")
            (0 until arr.length()).map { index ->
                val row = arr.getJSONObject(index)
                SolvedNode(
                    bssid = row.optStringOrNull("bssid"),
                    address = row.optStringOrNull("address"),
                    x = row.optDouble("x", 0.0),
                    y = row.optDouble("y", 0.0),
                    offsetM = row.optDouble("offset_m", 0.0),
                )
            }
        } else {
            emptyList()
        },
        rssiOffsetDb = o.optDoubleOrNull("rssi_offset_db"),
        nearLabel = o.optStringOrNull("near_label"),
        bridge = if (o.optBoolOrNull("bridge") == true) true else null,
        into = o.optStringOrNull("into"),
        geometry = o.optStringOrNull("geometry"),
        headingDriftRadPerM = o.optDoubleOrNull("heading_drift_rad_per_m"),
        movingCount = o.optIntOrNull("moving_count"),
        verticalAccuracyM = o.optDoubleOrNull("vertical_accuracy_m"),
        stopNEff = o.optDoubleOrNull("stop_n_eff"),
        stopRho = o.optDoubleOrNull("stop_rho"),
        stopSource = o.optStringOrNull("stop_source"),
    )
}

private fun NorthAlignment.Companion.parse(o: JSONObject) = NorthAlignment(
    generation = o.getInt("generation"),
    heading = o.optDoubleOrNull("heading"),
    headingFrame = o.optString("heading_frame", "magnetic"),
    source = o.optString("source", "magnetic"),
    headingAccuracyRad = o.optDoubleOrNull("heading_accuracy_rad"),
    fieldUt = o.optDoubleOrNull("field_ut"),
    fieldSpreadRad = o.optDoubleOrNull("field_spread_rad"),
)

private fun StepSample.toJson(): JSONObject {
    val o = JSONObject()
    o.put("raw", raw)
    o.putValue("heading", heading)
    o.put("step_length_m", stepLengthM)
    o.put("x", x)
    o.put("y", y)
    if (flags != 0) o.put("flags", flags)
    return o
}

private fun StepSample.Companion.parse(o: JSONObject) = StepSample(
    raw = o.getLong("raw"),
    heading = o.optDoubleOrNull("heading"),
    stepLengthM = o.getDouble("step_length_m"),
    x = o.getDouble("x"),
    y = o.getDouble("y"),
    flags = o.optInt("flags", 0),
)

private fun BlePlacement.toJson(): JSONObject {
    val o = JSONObject()
    o.put("kind", kind)
    o.putValue("uuid", uuid)
    o.putValue("major", major)
    o.putValue("minor", minor)
    o.putValue("measured_power", measuredPower)
    o.putValue("namespace", namespace)
    o.putValue("instance", instance)
    o.putValue("latitude", latitude)
    o.putValue("longitude", longitude)
    o.putValue("north_m", northM)
    o.putValue("east_m", eastM)
    o.putValue("tx_power", txPower)
    o.putValue("floor", floor)
    o.putValue("altitude_m", altitudeM)
    o.putValue("stationary", stationary)
    o.putValue("precision", precision)
    return o
}

private fun BlePlacement.Companion.parse(o: JSONObject) = BlePlacement(
    kind = o.getString("kind"),
    uuid = o.optStringOrNull("uuid"),
    major = o.optIntOrNull("major"),
    minor = o.optIntOrNull("minor"),
    measuredPower = o.optIntOrNull("measured_power"),
    namespace = o.optStringOrNull("namespace"),
    instance = o.optStringOrNull("instance"),
    latitude = o.optDoubleOrNull("latitude"),
    longitude = o.optDoubleOrNull("longitude"),
    northM = o.optDoubleOrNull("north_m"),
    eastM = o.optDoubleOrNull("east_m"),
    txPower = o.optIntOrNull("tx_power"),
    floor = o.optIntOrNull("floor"),
    altitudeM = o.optDoubleOrNull("altitude_m"),
    stationary = o.optBoolOrNull("stationary"),
    precision = o.optIntOrNull("precision"),
)

private fun BleSighting.toJson(): JSONObject {
    val o = JSONObject()
    o.put("address", address)
    o.put("rssi", rssi)
    o.putValue("tx_power", txPower)
    if (placement != null) o.put("placement", placement.toJson())
    o.putValue("adv", adv)
    o.putValue("mono_us", eventMonoUs)
    o.putValue("is_connectable", connectable)
    o.putValue("primary_phy", primaryPhy)
    o.putValue("secondary_phy", secondaryPhy)
    o.putValue("advertising_sid", advertisingSid)
    o.putValue("scan_tx_power", scanTxPower)
    o.putValue("periodic_advertising_interval", periodicInterval)
    o.putValue("data_status", dataStatus)
    if (duringPause == true) o.put("during_pause", true)
    return o
}

private fun parseBleAds(arr: JSONArray): List<BleSighting>? {
    val ads = ArrayList<BleSighting>(arr.length())
    for (i in 0 until arr.length()) {
        val sighting = BleSighting.parseAdvert(arr.getJSONObject(i), eventTime = true) ?: continue
        ads.add(sighting)
    }
    return ads.takeIf { it.isNotEmpty() }
}

private fun BleSighting.Companion.parse(o: JSONObject): BleSighting? = parseAdvert(o, eventTime = false)

private fun BleSighting.Companion.parseAdvert(o: JSONObject, eventTime: Boolean): BleSighting? {
    if (!o.has("address") || !o.has("rssi")) return null
    val placement = if (o.has("placement")) BlePlacement.parse(o.getJSONObject("placement")) else null
    val adv = o.optStringOrNull("adv")
    if (placement == null && adv == null) return null
    return BleSighting(
        address = o.getString("address"),
        rssi = o.getInt("rssi"),
        txPower = o.optIntOrNull("tx_power"),
        placement = placement,
        adv = adv,
        eventMonoUs = if (eventTime) o.optLongOrNull("mono_us") else null,
        connectable = o.optBoolOrNull("is_connectable"),
        primaryPhy = o.optIntOrNull("primary_phy"),
        secondaryPhy = o.optIntOrNull("secondary_phy"),
        advertisingSid = o.optIntOrNull("advertising_sid"),
        scanTxPower = o.optIntOrNull("scan_tx_power"),
        periodicInterval = o.optIntOrNull("periodic_advertising_interval"),
        dataStatus = o.optIntOrNull("data_status"),
        duringPause = if (o.optBoolOrNull("during_pause") == true) true else null,
    )
}

private fun UwbSighting.toJson(): JSONObject {
    val o = JSONObject()
    o.put("address", address)
    o.putValue("distance_m", distanceM)
    o.putValue("rssi", rssi)
    appendAngles(o)
    return o
}

private fun UwbSighting.writeResult(o: JSONObject) {
    o.put("address", address)
    o.putValue("distance_m", distanceM)
    appendAngles(o)
}

private fun UwbSighting.appendAngles(o: JSONObject) {
    o.putValue("azimuth_deg", azimuthDeg)
    if (azimuthDeg != null) o.put("azimuth_frame", "phone")
    o.putValue("elevation_deg", elevationDeg)
    if (elevationDeg != null) o.put("elevation_frame", "phone")
    o.putValue("heading", heading)
    o.putValue("map_azimuth_deg", mapAzimuthDeg)
    if (orientQx != null && orientQy != null && orientQz != null && orientQw != null) {
        o.put("orient_qx", orientQx)
        o.put("orient_qy", orientQy)
        o.put("orient_qz", orientQz)
        o.put("orient_qw", orientQw)
        o.put("orient_frame", orientFrame ?: "magnetic")
    }
}

private fun UwbSighting.Companion.parseResult(o: JSONObject) = UwbSighting(
    address = o.getString("address"),
    distanceM = o.optDoubleOrNull("distance_m"),
    azimuthDeg = o.optDoubleOrNull("azimuth_deg"),
    elevationDeg = o.optDoubleOrNull("elevation_deg"),
    heading = o.optDoubleOrNull("heading"),
    mapAzimuthDeg = o.optDoubleOrNull("map_azimuth_deg"),
    orientQx = o.optDoubleOrNull("orient_qx"),
    orientQy = o.optDoubleOrNull("orient_qy"),
    orientQz = o.optDoubleOrNull("orient_qz"),
    orientQw = o.optDoubleOrNull("orient_qw"),
    orientFrame = o.optStringOrNull("orient_frame"),
)

private fun LocationSnapshot.write(o: JSONObject) {
    if (gpsUpdating == false) o.put("gps_updating", false)
    if (arcoreUpdating == false) o.put("arcore_updating", false)
    if (stepsUpdating == false) o.put("steps_updating", false)
    gps?.let { o.put("gps", it.toJson()) }
    gnss?.let { o.put("gnss", it.toJson()) }
    arcore?.let { o.put("arcore", it.toJson()) }
    steps?.let { o.put("steps", it.toJson()) }
    o.putValue("baro", baroHpa)
    if (uwb != null) o.put("uwb", JSONArray().apply { uwb.forEach { put(it.toJson()) } })
    if (ble != null) o.put("ble", JSONArray().apply { ble.forEach { put(it.toJson()) } })
    o.putValue("heading", heading)
    o.putValue("heading_frame", headingFrame ?: if (heading != null) "magnetic" else null)
    o.putValue("heading_accuracy_rad", headingAccuracyRad)
    o.putValue("declination_deg", declinationDeg)
    o.putValue("declination_lat", declinationLat)
    o.putValue("declination_lon", declinationLon)
    o.putValue("declination_alt_m", declinationAltM)
    o.putValue("declination_time_ms", declinationTimeMs)
    o.putValue("declination_source", declinationSource)
    o.putValue("declination_accuracy_m", declinationAccuracyM)
    if (declinationUnknown) o.put("declination", "unknown")
    o.putValue("good_source", goodSource)
    o.putValue("step_drift_m", stepDriftM)
    o.putValue("gps_east_m", gpsEastM)
    o.putValue("gps_north_m", gpsNorthM)
    o.putValue("anchor_error_m", anchorErrorM)
    o.putValue("ar_backtrack_m", arBacktrackM)
    compass?.write(o)
}

private fun LocationSnapshot.Companion.parse(o: JSONObject, pose: Boolean = true): LocationSnapshot? {
    val gnss = if (o.opt("gnss") is JSONObject) GnssFix.parse(o.getJSONObject("gnss")) else null
    val uwb = if (o.opt("uwb") is JSONArray) {
        val arr = o.getJSONArray("uwb")
        (0 until arr.length()).map {
            val u = arr.getJSONObject(it)
            UwbSighting(
                u.getString("address"),
                u.optDoubleOrNull("distance_m"),
                u.optIntOrNull("rssi"),
                u.optDoubleOrNull("azimuth_deg"),
                u.optDoubleOrNull("elevation_deg"),
                u.optDoubleOrNull("heading"),
                u.optDoubleOrNull("map_azimuth_deg"),
                orientQx = u.optDoubleOrNull("orient_qx"),
                orientQy = u.optDoubleOrNull("orient_qy"),
                orientQz = u.optDoubleOrNull("orient_qz"),
                orientQw = u.optDoubleOrNull("orient_qw"),
                orientFrame = u.optStringOrNull("orient_frame"),
            )
        }
    } else {
        null
    }
    val ble = if (o.opt("ble") is JSONArray) {
        val arr = o.getJSONArray("ble")
        (0 until arr.length()).mapNotNull { BleSighting.parse(arr.getJSONObject(it)) }.takeIf { it.isNotEmpty() }
    } else {
        null
    }
    val headingFrame = if (pose) o.optStringOrNull("heading_frame") else null
    val snap = LocationSnapshot(
        gps = if (o.opt("gps") is JSONObject) Fix.parse(o.getJSONObject("gps")) else null,
        gnss = gnss,
        arcore = if (o.opt("arcore") is JSONObject) ArFix.parse(o.getJSONObject("arcore")) else null,
        steps = if (o.opt("steps") is JSONObject) StepSample.parse(o.getJSONObject("steps")) else null,
        baroHpa = o.optDoubleOrNull("baro"),
        uwb = uwb,
        ble = ble,
        gpsUpdating = o.optBoolOrNull("gps_updating"),
        arcoreUpdating = o.optBoolOrNull("arcore_updating"),
        stepsUpdating = o.optBoolOrNull("steps_updating"),
        heading = if (headingFrame != null) o.optDoubleOrNull("heading") else null,
        headingFrame = headingFrame,
        headingAccuracyRad = if (pose) o.optDoubleOrNull("heading_accuracy_rad") else null,
        declinationDeg = if (pose) o.optDoubleOrNull("declination_deg") else null,
        declinationLat = if (pose) o.optDoubleOrNull("declination_lat") else null,
        declinationLon = if (pose) o.optDoubleOrNull("declination_lon") else null,
        declinationAltM = if (pose) o.optDoubleOrNull("declination_alt_m") else null,
        declinationTimeMs = if (pose) o.optLongOrNull("declination_time_ms") else null,
        declinationSource = if (pose) o.optStringOrNull("declination_source") else null,
        declinationAccuracyM = if (pose) o.optDoubleOrNull("declination_accuracy_m") else null,
        declinationUnknown = pose && o.optStringOrNull("declination") == "unknown",
        goodSource = if (pose) o.optStringOrNull("good_source") else null,
        stepDriftM = if (pose) o.optDoubleOrNull("step_drift_m") else null,
        gpsEastM = if (pose) o.optDoubleOrNull("gps_east_m") else null,
        gpsNorthM = if (pose) o.optDoubleOrNull("gps_north_m") else null,
        anchorErrorM = if (pose) o.optDoubleOrNull("anchor_error_m") else null,
        arBacktrackM = if (pose) o.optDoubleOrNull("ar_backtrack_m") else null,
        compass = if (pose) CompassReading.parse(o) else null,
    )
    val empty = snap.gps == null && snap.gnss == null &&
        snap.arcore == null && snap.steps == null && snap.baroHpa == null && snap.uwb == null &&
        snap.ble == null && snap.gpsUpdating == null &&
        snap.arcoreUpdating == null && snap.stepsUpdating == null &&
        snap.heading == null && snap.headingFrame == null && snap.goodSource == null &&
        snap.stepDriftM == null && snap.gpsEastM == null && snap.gpsNorthM == null &&
        snap.anchorErrorM == null && snap.arBacktrackM == null && snap.compass == null &&
        snap.declinationDeg == null && snap.declinationLat == null && snap.declinationLon == null &&
        snap.declinationAltM == null && snap.declinationTimeMs == null &&
        snap.declinationSource == null && snap.declinationAccuracyM == null && !snap.declinationUnknown
    return if (empty) null else snap
}

private fun Association.write(o: JSONObject) {
    val body = JSONObject()
    body.put("associated", associated)
    if (ssidUnreadable == true) body.put("ssid_unreadable", true)
    body.putValue("ssid", ssid)
    body.putValue("bssid", bssid)
    body.putValue("rssi", rssi)
    body.putValue("freq_mhz", freqMhz)
    if (addresses != null) {
        body.put("addresses", JSONArray().apply {
            addresses.forEach {
                put(
                    JSONObject()
                        .put("address", it.address)
                        .put("prefix_length", it.prefixLength)
                        .put("scope", it.scope),
                )
            }
        })
    }
    body.putValue("ptr", ptr)
    body.putValue("ptr_outcome", ptrOutcome)
    body.putValue("ptr_reason", ptrReason)
    body.putValue("domains", domains)
    body.putValue("dhcp_outcome", dhcpOutcome)
    if (dhcp != null) {
        body.put("dhcp", JSONArray().apply {
            dhcp.forEach {
                put(
                    JSONObject()
                        .put("side", it.side)
                        .put("id", it.id)
                        .put("hex", it.hex)
                        .putValue("text", it.text),
                )
            }
        })
    }
    body.putValue("dhcp_hostname", dhcpHostname)
    if (dhcpHostnameUnavailable == true) body.put("dhcp_hostname_unavailable", true)
    o.put("association", body)
}

private fun Association.Companion.parse(o: JSONObject): Association {
    val addresses = if (o.has("addresses")) {
        val arr = o.getJSONArray("addresses")
        (0 until arr.length()).map {
            val a = arr.getJSONObject(it)
            IpAddress(a.getString("address"), a.getInt("prefix_length"), a.getString("scope"))
        }
    } else {
        null
    }
    return Association(
        associated = o.getBoolean("associated"),
        ssidUnreadable = if (o.optBoolOrNull("ssid_unreadable") == true) true else null,
        ssid = o.optStringOrNull("ssid"),
        bssid = o.optStringOrNull("bssid"),
        rssi = o.optIntOrNull("rssi"),
        freqMhz = o.optIntOrNull("freq_mhz"),
        addresses = addresses,
        ptr = o.optStringOrNull("ptr"),
        ptrOutcome = o.optStringOrNull("ptr_outcome"),
        ptrReason = o.optStringOrNull("ptr_reason"),
        domains = o.optStringOrNull("domains"),
        dhcpOutcome = o.optStringOrNull("dhcp_outcome"),
        dhcp = if (o.has("dhcp")) parseDhcpOptions(o.getJSONArray("dhcp")) else null,
        dhcpHostname = o.optStringOrNull("dhcp_hostname"),
        dhcpHostnameUnavailable = if (o.optBoolOrNull("dhcp_hostname_unavailable") == true) true else null,
    )
}

private fun parseDhcpOptions(arr: JSONArray): List<DhcpOption> {
    val out = ArrayList<DhcpOption>()
    for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val side = item.optStringOrNull("side") ?: continue
        val id = item.optIntOrNull("id") ?: continue
        val hex = item.optStringOrNull("hex") ?: continue
        out.add(DhcpOption(side, id, hex, item.optStringOrNull("text")))
    }
    return out
}

/** A delivery is fresh when its (bssid, heard_us) list differs from the previous one. The first list is fresh. */
fun isFreshResultList(previous: List<Pair<String, Long>>?, next: List<Pair<String, Long>>): Boolean {
    if (previous == null) return true
    return previous != next.sortedWith(compareBy({ it.first }, { it.second }))
}

fun resultListKey(next: List<Pair<String, Long>>): List<Pair<String, Long>> {
    return next.sortedWith(compareBy({ it.first }, { it.second }))
}

/** A delivery after a new startScan is cached when the (bssid, heard_us) list matches. It is not dropped. */
fun deliveryCached(previous: List<Pair<String, Long>>?, next: List<Pair<String, Long>>): Boolean {
    if (previous == null) return false
    return !isFreshResultList(previous, next)
}

/**
 * One open scan attempt accepts one broadcast. A second broadcast before the next
 * startScan writes nothing. The next open accepts again.
 */
class ScanAttemptGate {
    private val lock = Object()
    private var open = false
    private var taken = false
    var resultsUpdated: Boolean = false
        private set

    fun openAttempt() = synchronized(lock) {
        open = true
        taken = false
        resultsUpdated = false
    }

    fun closeAttempt() = synchronized(lock) {
        open = false
        taken = false
    }

    /** @return true when this broadcast is the delivery for the open attempt. */
    fun onBroadcast(updated: Boolean): Boolean = synchronized(lock) {
        if (!open || taken) return false
        taken = true
        resultsUpdated = updated
        lock.notifyAll()
        true
    }

    fun awaitDelivery(deadlineElapsedMs: Long, stillRunning: () -> Boolean): Boolean = synchronized(lock) {
        while (open && !taken && stillRunning() && AppClock.monoMs() < deadlineElapsedMs) {
            val remain = deadlineElapsedMs - AppClock.monoMs()
            if (remain <= 0) break
            try {
                AppClock.wait(lock, remain)
            } catch (_: InterruptedException) {
            }
        }
        taken && open
    }

    fun cancel() = synchronized(lock) {
        open = false
        lock.notifyAll()
    }
}

/** A refused startScan waits out the throttle interval only while scan throttling is on. */
fun retryWaitMs(refused: Boolean, throttled: Boolean, pauseMs: Long): Long {
    if (refused && throttled) return WalkConstants.THROTTLE_RETRY_MS
    return pauseMs
}

const val REDACTED_BSSID = "02:00:00:00:00:00"
const val UNKNOWN_SSID = "<unknown ssid>"

/** Drops surrounding quotes. `<unknown ssid>` and a blank name are omitted. */
fun unquotedSsid(raw: String?): String? {
    var text = raw?.trim() ?: return null
    if (text.length >= 2 && text.first() == '"' && text.last() == '"') {
        text = text.substring(1, text.length - 1)
    }
    if (text.isEmpty() || text == UNKNOWN_SSID) return null
    return text
}

fun addressScope(host: String): String {
    val address = java.net.InetAddress.getByName(host)
    if (address.isLinkLocalAddress) return "link-local"
    if (address is java.net.Inet6Address) {
        val first = address.address[0].toInt() and 0xff
        if (first and 0xfe == 0xfc) return "unique-local"
        return "global"
    }
    val b = address.address
    val a0 = b[0].toInt() and 0xff
    val a1 = b[1].toInt() and 0xff
    if (a0 == 10 || (a0 == 192 && a1 == 168) || (a0 == 172 && a1 in 16..31) || (a0 == 100 && a1 in 64..127)) {
        return "unique-local"
    }
    return "global"
}

/** Drops the redacted BSSID and unknown SSID. An associated network with no readable SSID stays associated. */
fun associationFacts(
    connected: Boolean,
    ssid: String?,
    bssid: String?,
    rssi: Int?,
    freqMhz: Int?,
    addresses: List<IpAddress>,
): Association {
    if (!connected) return Association(associated = false)
    val cleanSsid = unquotedSsid(ssid)
    var cleanBssid = bssid?.trim()?.lowercase()
    if (cleanBssid.isNullOrEmpty() || cleanBssid == REDACTED_BSSID) cleanBssid = null
    return Association(
        associated = true,
        ssidUnreadable = if (cleanSsid == null) true else null,
        ssid = cleanSsid,
        bssid = cleanBssid,
        rssi = rssi,
        freqMhz = freqMhz?.takeIf { it > 0 },
        addresses = addresses.takeIf { it.isNotEmpty() },
    )
}

/** Holds the scan line until ranging finishes. When the device cannot range, writes immediately. */
class ScanHold {
    fun submit(canRange: Boolean, writeNow: () -> Unit, startRanging: (onDone: () -> Unit) -> Unit) {
        if (!canRange) writeNow() else startRanging(writeNow)
    }
}
