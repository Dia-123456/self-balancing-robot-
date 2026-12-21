package com.grafito.balancebot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {

    companion object {
        const val SEND_EVERY_NS = 8_000_000L      // tilt about 125 times a second
        // Kept low on purpose; the firmware caps these too (Balance.h SAFE_MAX_SPEED etc).
        const val MAX_DRIVE = 300f                // wheel deg/s at full joystick (50 rpm)
        const val MAX_TURN = 200f
        const val TEST_MAX_RPM = 100f
        const val TEST_DEFAULT_RPM = 20f
        const val MODE_ACCEL = 0
        const val MODE_VEL = 1
    }

    // ---------- settings (defaults = the simulated, tuned ones) ----------
    /** perMode: separate values for acceleration and velocity mode. */
    class Setting(
        val id: Int, val label: String, val help: String, val min: Float, val max: Float,
        val decimals: Int, val perMode: Boolean, val defAccel: Float, val defVel: Float = defAccel,
    ) {
        val value = floatArrayOf(defAccel, defVel)          // [mode]
        fun def(mode: Int) = if (mode == MODE_VEL) defVel else defAccel
    }
    private val settings = listOf(
        Setting(Proto.P_KP, "Kp", "push per mm of lean", 0f, 1500f, 0, true, 400f, 60f),
        Setting(Proto.P_KI, "Ki", "integral: fixes a steady lean", 0f, 1000f, 0, true, 300f, 400f),
        Setting(Proto.P_KD, "Kd", "damping: brakes the swing", 0f, 200f, 1, true, 60f, 0f),
        Setting(Proto.P_I_LIMIT, "I limit", "max |Ki·∫e|", 0f, 10000f, 0, true, 3000f, 9600f),
        Setting(Proto.P_KV, "Kv", "outer loop: lean per wheel speed (0 = off)", 0f, 0.02f, 4, false, 0.004f),
        Setting(Proto.P_KX, "Kx", "outer loop: lean per wheel travel (0 = off)", 0f, 0.02f, 4, false, 0.004f),
        Setting(Proto.P_R_MM, "R (mm)", "axle to centre of mass", 20f, 200f, 0, false, 60f),
        Setting(Proto.P_MAX_ACCEL, "Max accel (deg/s²)", "1440 = your notes; 20000 = tested", 1000f, 30000f, 0, false, 20000f),
        Setting(Proto.P_FALL_ANGLE, "Fall angle (°)", "beyond this: stop", 10f, 60f, 0, false, 45f),
    )
    private var mode = MODE_ACCEL

    // ---------- sensors ----------
    private lateinit var sm: SensorManager
    private val sensorThread = HandlerThread("sensors").apply { start() }
    private val rot = FloatArray(9)
    @Volatile private var pitch = 0f          // deg, + = leaning forward
    @Volatile private var rate = 0f           // deg/s, + = falling forward
    @Volatile private var flip = false
    private var lastSendNs = 0L

    // ---------- robot ----------
    private val main = Handler(Looper.getMainLooper())
    private lateinit var link: RobotLink
    private var st: Status? = null
    private var stAtMs = 0L
    private val t0Ms = SystemClock.elapsedRealtime()

    // ---------- run log: every try is saved, see RunLog.kt ----------
    private lateinit var runs: RunLog
    private var runNote = ""                  // typed on the Runs page, saved into each new run
    private val settingKeys = mapOf(Proto.P_KP to "kp", Proto.P_KI to "ki", Proto.P_KD to "kd", Proto.P_I_LIMIT to "i_limit",
        Proto.P_KV to "kv", Proto.P_KX to "kx", Proto.P_R_MM to "R_mm", Proto.P_MAX_ACCEL to "max_accel_dps2",
        Proto.P_FALL_ANGLE to "fall_angle_deg")

    // ---------- UI ----------
    private val bg = Color.rgb(19, 23, 28)
    private val card = Color.rgb(30, 36, 44)
    private val btn = Color.rgb(45, 52, 62)
    private val fg = Color.rgb(230, 234, 239)
    private val muted = Color.rgb(151, 162, 174)
    private val accent = Color.rgb(224, 86, 27)
    private val green = Color.rgb(42, 157, 75)
    private val blue = Color.rgb(31, 111, 235)
    private val red = Color.rgb(200, 40, 40)
    private val purple = Color.rgb(143, 99, 214)
    private val orange = Color.rgb(224, 142, 11)

    private lateinit var statusTv: TextView
    private lateinit var connBtn: Button
    private lateinit var tabs: List<Button>
    private lateinit var pages: List<View>
    private lateinit var bigTv: TextView
    private lateinit var armBtn: Button
    private lateinit var joy: Joystick
    private lateinit var motors: List<MotorPanel>
    private lateinit var charts: List<LiveChart>
    private lateinit var recBtn: Button
    private lateinit var runList: LinearLayout
    private val settingViews = mutableListOf<() -> Unit>()   // refreshers for the Tune page
    private lateinit var modeBtns: List<Button>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        link = RobotLink(this, ::setStatus, ::pushSettings, ::onStatus)
        runs = RunLog(File(getExternalFilesDir(null) ?: filesDir, "runs"))
        loadPrefs()
        buildUi()
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        main.post(uiTick)
        main.post(motorTick)
    }

    override fun onResume() {
        super.onResume()
        val h = Handler(sensorThread.looper)
        sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
    }

    override fun onPause() {
        super.onPause()
        sm.unregisterListener(this)
        if (link.connecting) link.disconnect()     // never leave the robot running without the app
        endRun("app closed")
        motors.forEach { it.off(send = false) }
    }

    override fun onDestroy() {
        super.onDestroy()
        sensorThread.quitSafely()
    }

    // =====================================================================
    //  Sensors. The phone lies face-up, its long side along the wheel axle.
    //  Robot tipping forward/back = phone rotating about its own long (Y) axis.
    // =====================================================================
    override fun onSensorChanged(e: SensorEvent) {
        val s = if (flip) -1f else 1f
        when (e.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                // rot[6..8] = "up" seen from the phone. Rotation about phone Y by +a gives up = (-sin a, 0, cos a)
                pitch = s * Math.toDegrees(atan2(-rot[6].toDouble(), rot[8].toDouble())).toFloat()
            }
            Sensor.TYPE_GYROSCOPE -> {
                rate = s * Math.toDegrees(e.values[1].toDouble()).toFloat()
                if (e.timestamp - lastSendNs >= SEND_EVERY_NS) {
                    lastSendNs = e.timestamp
                    val drive = (joy.jy * MAX_DRIVE).toInt(); val turn = (joy.jx * MAX_TURN).toInt()
                    link.pump { Proto.tilt(pitch, rate, drive, turn) }
                    runs.phone(now(), pitch, rate, drive, turn)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // =====================================================================
    //  Robot link
    // =====================================================================
    private fun connectClicked() {
        if (link.connecting) { link.disconnect(); return }
        val need = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1) else link.connect()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (code != 1) return
        if (res.isNotEmpty() && res.all { it == PackageManager.PERMISSION_GRANTED }) link.connect()
        else setStatus("Bluetooth permission is needed to talk to the robot.")
    }

    /** On connect the phone's settings are the ones in use. Mode goes first: changing it resets the gains on the robot. */
    private fun pushSettings() {
        link.command(Proto.param(Proto.P_MODE, mode.toFloat()))
        settings.forEach { link.param(it.id, it.value[mode]) }
    }

    private fun onStatus(s: Status) {
        st = s
        stAtMs = SystemClock.elapsedRealtime()
        val t = now()
        charts[0].add(t, s.tilt, s.theta0)
        charts[1].add(t, s.rsin)
        charts[2].add(t, s.i)
        charts[3].add(t, s.wheelSpeed / 6f, s.measA / 6f)
        if (s.armed && !runs.active) runs.start(t, runHeader(s))
        if (runs.robot(t, s)) runSaved()
    }

    private fun now() = (SystemClock.elapsedRealtime() - t0Ms) / 1000f

    /** Everything needed to rerun this try in the simulator. */
    private fun runHeader(s: Status?): Map<String, Any> = LinkedHashMap<String, Any>().apply {
        put("started", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        put("mode", if (mode == MODE_ACCEL) "acceleration" else "velocity")
        settings.forEach { put(settingKeys[it.id] ?: "p${it.id}", it.value[valueSlot(it)]) }
        put("max_speed_dps", 900)                                   // firmware cap, SAFE_MAX_SPEED
        put("trim_deg", s?.trim ?: Float.NaN)
        put("reverse_tilt", flip)
        put("note", runNote)
    }

    private fun logEvent(text: String) = runs.event(now(), text)

    private fun endRun(why: String) { if (runs.finish(now(), why) != null) runSaved() }

    private fun runSaved() = main.post {
        runs.list().firstOrNull()?.let { setStatus("Run saved: ${it.end["outcome"]}, balanced ${it.end["balanced_s"]} s") }
        if (::runList.isInitialized) fillRunList()
        recBtn.text = "● Record"; recBtn.setBackgroundColor(btn)
    }

    private fun live() = st?.takeIf { link.ready && SystemClock.elapsedRealtime() - stAtMs < 1000 }

    // =====================================================================
    //  Motor test: Motor A / Motor B, each with ON, CW, ACW and a speed.
    //  CW/ACW are as seen from outside, looking at that wheel. The robot's
    //  "+ = forward" is CW on the right wheel (A) and ACW on the left (B).
    // =====================================================================
    inner class MotorPanel(val id: Int, val name: String, val side: String) {
        var on = false; private set
        var dir = 0; private set                    // +1 CW, -1 ACW, 0 stopped
        var rpm = TEST_DEFAULT_RPM
        var swap = false
        private lateinit var power: Button
        private lateinit var cw: Button
        private lateinit var acw: Button
        private lateinit var readout: TextView

        private fun cwSign() = (if (id == 1) 1f else -1f) * (if (swap) -1f else 1f)
        fun dps() = dir * rpm * 6f * cwSign()

        fun off(send: Boolean = true) {
            val wasOn = on
            on = false; dir = 0
            if (send && wasOn) link.command(Proto.motor(id, false, 0f))
            if (::power.isInitialized) refresh()
        }

        fun view(): View {
            val box = cardBox()
            box.addView(text("MOTOR $name  ($side wheel)", 13f, muted, true))
            power = button("MOTOR $name : OFF", btn) {
                if (!canTest()) return@button
                on = !on; dir = 0
                link.command(Proto.motor(id, on, 0f))
                refresh()
            }.apply { height = dp(64) }
            box.addView(power, lp(top = 8))
            val row = LinearLayout(this@MainActivity)
            cw = button("⟳  CW", btn) { go(+1) }
            acw = button("⟲  ACW", btn) { go(-1) }
            row.addView(cw, LinearLayout.LayoutParams(0, dp(56), 1f).apply { rightMargin = dp(6) })
            row.addView(acw, LinearLayout.LayoutParams(0, dp(56), 1f).apply { leftMargin = dp(6) })
            box.addView(row, lp(top = 8))
            box.addView(numberRow("Speed (rpm)", 0f, TEST_MAX_RPM, 0, { rpm }) { rpm = it; savePrefs() }, lp(top = 10))
            box.addView(CheckBox(this@MainActivity).apply {
                text = "Swap CW/ACW (if this wheel turns the wrong way)"; setTextColor(fg); isChecked = swap
                setOnCheckedChangeListener { _, c -> swap = c; savePrefs() }
            }, lp(top = 4))
            readout = text("", 15f, fg).apply { typeface = Typeface.MONOSPACE }
            box.addView(readout, lp(top = 6))
            refresh()
            return box
        }

        private fun go(d: Int) {
            if (!on) return
            dir = if (dir == d) 0 else d             // press the lit button again to stop
            refresh()
        }

        fun refresh() {
            power.text = "MOTOR $name : ${if (on) "ON" else "OFF"}"
            power.setBackgroundColor(if (on) green else btn)
            for ((b, d) in listOf(cw to 1, acw to -1)) {
                b.isEnabled = on
                b.alpha = if (on) 1f else 0.4f
                b.setBackgroundColor(if (on && dir == d) blue else btn)
            }
        }

        fun updateReadout(s: Status?) {
            val setTxt = if (!on) "off" else if (dir == 0) "stopped" else "%.0f rpm %s".format(rpm, if (dir > 0) "CW" else "ACW")
            val meas = s?.let { if (id == 1) it.measA else it.measB }
            val actTxt = when {
                meas == null -> "—"
                meas.isNaN() -> "no data from board ${if (id == 2) "B" else "A"}"
                abs(meas) < 3f -> "0 rpm"
                else -> "%.0f rpm %s".format(abs(meas) / 6f, if (meas * cwSign() > 0) "CW" else "ACW")
            }
            readout.text = "set     $setTxt\nactual  $actTxt"
        }
    }

    private fun canTest(): Boolean {
        val s = live()
        return when {
            s == null -> { setStatus("Connect to the robot first."); false }
            s.state == 1 -> { setStatus("Stop balancing before testing motors."); false }
            else -> true
        }
    }

    /** Resend running tests every 100 ms: the robot stops a motor that hears nothing for 500 ms. */
    private val motorTick = object : Runnable {
        override fun run() {
            if (link.ready) motors.filter { it.on }.forEach { link.command(Proto.motor(it.id, true, it.dps())) }
            else motors.forEach { it.off(send = false) }
            main.postDelayed(this, 100)
        }
    }

    // =====================================================================
    //  UI (built in code, no layout files)
    // =====================================================================
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int = 12) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun text(s: String, size: Float = 15f, color: Int = fg, bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun button(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; setTextColor(Color.WHITE); setBackgroundColor(color); textSize = 15f; isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(28))
    }

    private fun cardBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        setBackgroundColor(card)
    }

    private fun scroll(v: View) = ScrollView(this).apply { addView(v) }

    /** Label, a typed value box and a slider, kept in step. */
    private fun numberRow(label: String, min: Float, max: Float, decimals: Int, get: () -> Float, set: (Float) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val name = text(label, 14f, fg)
        val edit = EditText(this).apply {
            textSize = 15f; setTextColor(fg); gravity = Gravity.END; setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val bar = SeekBar(this).apply { this.max = 1000 }
        fun show() {
            edit.setText("%.${decimals}f".format(Locale.US, get()))
            bar.progress = (((get() - min) / (max - min)) * 1000).roundToInt()
        }
        edit.setOnEditorActionListener { v, _, _ ->
            v.text.toString().toFloatOrNull()?.let { set(it.coerceIn(min, max)) }
            show(); v.clearFocus(); false
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                set(min + (max - min) * p / 1000f)
                edit.setText("%.${decimals}f".format(Locale.US, get()))
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(edit, LinearLayout.LayoutParams(dp(110), -2))
        box.addView(top); box.addView(bar)
        show()
        settingViews.add(::show)
        return box
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }

        // header: always visible
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(text("Grafito Balance Bot", 21f, fg, true), LinearLayout.LayoutParams(0, -2, 1f))
        connBtn = button("Connect", btn) { connectClicked() }
        titleRow.addView(connBtn, LinearLayout.LayoutParams(-2, dp(44)))
        head.addView(titleRow)
        statusTv = text("Not connected", 13f, muted); head.addView(statusTv, lp(top = 4))
        val tabRow = LinearLayout(this)
        tabs = listOf("Balance", "Motors", "Graphs", "Tune", "Runs").mapIndexed { i, name ->
            button(name, btn) { showPage(i) }.also {
                it.textSize = 13f; it.setPadding(0, 0, 0, 0)
                tabRow.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) leftMargin = dp(4) })
            }
        }
        head.addView(tabRow, lp(top = 10))
        root.addView(head)

        motors = listOf(MotorPanel(1, "A", "right"), MotorPanel(2, "B", "left"))
        loadMotorPrefs()
        pages = listOf(balancePage(), motorsPage(), graphsPage(), tunePage(), runsPage())
        val frame = FrameLayout(this)
        pages.forEach { frame.addView(it) }
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showPage(0)
    }

    private fun showPage(i: Int) {
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { k, b -> b.setBackgroundColor(if (k == i) accent else btn) }
        if (i == 4) fillRunList()
    }

    private fun balancePage(): View {
        val col = column()
        bigTv = text("", 18f, fg).apply { typeface = Typeface.MONOSPACE }
        col.addView(cardBox().apply { addView(bigTv) }, lp(top = 8))
        armBtn = button("START BALANCING", accent) {
            val s = live() ?: run { setStatus("Connect first."); return@button }
            if (s.armed) { link.command(Proto.arm(false)); logEvent("STOP pressed") }
            else {
                motors.forEach { it.off() }              // balancing takes over the motors
                link.command(Proto.arm(true))
            }
        }.apply { height = dp(76); textSize = 18f }
        col.addView(armBtn, lp(top = 14))
        col.addView(text("Hold the robot upright (within 10°), tap Start, then let go gently.", 13f, muted), lp(top = 6))
        val row = LinearLayout(this)
        row.addView(button("Set upright", btn) {
            if (live() != null) { link.command(Proto.zero()); logEvent("set upright"); setStatus("This tilt is now 0° (upright). Save to keep it.") }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        row.addView(button("Save to robot", btn) { saveToRobot() },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) })
        col.addView(row, lp(top = 12))
        col.addView(CheckBox(this).apply {
            text = "Reverse tilt direction"; setTextColor(fg); isChecked = flip
            setOnCheckedChangeListener { _, on -> flip = on; savePrefs(); logEvent("reverse tilt $on") }
        }, lp(top = 16))
        col.addView(text("Tip the robot forward by hand: θ must go positive. If it goes negative, tick this box.", 13f, muted), lp(top = 2))

        // Joystick pinned to the bottom, outside the scroll, so it is always in reach
        // and dragging it never scrolls the page.
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(scroll(col), LinearLayout.LayoutParams(-1, 0, 1f))
        val drive = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(12))
        }
        drive.addView(text("Drive", 13f, muted, true))
        joy = Joystick(this)
        drive.addView(joy, lp(top = 4))
        page.addView(drive, LinearLayout.LayoutParams(-1, -2))
        return page
    }

    private fun motorsPage(): View {
        val col = column()
        col.addView(text("For testing. Only works while the robot is not balancing. A motor stops by itself " +
                         "if the phone goes quiet for half a second.", 13f, muted), lp(top = 8))
        motors.forEach { col.addView(it.view(), lp(top = 12)) }
        col.addView(button("STOP ALL", red) { motors.forEach { it.off() } }.apply { height = dp(60) }, lp(top = 16))
        return scroll(col)
    }

    private fun graphsPage(): View {
        val col = column()
        charts = listOf(
            LiveChart(this, "θ", "deg", 5f, listOf("θ" to blue, "θ0" to orange)),
            LiveChart(this, "R·sinθ", "mm", 5f, listOf("R·sinθ" to purple)),
            LiveChart(this, "Integral Ki·∫e", "out", 100f, listOf("I" to green)),
            LiveChart(this, "Wheel speed", "rpm", 30f, listOf("set" to fg, "A actual" to orange)),
        )
        charts.forEach { col.addView(it, lp(top = 10)) }
        val row = LinearLayout(this)
        recBtn = button("● Record", btn) { toggleRecording() }
        row.addView(recBtn, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        row.addView(button("Clear", btn) { charts.forEach { it.clear() } },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) })
        col.addView(row, lp(top = 14))
        col.addView(text("Every balancing try is saved by itself (Runs tab). Record saves anything else, " +
                         "e.g. tipping the robot by hand to check the tilt sign.", 13f, muted), lp(top = 6))
        return scroll(col)
    }

    private fun tunePage(): View {
        val col = column()
        col.addView(text("Output mode", 13f, muted, true), lp(top = 8))
        val row = LinearLayout(this)
        modeBtns = listOf("Acceleration", "Velocity").mapIndexed { m, name ->
            button(name, btn) { setMode(m) }.also {
                row.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (m > 0) leftMargin = dp(6) })
            }
        }
        col.addView(row, lp(top = 6))
        col.addView(text("Kp, Ki, Kd and I limit are kept separately for each mode.", 13f, muted), lp(top = 4))
        settings.forEach { s ->
            col.addView(numberRow("${s.label} — ${s.help}", s.min, s.max, s.decimals, { s.value[valueSlot(s)] }) { v ->
                s.value[valueSlot(s)] = v
                link.param(s.id, v)
                savePrefs()
                logEvent("set ${settingKeys[s.id]}=$v")
            }, lp(top = 10))
        }
        val presets = LinearLayout(this)
        presets.addView(button("Tested defaults", btn) {
            settings.forEach { s -> s.value[valueSlot(s)] = s.def(mode); link.param(s.id, s.value[valueSlot(s)]) }
            refreshSettings(); savePrefs(); setStatus("Tested defaults loaded."); logEvent("tested defaults")
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        presets.addView(button("Exactly my notes", btn) {
            for ((id, v) in listOf(Proto.P_KV to 0f, Proto.P_KX to 0f, Proto.P_MAX_ACCEL to 1440f)) {
                val s = settings.first { it.id == id }
                s.value[valueSlot(s)] = v; link.param(id, v)
            }
            refreshSettings(); savePrefs()
            setStatus("Outer loop off, max accel 1440. Expect drift, and falls beyond ~6°.")
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) })
        col.addView(presets, lp(top = 16))
        col.addView(button("Save to robot", btn) { saveToRobot() }.apply { height = dp(52) }, lp(top = 10))
        col.addView(text("Changes apply on the robot at once. Save to robot keeps them after a power cycle; " +
                         "the phone remembers them too and sends them every time it connects.", 13f, muted), lp(top = 6))
        refreshSettings()
        return scroll(col)
    }

    private fun valueSlot(s: Setting) = if (s.perMode) mode else MODE_ACCEL

    private fun setMode(m: Int) {
        if (m == mode) return
        mode = m
        if (link.ready) pushSettings()
        logEvent("mode ${if (m == MODE_ACCEL) "acceleration" else "velocity"}")
        refreshSettings(); savePrefs()
        setStatus(if (m == MODE_ACCEL) "Acceleration mode: PID output = wheel acceleration."
                  else "Velocity mode: PID output = wheel speed.")
    }

    private fun refreshSettings() {
        settingViews.forEach { it() }
        if (::modeBtns.isInitialized) modeBtns.forEachIndexed { k, b -> b.setBackgroundColor(if (k == mode) accent else btn) }
    }

    private fun saveToRobot() {
        if (live() == null) { setStatus("Connect first."); return }
        link.command(Proto.save()); savePrefs()
        setStatus("Saved on the robot and the phone.")
    }

    private fun toggleRecording() {
        if (runs.active) { endRun("Record stopped"); return }
        runs.start(now(), runHeader(live()), isManual = true)
        recBtn.text = "■ Stop and save"; recBtn.setBackgroundColor(red)
        setStatus("Recording…")
    }

    // =====================================================================
    //  Runs: every saved try, newest first. Tap one for its graph and a note.
    // =====================================================================
    private fun runsPage(): View {
        val col = column()
        col.addView(text("Note for the next runs (e.g. \"on the ground\", \"held in the air\")", 13f, muted, true), lp(top = 8))
        col.addView(EditText(this).apply {
            setText(runNote); textSize = 15f; setTextColor(fg); setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { v, _, _ -> runNote = v.text.toString().trim(); savePrefs(); v.clearFocus(); false }
            setOnFocusChangeListener { v, has -> if (!has) { runNote = (v as EditText).text.toString().trim(); savePrefs() } }
        })
        val row = LinearLayout(this)
        row.addView(button("Export all (zip)", btn) { exportRuns() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) })
        row.addView(button("Delete all", btn) {
            AlertDialog.Builder(this).setMessage("Delete every saved run on this phone?")
                .setPositiveButton("Delete") { _, _ -> runs.deleteAll(); fillRunList() }
                .setNegativeButton("Cancel", null).show()
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) })
        col.addView(row, lp(top = 10))
        col.addView(text("Laptop, phone on USB: python tools/runs.py pull", 13f, muted), lp(top = 6))
        runList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(runList, lp(top = 4))
        return scroll(col)
    }

    private fun fillRunList() {
        runList.removeAllViews()
        val all = runs.list()
        if (all.isEmpty()) runList.addView(text("No runs yet. Every START BALANCING is saved here.", 14f, muted), lp(top = 12))
        all.forEachIndexed { k, info ->
            val h = info.head; val e = info.end
            val outcome = e["outcome"] ?: if (k == 0 && runs.active) "recording…" else "unfinished"
            val bad = listOf("Fell", "Ran", "Signal", "no data").any { outcome.startsWith(it) }
            val box = cardBox()
            box.addView(text("${h["started"] ?: info.file.name}   $outcome", 14f, if (bad) Color.rgb(240, 110, 110) else fg, true))
            fun g(key: String) = h[key]?.toFloatOrNull()?.let { "%.4g".format(Locale.US, it).trimEnd('0').trimEnd('.') } ?: "?"
            box.addView(text("${h["mode"] ?: "?"}  Kp ${g("kp")}  Ki ${g("ki")}  Kd ${g("kd")}  R ${g("R_mm")}\n" +
                             "balanced ${e["balanced_s"] ?: "?"} s · peak ${e["peak_rpm"] ?: "?"} rpm · max tilt ${e["peak_theta_deg"] ?: "?"}°",
                             13f, fg).apply { typeface = Typeface.MONOSPACE }, lp(top = 4))
            if (!h["note"].isNullOrEmpty()) box.addView(text("note: ${h["note"]}", 13f, muted), lp(top = 2))
            val detail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            box.addView(detail)
            box.setOnClickListener {
                if (detail.visibility == View.VISIBLE) { detail.visibility = View.GONE; detail.removeAllViews() }
                else { runDetail(info, detail); detail.visibility = View.VISIBLE }
            }
            runList.addView(box, lp(top = 10))
        }
    }

    /** θ and wheel speed over the whole run, plus a note box. */
    private fun runDetail(info: RunLog.Info, into: LinearLayout) {
        val rows = info.file.readLines().filter { it.startsWith("R,") }.map { it.split(',') }
        fun f(r: List<String>, k: Int) = r.getOrNull(k)?.toFloatOrNull() ?: Float.NaN
        val t0 = rows.firstOrNull()?.let { f(it, 1) } ?: 0f
        val len = ((rows.lastOrNull()?.let { f(it, 1) } ?: t0) - t0).coerceAtLeast(1f)
        val th = LiveChart(this, "θ", "deg", 5f, listOf("θ" to blue, "θ0" to orange), windowS = len)
        val wh = LiveChart(this, "Wheel speed", "rpm", 30f, listOf("set" to fg, "A actual" to orange), windowS = len)
        rows.forEach { r ->
            val t = f(r, 1) - t0
            th.add(t, f(r, 3), f(r, 4))
            wh.add(t, f(r, 9) / 6f, f(r, 13) / 6f)
        }
        into.addView(th, lp(top = 8)); into.addView(wh, lp(top = 6))
        val note = EditText(this).apply { hint = "add a note: what happened?"; textSize = 14f; setTextColor(fg); setHintTextColor(muted) }
        into.addView(note, lp(top = 6))
        into.addView(button("Save note", btn) {
            val n = note.text.toString().trim()
            if (n.isNotEmpty()) { runs.addNote(info.file, n); fillRunList() }
        }, lp(top = 4))
    }

    private fun exportRuns() {
        val name = "grafito_runs_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".zip"
        try {
            val where = if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/GrafitoBalance")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("no storage")
                contentResolver.openOutputStream(uri)!!.use { runs.zip(it) }
                "Downloads/GrafitoBalance/$name"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GrafitoBalance").apply { mkdirs() }
                File(dir, name).outputStream().use { runs.zip(it) }
                "${dir.path}/$name"
            }
            setStatus("Exported ${runs.list().size} runs to $where")
        } catch (e: Exception) {
            setStatus("Could not export: ${e.message}")
        }
    }

    private val uiTick = object : Runnable {
        override fun run() {
            val s = live()
            val state = s?.let { Status.NAMES[it.state] ?: "?" } ?: "—"
            val theta = s?.tilt ?: pitch
            bigTv.text = String.format(Locale.US,
                "θ (tilt)      %+6.1f°\nR·sinθ        %+6.1f mm\nRobot         %s\nWheel         %+6.0f rpm",
                theta, s?.rsin ?: 0f, state, (s?.wheelSpeed ?: 0f) / 6f)
            bigTv.setTextColor(when (s?.state) { 1 -> green; 2, 3, 4 -> Color.rgb(240, 110, 110); else -> fg })
            val armed = s?.armed == true
            armBtn.text = if (armed) "STOP" else "START BALANCING"
            armBtn.setBackgroundColor(if (armed) red else accent)
            connBtn.text = if (link.connecting) "Disconnect" else "Connect"
            motors.forEach { it.updateReadout(s) }
            // the robot went quiet in the middle of a balancing run: close the file
            if (runs.active && !runs.manual && SystemClock.elapsedRealtime() - stAtMs > 1500) endRun("no data from robot")
            main.postDelayed(this, 100)
        }
    }

    private fun setStatus(s: String) { main.post { statusTv.text = s } }

    // ---------- phone-side memory ----------
    private fun loadPrefs() {
        val p = getSharedPreferences("bbot", MODE_PRIVATE)
        flip = p.getBoolean("flip", false)
        mode = p.getInt("mode", MODE_ACCEL)
        runNote = p.getString("runNote", "") ?: ""
        settings.forEach { s ->
            for (m in 0..1) s.value[m] = p.getFloat("s${s.id}_$m", s.def(m))
        }
    }

    private fun loadMotorPrefs() {
        val p = getSharedPreferences("bbot", MODE_PRIVATE)
        motors.forEach { it.rpm = p.getFloat("testRpm${it.id}", TEST_DEFAULT_RPM).coerceIn(0f, TEST_MAX_RPM); it.swap = p.getBoolean("swap${it.id}", false) }
    }

    private fun savePrefs() {
        getSharedPreferences("bbot", MODE_PRIVATE).edit().apply {
            putBoolean("flip", flip)
            putInt("mode", mode)
            putString("runNote", runNote)
            settings.forEach { s -> for (m in 0..1) putFloat("s${s.id}_$m", s.value[m]) }
            if (::motors.isInitialized) motors.forEach { putFloat("testRpm${it.id}", it.rpm); putBoolean("swap${it.id}", it.swap) }
        }.apply()
    }
}
