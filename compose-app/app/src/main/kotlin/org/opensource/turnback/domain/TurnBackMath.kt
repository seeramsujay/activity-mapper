package org.opensource.turnback.domain

import org.opensource.turnback.data.ActivityType
import kotlin.math.roundToLong

/**
 * Fatigue-asymmetric turn-back point.
 *
 * T_out = T_target / (1 + S * gamma), with S = 1 + buffer/100 and gamma = 1.15 for
 * human-powered activities (the return leg is slower) or 1.0 for motor vehicles.
 * With the defaults (8% buffer, gamma 1.15) the alarm fires at ~44.6% of the target.
 */
object TurnBackMath {
    const val HUMAN_FATIGUE_GAMMA = 1.15
    const val MOTOR_GAMMA = 1.0
    const val DEFAULT_BUFFER_PCT = 8.0

    fun outboundLimitSeconds(targetDurationSeconds: Int, safetyBufferPct: Double, activity: ActivityType): Long {
        if (targetDurationSeconds <= 0) return 0
        val gamma = if (activity.isMotorVehicle) MOTOR_GAMMA else HUMAN_FATIGUE_GAMMA
        val s = 1.0 + safetyBufferPct / 100.0
        return (targetDurationSeconds / (1.0 + s * gamma)).roundToLong()
    }

    /** True once [activeElapsedMs] of workout time has reached the outbound limit. */
    fun isTurnBackDue(activeElapsedMs: Long, targetDurationSeconds: Int, safetyBufferPct: Double, activity: ActivityType): Boolean {
        if (targetDurationSeconds <= 0) return false
        return activeElapsedMs / 1000 >= outboundLimitSeconds(targetDurationSeconds, safetyBufferPct, activity)
    }
}
