package com.davidlang.wifimapper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** One Ebyte range line. `distance_cm` is the integer the module sent. Not a `uwb` or `rtt` record. */
data class ModuleRange(
    val raw: String,
    val qual: String,
    val address: String? = null,
    val distanceCm: Int? = null,
    val distanceM: Double? = null,
    val db: Int? = null,
    val slot: Int? = null,
    val role: String? = null,
    val buffered: Boolean? = null,
    val stale: Boolean? = null,
    val setId: String? = null,
) {
    fun write(o: JSONObject) {
        o.put("raw", raw)
        o.put("qual", qual)
        o.putValue("address", address)
        o.putValue("distance_cm", distanceCm)
        o.putValue("distance_m", distanceM)
        o.putValue("db", db)
        o.putValue("slot", slot)
        o.putValue("role", role)
        if (buffered == true) o.put("buffered", true)
        if (stale == true) o.put("stale", true)
        o.putValue("set_id", setId)
    }

    companion object {
        fun parse(o: JSONObject): ModuleRange {
            return ModuleRange(
                raw = o.optStringOrNull("raw").orEmpty(),
                qual = o.optStringOrNull("qual") ?: "ok",
                address = o.optStringOrNull("address"),
                distanceCm = o.optIntOrNull("distance_cm"),
                distanceM = o.optDoubleOrNull("distance_m"),
                db = o.optIntOrNull("db"),
                slot = o.optIntOrNull("slot"),
                role = o.optStringOrNull("role"),
                buffered = if (o.optBoolOrNull("buffered") == true) true else null,
                stale = if (o.optBoolOrNull("stale") == true) true else null,
                setId = o.optStringOrNull("set_id"),
            )
        }
    }
}

private val BASE_LINE = Regex("""P(\d),([0-9A-Fa-f]{4}),(-?\d+)cm,(-?\d+)dB""")
private val TAG_LINE = Regex("""P,([0-9A-Fa-f]{4}),(-?\d+)cm""")
private val ROLE_REPLY = Regex("""ROLE:(\d+)""")
private val RN_REPLY = Regex("""RESPONDER_NUM:(\d+)""")
private val INTV_REPLY = Regex("""INTV:(\d+)""")
private val SRC_REPLY = Regex("""SRC_ADDR:([0-9A-Fa-f]{4})""")
private val CH_REPLY = Regex("""CH:(\d+)""")
private val VERSION_REPLY = Regex("""VERSION:(\S+)""")
private val MODULE_CHARSET = Charset.forName("ISO-8859-1")

/** Byte-swapped 4-hex address, as the module prints it. `0200` is tag `0002`. */
internal fun moduleAddress(printed: String): String {
    val hex = printed.lowercase()
    return "ebyte:" + hex.substring(2, 4) + hex.substring(0, 2)
}

/**
 * Strict whole-line match. A spliced fragment is `unparsed` and is kept.
 * `0cm` is kept with `qual` `zero`. AT replies are not range lines.
 */
internal fun parseModuleLine(text: String): ModuleRange? {
    val line = text.trim('\r', '\n')
    if (line.isEmpty()) return null
    if (line == "AT_MODE" || line == "+OK" || line.startsWith("+ERROR") ||
        line.startsWith("VERSION:") || line.startsWith("AT+") ||
        line.startsWith("ROLE:") || line.startsWith("SRC_ADDR:") ||
        line.startsWith("DST_ADDR") || line.startsWith("RESPONDER_NUM:") ||
        line.startsWith("CH:") || line.startsWith("INTV:")
    ) return null
    val base = BASE_LINE.matchEntire(line)
    if (base != null) {
        val cm = base.groupValues[3].toInt()
        return ModuleRange(
            raw = line,
            qual = if (cm == 0) "zero" else "ok",
            address = moduleAddress(base.groupValues[2]),
            distanceCm = cm,
            distanceM = cm / 100.0,
            db = base.groupValues[4].toInt(),
            slot = base.groupValues[1].toInt(),
            role = "base",
        )
    }
    val tag = TAG_LINE.matchEntire(line)
    if (tag != null) {
        val cm = tag.groupValues[2].toInt()
        return ModuleRange(
            raw = line,
            qual = if (cm == 0) "zero" else "ok",
            address = moduleAddress(tag.groupValues[1]),
            distanceCm = cm,
            distanceM = cm / 100.0,
            role = "tag",
        )
    }
    return ModuleRange(raw = line, qual = "unparsed")
}

/**
 * Saved USB serials. A permitted serial in this set opens with no plug instruction.
 * Any other serial is identified only during a plug-in window.
 * The handshake is not decided here. The opener still runs it.
 */
internal class ModuleGate(known: Set<String> = emptySet()) {
    private val known = known.toMutableSet()

    fun knownSerials(): Set<String> = known.toSet()

    fun isKnown(serial: String): Boolean = serial.isNotEmpty() && serial in known

    fun remember(serial: String) {
        if (serial.isNotEmpty()) known += serial
    }
}

/**
 * Device names that attach during one plug-in window.
 * [begin] opens the window. Names in [alreadyPresent] are not arrivals.
 * [arm] starts the clock. Until then an attach still counts.
 * An attach at or after the deadline does not join the window in progress.
 * [detach] drops that name, so one module that leaves and enumerates again is one arrival,
 * and a second arrival is still probed after the first one leaves.
 * [beginGap] records attaches while the reader is waiting between windows.
 * The next [begin] treats those names as arrivals even though they are already present.
 */
internal class PlugWatch {
    private val arrivals = LinkedHashSet<String>()
    private val present = HashSet<String>()
    private val between = LinkedHashSet<String>()
    private var deadlineMs = 0L
    private var watching = false
    private var gap = false

    fun watching(): Boolean = watching

    fun begin(alreadyPresent: Collection<String>) {
        arrivals.clear()
        present.clear()
        present.addAll(alreadyPresent)
        for (name in between) {
            present.remove(name)
            arrivals += name
        }
        between.clear()
        deadlineMs = 0L
        watching = true
    }

    fun arm(deadlineMs: Long) {
        this.deadlineMs = deadlineMs
    }

    fun end() {
        watching = false
        deadlineMs = 0L
    }

    fun beginGap() {
        gap = true
    }

    fun endGap() {
        gap = false
    }

    fun attach(name: String, nowMs: Long) {
        if (name.isEmpty()) return
        if (watching) {
            if (name in present) return
            if (deadlineMs != 0L && nowMs >= deadlineMs) return
            arrivals += name
            return
        }
        if (gap) between += name
    }

    fun detach(name: String) {
        present.remove(name)
        arrivals.remove(name)
        between.remove(name)
    }

    fun names(): List<String> = arrivals.toList()
}

/**
 * The serial to open from one probe.
 * A readable serial opens when the port is free. A later serial does not take that port.
 * An empty read opens nothing.
 */
internal fun serialToOpen(read: String?, portHeld: Boolean): String? {
    if (read.isNullOrEmpty() || portHeld) return null
    return read
}

/**
 * An attach assigns the device the open read loop is bound to only while no module is open.
 * The loop stays on the open device, so this attach does not close that port.
 */
internal fun attachAssignsOffered(moduleOpen: Boolean): Boolean = !moduleOpen

/**
 * Next step in the plug window.
 * An arrival already waiting is probed, including after the deadline and while another serial is readable.
 * A readable serial opens once nothing is waiting, without sleeping out the window.
 * The deadline ends the window only when nothing is waiting to be probed.
 */
internal enum class PlugPace { PROBE, OPEN, WAIT, END }

internal fun plugPace(readable: Boolean, waiting: Boolean, deadlinePassed: Boolean): PlugPace = when {
    waiting -> PlugPace.PROBE
    readable -> PlugPace.OPEN
    deadlinePassed -> PlugPace.END
    else -> PlugPace.WAIT
}

/** Which plug sentence is showing. A failed open is not the try-again sentence. */
internal enum class PlugPrompt { PLUG, TRY_AGAIN, OPEN_FAILED }

internal fun plugPromptText(prompt: PlugPrompt): String = when (prompt) {
    PlugPrompt.PLUG -> modulePlugMessage()
    PlugPrompt.TRY_AGAIN -> moduleTryAgainMessage()
    PlugPrompt.OPEN_FAILED -> moduleOpenFailedMessage()
}

/** These sentences are the plug prompts. A map or GPS note is not one of them. */
internal fun isPlugNotice(text: String): Boolean =
    text == modulePlugMessage() ||
        text == moduleTryAgainMessage() ||
        text == moduleOpenFailedMessage()

/** A saved permitted module is opened at once. Any other already-attached Ebyte is skipped. */
internal fun skipAlreadyAttached(savedPermittedPresent: Boolean, otherEbytePresent: Boolean): Boolean =
    !savedPermittedPresent && otherEbytePresent

/**
 * The permission wait inside a probe of an open module.
 * It ends when that open has ended, and when the reader has stopped.
 */
internal fun probePermissionWaits(stopped: Boolean, openStillHeld: Boolean): Boolean =
    !stopped && openStillHeld

internal enum class ModulePhase { WAITING, OPENED, RANGING, STOPPED }

/** How a stop or a startup restore treats the needs-restore flag. */
internal enum class StopRestore { RESTORED, DISAGREE, MISSED }

internal const val READ_BACK_NO_AT_MODE = "no-at-mode"
internal const val READ_BACK_NO_REPLY = "no-reply"
internal const val READ_BACK_HALTED = "halted"
internal const val READ_BACK_DIFFER = "differ"

/**
 * The module line under built-in UWB. Map, GPS, and scan notes are not inputs.
 * A failure stays until the condition clears or [dismiss] removes it.
 * Needs-restore stays until a later restore read-back shows the module restored.
 * No plug sentence is shown until [waiting] asks for one.
 */
internal class ModuleLineState {
    private val lock = Any()
    private var generation = 0
    private var phase = ModulePhase.WAITING
    private var prompt = PlugPrompt.PLUG
    /** False until [waiting]. A saved module already attached never asks, so the plug sentence stays off. */
    private var plugAsked = false
    private var targets: List<String> = emptyList()
    private var failure: String? = null
    /** The latest configure sentence. A new one replaces it. Other warnings stay. */
    private var configureNotice: String? = null
    private var skipped = false
    private var needsRestore = false

    fun text(): String = synchronized(lock) { composed() }

    fun snapshot(): Pair<Int, String> = synchronized(lock) { generation to composed() }

    fun waiting(prompt: PlugPrompt, unknownAlready: Boolean) = synchronized(lock) {
        phase = ModulePhase.WAITING
        this.prompt = prompt
        plugAsked = true
        targets = emptyList()
        skipped = unknownAlready && prompt != PlugPrompt.OPEN_FAILED
        if (prompt == PlugPrompt.OPEN_FAILED) {
            failure = null
            configureNotice = null
        }
        generation += 1
    }

    fun opened() = synchronized(lock) {
        phase = ModulePhase.OPENED
        skipped = false
        targets = emptyList()
        clearSentence(moduleOpenFailedMessage())
        clearSentence(moduleHandshakeFailedMessage())
        generation += 1
    }

    /**
     * Configure matched. A no-anchor sentence is set after this, when the wait expires.
     * A failure that is still true stays, including an aged restore record.
     */
    fun ranging(targets: List<String>) = synchronized(lock) {
        phase = ModulePhase.RANGING
        this.targets = targets.toList()
        skipped = false
        retainFailure(moduleRestoreAgedMessage())
        configureNotice = null
        generation += 1
    }

    /** The walk ended and the module is still attached. Warnings that are still true stay. */
    fun showWalkStopped() = synchronized(lock) {
        phase = ModulePhase.STOPPED
        skipped = false
        generation += 1
    }

    /** A new walk replaces the stopped sentence. The next configure writes the ranging line. */
    fun resumeAfterStop() = synchronized(lock) {
        if (phase != ModulePhase.STOPPED) return@synchronized
        phase = ModulePhase.OPENED
        generation += 1
    }

    /**
     * Reports [text]. A configure sentence replaces the previous configure sentence.
     * A warning that is still true stays, including an aged restore record and a
     * no-anchor sentence, until that condition clears or the user dismisses it.
     */
    fun fail(text: String) = synchronized(lock) {
        val before = failure
        if (!stickyFailure(text)) {
            val previous = configureNotice
            if (previous != null && previous != text) clearSentence(previous)
            configureNotice = text
        }
        when {
            failure.isNullOrEmpty() -> failure = text
            failure == text || failure!!.split("\n").contains(text) -> Unit
            else -> failure = failure + "\n" + text
        }
        if (failure != before) generation += 1
    }

    fun addFailure(text: String) = synchronized(lock) {
        when {
            failure.isNullOrEmpty() -> failure = text
            failure == text || failure!!.split("\n").contains(text) -> return@synchronized
            else -> failure = failure + "\n" + text
        }
        generation += 1
    }

    fun clearFailure(sentence: String) = synchronized(lock) {
        val before = failure ?: return@synchronized
        clearSentence(sentence)
        if (failure != before) generation += 1
    }

    fun anchorHeard() = synchronized(lock) {
        val before = failure ?: return@synchronized
        if (!before.split("\n").contains(moduleNoAnchorMessage())) return@synchronized
        clearSentence(moduleNoAnchorMessage())
        generation += 1
    }

    fun isSkipped(): Boolean = synchronized(lock) { skipped }

    /** Removes a failure sentence. Needs-restore is not a failure sentence. */
    fun dismiss(): Boolean = synchronized(lock) {
        if (failure != null) {
            failure = null
            configureNotice = null
            generation += 1
            return@synchronized true
        }
        if (phase == ModulePhase.WAITING && prompt == PlugPrompt.OPEN_FAILED) {
            prompt = PlugPrompt.PLUG
            generation += 1
            return@synchronized true
        }
        false
    }

    fun setNeedsRestore(on: Boolean) = synchronized(lock) {
        if (needsRestore == on) return@synchronized
        needsRestore = on
        generation += 1
    }

    fun hasFailure(sentence: String): Boolean = synchronized(lock) {
        failure?.split("\n")?.contains(sentence) == true
    }

    /** Drops failure sentences whose condition has cleared. [keep] stays until dismiss or its own clear. */
    private fun retainFailure(keep: String) {
        val current = failure ?: return
        val parts = current.split("\n").filter { it == keep }
        failure = parts.joinToString("\n").ifBlank { null }
    }

    /** An aged restore record, a no-anchor sentence, and a failed handshake stay across [fail]. */
    private fun stickyFailure(text: String): Boolean =
        text == moduleRestoreAgedMessage() ||
            text == moduleNoAnchorMessage() ||
            text == moduleHandshakeFailedMessage()

    private fun clearSentence(sentence: String) {
        if (configureNotice == sentence) configureNotice = null
        val current = failure ?: return
        if (current == sentence) {
            failure = null
            return
        }
        val parts = current.split("\n").filter { it != sentence && it.isNotBlank() }
        failure = parts.joinToString("\n").ifBlank { null }
    }

    private fun composed(): String {
        val lines = ArrayList<String>(4)
        if (needsRestore) lines += moduleNeedsRestoreMessage()
        val phaseLine = when {
            skipped && phase == ModulePhase.WAITING -> moduleSkippedMessage()
            phase == ModulePhase.RANGING -> moduleRangingText(targets)
            phase == ModulePhase.OPENED -> moduleOpenedText()
            phase == ModulePhase.STOPPED -> moduleWalkStoppedMessage()
            plugAsked -> plugPromptText(prompt)
            else -> ""
        }
        if (!failure.isNullOrEmpty()) {
            for (part in failure!!.split("\n")) {
                if (part.isNotBlank() && part != phaseLine && part != moduleNeedsRestoreMessage() && part !in lines) {
                    lines += part
                }
            }
        }
        if (phaseLine.isNotBlank() && phaseLine !in lines) lines += phaseLine
        return lines.joinToString("\n")
    }
}

/**
 * Walk start. A saved permitted module that is already attached is not told to plug in.
 * Needs-restore, when set, stays on the line. A later configure does not clear it.
 */
internal fun showModuleLineAtStart(
    line: ModuleLineState,
    savedPermittedAttached: Boolean,
    unknownAlready: Boolean,
    needsRestore: Boolean,
) {
    line.setNeedsRestore(needsRestore)
    if (savedPermittedAttached) return
    line.waiting(PlugPrompt.PLUG, unknownAlready)
}

/** How long the plug-in instruction watches for a new Ebyte device. */
internal const val PLUG_WINDOW_MS = 20_000L

/** Pause after a window that read no module serial, before the next window. */
internal const val PLUG_AGAIN_MS = 1_000L

internal interface ModulePort {
    fun write(bytes: ByteArray)
    /** Bytes read, or empty when the wait ends with nothing. */
    fun read(timeoutMs: Int): ByteArray
}

/** Operating point. RN 5 at 80 ms is above the proven RN 5 floor of 70 ms. */
internal const val OPERATING_RN = 5
internal const val OPERATING_INTV_MS = 80
internal const val EXPECTED_VERSION = "7530-0-11"
internal const val EXPECTED_CHANNEL = 9
internal const val WALKER_SOURCE = "0001"
internal const val RESTORE_LIMIT_MS = 15_000L
/** A base left behind is restored only while its record is newer than this. */
internal const val RESTORE_FRESH_MS = 4L * 60L * 60L * 1000L
internal const val ANCHOR_WAIT_MS = 10_000L
internal const val RESET_STALE_MS = 300L
internal const val CONFIGURE_TRIES = 3

/** Addresses that are never a venue anchor for the walker. */
internal val BLOCKED_ANCHOR = setOf("0000", "FFFF", "AA00", "0001")

internal enum class ModuleRole { TAG, BASE }

internal data class StoredModule(
    val role: ModuleRole,
    val slots: List<String>,
    val responderNum: Int,
    val intvMs: Int,
    val source: String = "",
    val channel: Int = EXPECTED_CHANNEL,
    val version: String = EXPECTED_VERSION,
)

internal sealed class SlotPlan {
    data object Skip : SlotPlan()
    data class Write(val commands: List<String>) : SlotPlan()
    data object Refuse : SlotPlan()
}

internal data class ModuleJob(
    val role: ModuleRole,
    val belowFloor: Boolean,
    val plan: SlotPlan,
)

/** Proven floor for a responder count. RN 3 and RN 4 have none, so they are not written. */
internal fun provenFloorMs(rn: Int): Int? = when (rn) {
    1 -> 30
    2 -> 40
    5 -> 70
    else -> null
}

internal fun pairAllowed(rn: Int, intvMs: Int): Boolean {
    val floor = provenFloorMs(rn) ?: return false
    return intvMs >= floor
}

/** Logical 4-hex address. `0000` is an empty slot and is not a device. */
internal fun deviceHex(token: String): String? {
    val match = Regex("""^(?:ebyte:)?([0-9A-Fa-f]{4})$""").matchEntire(token.trim()) ?: return null
    val hex = match.groupValues[1].uppercase()
    if (hex == "0000") return null
    return hex
}

/**
 * Unique device addresses, sorted by address.
 * The input order does not change which addresses are kept or the order they come out.
 */
internal fun addressesInOrder(devices: Iterable<String>): List<String> {
    val unique = ArrayList<String>()
    for (device in devices) {
        val hex = deviceHex(device) ?: continue
        if (hex !in unique) unique += hex
    }
    unique.sort()
    return unique
}

/**
 * Five destination slots. The unique addresses are sorted by address, then repeated.
 * An empty slot is not produced. No devices, or more than five, is not a write.
 */
internal fun filledSlots(devices: List<String>): List<String>? {
    val unique = addressesInOrder(devices)
    if (unique.isEmpty() || unique.size > 5) return null
    return List(5) { unique[it % unique.size] }
}

/** A tag whose stored interval is below the proven floor for its responder count. */
internal fun tagBelowFloor(current: StoredModule): Boolean {
    if (current.role != ModuleRole.TAG) return false
    val floor = provenFloorMs(current.responderNum) ?: return false
    return current.intvMs < floor
}

/** Tags stored below their floor come before any base write. */
internal fun orderJobs(jobs: List<ModuleJob>): List<ModuleJob> {
    val first = ArrayList<ModuleJob>()
    val rest = ArrayList<ModuleJob>()
    for (job in jobs) {
        if (job.role == ModuleRole.TAG && job.belowFloor) first += job else rest += job
    }
    return first + rest
}

/**
 * True when the interval is written before the responder count.
 * Null when no intermediate pair stays on a proven floor, so nothing is written.
 * A tag below its floor is moved off that value before the count changes.
 */
internal fun intvBeforeResponder(current: StoredModule): Boolean? {
    val floor = provenFloorMs(current.responderNum)
    val targetFloor = provenFloorMs(OPERATING_RN) ?: return null
    if (current.intvMs < targetFloor) {
        if (floor == null || OPERATING_INTV_MS < floor) return null
        return true
    }
    if (tagBelowFloor(current)) {
        if (floor == null || OPERATING_INTV_MS < floor) return null
        return true
    }
    return false
}

internal fun parseSlots(text: String): List<String>? {
    val slots = ArrayList<String>(5)
    for (n in 1..5) {
        val match = Regex("""DST_ADDR$n:([0-9A-Fa-f]{4})""").find(text) ?: return null
        slots += match.groupValues[1].uppercase()
    }
    return slots
}

internal fun commandsAllowed(commands: List<String>, ownSource: String = ""): Boolean {
    if (commands.isEmpty()) return false
    val own = ownSource.uppercase()
    for (cmd in commands) {
        when {
            cmd == "AT+ROLE=0" || cmd == "AT+ROLE=1" -> Unit
            cmd.startsWith("AT+SRCADDR=") -> {
                val body = cmd.removePrefix("AT+SRCADDR=")
                val ownOk = own.length == 4 && body == own && body != "0000"
                if (body != WALKER_SOURCE && !ownOk) return false
            }
            cmd.startsWith("AT+DSTADDR=") -> {
                val body = cmd.removePrefix("AT+DSTADDR=")
                if (!Regex("""[0-9A-F]{20}""").matches(body)) return false
            }
            cmd.startsWith("AT+RESPONDER_NUM=") -> {
                val rn = cmd.removePrefix("AT+RESPONDER_NUM=").toIntOrNull() ?: return false
                if (rn != OPERATING_RN || !pairAllowed(rn, OPERATING_INTV_MS)) return false
            }
            cmd.startsWith("AT+INTV=") -> {
                val intv = cmd.removePrefix("AT+INTV=").toIntOrNull() ?: return false
                if (intv != OPERATING_INTV_MS || !pairAllowed(OPERATING_RN, intv)) return false
            }
            else -> return false
        }
    }
    return true
}

internal fun slotPlan(current: StoredModule, devices: List<String>): SlotPlan {
    val slots = filledSlots(devices) ?: return SlotPlan.Refuse
    if (!pairAllowed(OPERATING_RN, OPERATING_INTV_MS)) return SlotPlan.Refuse
    if (current.slots == slots && current.responderNum == OPERATING_RN && current.intvMs == OPERATING_INTV_MS) {
        return SlotPlan.Skip
    }
    val commands = ArrayList<String>()
    if (current.slots != slots) commands += "AT+DSTADDR=" + slots.joinToString("")
    val needIntv = current.intvMs != OPERATING_INTV_MS
    val needRn = current.responderNum != OPERATING_RN
    if (needIntv || needRn) {
        val intvFirst = intvBeforeResponder(current) ?: return SlotPlan.Refuse
        val floor = provenFloorMs(current.responderNum)
        if (intvFirst && needIntv) {
            if (floor == null || OPERATING_INTV_MS < floor) return SlotPlan.Refuse
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
        if (needRn) {
            val intvNow = if (intvFirst && needIntv) OPERATING_INTV_MS else current.intvMs
            if (!pairAllowed(OPERATING_RN, intvNow)) return SlotPlan.Refuse
            commands += "AT+RESPONDER_NUM=$OPERATING_RN"
        }
        if (!intvFirst && needIntv) {
            if (!pairAllowed(OPERATING_RN, OPERATING_INTV_MS)) return SlotPlan.Refuse
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
    }
    if (commands.isEmpty() || !commandsAllowed(commands)) return SlotPlan.Refuse
    return SlotPlan.Write(commands)
}

/**
 * One plan per module. A tag that is below its floor is planned before any base.
 * When that tag cannot be moved off the floor, the base is not written either.
 */
internal fun plansInOrder(modules: List<Pair<StoredModule, List<String>>>): List<SlotPlan> {
    val jobs = modules.map { (current, devices) ->
        ModuleJob(current.role, tagBelowFloor(current), slotPlan(current, addressesInOrder(devices)))
    }
    val ordered = orderJobs(jobs)
    val out = ArrayList<SlotPlan>()
    var blocked = false
    for (job in ordered) {
        if (blocked) {
            out += SlotPlan.Refuse
            continue
        }
        if (job.role == ModuleRole.TAG && job.belowFloor && job.plan is SlotPlan.Refuse) blocked = true
        out += job.plan
    }
    return out
}

internal fun planConfigure(current: StoredModule, devices: List<String>): SlotPlan {
    return plansInOrder(listOf(current to devices)).first()
}

internal enum class WalkRefuse { VERSION, CHANNEL, FLOOR, TOO_MANY, NONE, NO_PROFILE }

internal sealed class WalkPlan {
    data class Skip(val anchors: List<String>) : WalkPlan()
    data class Write(val commands: List<String>, val anchors: List<String>) : WalkPlan()
    data class Refuse(val reason: WalkRefuse) : WalkPlan()
}

/** One Ebyte anchor from a venue `uwb` that begins with `ebyte:`. Bare hex and phone addresses are not candidates. */
internal fun usableAnchors(entries: Iterable<VenueEntry>, ownHex: String? = null): List<String> {
    val own = ownHex?.uppercase()
    val out = ArrayList<String>()
    for (entry in entries) {
        if (!entry.isCurrent()) continue
        val uwb = entry.uwb.trim()
        if (!uwb.startsWith("ebyte:")) continue
        val hex = deviceHex(uwb) ?: continue
        if (hex in BLOCKED_ANCHOR || hex == own) continue
        if (hex !in out) out += hex
    }
    return out
}

private val UWB_SSID = Regex("""(?i)^uwb([0-9a-f]{4})$""")

/**
 * Put one module range on every heard section of that module, and on a `uwbXXXX` section for each missing band.
 * A module that was not heard becomes one ebyte stray. Angles stay absent.
 */
internal fun applyModuleRanges(bssids: MutableList<BssidObs>, reports: List<ModuleReport>, heardUs: Long): List<StrayRange> {
    val stray = ArrayList<StrayRange>()
    for (report in reports) {
        val hex = report.address.removePrefix("ebyte:").uppercase()
        val members = HashSet<String>()
        if (hex.length == 4) {
            for (obs in bssids) {
                if (moduleSsidHex(obs.ssid) != hex) continue
                members += obs.bssid.lowercase()
                obs.mbssid?.forEach { members += it.bssid.lowercase() }
            }
        }
        if (members.isEmpty()) {
            stray += StrayRange(source = "ebyte", distanceM = report.distanceM)
            continue
        }
        val uwb = RangeUwb(distanceM = report.distanceM)
        for (i in bssids.indices) {
            if (bssids[i].bssid.lowercase() in members) bssids[i] = bssids[i].copy(rangeUwb = uwb)
        }
        val have = bssids.filter { moduleSsidHex(it.ssid) == hex }.map { bandOfMhz(it.freqMhz) }.toSet()
        for ((band, freq, code) in listOf(Triple("2.4", 2412, 0), Triple("5", 5180, 1), Triple("6", 5955, 2))) {
            if (band in have) continue
            val hi = hex.substring(0, 2).toInt(16)
            val lo = hex.substring(2, 4).toInt(16)
            val mac = String.format("%02x:%02x:%02x:%02x:%02x:%02x", 0x02, 0x00, hi, lo, code, 0x00)
            bssids += BssidObs(bssid = mac, rssi = 0, freqMhz = freq, heardUs = heardUs, ssid = "uwb$hex", rangeUwb = uwb)
        }
    }
    return stray
}

/**
 * A phone range whose venue `uwb` is this hello hash and whose BSSID was heard.
 * Angles are stored when the sighting has them. Accuracy stays absent.
 * A phone that matches no heard BSSID returns false so the caller can keep a stray.
 */
internal fun placePhoneRange(bssids: MutableList<BssidObs>, sighting: UwbSighting, venue: VenueMap): Boolean {
    val hello = sighting.address.trim()
    val distance = sighting.distanceM
    if (hello.isEmpty() || hello.startsWith("ebyte:") || distance == null) return false
    val macs = HashSet<String>()
    for (entry in venue.entries) {
        if (!entry.isCurrent()) continue
        val uwb = entry.uwb.trim()
        if (uwb.isEmpty() || uwb.startsWith("ebyte:")) continue
        if (!uwb.equals(hello, ignoreCase = true)) continue
        val bssid = realMac(entry.bssid)
        if (bssid != null) macs += bssid
        for (member in entry.members) {
            val mac = realMac(member) ?: continue
            macs += mac
        }
    }
    if (macs.isEmpty()) return false
    val range = RangeUwb(
        distanceM = distance,
        azimuthDeg = sighting.azimuthDeg,
        elevationDeg = sighting.elevationDeg,
    )
    var hit = false
    for (i in bssids.indices) {
        val mac = realMac(bssids[i].bssid) ?: continue
        if (mac !in macs) continue
        bssids[i] = bssids[i].copy(rangeUwb = range)
        hit = true
    }
    return hit
}

/** Four hex digits after `uwb`. Anything else is not a heard module address. */
internal fun moduleSsidHex(ssid: String?): String? {
    val text = unquotedSsid(ssid) ?: return null
    val match = UWB_SSID.matchEntire(text) ?: return null
    return match.groupValues[1].uppercase()
}

/**
 * Heard module addresses, in scan order.
 * The same addresses a venue anchor rejects are skipped. At most five, with no rotation.
 */
internal fun heardModuleTargets(obs: List<BssidObs>, ownHex: String? = null): List<String> {
    val own = ownHex?.uppercase()
    val out = ArrayList<String>()
    for (row in obs) {
        val hex = moduleSsidHex(row.ssid) ?: continue
        if (hex in BLOCKED_ANCHOR || hex == own) continue
        if (hex !in out) out += hex
        if (out.size == 5) break
    }
    return out
}

/**
 * Heard addresses remembered so far, plus any newly heard `uwbXXXX`, in address order.
 * A quiet scan adds nothing, so a remembered name stays. Names past the first five stay in this list.
 */
internal fun rememberedModuleHexes(current: List<String>, heard: List<BssidObs>, ownHex: String? = null): List<String> {
    val own = ownHex?.uppercase()
    val have = ArrayList<String>()
    for (item in current) {
        val hex = deviceHex(item) ?: continue
        if (hex in BLOCKED_ANCHOR || hex == own || hex in have) continue
        have += hex
    }
    for (row in heard) {
        val hex = moduleSsidHex(row.ssid) ?: continue
        if (hex in BLOCKED_ANCHOR || hex == own || hex in have) continue
        have += hex
    }
    return addressesInOrder(have)
}

/**
 * Venue anchors when the level has any. Otherwise the remembered heard modules, five of them written.
 * A newly heard name is inserted in address order. A quiet scan does not remove one.
 * [levelChanged] does not drop a remembered name. Only usable venue anchors replace the list.
 */
internal fun moduleDeviceList(
    entries: Iterable<VenueEntry>,
    heard: List<BssidObs>,
    ownHex: String? = null,
    current: List<String> = emptyList(),
    @Suppress("UNUSED_PARAMETER") levelChanged: Boolean = false,
): List<String> {
    val anchors = usableAnchors(entries, ownHex)
    if (anchors.isNotEmpty()) return addressesInOrder(anchors).map { "ebyte:$it" }
    return rememberedModuleHexes(current, heard, ownHex).take(5).map { "ebyte:$it" }
}

internal fun storedText(module: StoredModule): String {
    val role = if (module.role == ModuleRole.BASE) "1" else "0"
    return "role=$role source=${module.source} slots=${module.slots.joinToString(",")} rn=${module.responderNum} ch=${module.channel} intv=${module.intvMs} version=${module.version}"
}

internal fun moduleVersionMessage(version: String): String =
    S("The module firmware is %1\$s. Walks use 7530-0-11.", version)

internal fun moduleChannelMessage(channel: Int): String =
    S("The module channel is %1\$d. Walks use channel 9.", channel)

internal fun moduleFloorMessage(): String =
    S("Responder count 5 and interval 80 are not on a proven floor for this module.")

internal fun moduleTooManyMessage(): String =
    S("This venue has more than five Ebyte anchors.")

internal fun moduleNoneMessage(): String =
    S("This venue has no usable Ebyte anchor.")

internal fun moduleRestoreAgedMessage(): String =
    S("A module restore record older than four hours was dropped.")

internal fun moduleOwnAddressMessage(): String =
    S("This module is already a base on 0001. Type its own address. Nothing was written.")

internal fun moduleNoAnchorMessage(): String =
    S("No anchor is answering.")

internal fun moduleMismatchMessage(): String =
    S("The module read-back did not match what was written.")

internal fun moduleNeedsRestoreMessage(): String =
    S("This module still needs to be restored.")

internal fun moduleRestoreFailedMessage(): String =
    S("The module could not be restored. It may still be probing.")

internal fun moduleAddressPrompt(): String =
    S("Type the module's own 4-digit address.")

internal fun moduleWalkStoppedMessage(): String = S("The walk stopped.")

internal fun modulePlugMessage(): String =
    S("Plug the module in.")

internal fun moduleTryAgainMessage(): String =
    S("That did not identify a module. Plug one module in and try again.")

internal fun moduleOpenFailedMessage(): String =
    S("The module was identified and did not open.")

internal fun moduleOpenedText(): String = S("Module open.")

internal fun moduleTargetName(token: String): String {
    val hex = token.substringAfter(':').trim().uppercase()
    return "uwb$hex"
}

internal fun moduleRangingText(targets: List<String>): String {
    val names = targets.joinToString(", ") { moduleTargetName(it) }
    return S("Ranging %1\$s.", names)
}

internal fun moduleHandshakeFailedMessage(): String = S("The handshake failed.")

internal fun moduleSkippedMessage(): String =
    S("An unknown module is already plugged in. Unplug it and plug it in again.")

/**
 * Role 1, source 0001, five slots, responder count 5, and interval 80.
 * Only fields that differ are written. Nothing to write is [WalkPlan.Skip], which does not reset.
 */
internal fun walkPlan(current: StoredModule, devices: List<String>, excludeHex: String?): WalkPlan {
    if (current.version != EXPECTED_VERSION) return WalkPlan.Refuse(WalkRefuse.VERSION)
    if (current.channel != EXPECTED_CHANNEL) return WalkPlan.Refuse(WalkRefuse.CHANNEL)
    val exclude = excludeHex?.uppercase()
    val anchors = ArrayList<String>()
    for (hex in addressesInOrder(devices)) {
        if (hex in BLOCKED_ANCHOR || hex == exclude) continue
        anchors += hex
    }
    if (anchors.isEmpty()) return WalkPlan.Refuse(WalkRefuse.NONE)
    if (anchors.size > 5) return WalkPlan.Refuse(WalkRefuse.TOO_MANY)
    val commands = ArrayList<String>()
    if (current.role != ModuleRole.BASE) commands += "AT+ROLE=1"
    if (current.source.uppercase() != WALKER_SOURCE) commands += "AT+SRCADDR=$WALKER_SOURCE"
    when (val slots = slotPlan(current, anchors)) {
        SlotPlan.Refuse -> return WalkPlan.Refuse(WalkRefuse.FLOOR)
        SlotPlan.Skip -> Unit
        is SlotPlan.Write -> commands += slots.commands
    }
    if (commands.isEmpty()) return WalkPlan.Skip(anchors)
    if (!commandsAllowed(commands, exclude.orEmpty())) return WalkPlan.Refuse(WalkRefuse.FLOOR)
    return WalkPlan.Write(commands, anchors)
}

/** Restore target: role 0, the saved source, slot 1 `0001`, the other slots `0000`, responder count 5, interval 80. */
internal fun restorePlan(current: StoredModule, profile: RestoreProfile): WalkPlan {
    val source = profile.source.uppercase()
    if (!Regex("""[0-9A-F]{4}""").matches(source) || source == "0000") return WalkPlan.Refuse(WalkRefuse.FLOOR)
    val slots = listOf("0001", "0000", "0000", "0000", "0000")
    val commands = ArrayList<String>()
    if (current.role != ModuleRole.TAG) commands += "AT+ROLE=0"
    if (current.source.uppercase() != source) commands += "AT+SRCADDR=$source"
    if (current.slots != slots) commands += "AT+DSTADDR=" + slots.joinToString("")
    val needIntv = current.intvMs != OPERATING_INTV_MS
    val needRn = current.responderNum != OPERATING_RN
    if (needIntv || needRn) {
        val intvFirst = intvBeforeResponder(current) ?: return WalkPlan.Refuse(WalkRefuse.FLOOR)
        val floor = provenFloorMs(current.responderNum)
        if (intvFirst && needIntv) {
            if (floor == null || OPERATING_INTV_MS < floor) return WalkPlan.Refuse(WalkRefuse.FLOOR)
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
        if (needRn) {
            val intvNow = if (intvFirst && needIntv) OPERATING_INTV_MS else current.intvMs
            if (!pairAllowed(OPERATING_RN, intvNow)) return WalkPlan.Refuse(WalkRefuse.FLOOR)
            commands += "AT+RESPONDER_NUM=$OPERATING_RN"
        }
        if (!intvFirst && needIntv) {
            if (!pairAllowed(OPERATING_RN, OPERATING_INTV_MS)) return WalkPlan.Refuse(WalkRefuse.FLOOR)
            commands += "AT+INTV=$OPERATING_INTV_MS"
        }
    }
    if (commands.isEmpty()) return WalkPlan.Skip(emptyList())
    if (!commandsAllowed(commands, source)) return WalkPlan.Refuse(WalkRefuse.FLOOR)
    return WalkPlan.Write(commands, emptyList())
}

internal fun restoreTarget(current: StoredModule, profile: RestoreProfile): StoredModule {
    return StoredModule(
        role = ModuleRole.TAG,
        slots = listOf("0001", "0000", "0000", "0000", "0000"),
        responderNum = OPERATING_RN,
        intvMs = OPERATING_INTV_MS,
        source = profile.source.uppercase(),
        channel = current.channel,
        version = current.version,
    )
}

internal fun sameStored(a: StoredModule, b: StoredModule): Boolean {
    return a.role == b.role &&
        a.source.equals(b.source, true) &&
        a.slots == b.slots &&
        a.responderNum == b.responderNum &&
        a.intvMs == b.intvMs &&
        a.channel == b.channel &&
        a.version == b.version
}

internal fun walkTarget(current: StoredModule, anchors: List<String>): StoredModule? {
    val slots = filledSlots(anchors) ?: return null
    return current.copy(
        role = ModuleRole.BASE,
        source = WALKER_SOURCE,
        slots = slots,
        responderNum = OPERATING_RN,
        intvMs = OPERATING_INTV_MS,
    )
}

/** The state read before the first write. Slot 1 is the only destination kept. */
internal data class RestoreProfile(
    val role: ModuleRole,
    val source: String,
    val dst1: String,
    val responderNum: Int,
    val intvMs: Int,
) {
    fun encode(): String {
        val roleBit = if (role == ModuleRole.BASE) "1" else "0"
        return "role=$roleBit source=$source dst1=$dst1 rn=$responderNum intv=$intvMs"
    }

    companion object {
        fun fromRead(current: StoredModule): RestoreProfile {
            return RestoreProfile(
                role = current.role,
                source = current.source.uppercase(),
                dst1 = current.slots.firstOrNull()?.uppercase() ?: "0000",
                responderNum = current.responderNum,
                intvMs = current.intvMs,
            )
        }

        fun parse(text: String): RestoreProfile? {
            val parts = HashMap<String, String>()
            for (token in text.split(' ')) {
                val cut = token.indexOf('=')
                if (cut <= 0) return null
                parts[token.substring(0, cut)] = token.substring(cut + 1)
            }
            val role = when (parts["role"]) {
                "0" -> ModuleRole.TAG
                "1" -> ModuleRole.BASE
                else -> return null
            }
            val source = parts["source"]?.uppercase() ?: return null
            val dst1 = parts["dst1"]?.uppercase() ?: return null
            val rn = parts["rn"]?.toIntOrNull() ?: return null
            val intv = parts["intv"]?.toIntOrNull() ?: return null
            if (!Regex("""[0-9A-F]{4}""").matches(source) || !Regex("""[0-9A-F]{4}""").matches(dst1)) return null
            return RestoreProfile(role, source, dst1, rn, intv)
        }
    }
}

internal interface ModuleMemory {
    fun profile(serial: String): RestoreProfile?
    fun saveProfile(serial: String, profile: RestoreProfile): Boolean
    fun needsRestore(serial: String): Boolean
    fun setNeedsRestore(serial: String, needs: Boolean)
    fun anyNeedsRestore(): Boolean
    /** Wall-clock millis when this serial became the base, or null when none is stored. */
    fun baseAtMs(serial: String): Long?
    /** A restore read-back missed the profile and no base time is stored yet: the flag and the time, in one write. */
    fun noteBecameBase(serial: String, atMs: Long)
    fun clearRecord(serial: String)
    fun recordSerials(): List<String>
}

internal class PrefsMemory(private val context: Context) : ModuleMemory {
    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun profile(serial: String): RestoreProfile? {
        val text = prefs().getString(profileKey(serial), null) ?: return null
        return RestoreProfile.parse(text)
    }

    override fun saveProfile(serial: String, profile: RestoreProfile): Boolean {
        val wrote = prefs().edit().putString(profileKey(serial), profile.encode()).commit()
        return wrote && profile(serial) == profile
    }

    override fun needsRestore(serial: String): Boolean = prefs().getBoolean(needsKey(serial), false)

    override fun setNeedsRestore(serial: String, needs: Boolean) {
        val edit = prefs().edit().putBoolean(needsKey(serial), needs)
        if (!needs) edit.remove(timeKey(serial))
        edit.commit()
    }

    override fun anyNeedsRestore(): Boolean {
        for ((key, value) in prefs().all) {
            if (key.startsWith("needs.") && value == true) return true
        }
        return false
    }

    override fun baseAtMs(serial: String): Long? {
        if (!prefs().contains(timeKey(serial))) return null
        return prefs().getLong(timeKey(serial), 0L)
    }

    override fun noteBecameBase(serial: String, atMs: Long) {
        prefs().edit()
            .putBoolean(needsKey(serial), true)
            .putLong(timeKey(serial), atMs)
            .commit()
    }

    override fun clearRecord(serial: String) {
        prefs().edit()
            .remove(profileKey(serial))
            .remove(needsKey(serial))
            .remove(timeKey(serial))
            .commit()
    }

    override fun recordSerials(): List<String> {
        val out = LinkedHashSet<String>()
        for (key in prefs().all.keys) {
            val serial = when {
                key.startsWith("profile.") -> key.removePrefix("profile.")
                key.startsWith("needs.") -> key.removePrefix("needs.")
                key.startsWith("time.") -> key.removePrefix("time.")
                else -> continue
            }
            if (serial.isNotEmpty()) out += serial
        }
        return out.toList()
    }

    fun markAgedNotice() {
        prefs().edit().putBoolean(AGED_NOTICE, true).commit()
    }

    fun takeAgedNotice(): Boolean {
        val stored = prefs()
        if (!stored.getBoolean(AGED_NOTICE, false)) return false
        stored.edit().remove(AGED_NOTICE).commit()
        return true
    }

    private fun profileKey(serial: String) = "profile.$serial"

    private fun needsKey(serial: String) = "needs.$serial"

    private fun timeKey(serial: String) = "time.$serial"

    private companion object {
        const val AGED_NOTICE = "aged.notice"
    }
}

internal fun moduleNeedsRestore(context: Context): Boolean = PrefsMemory(context).anyNeedsRestore()

internal fun moduleTakeAgedNotice(context: Context): String? {
    if (!PrefsMemory(context).takeAgedNotice()) return null
    return moduleRestoreAgedMessage()
}

/**
 * Walk start shows a dropped restore record. Another serial that still needs
 * restore does not replace that drop; both stay on the notice.
 */
internal fun openingModuleNotice(aged: String?, anyNeedsRestore: Boolean): String? {
    val lines = ArrayList<String>(2)
    if (!aged.isNullOrEmpty()) lines += aged
    if (anyNeedsRestore) lines += moduleNeedsRestoreMessage()
    if (lines.isEmpty()) return null
    return lines.joinToString("\n")
}

internal enum class RestoreAge { FRESH, AGED, ABSENT }

/**
 * A pending record is the saved tag profile, the needs-restore flag, and the time.
 * Newer than [freshMs] can be applied. Older is not. A flag with no time is not applied.
 */
internal fun restoreAge(
    memory: ModuleMemory,
    serial: String,
    nowMs: Long,
    freshMs: Long = RESTORE_FRESH_MS,
): RestoreAge {
    if (serial.isEmpty() || !memory.needsRestore(serial) || memory.profile(serial) == null) return RestoreAge.ABSENT
    val at = memory.baseAtMs(serial) ?: return RestoreAge.ABSENT
    val age = nowMs - at
    if (age < 0L) return RestoreAge.FRESH
    if (age >= freshMs) return RestoreAge.AGED
    return RestoreAge.FRESH
}

/** Removes each record that is not newer than four hours. The caller notes the drop. */
internal fun dropAgedRecords(
    memory: ModuleMemory,
    nowMs: Long,
    freshMs: Long = RESTORE_FRESH_MS,
): List<String> {
    val dropped = ArrayList<String>()
    for (serial in memory.recordSerials()) {
        if (restoreAge(memory, serial, nowMs, freshMs) != RestoreAge.AGED) continue
        memory.clearRecord(serial)
        dropped += serial
    }
    return dropped
}

/**
 * A distance far from the running median for that address is rejected.
 * Fewer than five accepted samples are kept, because the median is not known yet.
 * The sample is not added when it is rejected.
 */
internal class DistanceMedian {
    private val samples = HashMap<String, ArrayDeque<Int>>()

    fun keep(address: String, cm: Int): Boolean {
        val prior = samples[address]
        if (prior != null && prior.size >= 5) {
            val sorted = prior.sorted()
            val med = sorted[sorted.size / 2]
            val limit = maxOf(200, med / 2)
            if (kotlin.math.abs(cm - med) > limit) return false
        }
        val queue = samples.getOrPut(address) { ArrayDeque() }
        queue.addLast(cm)
        while (queue.size > 16) queue.removeFirst()
        return true
    }
}

internal class AnchorWatch(addresses: Collection<String>, private val deadlineMs: Long) {
    private val want = addresses.map { it.uppercase() }.toSet()
    private var heard = false
    private var told = false

    fun onRange(address: String?) {
        val hex = address?.substringAfter(':')?.uppercase() ?: return
        if (hex in want) heard = true
    }

    fun hasHeard(): Boolean = heard

    fun due(nowMs: Long): String? {
        if (heard || told || nowMs < deadlineMs) return null
        told = true
        return moduleNoAnchorMessage()
    }
}

/** One start or stop line on the track. */
data class ModuleNote(
    val phase: String,
    val serial: String? = null,
    val version: String? = null,
    val fieldsRead: String? = null,
    val fieldsWritten: String? = null,
    val readBack: String? = null,
    val readBackReason: String? = null,
    val result: String? = null,
    val profileSaved: Boolean? = null,
    val needsRestore: Boolean? = null,
    val setId: String? = null,
) {
    fun write(o: JSONObject) {
        o.put("phase", phase)
        o.putValue("serial", serial)
        o.putValue("version", version)
        o.putValue("fields_read", fieldsRead)
        o.putValue("fields_written", fieldsWritten)
        o.putValue("read_back", readBack)
        o.putValue("read_back_reason", readBackReason)
        o.putValue("result", result)
        if (profileSaved != null) o.put("profile_saved", profileSaved)
        if (needsRestore != null) o.put("needs_restore", needsRestore)
        o.putValue("set_id", setId)
    }

    companion object {
        fun parse(o: JSONObject): ModuleNote {
            return ModuleNote(
                phase = o.optStringOrNull("phase").orEmpty(),
                serial = o.optStringOrNull("serial"),
                version = o.optStringOrNull("version"),
                fieldsRead = o.optStringOrNull("fields_read"),
                fieldsWritten = o.optStringOrNull("fields_written"),
                readBack = o.optStringOrNull("read_back"),
                readBackReason = o.optStringOrNull("read_back_reason"),
                result = o.optStringOrNull("result"),
                profileSaved = o.optBoolOrNull("profile_saved"),
                needsRestore = o.optBoolOrNull("needs_restore"),
                setId = o.optStringOrNull("set_id"),
            )
        }
    }
}

internal data class ConfigureResult(
    val ok: Boolean,
    val refused: Boolean,
    val reason: WalkRefuse? = null,
    val read: StoredModule? = null,
    val written: List<String> = emptyList(),
    val readBack: StoredModule? = null,
    /** Why [readBack] is missing, or [READ_BACK_DIFFER] when the settings differ. */
    val readBackReason: String? = null,
    val profileSaved: Boolean = false,
    val askOwnAddress: Boolean = false,
    val label: String = "",
    val anchors: List<String> = emptyList(),
    val resetDone: Boolean = false,
    /** `AT+RESET` was written and stop cut the wait before `+OK`. */
    val resetSent: Boolean = false,
)

internal fun noticeFor(result: ConfigureResult): String? {
    return when (result.reason) {
        WalkRefuse.VERSION -> moduleVersionMessage(result.read?.version ?: "")
        WalkRefuse.CHANNEL -> moduleChannelMessage(result.read?.channel ?: 0)
        WalkRefuse.FLOOR -> moduleFloorMessage()
        WalkRefuse.TOO_MANY -> moduleTooManyMessage()
        WalkRefuse.NONE -> moduleNoneMessage()
        WalkRefuse.NO_PROFILE -> moduleOwnAddressMessage()
        null -> if (result.label == "mismatch") moduleMismatchMessage() else null
    }
}

/**
 * The anchor watch to store after one configure, and whether it replaces the one already running.
 * A finished reset replaces that watch, including with none, so the old no-anchor sentence
 * cannot replace this result.
 */
internal data class ConfigureDisplay(
    val watch: AnchorWatch?,
    val replaceWatch: Boolean,
)

/**
 * A configure whose reset finished is not still ranging the previous targets.
 * A null read-back adds no failure. A real reason stays on the line
 * beside a warning that is still true.
 * A configure that did not reset leaves the previous ranging line and watch.
 */
internal fun applyConfigureDisplay(
    line: ModuleLineState,
    result: ConfigureResult,
    nowMs: Long,
): ConfigureDisplay {
    if (result.ok) {
        line.ranging(result.anchors)
        return ConfigureDisplay(
            AnchorWatch(result.anchors, nowMs + ANCHOR_WAIT_MS),
            replaceWatch = true,
        )
    }
    if (result.resetDone) {
        line.opened()
        line.clearFailure(moduleNoAnchorMessage())
    }
    noticeFor(result)?.let { line.fail(it) }
    return ConfigureDisplay(null, replaceWatch = result.resetDone)
}

/**
 * The read-back text when one happened, and the reason when it did not or the settings differ.
 * A matching read-back has text and no reason. A miss has a reason and no text.
 */
internal fun readBackFields(result: ConfigureResult): Pair<String?, String?> {
    val text = result.readBack?.let { storedText(it) }
    val reason = when {
        text != null && result.readBackReason == READ_BACK_DIFFER -> READ_BACK_DIFFER
        text != null -> null
        else -> result.readBackReason
    }
    return text to reason
}

/** A null read-back does not set the flag. A read-back that is not the restore target does. */
internal fun applyRestoreRead(
    memory: ModuleMemory,
    serial: String,
    readBack: StoredModule?,
    ok: Boolean,
    nowMs: Long,
) {
    if (serial.isEmpty()) return
    if (ok) {
        memory.setNeedsRestore(serial, false)
        return
    }
    if (readBack == null) return
    noteStopRecord(memory, serial, StopRestore.DISAGREE, nowMs)
}

/**
 * Handshake and line split for one open port. Range lines are delivered as they complete.
 * This object does not run on the Wi-Fi scan thread.
 */
internal class ModuleSession(
    private val port: ModulePort,
    private val onRange: (ModuleRange) -> Unit,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val pending = StringBuilder()
    private val median = DistanceMedian()
    private var refused = false
    private var resetAtMs: Long? = null
    private var detail: ConfigureResult? = null
    /** True after the latest `exchange` write. False when stop wins before that write. */
    private var exchangeWrote = false
    /** Why the latest read-back attempt produced no settings. Cleared at each attempt. */
    private var readGap: String? = null

    private fun markGap(reason: String) {
        if (readGap == null) readGap = reason
    }
    var setId: String? = null
    var halt: () -> Boolean = { false }

    /** Restore stops once this instant has passed. [Long.MAX_VALUE] means no limit. */
    private var giveUpAtMs: Long = Long.MAX_VALUE

    /** True after the restore limit. Stop alone does not set this. */
    internal fun restoreExpired(): Boolean = nowMs() >= giveUpAtMs

    private fun abandon(): Boolean = halt() || restoreExpired()

    /** The first 300 ms after this instant are stale on a range line. */
    internal fun noteReset(atMs: Long) {
        resetAtMs = atMs
    }

    /** True when the last configure stopped on a refusal. A failed write leaves this false. */
    internal fun lastRefused(): Boolean = refused

    internal fun lastDetail(): ConfigureResult? = detail

    /** The clock `configure` uses for reply deadlines. */
    internal fun elapsedMs(): Long = nowMs()

    /** `+++`, then `AT+VERSION`, then `AT+EXIT`. Returns false when identify does not answer. */
    fun handshake(openedAtMs: Long): Boolean {
        port.write("+++".toByteArray(MODULE_CHARSET))
        if (!pumpUntil("AT_MODE", openedAtMs)) return false
        port.write("AT+VERSION".toByteArray(MODULE_CHARSET))
        if (!pumpUntil("VERSION:", openedAtMs)) return false
        port.write("AT+EXIT".toByteArray(MODULE_CHARSET))
        pumpUntil("+OK", openedAtMs)
        return true
    }

    /**
     * Read role, source, slots, responder count, channel, interval, and version.
     * A field that already matches is not written. A match does not reset.
     * A refusal does not reset. After a reset the same fields are read back.
     * `AT+RESET` answered `+OK` leaves AT mode, so the read-back sends `+++` again.
     * No reply and `+ERROR` are followed by `AT+EXIT`.
     * A stop after `AT+RESET` is written and before `+OK` is read sets resetSent.
     */
    fun configure(
        devices: List<String>,
        openedAtMs: Long,
        memory: ModuleMemory,
        serial: String = "",
    ): Boolean {
        refused = false
        detail = null
        readGap = null
        if (!enterAt(openedAtMs)) {
            detail = failed("failed")
            return false
        }
        val current = readStored(openedAtMs)
        if (current == null) {
            leaveAt(openedAtMs)
            detail = failed("failed")
            return false
        }
        val working = current.role == ModuleRole.BASE && current.source.equals(WALKER_SOURCE, true)
        val exclude: String
        val profileSaved: Boolean
        if (working) {
            val kept = memory.profile(serial)
            if (kept == null) {
                leaveAt(openedAtMs)
                refused = true
                detail = ConfigureResult(
                    ok = false,
                    refused = true,
                    reason = WalkRefuse.NO_PROFILE,
                    read = current,
                    askOwnAddress = true,
                    label = "no-profile",
                )
                return false
            }
            exclude = kept.source
            profileSaved = true
        } else {
            val profile = RestoreProfile.fromRead(current)
            if (!memory.saveProfile(serial, profile) || memory.profile(serial)?.source != profile.source) {
                leaveAt(openedAtMs)
                detail = failed("failed", current)
                return false
            }
            exclude = current.source
            profileSaved = true
        }
        when (val plan = walkPlan(current, devices, exclude)) {
            is WalkPlan.Skip -> {
                leaveAt(openedAtMs)
                detail = ConfigureResult(
                    ok = true,
                    refused = false,
                    read = current,
                    written = emptyList(),
                    profileSaved = profileSaved,
                    label = "matched",
                    anchors = plan.anchors,
                )
                return true
            }
            is WalkPlan.Refuse -> {
                leaveAt(openedAtMs)
                refused = true
                detail = ConfigureResult(
                    ok = false,
                    refused = true,
                    reason = plan.reason,
                    read = current,
                    profileSaved = profileSaved,
                    label = plan.reason.name.lowercase(),
                )
                return false
            }
            is WalkPlan.Write -> {
                if (!writeAll(plan.commands, openedAtMs)) {
                    detail = failed("failed", current, plan.commands, profileSaved)
                    return false
                }
                resetAtMs = nowMs()
                val reset = exchange("AT+RESET", openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
                val wroteReset = exchangeWrote
                if (!okReply(reset)) {
                    val cutOff = wroteReset && reset == null && halt()
                    if (halt() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_REPLY)
                    leaveAt(openedAtMs)
                    detail = failed("failed", current, plan.commands, profileSaved).copy(resetSent = cutOff)
                    return false
                }
                val back = readBack(openedAtMs)
                val expected = walkTarget(current, plan.anchors)
                val differ = back != null && expected != null && !sameStored(back, expected)
                if (back == null || expected == null || differ) {
                    detail = failed(
                        if (differ) "mismatch" else "failed",
                        current,
                        plan.commands,
                        profileSaved,
                        back,
                        if (differ) READ_BACK_DIFFER else readGap,
                    ).copy(resetDone = true)
                    return false
                }
                detail = ConfigureResult(
                    ok = true,
                    refused = false,
                    read = current,
                    written = plan.commands,
                    readBack = back,
                    profileSaved = profileSaved,
                    label = "written",
                    anchors = plan.anchors,
                )
                return true
            }
        }
    }

    /**
     * Role 0, the saved source, slot 1 `0001`, the other slots `0000`, responder count 5, and interval 80.
     * Gives up when [limitMs] has passed, including during the read, the writes, and the read-back.
     * One reset when a field differs, then a read-back and `AT+EXIT`. Giving up after `+++` still sends `AT+EXIT`.
     */
    fun restore(profile: RestoreProfile?, openedAtMs: Long, limitMs: Long): ConfigureResult {
        giveUpAtMs = nowMs() + limitMs
        readGap = null
        try {
            if (profile == null) return failed("restore-failed")
            if (restoreExpired()) {
                markGap(READ_BACK_HALTED)
                return failed("restore-failed")
            }
            if (!enterAt(openedAtMs)) return failed("restore-failed")
            val current = readStored(openedAtMs)
            if (current == null || restoreExpired()) {
                if (current != null) markGap(READ_BACK_HALTED)
                leaveAt(openedAtMs)
                return failed("restore-failed", current)
            }
            when (val plan = restorePlan(current, profile)) {
                is WalkPlan.Skip -> {
                    leaveAt(openedAtMs)
                    return ConfigureResult(
                        ok = true,
                        refused = false,
                        read = current,
                        readBack = current,
                        label = "restored",
                    )
                }
                is WalkPlan.Refuse -> {
                    leaveAt(openedAtMs)
                    return failed("restore-failed", current)
                }
                is WalkPlan.Write -> {
                    if (restoreExpired()) {
                        markGap(READ_BACK_HALTED)
                        leaveAt(openedAtMs)
                        return failed("restore-failed", current, plan.commands)
                    }
                    if (!writeAll(plan.commands, openedAtMs)) {
                        return failed("restore-failed", current, plan.commands)
                    }
                    if (restoreExpired()) {
                        markGap(READ_BACK_HALTED)
                        leaveAt(openedAtMs)
                        return failed("restore-failed", current, plan.commands)
                    }
                    resetAtMs = nowMs()
                    val reset = exchange("AT+RESET", openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
                    if (!okReply(reset)) {
                        if (abandon() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_REPLY)
                        leaveAt(openedAtMs)
                        return failed("restore-failed", current, plan.commands)
                    }
                    val back = readBack(openedAtMs)
                    val expected = restoreTarget(current, profile)
                    val differ = back != null && !sameStored(back, expected)
                    if (back == null || differ) {
                        return failed(
                            "restore-failed",
                            current,
                            plan.commands,
                            readBack = back,
                            reason = if (differ) READ_BACK_DIFFER else readGap,
                        )
                    }
                    return ConfigureResult(
                        ok = true,
                        refused = false,
                        read = current,
                        written = plan.commands,
                        readBack = back,
                        label = "restored",
                    )
                }
            }
        } finally {
            giveUpAtMs = Long.MAX_VALUE
        }
    }

    /**
     * Role 0 when the module is a base. A tag is left as it is.
     * The saved profile is not read, and role 1 is not written.
     */
    fun applyTagRole(openedAtMs: Long): Boolean {
        refused = false
        detail = null
        readGap = null
        if (!enterAt(openedAtMs)) {
            detail = failed("failed")
            return false
        }
        val current = readStored(openedAtMs)
        if (current == null) {
            leaveAt(openedAtMs)
            detail = failed("failed")
            return false
        }
        if (current.role == ModuleRole.TAG) {
            leaveAt(openedAtMs)
            detail = ConfigureResult(
                ok = true,
                refused = false,
                read = current,
                label = "tag",
            )
            return true
        }
        val commands = listOf("AT+ROLE=0")
        if (!commandsAllowed(commands)) {
            leaveAt(openedAtMs)
            detail = failed("failed", current)
            return false
        }
        if (!writeAll(commands, openedAtMs)) {
            detail = failed("failed", current, commands)
            return false
        }
        resetAtMs = nowMs()
        val reset = exchange("AT+RESET", openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
        if (!okReply(reset)) {
            if (abandon() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_REPLY)
            leaveAt(openedAtMs)
            detail = failed("failed", current, commands)
            return false
        }
        val back = readBack(openedAtMs)
        val tagged = back?.role == ModuleRole.TAG
        if (!tagged) {
            detail = failed(
                "failed",
                current,
                commands,
                readBack = back,
                reason = if (back != null) READ_BACK_DIFFER else readGap,
            ).copy(resetDone = true)
            return false
        }
        detail = ConfigureResult(
            ok = true,
            refused = false,
            read = current,
            written = commands,
            readBack = back,
            label = "tag",
        )
        return true
    }

    private fun readBack(openedAtMs: Long): StoredModule? {
        readGap = null
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        if (!enterAt(openedAtMs)) return null
        if (abandon()) {
            leaveAt(openedAtMs)
            markGap(READ_BACK_HALTED)
            return null
        }
        val back = readStored(openedAtMs)
        leaveAt(openedAtMs)
        return back
    }

    private fun writeAll(commands: List<String>, openedAtMs: Long): Boolean {
        for (cmd in commands) {
            if (abandon()) {
                markGap(READ_BACK_HALTED)
                leaveAt(openedAtMs)
                return false
            }
            val reply = exchange(cmd, openedAtMs) { it.contains("+OK") || it.contains("+ERROR") }
            if (!okReply(reply)) {
                if (abandon() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_REPLY)
                leaveAt(openedAtMs)
                return false
            }
        }
        return true
    }

    private fun failed(
        label: String,
        read: StoredModule? = null,
        written: List<String> = emptyList(),
        profileSaved: Boolean = false,
        readBack: StoredModule? = null,
        reason: String? = readGap,
    ): ConfigureResult {
        return ConfigureResult(
            ok = false,
            refused = false,
            read = read,
            written = written,
            readBack = readBack,
            readBackReason = reason,
            profileSaved = profileSaved,
            label = label,
        )
    }

    private fun enterAt(openedAtMs: Long): Boolean {
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return false
        }
        port.write("+++".toByteArray(MODULE_CHARSET))
        val entered = pumpUntil("AT_MODE", openedAtMs)
        if (!entered) {
            if (abandon() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_AT_MODE)
            if (restoreExpired()) leaveAt(openedAtMs)
        }
        return entered
    }

    private fun readStored(openedAtMs: Long): StoredModule? {
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val versionText = query("AT+VERSION", openedAtMs) { VERSION_REPLY.containsMatchIn(it) } ?: return null
        val version = VERSION_REPLY.find(versionText)?.groupValues?.get(1) ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val roleText = query("AT+ROLE=?", openedAtMs) { ROLE_REPLY.containsMatchIn(it) } ?: return null
        val role = when (ROLE_REPLY.find(roleText)?.groupValues?.get(1)?.toIntOrNull()) {
            0 -> ModuleRole.TAG
            1 -> ModuleRole.BASE
            else -> {
                markGap(READ_BACK_NO_REPLY)
                return null
            }
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val srcText = query("AT+SRCADDR=?", openedAtMs) { SRC_REPLY.containsMatchIn(it) } ?: return null
        val source = SRC_REPLY.find(srcText)?.groupValues?.get(1)?.uppercase() ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val dstText = query("AT+DSTADDR=?", openedAtMs) { parseSlots(it) != null } ?: return null
        val slots = parseSlots(dstText) ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val rnText = query("AT+RESPONDER_NUM=?", openedAtMs) { RN_REPLY.containsMatchIn(it) } ?: return null
        val rn = RN_REPLY.find(rnText)?.groupValues?.get(1)?.toIntOrNull() ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val chText = query("AT+CH=?", openedAtMs) { CH_REPLY.containsMatchIn(it) } ?: return null
        val channel = CH_REPLY.find(chText)?.groupValues?.get(1)?.toIntOrNull() ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val intvText = query("AT+INTV=?", openedAtMs) { INTV_REPLY.containsMatchIn(it) } ?: return null
        val intv = INTV_REPLY.find(intvText)?.groupValues?.get(1)?.toIntOrNull() ?: run {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        return StoredModule(role, slots, rn, intv, source, channel, version)
    }

    private fun query(command: String, openedAtMs: Long, ready: (String) -> Boolean): String? {
        if (abandon()) {
            markGap(READ_BACK_HALTED)
            return null
        }
        val text = exchange(command, openedAtMs) { ready(it) || it.contains("+ERROR") }
        if (text == null) {
            if (abandon() || restoreExpired()) markGap(READ_BACK_HALTED) else markGap(READ_BACK_NO_REPLY)
            return null
        }
        if (text.contains("+ERROR") || !ready(text)) {
            markGap(READ_BACK_NO_REPLY)
            return null
        }
        return text
    }

    private fun exchange(command: String, openedAtMs: Long, done: (String) -> Boolean): String? {
        exchangeWrote = false
        if (abandon()) return null
        port.write(command.toByteArray(MODULE_CHARSET))
        exchangeWrote = true
        val seen = StringBuilder()
        val deadline = minOf(nowMs() + 1_500L, giveUpAtMs)
        while (nowMs() < deadline) {
            if (abandon()) return null
            val bytes = port.read(200)
            if (bytes.isEmpty()) continue
            seen.append(bytes.toString(MODULE_CHARSET))
            accept(bytes, openedAtMs)
            if (done(seen.toString())) return seen.toString()
            if (seen.length > 4096) seen.delete(0, seen.length - 2048)
        }
        return null
    }

    private fun leaveAt(openedAtMs: Long) {
        port.write("AT+EXIT".toByteArray(MODULE_CHARSET))
        pumpUntil("+OK", openedAtMs)
    }

    private fun okReply(text: String?): Boolean {
        if (text == null) return false
        if (text.contains("+ERROR")) return false
        return text.contains("+OK")
    }

    fun accept(bytes: ByteArray, openedAtMs: Long) {
        if (bytes.isEmpty()) return
        pending.append(bytes.toString(MODULE_CHARSET))
        while (true) {
            var cut = pending.indexOf("\n")
            val cr = pending.indexOf("\r")
            if (cr >= 0 && (cut < 0 || cr < cut)) cut = cr
            if (cut < 0) return
            val line = pending.substring(0, cut)
            pending.delete(0, cut + 1)
            val parsed = parseModuleLine(line) ?: continue
            val now = nowMs()
            val sinceOpen = now - openedAtMs < 1_000L
            val sinceReset = resetAtMs?.let { now - it < RESET_STALE_MS } == true
            var next = parsed
            if (sinceOpen) next = next.copy(buffered = true)
            if (sinceOpen || sinceReset) next = next.copy(stale = true)
            val cm = next.distanceCm
            val address = next.address
            if (next.qual == "ok" && cm != null && address != null && !median.keep(address, cm)) {
                next = next.copy(qual = "rejected")
            }
            if (next.setId == null && setId != null) next = next.copy(setId = setId)
            onRange(next)
        }
    }

    private fun pumpUntil(token: String, openedAtMs: Long): Boolean {
        val seen = StringBuilder()
        val deadline = minOf(nowMs() + 1_500L, giveUpAtMs)
        while (nowMs() < deadline) {
            if (abandon()) return false
            val bytes = port.read(200)
            if (bytes.isNotEmpty()) {
                seen.append(bytes.toString(MODULE_CHARSET))
                accept(bytes, openedAtMs)
                if (seen.contains(token)) return true
                if (seen.length > 4096) seen.delete(0, seen.length - 2048)
            }
        }
        return false
    }
}

private const val EBYTE_VID = 0x1a86
private const val EBYTE_PID = 0x55d4
private const val USB_PERMISSION = "com.davidlang.wifimapper.USB_PERMISSION"
private const val PREFS = "uwb_module"

/**
 * The tag list for one reader. `appliedEpoch` advances only when `configure` returns
 * true, and only for the rest of that open. A refusal is held for that open so the
 * AT exchange is not repeated, and it is not a success. Any other failure is tried
 * at most three times, five seconds apart, on that open. A new device list or a new
 * open tries at once. That wait is not a success or a refusal.
 */
internal class ModuleDevices {
    private val lock = Any()
    private var deviceList: List<String> = emptyList()
    private var deviceEpoch = 0
    private var appliedEpoch = 0
    private var appliedOpen = Long.MIN_VALUE
    private var heldEpoch = 0
    private var heldOpen = Long.MIN_VALUE
    private var failedEpoch = 0
    private var failedOpen = Long.MIN_VALUE
    private var failedAt = Long.MIN_VALUE
    private var failCount = 0

    fun setDevices(devices: List<String>) {
        synchronized(lock) {
            deviceList = devices.toList()
            deviceEpoch += 1
        }
    }

    /** Bump the epoch so a held refusal is tried again. Used after the own address is typed. */
    fun retry() {
        synchronized(lock) { deviceEpoch += 1 }
    }

    /** True when `configure` ran. */
    fun applyDevices(
        session: ModuleSession,
        openedAt: Long,
        openId: Long,
        memory: ModuleMemory,
        serial: String = "",
    ): Boolean {
        val (epoch, list) = synchronized(lock) { deviceEpoch to deviceList }
        if (appliedOpen == openId && appliedEpoch == epoch) return false
        if (heldOpen == openId && heldEpoch == epoch) return false
        val sameFailure = failedOpen == openId && failedEpoch == epoch
        if (sameFailure && failCount >= CONFIGURE_TRIES) return false
        if (sameFailure && session.elapsedMs() < failedAt + 5_000L) return false
        if (list.isEmpty()) return false
        val ok = session.configure(list, openedAt, memory, serial)
        val nowEpoch = synchronized(lock) { deviceEpoch }
        if (nowEpoch != epoch) return true
        if (ok) {
            appliedEpoch = epoch
            appliedOpen = openId
            failCount = 0
        } else if (session.lastRefused()) {
            heldEpoch = epoch
            heldOpen = openId
        } else {
            failCount = if (sameFailure) failCount + 1 else 1
            failedEpoch = epoch
            failedOpen = openId
            failedAt = session.elapsedMs()
        }
        return true
    }
}

/**
 * Stop restores when this open made the module a base, or when `AT+RESET` was written and
 * `+OK` was not read. `baseLive` is not required for that second case.
 * That reset does not set needs-restore. The restore read-back sets the flag only when
 * the settings differ. A missed read-back leaves the flag unchanged.
 */
internal fun stopOwesRestore(baseLive: Boolean, resetSent: Boolean): Boolean =
    baseLive || resetSent

/**
 * Stop result for one serial.
 * [StopRestore.RESTORED] clears the flag and the time.
 * [StopRestore.DISAGREE] sets the flag. A serial with no time stores this failure's time.
 * [StopRestore.MISSED] leaves the flag and the time unchanged.
 */
internal fun noteStopRecord(
    memory: ModuleMemory,
    serial: String,
    outcome: StopRestore,
    nowMs: Long,
) {
    if (serial.isEmpty()) return
    when (outcome) {
        StopRestore.RESTORED -> memory.setNeedsRestore(serial, false)
        StopRestore.MISSED -> Unit
        StopRestore.DISAGREE -> {
            if (memory.baseAtMs(serial) == null) memory.noteBecameBase(serial, nowMs)
            else memory.setNeedsRestore(serial, true)
        }
    }
}

/**
 * USB serial reader for the Ebyte module. Owns the port on its own thread.
 * The Wi-Fi scan thread does not call this. Slot fills and interval writes run here.
 */
internal class EbyteReader(
    private val context: Context,
    private val onRange: (ModuleRange) -> Unit,
    private val onNote: (ModuleNote) -> Unit = {},
    private val onNotice: (String) -> Unit = {},
    private val onAsk: () -> Unit = {},
    private val memory: ModuleMemory = PrefsMemory(context),
) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val wake = Object()
    private val noteLock = Any()
    private val gate = ModuleGate(loadKnown())
    private val moduleDevices = ModuleDevices()
    private var openSerial = 0L
    private var setId: String? = null
    private var activeSerial = ""
    private var anchorWatch: AnchorWatch? = null
    private var notedStop = false
    /** True while a walk wants this module to be a base. False sets it back to a tag. */
    @Volatile private var walkActive = false
    private var walkEpoch = 0
    private var walkSettled = 0
    /** True while the startup restore is exchanging, so those lines are not a walk. */
    private var suppressRanges = false
    @Volatile private var baseLive = false
    /** `AT+RESET` was written on this open and `+OK` was not read. */
    @Volatile private var resetUnacked = false
    @Volatile private var restoring = false
    @Volatile private var stopped = false
    @Volatile private var connection: UsbDeviceConnection? = null
    private var thread: Thread? = null
    private var offered: UsbDevice? = null
    /** True from the moment a module is opened until that open returns. An attach must not replace [offered]. */
    private var moduleOpen = false
    /** Device names that failed to open. A later attach clears the name. */
    private val skipUntilAttach = HashSet<String>()
    /** Names that attach during the plug-in window. A late attach and a detach do not stay in it. */
    private val plugWatch = PlugWatch()
    /** Device names already probed in the window that is open. A detach clears the name. */
    private val plugProbed = HashSet<String>()
    /**
     * Serials probed while a module was open.
     * [permittedKnown] and a later probe in this walk do not open them.
     * [beginWalk] clears them, so the next walk may open a saved permitted serial.
     */
    private val ineligibleSerials = HashSet<String>()
    /** Detach generation for a device name, so a replug after the snapshot still counts. */
    private val detachEpoch = HashMap<String, Int>()
    private var usbEpoch = 0
    private var asked: UsbDevice? = null
    private var permissionSettled = false
    private var plugNotice = false
    private val line = ModuleLineState()
    private val publishLock = Any()
    private var publishedGen = -1

    fun currentLine(): String = line.text()

    /** Drops a failure sentence. Needs-restore stays until a read-back shows it restored. */
    fun dismissFailure(): Boolean {
        if (!line.dismiss()) return false
        publishLine()
        return true
    }

    fun showNoDevices() {
        line.addFailure(moduleNoneMessage())
        publishLine()
    }

    fun clearNoDevices() {
        line.clearFailure(moduleNoneMessage())
        publishLine()
    }

    private fun publishLine() {
        val (gen, text) = line.snapshot()
        val send = synchronized(publishLock) {
            if (gen <= publishedGen) {
                false
            } else {
                publishedGen = gen
                true
            }
        }
        if (send) onNotice(text)
    }

    /**
     * An Ebyte device that was already attached and that this walk has not opened.
     * It is not probed, and no permission dialog is requested.
     * A device that already failed to open is not described as unknown.
     */
    private fun unknownAlreadyPresent(): Boolean {
        val saved = permittedKnown() != null
        val tried = synchronized(wake) { skipUntilAttach.toSet() }
        val untouched = attachedEbyte().any { it.deviceName !in tried }
        return skipAlreadyAttached(saved, untouched)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = usbDevice(intent) ?: return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> offer(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> detach(device)
                USB_PERMISSION -> {
                    synchronized(wake) {
                        permissionSettled = true
                        wake.notifyAll()
                    }
                }
            }
        }
    }

    fun start() {
        if (thread != null) return
        stopped = false
        synchronized(wake) { ineligibleSerials.clear() }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        for (device in usb?.deviceList?.values.orEmpty()) offer(device)
        val aged = moduleTakeAgedNotice(context)
        if (aged != null) line.addFailure(aged)
        showModuleLineAtStart(
            line,
            savedPermittedAttached = permittedKnown() != null,
            unknownAlready = unknownAlreadyPresent(),
            needsRestore = memory.anyNeedsRestore(),
        )
        publishLine()
        val worker = Thread({ loop() }, "uwb-module")
        thread = worker
        worker.start()
    }

    fun stop() {
        stopped = true
        synchronized(wake) { wake.notifyAll() }
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        val worker = thread
        worker?.join(20_000L)
        dismissPlug()
        val stillExchanging = worker != null && worker.isAlive
        if (stopOwesRestore(baseLive, resetUnacked)) noteStop(null, false, READ_BACK_HALTED)
        if (stillExchanging) return
        closePort()
        thread = null
    }

    /** A walk is active. The open module is configured as a base. A second module from the last walk may open. */
    fun beginWalk() {
        synchronized(noteLock) { notedStop = false }
        synchronized(wake) {
            ineligibleSerials.clear()
            walkActive = true
            wake.notifyAll()
        }
        moduleDevices.retry()
        line.resumeAfterStop()
        publishLine()
    }

    /**
     * The walk ended. An open module is set back to a tag before this returns.
     * The reader stays up. Stop still ends a permission wait at once.
     */
    fun endWalk() {
        val epoch = synchronized(wake) {
            if (!walkActive && walkSettled >= walkEpoch) return
            walkActive = false
            walkEpoch += 1
            wake.notifyAll()
            walkEpoch
        }
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        synchronized(wake) {
            while (walkSettled < epoch && thread?.isAlive == true && SystemClock.elapsedRealtime() < deadline) {
                val remain = deadline - SystemClock.elapsedRealtime()
                if (remain <= 0L) return
                try {
                    wake.wait(remain)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    /** Tag list for the next configure. The uwb-module thread performs the write. */
    fun setDevices(devices: List<String>, id: String? = null) {
        if (id != null) setId = id
        moduleDevices.setDevices(devices)
        synchronized(wake) { wake.notifyAll() }
    }

    /** Lab default for a base whose own address was not saved. The next configure may write. */
    fun saveOwnAddress(hex: String) {
        val serial = activeSerial
        if (serial.isEmpty()) return
        val profile = RestoreProfile(ModuleRole.TAG, hex.uppercase(), WALKER_SOURCE, OPERATING_RN, OPERATING_INTV_MS)
        memory.saveProfile(serial, profile)
        moduleDevices.retry()
        synchronized(wake) { wake.notifyAll() }
    }

    fun deliver(intent: Intent?) {
        val device = intent?.let { usbDevice(it) } ?: return
        when (intent.action) {
            UsbManager.ACTION_USB_DEVICE_DETACHED -> detach(device)
            else -> offer(device)
        }
    }

    private fun offer(device: UsbDevice) {
        if (!isEbyte(device)) return
        synchronized(wake) {
            skipUntilAttach.remove(device.deviceName)
            plugWatch.attach(device.deviceName, SystemClock.elapsedRealtime())
            if (attachAssignsOffered(moduleOpen || connection != null)) offered = device
            wake.notifyAll()
        }
    }

    /** Detach closes the port. It does not identify a module. */
    private fun detach(device: UsbDevice) {
        val closedOpen = synchronized(wake) {
            val wasOpen = offered == device && (moduleOpen || connection != null)
            if (offered == device) offered = null
            if (asked == device) asked = null
            skipUntilAttach.remove(device.deviceName)
            plugWatch.detach(device.deviceName)
            plugProbed.remove(device.deviceName)
            usbEpoch += 1
            detachEpoch[device.deviceName] = usbEpoch
            wake.notifyAll()
            wasOpen
        }
        closePort()
        if (closedOpen) {
            line.clearFailure(moduleNoAnchorMessage())
            line.waiting(PlugPrompt.PLUG, unknownAlreadyPresent())
            publishLine()
        } else if (line.isSkipped() && !unknownAlreadyPresent()) {
            line.waiting(PlugPrompt.PLUG, false)
            publishLine()
        }
    }

    private fun loop() {
        var prompt = PlugPrompt.PLUG
        while (!stopped) {
            ackIdleWalkEnd()
            val known = permittedKnown()
            if (known != null) {
                val serial = serialOf(known)
                note("attach", serial, "attached")
                note("permission", serial, "granted")
                note("serial", serial, if (serial.isEmpty()) "empty" else "read")
                note("decision", serial, "saved")
                saveKnown()
                val opened = openNow(known)
                prompt = when {
                    opened -> PlugPrompt.PLUG
                    line.hasFailure(moduleHandshakeFailedMessage()) -> PlugPrompt.PLUG
                    else -> PlugPrompt.OPEN_FAILED
                }
                continue
            }
            when (runPlugWindow(prompt)) {
                WindowResult.OPENED -> prompt = PlugPrompt.PLUG
                WindowResult.OPEN_FAILED -> {
                    if (!line.hasFailure(moduleHandshakeFailedMessage())) prompt = PlugPrompt.OPEN_FAILED
                }
                WindowResult.NONE -> {
                    prompt = PlugPrompt.TRY_AGAIN
                    pauseBeforeNextPlug()
                }
            }
            if (stopped) return
        }
    }

    /**
     * A permitted Ebyte device whose serial is already saved. No plug instruction.
     * A held port stays with the module that is open.
     * A serial probed while a module was open stays closed for the rest of this walk.
     */
    private fun permittedKnown(): UsbDevice? {
        if (connection != null) return null
        val manager = usb ?: return null
        for (device in attachedEbyte()) {
            if (skipped(device.deviceName)) continue
            if (!manager.hasPermission(device)) continue
            val serial = serialOf(device)
            if (ineligible(serial)) continue
            if (gate.isKnown(serial)) return device
        }
        return null
    }

    private enum class WindowResult { OPENED, OPEN_FAILED, NONE }

    private fun runPlugWindow(prompt: PlugPrompt): WindowResult {
        val epoch = synchronized(wake) { usbEpoch }
        val present = attachedEbyte().map { it.deviceName }
        synchronized(wake) {
            plugProbed.clear()
            val already = ArrayList<String>()
            for (name in present) {
                val detachedAt = detachEpoch[name]
                if (detachedAt == null || detachedAt <= epoch) already += name
            }
            plugWatch.begin(already)
        }
        showPlug(prompt)
        val action = collectPlug()
        if (action == null || stopped) {
            synchronized(wake) { plugWatch.end() }
            if (!stopped) note("decision", null, "rejected")
            return WindowResult.NONE
        }
        val ok = try {
            openNow(action)
        } finally {
            probeArrivals()
            synchronized(wake) { plugWatch.end() }
        }
        return if (ok) WindowResult.OPENED else WindowResult.OPEN_FAILED
    }

    /**
     * Probe each Ebyte device that attaches during the window, as it attaches.
     * A device already attached when the window opens is not an arrival.
     * An attach at or after the deadline does not count, including while permission waits.
     * A serial read may run past the deadline. A name that attached before the deadline
     * is still read, including one that arrived during that read.
     * An arrival already waiting is probed on the next pass. The window is not slept out first.
     * The first readable serial is opened without waiting for the window to end.
     * A later readable serial is saved and does not take the port.
     * No readable serial returns null.
     */
    private fun collectPlug(): UsbDevice? {
        val deadline = SystemClock.elapsedRealtime() + PLUG_WINDOW_MS
        synchronized(wake) { plugWatch.arm(deadline) }
        var chosen: UsbDevice? = null
        while (!stopped) {
            val found = probeArrivals()
            if (chosen == null && found != null) chosen = found
            if (stopped) break
            when (plugPace(chosen != null, unprobedArrival(), SystemClock.elapsedRealtime() >= deadline)) {
                PlugPace.OPEN -> return chosen
                PlugPace.PROBE -> continue
                PlugPace.END -> break
                PlugPace.WAIT -> if (!awaitArrival(deadline)) break
            }
        }
        return if (stopped) null else chosen
    }

    /**
     * Permission and serial for each arrival not yet probed. Does not open a second port.
     * After the reader has stopped, this does not read a serial and does not request permission.
     * A serial read while a module is open is saved and stays ineligible until the next walk.
     */
    private fun probeArrivals(whileOpen: (() -> Boolean)? = null): UsbDevice? {
        if (stopped) return null
        if (whileOpen != null && !whileOpen()) return null
        if (!synchronized(wake) { plugWatch.watching() }) return null
        var chosen: UsbDevice? = null
        for (name in arrivals()) {
            if (stopped) return chosen
            val fresh = synchronized(wake) { plugProbed.add(name) }
            if (!fresh) continue
            if (stopped) return chosen
            note("attach", null, "attached")
            val found = ebyteNamed(name) ?: continue
            if (stopped) return chosen
            val moduleWasOpen = synchronized(wake) { moduleOpen || connection != null }
            val read = readSerial(found, whileOpen) ?: continue
            val known = gate.isKnown(read)
            gate.remember(read)
            saveKnown()
            if (moduleWasOpen) markIneligible(read)
            note("decision", read, if (known) "saved" else "identified")
            val open = serialToOpen(
                read,
                chosen != null || connection != null || ineligible(read),
            )
            if (open != null) chosen = found
        }
        return chosen
    }

    /**
     * Probes arrivals on this thread while [device] is the open module.
     * It reads the open module and does not assign [offered].
     * The permission wait ends when this open ends, including when [openHeld] is false,
     * so a replug of the first module does not keep this probe.
     * The open read loop keeps transferring, applying devices, checking anchors,
     * and accepting ranges while this probe waits on a USB permission dialog.
     */
    private fun probeWhileOpen(device: UsbDevice, openId: Long) {
        val still = { probePermissionWaits(stopped, sameOpen(device, openId)) }
        while (still()) {
            val pause = try {
                probeArrivals(still)
                false
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
                true
            }
            if (!waitProbe(still, pause)) return
        }
    }

    private fun sameOpen(device: UsbDevice, openId: Long): Boolean {
        if (!openHeld(device)) return false
        return synchronized(wake) { openSerial == openId }
    }

    private fun openHeld(device: UsbDevice): Boolean = synchronized(wake) {
        !stopped && offered == device && connection != null
    }

    /** False when this open has ended. A failed probe waits so it cannot spin. */
    private fun waitProbe(stillOpen: () -> Boolean, pause: Boolean): Boolean {
        synchronized(wake) {
            if (!stillOpen()) return false
            val pending = !pause &&
                plugWatch.watching() &&
                plugWatch.names().any { it !in plugProbed }
            if (!pending) {
                try {
                    wake.wait(200)
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return stillOpen()
    }

    private fun markIneligible(serial: String) {
        if (serial.isEmpty()) return
        synchronized(wake) { ineligibleSerials += serial }
    }

    private fun ineligible(serial: String): Boolean = synchronized(wake) {
        serial in ineligibleSerials
    }

    private fun unprobedArrival(): Boolean = synchronized(wake) {
        plugWatch.names().any { it !in plugProbed }
    }

    /**
     * True when the loop should probe again.
     * An arrival already recorded returns at once, so a notify from that attach
     * does not leave the window sleeping until the deadline.
     */
    private fun awaitArrival(deadlineMs: Long): Boolean {
        if (ackIdleWalkEnd()) return false
        synchronized(wake) {
            if (unprobedArrival()) return true
            val remain = deadlineMs - SystemClock.elapsedRealtime()
            val walkEnded = !walkActive && walkEpoch > walkSettled
            if (remain <= 0L || stopped || walkEnded) return false
            try {
                wake.wait(remain)
            } catch (_: InterruptedException) {
                return false
            }
        }
        if (ackIdleWalkEnd()) return false
        return !stopped
    }

    /** After a window that identified nothing, wait before the next plug window. */
    private fun pauseBeforeNextPlug() {
        val deadline = SystemClock.elapsedRealtime() + PLUG_AGAIN_MS
        synchronized(wake) { plugWatch.beginGap() }
        try {
            while (!stopped && SystemClock.elapsedRealtime() < deadline) {
                if (!waitUntil(deadline)) return
            }
        } finally {
            synchronized(wake) { plugWatch.endGap() }
        }
    }

    /**
     * Permission and the serial for one device that attached during the window.
     * Null when the serial cannot be read. A saved serial is still returned.
     */
    private fun readSerial(device: UsbDevice, whileOpen: (() -> Boolean)? = null): String? {
        if (stopped) return null
        if (whileOpen != null && !whileOpen()) return null
        val manager = usb ?: return null
        val granted = if (manager.hasPermission(device)) {
            true
        } else {
            ensurePermission(device, whileOpen)
        }
        if (stopped) return null
        if (whileOpen != null && !whileOpen()) return null
        val serial = if (granted) serialOf(device) else ""
        note("permission", serial.ifEmpty { null }, if (granted) "granted" else "denied")
        if (!granted) return null
        note("serial", serial.ifEmpty { null }, if (serial.isEmpty()) "empty" else "read")
        if (serial.isEmpty()) return null
        return serial
    }

    private fun openNow(device: UsbDevice): Boolean {
        synchronized(wake) {
            offered = device
            moduleOpen = true
        }
        try {
            dismissPlug()
            val ok = openAndRead(device)
            if (!ok) {
                failOpen(device)
                if (line.hasFailure(moduleHandshakeFailedMessage())) {
                    line.waiting(PlugPrompt.PLUG, unknownAlreadyPresent())
                } else {
                    line.waiting(PlugPrompt.OPEN_FAILED, false)
                }
            } else {
                line.clearFailure(moduleNoAnchorMessage())
                line.waiting(PlugPrompt.PLUG, unknownAlreadyPresent())
            }
            publishLine()
            return ok
        } finally {
            synchronized(wake) { moduleOpen = false }
        }
    }

    private fun failOpen(device: UsbDevice) {
        synchronized(wake) {
            if (offered == device) offered = null
            skipUntilAttach += device.deviceName
            if (asked == device) asked = null
            wake.notifyAll()
        }
    }

    private fun ensurePermission(device: UsbDevice, whileOpen: (() -> Boolean)? = null): Boolean {
        val manager = usb ?: return false
        if (!probePermissionWaits(stopped, whileOpen?.invoke() ?: true)) return false
        if (skipped(device.deviceName)) return false
        if (manager.hasPermission(device)) {
            synchronized(wake) { if (asked == device) asked = null }
            return true
        }
        val start = synchronized(wake) {
            when {
                asked == device -> false
                asked != null -> return false
                else -> {
                    permissionSettled = false
                    asked = device
                    true
                }
            }
        }
        if (start) {
            if (!probePermissionWaits(stopped, whileOpen?.invoke() ?: true)) {
                synchronized(wake) { if (asked == device) asked = null }
                return false
            }
            requestPermission(manager, device)
        }
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        while (probePermissionWaits(stopped, whileOpen?.invoke() ?: true) && !manager.hasPermission(device)) {
            val finished = synchronized(wake) {
                if (!probePermissionWaits(stopped, whileOpen?.invoke() ?: true)) return@synchronized true
                val remain = deadline - SystemClock.elapsedRealtime()
                if (permissionSettled || asked != device || remain <= 0L) {
                    true
                } else {
                    try {
                        wake.wait(remain)
                    } catch (_: InterruptedException) {
                        return false
                    }
                    false
                }
            }
            if (finished) break
        }
        if (!probePermissionWaits(stopped, whileOpen?.invoke() ?: true)) {
            synchronized(wake) { if (asked == device) asked = null }
            return false
        }
        val granted = !stopped && manager.hasPermission(device)
        synchronized(wake) {
            val finished = granted || permissionSettled || SystemClock.elapsedRealtime() >= deadline
            if (asked == device && (granted || finished)) asked = null
        }
        return granted
    }

    private fun waitUntil(deadlineMs: Long): Boolean {
        if (ackIdleWalkEnd()) return false
        synchronized(wake) {
            val remain = deadlineMs - SystemClock.elapsedRealtime()
            val walkEnded = !walkActive && walkEpoch > walkSettled && connection == null && !moduleOpen
            if (remain <= 0L || stopped || walkEnded) return false
            try {
                wake.wait(remain)
            } catch (_: InterruptedException) {
                return false
            }
        }
        if (ackIdleWalkEnd()) return false
        return !stopped
    }

    /** When no module is open, a walk end is finished here so [endWalk] does not wait out a plug window. */
    private fun ackIdleWalkEnd(): Boolean {
        val epoch = synchronized(wake) {
            if (walkActive || moduleOpen || connection != null) return false
            if (walkSettled >= walkEpoch) return false
            walkEpoch
        }
        settleWalk(epoch)
        return true
    }

    private fun settleWalk(epoch: Int) {
        synchronized(wake) {
            if (walkSettled < epoch) walkSettled = epoch
            wake.notifyAll()
        }
    }

    /** Restore when this open owes one, then write role 0 without needing a saved profile. */
    private fun finishWalkOnOpen(session: ModuleSession, openedAt: Long, device: UsbDevice) {
        if (connection != null && stopOwesRestore(baseLive, resetUnacked)) {
            restoring = true
            try {
                val result = session.restore(memory.profile(activeSerial), openedAt, RESTORE_LIMIT_MS)
                noteStop(result.readBack, result.ok, result.readBackReason)
            } finally {
                restoring = false
            }
        }
        if (connection != null) session.applyTagRole(openedAt)
        if (synchronized(wake) { offered == device && connection != null }) {
            line.showWalkStopped()
            publishLine()
        }
    }

    private fun showPlug(prompt: PlugPrompt) {
        plugNotice = true
        line.waiting(prompt, unknownAlreadyPresent())
        publishLine()
    }

    private fun dismissPlug() {
        plugNotice = false
    }

    private fun note(phase: String, serial: String?, result: String?) {
        onNote(
            ModuleNote(
                phase = phase,
                serial = serial?.takeIf { it.isNotEmpty() },
                result = result,
                setId = setId,
            ),
        )
    }

    private fun arrivals(): List<String> = synchronized(wake) { plugWatch.names() }

    private fun skipped(name: String): Boolean = synchronized(wake) { name in skipUntilAttach }

    private fun attachedEbyte(): List<UsbDevice> {
        return usb?.deviceList?.values?.filter { isEbyte(it) }.orEmpty()
    }

    private fun ebyteNamed(name: String): UsbDevice? {
        val device = usb?.deviceList?.get(name) ?: return null
        return if (isEbyte(device)) device else null
    }

    private fun openAndRead(device: UsbDevice): Boolean {
        synchronized(ModulePortClaim.lock) { ModulePortClaim.held = true }
        try {
            return openClaimed(device)
        } finally {
            suppressRanges = false
            synchronized(ModulePortClaim.lock) { ModulePortClaim.held = false }
        }
    }

    private fun openClaimed(device: UsbDevice): Boolean {
        resetUnacked = false
        val serial = serialOf(device).takeIf { it.isNotEmpty() }
        val manager = usb
        if (manager == null) {
            note("claim", serial, "failed")
            return false
        }
        val ends = endpoints(device)
        if (ends == null) {
            note("claim", serial, "failed")
            return false
        }
        val conn = try {
            manager.openDevice(device)
        } catch (e: Throwable) {
            note("exception", serial, exceptionText(e))
            return false
        }
        if (conn == null) {
            note("claim", serial, "failed")
            return false
        }
        connection = conn
        val claimed = ArrayList<UsbInterface>()
        try {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (conn.claimInterface(iface, true)) claimed += iface
            }
            note("claim", serial, if (claimed.isEmpty()) "failed" else "claimed")
            val coded = setLineCoding(conn, ends.control)
            note("line", serial, if (coded) "set" else "failed")
            val port = UsbModulePort(conn, ends.inn, ends.out)
            val openedAt = SystemClock.elapsedRealtime()
            suppressRanges = true
            val session = ModuleSession(port, ::deliverRange)
            session.halt = { session.restoreExpired() || (stopped && !restoring) }
            session.setId = setId
            val shook = session.handshake(openedAt)
            note("handshake", serial, if (shook) "ok" else "failed")
            if (!shook) {
                line.fail(moduleHandshakeFailedMessage())
                publishLine()
                return false
            }
            activeSerial = serialOf(device)
            line.opened()
            publishLine()
            val nowWall = System.currentTimeMillis()
            val dropped = dropAgedRecords(memory, nowWall)
            if (dropped.isNotEmpty()) {
                line.addFailure(moduleRestoreAgedMessage())
                publishLine()
                if (activeSerial in dropped) {
                    onNote(ModuleNote(phase = "restore", serial = activeSerial, result = "aged"))
                }
            }
            if (restoreAge(memory, activeSerial, nowWall) == RestoreAge.FRESH) {
                restoring = true
                try {
                    val result = session.restore(memory.profile(activeSerial), openedAt, RESTORE_LIMIT_MS)
                    applyRestoreRead(memory, activeSerial, result.readBack, result.ok, System.currentTimeMillis())
                    line.setNeedsRestore(memory.anyNeedsRestore())
                    val (text, reason) = readBackFields(result)
                    onNote(
                        ModuleNote(
                            phase = "restore",
                            serial = activeSerial,
                            readBack = text,
                            readBackReason = reason,
                            result = if (result.ok) "restored" else "restore-failed",
                            needsRestore = memory.needsRestore(activeSerial),
                        ),
                    )
                    publishLine()
                } finally {
                    restoring = false
                }
            }
            if (!walkActive) session.applyTagRole(openedAt)
            suppressRanges = false
            val openId = ++openSerial
            val buf = ByteArray(512)
            val probe = Thread({ probeWhileOpen(device, openId) }, "uwb-probe")
            probe.start()
            try {
                while (!stopped && offered == device && connection != null) {
                    session.setId = setId
                    val epoch = synchronized(wake) { if (walkActive) -1 else walkEpoch }
                    val pending = epoch >= 0 && synchronized(wake) { epoch > walkSettled }
                    if (pending) {
                        finishWalkOnOpen(session, openedAt, device)
                        settleWalk(epoch)
                    } else if (walkActive && moduleDevices.applyDevices(session, openedAt, openId, memory, activeSerial)) {
                        val result = session.lastDetail()
                        if (result != null) handleConfigure(result)
                    }
                    val due = anchorWatch?.due(SystemClock.elapsedRealtime())
                    if (due != null) {
                        line.fail(due)
                        publishLine()
                    }
                    if (stopped || offered != device || connection == null) break
                    val n = conn.bulkTransfer(ends.inn, buf, buf.size, 200)
                    if (n <= 0) continue
                    session.accept(buf.copyOf(n), openedAt)
                }
            } finally {
                synchronized(wake) { wake.notifyAll() }
                try {
                    probe.join()
                } catch (_: InterruptedException) {
                }
            }
            if (stopped && stopOwesRestore(baseLive, resetUnacked)) {
                if (connection != null) {
                    restoring = true
                    val result = session.restore(memory.profile(activeSerial), openedAt, RESTORE_LIMIT_MS)
                    restoring = false
                    noteStop(result.readBack, result.ok, result.readBackReason)
                }
            }
            return true
        } catch (e: Throwable) {
            note("exception", serial, exceptionText(e))
            return false
        } finally {
            if (stopOwesRestore(baseLive, resetUnacked)) noteStop(null, false, READ_BACK_HALTED)
            for (iface in claimed) {
                try {
                    conn.releaseInterface(iface)
                } catch (_: Throwable) {
                }
            }
            closePort()
        }
    }

    private fun deliverRange(range: ModuleRange) {
        if (suppressRanges) return
        val watch = anchorWatch
        if (watch != null) {
            watch.onRange(range.address)
            if (watch.hasHeard()) line.anchorHeard()
        }
        publishLine()
        onRange(range)
    }

    private fun handleConfigure(result: ConfigureResult) {
        val (text, reason) = readBackFields(result)
        onNote(
            ModuleNote(
                phase = "start",
                serial = activeSerial,
                version = result.read?.version,
                fieldsRead = result.read?.let { storedText(it) },
                fieldsWritten = if (result.written.isEmpty()) "none" else result.written.joinToString(" "),
                readBack = text,
                readBackReason = reason,
                result = result.label,
                profileSaved = result.profileSaved,
                setId = setId,
            ),
        )
        if (result.askOwnAddress) onAsk()
        resetUnacked = result.resetSent
        if (result.ok || result.resetDone) baseLive = true
        line.setNeedsRestore(memory.anyNeedsRestore())
        val shown = applyConfigureDisplay(line, result, SystemClock.elapsedRealtime())
        if (shown.replaceWatch) anchorWatch = shown.watch
        publishLine()
    }

    private fun noteStop(readBack: StoredModule?, ok: Boolean, reason: String?) {
        synchronized(noteLock) {
            if (notedStop) return
            notedStop = true
            val outcome = when {
                ok -> StopRestore.RESTORED
                readBack != null -> StopRestore.DISAGREE
                else -> StopRestore.MISSED
            }
            noteStopRecord(memory, activeSerial, outcome, System.currentTimeMillis())
            val needs = if (activeSerial.isEmpty()) outcome == StopRestore.DISAGREE else memory.needsRestore(activeSerial)
            onNote(
                ModuleNote(
                    phase = "stop",
                    serial = activeSerial.takeIf { it.isNotEmpty() },
                    readBack = readBack?.let { storedText(it) },
                    readBackReason = when {
                        ok -> null
                        readBack != null -> READ_BACK_DIFFER
                        else -> reason
                    },
                    result = if (ok) "restored" else "restore-failed",
                    needsRestore = needs,
                    setId = setId,
                ),
            )
            line.setNeedsRestore(memory.anyNeedsRestore())
            publishLine()
            baseLive = false
            resetUnacked = false
        }
    }

    private fun requestPermission(manager: UsbManager, device: UsbDevice) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(USB_PERMISSION).setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
        manager.requestPermission(device, pending)
    }

    private fun closePort() {
        val conn = connection
        connection = null
        try {
            conn?.close()
        } catch (_: Throwable) {
        }
    }

    private fun saveKnown() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet("serials", gate.knownSerials())
            .apply()
    }

    private fun loadKnown(): Set<String> {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("serials", emptySet())
            .orEmpty()
    }

    private fun exceptionText(e: Throwable): String {
        val name = e.javaClass.simpleName.ifEmpty { "Throwable" }
        val message = e.message?.trim().orEmpty().lineSequence().firstOrNull().orEmpty()
        val text = if (message.isEmpty()) name else "$name: $message"
        return if (text.length <= 200) text else text.take(200)
    }
}

private object ModulePortClaim {
    val lock = Any()
    var held = false
}

/**
 * Drops a restore record older than four hours.
 * A newer record is applied when that USB device is already permitted.
 * No device, or no permission, leaves the record for the next attach.
 * This does not configure a walk and does not record ranges.
 */
internal fun restoreFreshAtStartup(
    context: Context,
    nowMs: Long = System.currentTimeMillis(),
    claimPort: Boolean = true,
) {
    val memory = PrefsMemory(context)
    if (dropAgedRecords(memory, nowMs).isNotEmpty()) memory.markAgedNotice()
    if (!claimPort) return
    val usb = context.getSystemService(UsbManager::class.java) ?: return
    val devices = usb.deviceList.values.filter { isEbyte(it) && usb.hasPermission(it) }
    if (devices.isEmpty()) return
    if (devices.none { restoreAge(memory, serialOf(it), nowMs) == RestoreAge.FRESH }) return
    Thread({
        synchronized(ModulePortClaim.lock) {
            if (!ModulePortClaim.held) {
                ModulePortClaim.held = true
                try {
                    val at = System.currentTimeMillis()
                    for (device in devices) restoreOneDevice(usb, device, memory, at)
                } finally {
                    ModulePortClaim.held = false
                }
            }
        }
    }, "uwb-restore").start()
}

private fun restoreOneDevice(usb: UsbManager, device: UsbDevice, memory: ModuleMemory, nowMs: Long) {
    val serial = serialOf(device)
    if (restoreAge(memory, serial, nowMs) != RestoreAge.FRESH) return
    if (!usb.hasPermission(device)) return
    val ends = endpoints(device) ?: return
    val conn = usb.openDevice(device) ?: return
    val claimed = ArrayList<UsbInterface>()
    try {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (conn.claimInterface(iface, true)) claimed += iface
        }
        setLineCoding(conn, ends.control)
        val port = UsbModulePort(conn, ends.inn, ends.out)
        val openedAt = SystemClock.elapsedRealtime()
        val session = ModuleSession(port, {})
        session.halt = { session.restoreExpired() }
        if (!session.handshake(openedAt)) return
        val result = session.restore(memory.profile(serial), openedAt, RESTORE_LIMIT_MS)
        applyRestoreRead(memory, serial, result.readBack, result.ok, System.currentTimeMillis())
    } catch (_: Throwable) {
    } finally {
        for (iface in claimed) {
            try {
                conn.releaseInterface(iface)
            } catch (_: Throwable) {
            }
        }
        try {
            conn.close()
        } catch (_: Throwable) {
        }
    }
}

private class UsbEnds(val control: UsbInterface, val inn: UsbEndpoint, val out: UsbEndpoint)

private class UsbModulePort(
    private val conn: UsbDeviceConnection,
    private val inn: UsbEndpoint,
    private val out: UsbEndpoint,
) : ModulePort {
    override fun write(bytes: ByteArray) {
        var rest = bytes
        while (rest.isNotEmpty()) {
            val n = conn.bulkTransfer(out, rest, rest.size, 500)
            if (n <= 0) return
            if (n >= rest.size) return
            rest = rest.copyOfRange(n, rest.size)
        }
    }

    override fun read(timeoutMs: Int): ByteArray {
        val buf = ByteArray(512)
        val n = conn.bulkTransfer(inn, buf, buf.size, timeoutMs)
        if (n <= 0) return ByteArray(0)
        return buf.copyOf(n)
    }
}

private fun isEbyte(device: UsbDevice): Boolean {
    return device.vendorId == EBYTE_VID && device.productId == EBYTE_PID
}

private fun serialOf(device: UsbDevice): String {
    return try {
        device.serialNumber?.trim().orEmpty()
    } catch (_: SecurityException) {
        ""
    }
}

private fun endpoints(device: UsbDevice): UsbEnds? {
    var control: UsbInterface? = null
    var data: UsbInterface? = null
    var inn: UsbEndpoint? = null
    var out: UsbEndpoint? = null
    for (i in 0 until device.interfaceCount) {
        val iface = device.getInterface(i)
        if (iface.interfaceClass == UsbConstants.USB_CLASS_COMM) control = iface
        for (e in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(e)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) {
                inn = ep
                data = iface
            } else {
                out = ep
                if (data == null) data = iface
            }
        }
    }
    val face = data ?: return null
    return UsbEnds(control ?: face, inn ?: return null, out ?: return null)
}

private fun setLineCoding(conn: UsbDeviceConnection, iface: UsbInterface): Boolean {
    val coding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
    coding.putInt(921600)
    coding.put(0) // one stop bit
    coding.put(0) // no parity
    coding.put(8)
    val index = iface.id
    val line = conn.controlTransfer(0x21, 0x20, 0, index, coding.array(), 7, 1_000)
    val state = conn.controlTransfer(0x21, 0x22, 0x3, index, null, 0, 1_000)
    return line >= 0 && state >= 0
}

private fun usbDevice(intent: Intent): UsbDevice? {
    return if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }
}
