// SPDX-License-Identifier: AGPL-3.0-or-later
package com.codezyu.band

import com.codezyu.band.data.LampBank
import com.codezyu.band.data.LampPass
import org.junit.Assert.*
import org.junit.Test

class FrostLightsTest {
    // Sample the left and right halves of the native number run at a lamp.
    private fun lit(passes: List<LampPass>, level: Int, kcal: Int): Boolean {
        val text = kcal.toString()
        return listOf(false,true).any { halo ->
            var light = false
            for (pass in passes) {
                val start = if (pass.centered) pass.shift - text.length else pass.shift
                val width = if (pass.centered) 2 else 1
                if (start > 0 || start + width * text.length <= 0) continue
                val n = text[-start / width].digitToInt()
                light = pass.paint(level,n,-start % width == 1,halo) ?: light
            }
            light
        }
    }

    @Test fun towerUsesTheChosenTargetAtEveryDigitBoundary() {
        for (goal in 1..9999) {
            val tower = LampBank.TOWER
            val k = tower.threshold(goal,81)
            assertEquals(goal,k)
            val layers = tower.passes(goal)
            for (n in intArrayOf(0,1,9,10,99,100,381,499,500,999,1000,9999,goal-1,goal,goal+1)) {
                if (n <= 9999 && lit(layers,k,n) != (n >= goal)) fail("$n / $goal")
            }
        }
    }

    @Test fun earlierLightsFollowTheStagesAndNeverStandForCompletion() {
        for (goal in listOf(1,7,10,42,90,100,159,160,199,200,275,300,375,381,399,400,
                450,500,750,999,1000,1001,1200,1234,3082,6179,9999)) {
            for (bank in LampBank.entries) {
                val layers=bank.passes(goal)
                if(layers.isEmpty())continue
                val levels=(bank.y until bank.y+bank.h).map { bank.threshold(goal,it) }.distinct()
                for (k in levels) {
                    assertTrue("$bank $k / $goal",k in 1..goal)
                    for (n in 0..9999) {
                        if(lit(layers,k,n)!=(n>=k)) fail("$bank at $n / $goal for level $k")
                    }
                }
            }
        }
    }
}
