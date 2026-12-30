// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band.data

/**
 * A lamp is lit by the live calorie number (Huawei value 1). The band centres
 * the string of pictures around an anchor. With each glyph two windows wide,
 * these are the parts which fall in the visible window:
 *
 * anchor       1 digit    2 digits    3 digits    4 digits
 * +3 widths       -          -        hundreds L  thousands R
 * +2 widths       -        tens L     hundreds R  hundreds L
 * +1 width     units L     tens R     tens L      hundreds R
 *
 * Left-aligned layers contribute only if the number contains that position.
 * A null decision lets the result of the less significant digit show through.
 */
internal enum class LampPass(val shift: Int, val centered: Boolean) {
    SECOND(-1, false), FOURTH(-3, false), THIRD(-2, false),
    INNER(1, true), PAIR(2, true), OUTER(3, true);

    fun paint(level: Int, digit: Int, right: Boolean, halo: Boolean): Boolean? {
        val tens = level / 10 % 10
        val units = level % 10
        fun compare(place: Int): Boolean? = if (digit == place) null else digit > place
        return when (this) {
            OUTER -> {
                val place = if (right) level / 1000 else level / 100
                val scale = if (right) 1000 else 100
                if (level % scale == 0) digit >= place else compare(place)
            }
            PAIR -> digit >= level / 10
            INNER -> when {
                level < 100 -> if (!right) digit >= level else if (units == 0) digit >= tens else compare(tens)
                level < 1000 -> if (right || digit < tens) false else null
                !right -> false
                else -> {
                    val hundreds = level / 100 % 10
                    // A short run has no third or fourth picture. The core
                    // lights at the exact threshold, the halo takes over
                    // when the next whole hundred has been crossed.
                    val pass = when {
                        level % 100 == 0 -> digit >= hundreds
                        halo -> digit > hundreds
                        else -> digit == hundreds
                    }
                    if (pass) null else false
                }
            }
            THIRD -> when {
                level < 1000 -> if (digit >= units) true else null
                level % 100 == 0 || halo -> true
                else -> compare(tens)
            }
            FOURTH -> digit >= units
            SECOND -> when {
                level < 100 -> digit >= units
                level < 1000 -> digit > tens || (digit == tens && units == 0)
                else -> false
            }
        }
    }
}

internal enum class LampBank(val x: Int, val y: Int, val w: Int, val h: Int) {
    NEAR(23, 277, 11, 24),
    BRIDGE(56, 257, 18, 20),
    GATE(109, 208, 12, 49),
    WING(77, 153, 10, 29),
    TOWER(148, 76, 6, 124);

    fun contains(px: Int, py: Int) = px in x until x + w && py in y until y + h

    fun passes(goal: Int): List<LampPass> =
        when (this) {
            NEAR -> when {
                goal < 160 -> emptyList()
                goal < 400 -> listOf(LampPass.PAIR, LampPass.OUTER)
                else -> listOf(LampPass.OUTER)
            }
            BRIDGE -> if (goal >= 160) listOf(LampPass.OUTER) else listOf(LampPass.INNER, LampPass.OUTER)
            GATE -> listOf(if (goal > 1000) LampPass.THIRD else LampPass.SECOND, LampPass.INNER, LampPass.OUTER)
            WING -> if (goal < 400) emptyList() else listOf(LampPass.OUTER)
            TOWER -> listOf(if (goal > 1000) LampPass.FOURTH else LampPass.SECOND,
                LampPass.THIRD, LampPass.INNER, LampPass.OUTER)
        }

    fun threshold(goal: Int, py: Int): Int {
        fun portion(percent: Int) = (goal * percent + 99) / 100
        fun milestone(percent: Int): Int {
            val target = portion(percent)
            val step = if (target > 1000) 1000 else 100
            return ((target + step / 2) / step).coerceAtLeast(1) * step
        }
        return when (this) {
            NEAR -> if (goal < 400) (portion(18) + 5) / 10 * 10 else milestone(16)
            BRIDGE -> {
                if (goal >= 160) return milestone(35)
                val target = portion(20)
                if (target < 10) target else (target + 5) / 10 * 10
            }
            GATE -> {
                val target = portion(if (py >= 244) 40 else if (py >= 234) 48 else 55)
                val step = when {
                    goal > 1000 && target >= 1000 -> 100
                    goal > 1000 || target >= 100 -> 10
                    else -> 1
                }
                ((target + step - 1) / step) * step
            }
            WING -> milestone(65)
            TOWER -> {
                if (py < 108) return goal
                val target = portion(if (py >= 172) 68 else if (py >= 145) 78 else 90)
                if (goal > 1000 && target < 1000) (target + 9) / 10 * 10 else target
            }
        }
    }
}
