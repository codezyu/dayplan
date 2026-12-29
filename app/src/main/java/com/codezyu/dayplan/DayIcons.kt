package com.codezyu.dayplan

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Single-weight line icons at a 24 dp viewport. */
object DayIcons {
    val Completed = line("完成", "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12M8 12L11 15L16 9")

    private fun line(name: String, path: String) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                pathData = addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()

    val WorkOutline = line("工作", "M3 7H21V20H3Z M9 7V4H15V7 M3 11Q12 15 21 11 M12 12V15")
    val Bedtime = line("睡眠", "M19.5 15A9 9 0 0 1 9 3A9.1 9.1 0 1 0 19.5 15Z M17 3V9 M14 6H20")
    val WbSunny =
        line(
            "起床",
            "M12 7A5 5 0 1 0 12 17A5 5 0 1 0 12 7Z M12 2V4 M12 20V22 M2 12H4 M20 12H22 M5 5L6.5 6.5 M17.5 17.5L19 19 M5 19L6.5 17.5 M17.5 6.5L19 5",
        )
    val BakeryDining =
        line("早餐", "M5 12C0 11 2 4 8 4H16C22 4 24 11 19 12V20H5Z M9 9L10 7 M14 9L15 7")
    val Restaurant = line("用餐", "M4 3V9Q4 12 7 12Q10 12 10 9V3 M7 3V21 M19 21V3Q14 5 15 13H19")
    val Coffee =
        line(
            "短休",
            "M4 9H17V14Q17 18 13 18H8Q4 18 4 14Z M17 10H19Q23 12 19 15H17 M6 21H17 M8 3V5 M13 3V5",
        )
    val Commute =
        line(
            "通勤",
            "M5 17V6Q5 3 8 3H16Q19 3 19 6V17Q19 19 17 19H7Q5 19 5 17Z M5 12H19 M8 15.5H9 M15 15.5H16 M8 19L6 22 M16 19L18 22 M5 7H19",
        )
    val DirectionsWalk =
        line(
            "散步",
            "M14 2A1.7 1.7 0 1 0 14 5.4A1.7 1.7 0 1 0 14 2Z M6 12L7 9L12 7L15 11L19 12 M12 7L10 14L15 17L16 22 M10 14L8 19L4 21",
        )
    val Forum = line("消息", "M4 4H20V17H11L6 21V17H4Z M8 9H16 M8 13H13")
    val BookmarkBorder = line("个人", "M6 3H18V21L12 17L6 21Z")
    val Event = line("事件", "M3 5H21V21H3Z M3 10H21 M8 3V7 M16 3V7 M8 15L11 18L16 13")
    val NightsStay =
        line("睡前", "M3 18H21 M6 21H18 M6 14Q1 6 11 2Q9 12 18 10L15 14 M17 3V7 M15 5H19")
    val Spa =
        line(
            "自由",
            "M12 20Q4 19 3 10Q11 11 12 20Q20 19 21 10Q13 11 12 20Z M8 10Q8 7 12 3Q16 7 16 10",
        )
    val ChevronRight = line("更多", "M9 5L16 12L9 19")
    val WbTwilight =
        line("此刻", "M2 16H22 M5 20H19 M6 16A6 6 0 0 1 18 16 M12 3V6 M3 7L5 9 M21 7L19 9")
    val ViewTimeline = line("日程", "M5 4V20 M5 5H7 M5 12H7 M5 19H7 M11 5H20 M11 12H17 M11 19H20")
    val Eyes =
        line(
            "眼睛",
            "M2 12Q6 5 12 5Q18 5 22 12Q18 19 12 19Q6 19 2 12Z M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12",
        )
    val Mind = line("精神", "M9 21V17A8 8 0 1 1 19 9L21 13H18V17H14V21 M8 10L10 8L12 11L14 8")
    val Ear =
        line("耳朵", "M5 10A7 7 0 1 1 18 13L15 16L14 19A4 4 0 0 1 6 18 M9 10A3 3 0 1 1 14 12L12 14")
    val Heart =
        line(
            "心率",
            "M12 21L3.8 13Q0 8 4 4.5Q8 1 12 5.5Q16 1 20 4.5Q24 8 20.2 13Z M5.5 11H9L10.6 8.4L13 14L15 11H18.5",
        )
    val Vitality =
        line("状态", "M2 12H7L10 5L14 19L17 12H22 M5 5A10 10 0 0 1 19 5 M5 19A10 10 0 0 0 19 19")
    val Drop =
        line("饮水", "M12 2C10 6 5 10 5 15A7 7 0 0 0 19 15C19 10 14 6 12 2Z M8.5 15Q9 18 12 18.5")
    val Music =
        line(
            "音乐",
            "M10 17V5L20 3V15 M10 17A3 3 0 1 1 4 17A3 3 0 1 1 10 17 M20 15A3 3 0 1 1 14 15A3 3 0 1 1 20 15",
        )
    val Phone = line("手机", "M8 2H16Q19 2 19 5V19Q19 22 16 22H8Q5 22 5 19V5Q5 2 8 2Z M11 18H13")
    val Monitor =
        line("电脑", "M5 4H19Q22 4 22 7V14Q22 17 19 17H5Q2 17 2 14V7Q2 4 5 4Z M12 17V21 M8 21H16")
    val PersonOutline =
        line("档案", "M12 3A4 4 0 1 0 12 11A4 4 0 0 0 12 3Z M4 21Q4 14 12 14Q20 14 20 21Z")
    val EditCalendar =
        line("变更", "M11 20H3V5H20V10 M3 10H13 M7 3V7 M15 3V7 M13 21L14 17L20 11L23 14L17 20Z")
    val Watch =
        line(
            "手环",
            "M8 6L9 2H15L16 6 M8 18L9 22H15L16 18 M8 6H16Q19 6 19 9V15Q19 18 16 18H8Q5 18 5 15V9Q5 6 8 6Z M8 12H10L11 10L13 14L14 12H16",
        )
    val DoNotDisturbOn = line("勿扰", "M2.5 12A9.5 9.5 0 1 0 21.5 12A9.5 9.5 0 0 0 2.5 12 M8 12H16")
    val Schedule = line("时间", "M2.5 12A9.5 9.5 0 1 0 21.5 12A9.5 9.5 0 0 0 2.5 12 M12 6V12L16 14")
    val Tune = line("偏好", "M3 7H8 M12 7H21 M3 17H12 M16 17H21 M8 5H12V9H8Z M12 15H16V19H12Z")
    val GridView = line("应用", "M3 3H10V10H3Z M14 3H21V10H14Z M3 14H10V21H3Z M14 14H21V21H14Z")
    val AutoAwesome =
        line("决策", "M10 5Q10 13 2 13Q10 13 10 21Q10 13 18 13Q10 13 10 5Z M19 2V8 M16 5H22")
    val History = line("记录", "M4 10A8.5 8.5 0 1 1 5 17 M2 6L4 11L9 9 M12 7V12L15 14")
    val LockClock = line("固定", "M5 10H19V21H5Z M8 10V7A4 4 0 0 1 16 7V10 M12 14V17")
    val OpenInNew = line("来源", "M13 4H20V11 M20 4L10 14 M9 5H4V20H19V15")
}
