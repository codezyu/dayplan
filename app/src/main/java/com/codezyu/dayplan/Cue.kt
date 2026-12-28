package com.codezyu.dayplan

data class Cue(
    val at: Int,
    val id: String,
    val title: String,
    val body: String,
    val item: Block? = null,
    val apps: String = "",
    val waterFeedbackId: String? = null,
)

fun Plan.cues(profile: Profile, responses: Map<String, Response>): List<Cue> {
    val result = mutableListOf<Cue>()
    val privateApps = profile.privateApps.isNotEmpty()
    for (block in blocks) {
        if (responses[block.id] == Response.DONE || responses[block.id] == Response.SKIP) continue
        if (block.notify) {
            val target = if (block.kind == Kind.INBOX) "open" else ""
            result += Cue(block.start, block.id, block.title, block.note, block, target)
        }
        if (block.kind == Kind.INBOX && privateApps) {
            result +=
                Cue(block.end, "close-${block.id}", "消息时间结束", "点此打开应用详情，按需结束私人应用。", apps = "stop")
        }
    }
    if (privateApps && blocks.any { it.kind == Kind.WORK }) {
        val at = maxOf(profile.wake, blocks.first { it.kind == Kind.WORK }.start - 5)
        if (current(at)?.kind !in listOf(Kind.EVENT, Kind.SLEEP)) {
            result += Cue(at, "focus", "准备工作", "可前往停止私人应用，办公软件保持运行。", apps = "stop")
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
