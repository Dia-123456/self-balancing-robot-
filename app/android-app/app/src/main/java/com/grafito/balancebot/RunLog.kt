package com.grafito.balancebot

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max

/**
 * Every balancing try is saved as one CSV in the app's own folder
 * (Android/data/com.grafito.balancebot/files/runs, read by tools/runs.py over adb).
 *
 *   # key=value          header: time, mode, every setting, note
 *   kind,t,...           R = robot status (20/s), P = phone tilt as sent (~125/s), E = event
 *   # end key=value      footer: outcome, seconds balanced, peaks
 *
 * A run starts when the robot arms (or Record is pressed) with the last second
 * before it, and ends a second after the robot disarms.
 */
class RunLog(private val dir: File) {
    companion object {
        const val COLUMNS = "kind,t_s,state,theta_deg,theta0_deg,rsin_mm,p,i,d,wheel_dps,accel_dps2," +
                            "cmdA_dps,cmdB_dps,measA_dps,measB_dps,pitch_deg,rate_dps,drive_dps,turn_dps,event"
        private const val PRE_S = 1.0f
        private const val POST_S = 1.0f
        private val STAMP = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    /** What the Runs page shows for one file. */
    class Info(val file: File, val head: Map<String, String>, val end: Map<String, String>)

    private var file: File? = null
    private var out: StringBuilder? = null
    private var t0 = 0f
    private var stopAt = Float.NaN              // end time once the robot disarmed
    @Volatile var manual = false; private set    // Record button: runs until pressed again
    private val pre = ArrayDeque<Pair<Float, String>>()
    // footer stats
    private var balancedS = 0f; private var lastT = 0f; private var lastState = 0
    private var peakDps = 0f; private var peakTheta = 0f; private var samples = 0

    init { dir.mkdirs() }

    val active get() = synchronized(this) { out != null }

    @Synchronized fun start(t: Float, head: Map<String, Any>, isManual: Boolean = false) {
        if (out != null) return
        val f = File(dir, "run_" + STAMP.format(Date()) + ".csv")
        val sb = StringBuilder("# grafito balance run v1\n")
        head.forEach { (k, v) -> sb.append("# ").append(k).append('=').append(v).append('\n') }
        sb.append(COLUMNS).append('\n')
        pre.forEach { sb.append(it.second) }   // the second before the start
        pre.clear()
        file = f; out = sb; t0 = t; stopAt = Float.NaN; manual = isManual
        balancedS = 0f; lastT = t; lastState = 0; peakDps = 0f; peakTheta = 0f; samples = 0
        f.writeText(sb.toString()); sb.setLength(0)
    }

    /** Robot status, 20 a second. Returns true when the run just ended (the file is complete). */
    @Synchronized fun robot(t: Float, s: Status): Boolean {
        val row = String.format(Locale.US, "R,%.3f,%d,%.3f,%.3f,%.3f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,,,,,\n",
            t, s.state, s.tilt, s.theta0, s.rsin, s.p, s.i, s.d, s.wheelSpeed, s.wheelAccel, s.cmdA, s.cmdB, s.measA, s.measB)
        val sb = out ?: run { buffer(t, row); return false }
        sb.append(row)
        if (lastState == 1) balancedS += t - lastT
        lastT = t; lastState = s.state; samples++
        if (s.state == 1) { peakDps = max(peakDps, abs(s.wheelSpeed)); peakTheta = max(peakTheta, abs(s.tilt)) }
        if (!manual && !s.armed && stopAt.isNaN()) {
            stopAt = t + POST_S
            sb.append(String.format(Locale.US, "E,%.3f,,,,,,,,,,,,,,,,,,stopped: %s\n", t, Status.NAMES[s.state] ?: s.state))
            endState = s.state
        }
        flushIfBig()
        if (!stopAt.isNaN() && t >= stopAt) { finish(t); return true }
        return false
    }
    private var endState = 0

    /** Phone tilt exactly as sent to the robot. */
    @Synchronized fun phone(t: Float, pitch: Float, rate: Float, drive: Int, turn: Int) {
        val row = String.format(Locale.US, "P,%.3f,,,,,,,,,,,,,,%.3f,%.2f,%d,%d,\n", t, pitch, rate, drive, turn)
        out?.append(row) ?: buffer(t, row)
    }

    @Synchronized fun event(t: Float, text: String) {
        out?.append(String.format(Locale.US, "E,%.3f,,,,,,,,,,,,,,,,,,%s\n", t, text.replace(',', ';').replace('\n', ' ')))
    }

    /** End now (Record pressed again, or the link dropped). Returns the file, or null if none was open. */
    @Synchronized fun finish(t: Float, why: String? = null): File? {
        val sb = out ?: return null
        val f = file!!
        if (why != null) sb.append(String.format(Locale.US, "E,%.3f,,,,,,,,,,,,,,,,,,stopped: %s\n", t, why))
        val outcome = when {
            why != null -> why
            manual -> "manual recording"
            else -> Status.NAMES[endState] ?: "state $endState"
        }
        sb.append("# end outcome=").append(outcome)
            .append(String.format(Locale.US, " length_s=%.1f balanced_s=%.1f peak_rpm=%.0f peak_theta_deg=%.1f samples=%d\n",
                t - t0, balancedS, peakDps / 6f, peakTheta, samples))
        f.appendText(sb.toString())
        out = null; file = null
        return f
    }

    private fun buffer(t: Float, row: String) {
        pre.addLast(t to row)
        while (pre.isNotEmpty() && pre.first().first < t - PRE_S) pre.removeFirst()
    }

    private fun flushIfBig() {
        val sb = out ?: return
        if (sb.length > 16_000) { file!!.appendText(sb.toString()); sb.setLength(0) }
    }

    // ---------- reading back ----------
    fun list(): List<Info> = (dir.listFiles { f -> f.name.startsWith("run_") && f.name.endsWith(".csv") } ?: emptyArray())
        .sortedByDescending { it.name }
        .map { read(it) }

    fun read(f: File): Info {
        val head = LinkedHashMap<String, String>(); val end = LinkedHashMap<String, String>()
        f.forEachLine { line ->
            when {
                line.startsWith("# end ") -> line.removePrefix("# end ").let { parseEnd(it, end) }
                line.startsWith("# ") && '=' in line -> line.removePrefix("# ").split('=', limit = 2).let { head[it[0]] = it[1] }
            }
        }
        return Info(f, head, end)
    }

    private fun parseEnd(s: String, into: MutableMap<String, String>) {
        // outcome can contain spaces: everything before " length_s=" is the outcome
        val k = s.indexOf(" length_s=")
        into["outcome"] = s.substring(0, if (k < 0) s.length else k).removePrefix("outcome=")
        if (k >= 0) s.substring(k + 1).split(' ').forEach { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { into[it[0]] = it[1] } }
    }

    /** Notes can be added after a run; the newest one wins. */
    fun addNote(f: File, note: String) = f.appendText("# note=${note.replace('\n', ' ')}\n")

    fun zip(to: java.io.OutputStream) = ZipOutputStream(to).use { z ->
        list().forEach { info -> z.putNextEntry(ZipEntry(info.file.name)); info.file.inputStream().use { it.copyTo(z) }; z.closeEntry() }
    }

    fun deleteAll() { if (!active) list().forEach { it.file.delete() } }
}
