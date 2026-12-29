package com.codezyu.dayplan

data class Cue(
    val at: Int,
    val id: String,
    val title: String,
    val body: String,
    val item: Block? = null,
    val apps: String = "",
    val waterFeedbackId: String? = null,
    val timerStep: String? = null,
)

internal fun Block.closeMessages(at: Int = end) =
    Cue(at, "close-$id", "消息时间结束，关闭私人应用", "点此进入系统应用详情，按需确认停止。办公应用保持运行。", apps = "stop")

fun Plan.cues(profile: Profile, responses: Map<String, Response>): List<Cue> {
    val result = mutableListOf<Cue>()
    val privateApps = profile.privateApps.isNotEmpty()
    for (block in blocks) {
        if (responses[block.id] == Response.DONE || responses[block.id] == Response.SKIP) continue
        if (block.kind == Kind.INBOX) {
            if (!privateApps) continue
            if (block.notify)
                result +=
                    Cue(
                        block.start,
                        block.id,
                        "集中看消息，打开私人应用",
                        "点此查看，${block.end.clock()} 提醒关闭。",
                        block,
                        "open",
                    )
            result += block.closeMessages()
        } else if (block.notify)
            result += Cue(block.start, block.id, block.title, block.note, block)
    }
    if (privateApps && blocks.any { it.kind == Kind.WORK }) {
        val at = maxOf(profile.wake, blocks.first { it.kind == Kind.WORK }.start - 5)
        if (current(at)?.kind !in listOf(Kind.EVENT, Kind.SLEEP)) {
            result += Cue(at, "focus", "准备工作，关闭私人应用", "点此选择要停止的私人应用。办公应用保持运行。", apps = "stop")
        }
    }
    return result
        .groupBy { it.at }
        .values
        .map { sameMinute ->
            val special = sameMinute.firstOrNull { it.apps.isNotEmpty() }
            if (special == null || sameMinute.size == 1) sameMinute.first()
            else
                special.copy(body = sameMinute.first { it != special }.title + " · " + special.body)
        }
        .sortedBy { it.at }
}

fun Plan.due(profile: Profile, responses: Map<String, Response>, minute: Int, id: String): Cue? =
    cues(profile, responses).firstOrNull { cue ->
        cue.id == id &&
            minute >= cue.at &&
            minute < minOf(cue.at + 10, cue.item?.end ?: Int.MAX_VALUE)
    }
