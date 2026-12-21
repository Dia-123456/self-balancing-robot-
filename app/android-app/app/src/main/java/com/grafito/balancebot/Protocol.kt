package com.grafito.balancebot

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Phone <-> robot messages. Must match firmware/GrafitoBalanceBot/Balance.h.
 * All little-endian.
 */
object Proto {
    val SVC: UUID = UUID.fromString("7a1e0001-6c3b-4b1a-9a2e-6b616c616e63")
    val RX: UUID = UUID.fromString("7a1e0002-6c3b-4b1a-9a2e-6b616c616e63")   // phone -> robot
    val TX: UUID = UUID.fromString("7a1e0003-6c3b-4b1a-9a2e-6b616c616e63")   // robot -> phone
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // MSG_PARAM ids (Balance.h BP_*)
    const val P_KP = 0
    const val P_KI = 1
    const val P_KD = 2
    const val P_KV = 3
    const val P_TRIM = 4
    const val P_MAX_SPEED = 5
    const val P_FALL_ANGLE = 6
    const val P_KX = 7
    const val P_R_MM = 8
    const val P_MAX_ACCEL = 9
    const val P_MODE = 10        // 0 = acceleration, 1 = velocity
    const val P_I_LIMIT = 11
    const val P_ARM_ANGLE = 12

    private fun buf(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    /** pitch and rate in deg, deg/s (+ = leaning / falling forward); drive, turn in wheel deg/s. */
    fun tilt(pitch: Float, rate: Float, drive: Int, turn: Int): ByteArray =
        buf(13).put(0x01).putFloat(pitch).putFloat(rate).putShort(drive.toShort()).putShort(turn.toShort()).array()

    fun arm(on: Boolean) = byteArrayOf(0x02, if (on) 1 else 0)
    fun param(id: Int, v: Float): ByteArray = buf(6).put(0x03).put(id.toByte()).putFloat(v).array()
    fun save() = byteArrayOf(0x04)
    fun zero() = byteArrayOf(0x05)

    /** Motor test. motor 1 = A (right), 2 = B (left); dps + = forward. Resend within 500 ms. */
    fun motor(motor: Int, enable: Boolean, dps: Float): ByteArray =
        buf(7).put(0x06).put(motor.toByte()).put(if (enable) 1 else 0).putFloat(dps).array()
}

/** Robot status, sent by board A 20 times a second. */
class Status(v: ByteArray) {
    private val b = ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
    val state = b.get(0).toInt()
    val tilt = b.getFloat(1)            // deg, after trim
    val wheelSpeed = b.getFloat(5)      // deg/s, balance command
    val trim = b.getFloat(9)
    val armed = b.get(13).toInt() != 0
    val cmdA = b.getFloat(14)           // deg/s, + = forward. A = right wheel, B = left
    val cmdB = b.getFloat(18)
    val measA = b.getFloat(22)          // encoder; NaN = no data
    val measB = b.getFloat(26)
    val rsin = b.getFloat(30)           // R*sin(theta), mm
    val p = b.getFloat(34)
    val i = b.getFloat(38)
    val d = b.getFloat(42)
    val theta0 = b.getFloat(46)
    val wheelAccel = b.getFloat(50)

    companion object {
        const val SIZE = 54
        val NAMES = mapOf(0 to "Ready", 1 to "Balancing", 2 to "Fell over, stopped",
                          3 to "Signal lost, stopped", 4 to "Ran at the speed limit, stopped")
        fun parse(v: ByteArray?): Status? = if (v != null && v.size >= SIZE) Status(v) else null
    }
}
