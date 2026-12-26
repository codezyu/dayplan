package com.codezyu.dayplan

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.sin

/** All contours are in card coordinates. This only redraws when the composition changes. */
@Composable
fun Sky(hour: Int, modifier: Modifier) {
    val night = hour < 6 || hour >= 21
    val dusk = hour in 17..20
    val ink = if (night) Color(0xFF1C2350) else if (dusk) Color(0xFF413870) else Color(0xFF3342AE)
    val high = if (night) Color(0xFF242958) else if (dusk) Color(0xFF7D63B6) else Color(0xFF6779EF)
    val haze = if (night) Color(0xFF817ED0) else if (dusk) Color(0xFFFFA983) else Color(0xFFFFC8AE)
    val water = if (night) Color(0xFF333D85) else if (dusk) Color(0xFF7758A4) else Color(0xFF6170D9)
    val ridge = if (night) Color(0xFF1D275A) else if (dusk) Color(0xFF514886) else Color(0xFF434FB7)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun p(x: Float, y: Float) = Offset(w * x, h * y)
        val sun = p(.807f, if (night) .37f else if (dusk) .476f else .42f)
        val radius = minOf(w * .087f, h * .132f)
        val sunlight = if (night) Color(0xFFFFF1D2) else Color(0xFFFFD293)
        drawRect(
            Brush.verticalGradient(
                0f to high,
                .31f to lerp(high, haze, .36f),
                .59f to haze,
                .9f to water,
            )
        )
        drawCircle(
            Brush.radialGradient(
                listOf(sunlight.copy(if (night) .25f else .55f), Color.Transparent),
                sun,
                radius * 3.3f,
            ),
            radius * 3.3f,
            sun,
        )
        if (night) {
            for (i in 0..33) {
                val at = p(.31f + .68f * (i * 13 % 37) / 37f, .035f + .46f * (i * 23 % 41) / 41f)
                if ((at - sun).getDistance() < radius * 1.2f) continue
                val r = (.38f + .18f * (i % 5)).dp.toPx()
                drawCircle(Color.White.copy(.73f), r, at)
                if (i % 7 == 1) {
                    drawLine(
                        Color.White.copy(.58f),
                        at - Offset(r * 3, 0f),
                        at + Offset(r * 3, 0f),
                        r * .66f,
                    )
                    drawLine(
                        Color.White.copy(.58f),
                        at - Offset(0f, r * 4),
                        at + Offset(0f, r * 4),
                        r * .66f,
                    )
                }
            }
        } else {
            for (i in 0..5) {
                val at = p(.45f + .092f * i, .23f + .058f * (i * 7 % 5))
                drawOval(
                    Color.White.copy(alpha = .12f),
                    at,
                    Size(w * (.24f - .021f * i), h * .009f),
                )
            }
        }
        for (i in 0..1) drawCircle(
            Color.White.copy(.18f - i * .04f),
            radius * (1.32f + i * .43f),
            sun,
            style = Stroke(.65.dp.toPx()),
        )
        val light =
            Brush.verticalGradient(
                listOf(Color(0xFFFFF3D5), sunlight),
                sun.y - radius,
                sun.y + radius,
            )
        if (night) {
            val disk = Path().apply { addOval(Rect(sun, radius)) }
            val offset = sun + Offset(radius * .38f, -radius * .26f)
            val shade = Path().apply { addOval(Rect(offset, radius * .94f)) }
            drawPath(Path.combine(PathOperation.Difference, disk, shade), light)
        } else {
            drawCircle(light, radius, sun)
            // A pair of birds above the far shore.
            for (i in 0..2) {
                val x = w * (.599f + .046f * i)
                val y = h * (.296f - .034f * (i % 2) - i * .028f)
                val scale = w * (.013f - i * .002f)
                val bird =
                    Path().apply {
                        moveTo(x - scale, y)
                        quadraticTo(x - scale * .5f, y - scale * .15f, x, y + scale * .56f)
                        quadraticTo(x + scale * .3f, y - scale * .07f, x + scale, y - scale * .2f)
                    }
                drawPath(bird, ink.copy(.6f), style = Stroke(1.1.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        fun contour(color: Color, vararg pts: Float) {
            val path =
                Path().apply {
                    moveTo(0f, h)
                    for (index in pts.indices step 2) lineTo(w * pts[index], h * pts[index + 1])
                    lineTo(w, h)
                    close()
                }
            drawPath(path, color)
        }
        contour(
            lerp(ridge, haze, .6f),
            0f,
            .5f,
            .35f,
            .52f,
            .50f,
            .45f,
            .54f,
            .486f,
            .58f,
            .43f,
            .604f,
            .448f,
            .645f,
            .396f,
            .677f,
            .429f,
            .695f,
            .425f,
            .735f,
            .49f,
            .77f,
            .52f,
            .797f,
            .53f,
            .835f,
            .505f,
            .86f,
            .502f,
            .902f,
            .442f,
            .92f,
            .45f,
            .956f,
            .375f,
            .982f,
            .39f,
            1f,
            .357f,
        )
        contour(
            lerp(ridge, haze, .34f),
            0f,
            .66f,
            .28f,
            .49f,
            .4f,
            .55f,
            .507f,
            .506f,
            .567f,
            .456f,
            .611f,
            .507f,
            .64f,
            .52f,
            .665f,
            .547f,
            .68f,
            .541f,
            .743f,
            .588f,
            .794f,
            .602f,
            .862f,
            .555f,
            .905f,
            .534f,
            .953f,
            .477f,
            1f,
            .494f,
        )
        drawRect(
            Brush.verticalGradient(listOf(lerp(water, haze, .51f), water, ink), h * .609f, h),
            topLeft = p(0f, .609f),
            size = Size(w, h * .391f),
        )
        for (i in 0..21) {
            val x = sun.x + sin(i * 4.3f) * w * .022f
            val y = h * (.614f + i * .0056f)
            val len = (.065f - .002f * i) * w * (.33f + .7f * (i * 11 % 13) / 13f)
            drawLine(
                sunlight.copy(.75f - i * .023f),
                Offset(x - len, y),
                Offset(x + len, y),
                .76.dp.toPx(),
                StrokeCap.Round,
            )
        }
        contour(
            lerp(ink, ridge, .8f),
            0f,
            .62f,
            .32f,
            .54f,
            .50f,
            .563f,
            .56f,
            .52f,
            .63f,
            .605f,
            .665f,
            .62f,
            .756f,
            .658f,
            .637f,
            .665f,
            .56f,
            .7f,
            .69f,
            .75f,
            .778f,
            .776f,
            .892f,
            .71f,
            .943f,
            .666f,
            .824f,
            .661f,
            .92f,
            .586f,
            .954f,
            .554f,
            1f,
            .516f,
        )
        drawRect(
            Brush.horizontalGradient(
                0f to ink,
                .25f to ink.copy(.92f),
                .48f to ink.copy(.68f),
                .72f to ink.copy(.06f),
                1f to Color.Transparent,
            )
        )
        drawRect(
            Brush.verticalGradient(.52f to Color.Transparent, .82f to ink.copy(.87f), 1f to ink)
        )
    }
}
