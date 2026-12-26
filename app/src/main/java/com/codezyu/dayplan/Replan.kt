package com.codezyu.dayplan

/** Changes start at "now". Never infer execution from an elapsed interval. */
fun Plan.preserveElapsed(previous: Plan?, now: Int): Plan {
    if (previous == null || previous.date != date || now <= 0 || previous.blocks.isEmpty())
        return this
    val past =
        previous.blocks
            .filter { it.start < now }
            .map { if (it.end > now) it.copy(end = now) else it }
            .toMutableList()
    val future =
        blocks
            .filter { it.end > now }
            .map { item -> if (item.start < now) item.copy(start = now) else item }
            .toMutableList()
    if (past.isEmpty() || future.isEmpty()) return if (past.isEmpty()) this else previous
    val a = past.last()
    val b = future.first()
    if (a.end == b.start && a.id == b.id && a.kind == b.kind) {
        past.removeAt(past.lastIndex)
        future[0] = b.copy(start = a.start)
    } else if (a.end < b.start) {
        past +=
            Block("gap-${a.end}", Kind.FREE, a.end, b.start, note = "等到 ${b.start.clock()} 开始下一项。")
    }
    val seen = past.mapTo(mutableSetOf()) { it.id }
    val revised =
        future.map { item ->
            if (item.id !in seen) item
            else if (item.kind == Kind.PAUSE)
                Block(
                    "work-${item.start}",
                    Kind.WORK,
                    item.start,
                    item.end,
                    note = "继续手头的工作。",
                    fixed = true,
                    work = true,
                )
            else if (item.fixed) item.copy(id = item.id + "@${item.start}")
            else Block("free-${item.start}", Kind.FREE, item.start, item.end, note = "这段时间留给自己。")
        }
    val merged = mutableListOf<Block>()
    for (item in past + revised) {
        val last = merged.lastOrNull()
        if (
            last != null &&
                item.kind == last.kind &&
                item.kind in listOf(Kind.FREE, Kind.WORK) &&
                last.end == item.start
        ) {
            merged[merged.lastIndex] = last.copy(end = item.end, note = item.note)
        } else merged += item
    }
    return copy(blocks = merged)
}

fun Plan.pacingKey() =
    blocks
        .filter { it.kind == Kind.PAUSE || it.kind == Kind.MOVE }
        .map { Triple(it.kind, it.start, it.end) }

fun Plan.responseChange(item: Block, c: Changes, action: Response, now: Int): Changes =
    when (action) {
        Response.LATER -> c.copy(deferred = c.deferred + (item.id to maxOf(now, item.start) + 10))
        Response.SKIP -> c.copy(skipped = c.skipped + item.id)
        Response.DONE -> c
    }

fun Plan.finished(item: Block, now: Int): Plan {
    if (item.fixed || !item.covers(now)) return this
    val list = blocks.toMutableList()
    val i = list.indexOf(item)
    if (i < 0) return this
    val next = list.getOrNull(i + 1)
    val replacement =
        if (item.kind == Kind.PAUSE && next?.kind == Kind.WORK)
            next.copy(start = now, notify = false)
        else Block("free-$now", Kind.FREE, now, item.end, note = "已完成，余下时间自由安排。")
    if (replacement.kind == Kind.WORK) list.removeAt(i + 1)
    list[i] = replacement
    if (now > item.start) list.add(i, item.copy(end = now))
    return copy(blocks = list)
}
