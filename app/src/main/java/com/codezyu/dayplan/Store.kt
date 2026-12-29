package com.codezyu.dayplan

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

data class DayRecord(
    val changes: Changes,
    val plan: Plan,
    val signature: String,
    val decision: String,
)

enum class Response {
    DONE,
    SKIP,
    LATER,
}

class Store(ctx: Context, databaseName: String = "dayplan.db") :
    SQLiteOpenHelper(ctx, databaseName, null, 5) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE option (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE days (day TEXT PRIMARY KEY, changes TEXT NOT NULL, plan TEXT NOT NULL, signature TEXT NOT NULL, decision TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE reactions (day TEXT, item TEXT, action TEXT, PRIMARY KEY (day, item))"
        )
        createIntake(db)
        createBodyHistory(db)
        createCheckIns(db)
        db.createBandTimeline()
    }

    private fun createIntake(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE intake (id INTEGER PRIMARY KEY, at_ms INTEGER NOT NULL, kind TEXT NOT NULL, amount INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        if (from < 2) createIntake(db)
        if (from < 3) createBodyHistory(db)
        if (from < 4) createCheckIns(db)
        if (from < 5) db.createBandTimeline()
    }

    private fun createCheckIns(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE check_ins(id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL, data TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE ai_reviews(id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL, minute INTEGER NOT NULL, token TEXT NOT NULL, result TEXT NOT NULL, effect TEXT)"
        )
    }

    // All journal and intake writes invalidate just this local input cache, not Band or AI
    // settings.
    @Volatile private var factsGeneration = Any()
    @Volatile private var facts: LocalFacts? = null

    internal class LocalFacts(
        val generation: Any,
        val since: Long,
        val end: Long,
        val entries: List<IntakeLog>,
        val events: List<CheckInEvent>,
    )

    internal fun localFacts(since: Long, end: Long): LocalFacts {
        val generation = factsGeneration
        facts
            ?.takeIf { it.generation === generation && it.since == since && it.end == end }
            ?.let {
                return it
            }
        return LocalFacts(generation, since, end, intake(since, end), checkIns(since, end)).also {
            facts = it
        }
    }

    internal fun recordCheckIn(data: CheckIn, ms: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL(
            "INSERT INTO check_ins(at_ms,data) VALUES (?,?)",
            arrayOf<Any>(ms, data.encode()),
        )
        factsGeneration = Any()
    }

    internal fun saveMealPrices(journal: Journal, result: AnalysisResult) {
        val priced = journal.pricedRows(result)
        if (priced.isEmpty()) return
        updateRange {
            for (event in priced) {
                // A sensor refresh can have queued another frame before this meal was priced.
                // Merge the new portions into the current row, preserving previously priced parts.
                val data =
                    readableDatabase
                        .rawQuery(
                            "SELECT data FROM check_ins WHERE id=? AND at_ms=?",
                            arrayOf(event.id.toString(), event.ms.toString()),
                        )
                        .use { if (it.moveToFirst()) CheckIn.decode(it.getString(0)) else null }
                        ?: continue
                val merged = data.copy(savedMeals = event.data.savedMeals + data.savedMeals)
                if (merged != data)
                    writableDatabase.execSQL(
                        "UPDATE check_ins SET data=? WHERE id=?",
                        arrayOf<Any>(merged.encode(), event.id),
                    )
            }
            Outcome()
        }
        factsGeneration = Any()
    }

    internal fun removeCheckIn(id: Long) {
        // A meal correction is kept in its own event. Removing the meal must not
        // leave an unattached duplicate, or erase another event's water/feelings.
        for (event in checkIns(0, Long.MAX_VALUE)) {
            var other = event.data
            if (other.replacesMeal == id)
                other =
                    other.copy(
                        foods = emptyList(),
                        parts = emptyList(),
                        energy = null,
                        meal = "",
                        replacesMeal = null,
                    )
            if (other.replacesDrink == id) other = other.copy(waterMl = null, replacesDrink = null)
            if (other == event.data) continue
            if (other.empty)
                writableDatabase.delete("check_ins", "id=?", arrayOf(event.id.toString()))
            else
                writableDatabase.execSQL(
                    "UPDATE check_ins SET data=? WHERE id=?",
                    arrayOf<Any>(other.encode(), event.id),
                )
        }
        writableDatabase.delete("check_ins", "id=?", arrayOf(id.toString()))
        factsGeneration = Any()
    }

    internal fun checkIns(from: Long, until: Long): List<CheckInEvent> =
        readableDatabase
            .rawQuery(
                "SELECT id,at_ms,data FROM check_ins WHERE at_ms>=? AND at_ms<=? ORDER BY at_ms DESC,id DESC",
                arrayOf(from.toString(), until.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) add(
                        CheckInEvent(
                            rows.getLong(0),
                            rows.getLong(1),
                            CheckIn.decode(rows.getString(2)),
                        )
                    )
                }
            }

    internal fun aiSettings() = AiSettings.decode(get("ai_settings"))

    internal fun saveAiSettings(settings: AiSettings) = put("ai_settings", settings.encode())

    internal fun saveReview(
        day: LocalDate,
        minute: Int,
        token: String,
        result: AnalysisResult,
    ): Review {
        val id =
            writableDatabase.insertOrThrow(
                "ai_reviews",
                null,
                android.content.ContentValues().apply {
                    put("day", day.toString())
                    put("minute", minute)
                    put("token", token)
                    put("result", result.encode())
                },
            )
        return Review(id, day, minute, token, result)
    }

    internal fun reviews(day: LocalDate, limit: Int = 40): List<Review> =
        readableDatabase
            .rawQuery(
                "SELECT id,day,minute,token,result,effect FROM ai_reviews WHERE day BETWEEN ? AND ? ORDER BY id DESC LIMIT ?",
                arrayOf(day.minusDays(6).toString(), day.toString(), limit.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) add(
                        Review(
                            rows.getLong(0),
                            LocalDate.parse(rows.getString(1)),
                            rows.getInt(2),
                            rows.getString(3),
                            AnalysisResult.decode(rows.getString(4)),
                            rows.getString(5)?.let { ActionEffect.valueOf(it) },
                        )
                    )
                }
            }

    internal fun rate(id: Long, effect: ActionEffect) {
        writableDatabase.execSQL(
            "UPDATE ai_reviews SET effect=? WHERE id=?",
            arrayOf<Any>(effect.name, id),
        )
    }

    /** Display-only recovery, including when a recent answer omitted one of the domains. */
    internal fun latestFindings(day: LocalDate, settings: AiSettings): Map<String, DatedFinding> {
        val wanted = AI_DOMAINS.keys.filter(settings::inScope).toSet()
        val result = linkedMapOf<String, DatedFinding>()
        readableDatabase
            .rawQuery(
                "SELECT day,minute,result FROM ai_reviews WHERE day BETWEEN ? AND ? ORDER BY id DESC",
                arrayOf(day.minusDays(6).toString(), day.toString()),
            )
            .use { rows ->
                while (result.size < wanted.size && rows.moveToNext()) {
                    val value = JSONObject(rows.getString(2))
                    if (value.optJSONArray("requested").strings().any { it !in wanted }) continue
                    for (item in value.optJSONArray("findings").validRows()) {
                        val id = item.textOrNull("domain") ?: continue
                        if (
                            id !in wanted ||
                                id in result ||
                                item.textOrNull("label")?.isFindingLabel() != true
                        )
                            continue
                        result[id] =
                            DatedFinding(
                                LocalDate.parse(rows.getString(0)),
                                rows.getInt(1),
                                Finding.read(item),
                            )
                    }
                }
            }
        return result
    }

    internal fun experience(day: LocalDate): List<String> =
        readableDatabase
            .rawQuery(
                "SELECT result,effect FROM ai_reviews WHERE day BETWEEN ? AND ? AND effect IS NOT NULL ORDER BY id DESC LIMIT 12",
                arrayOf(day.minusDays(6).toString(), day.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        add(
                            ActionKind.valueOf(JSONObject(rows.getString(0)).getString("kind"))
                                .title + " · " + ActionEffect.valueOf(rows.getString(1)).label
                        )
                    }
                }
            }

    private fun createBodyHistory(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE body_history(day TEXT NOT NULL, minute INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(day,minute))"
        )
    }

    // Only keep the previous days' compact context in memory. Today's observations
    // never enter their own baseline. Old unstructured snapshots stay readable.
    private var priorCache: Pair<LocalDate, PersonalHistory>? = null

    @Synchronized
    internal fun priorHistory(date: LocalDate): PersonalHistory {
        priorCache
            ?.takeIf { it.first == date }
            ?.let {
                return it.second
            }
        val bounds = arrayOf(date.minusDays(28).toString(), date.toString())
        val days = mutableMapOf<LocalDate, DayContext>()
        val moments = mutableListOf<PriorMoment>()
        val actions = mutableMapOf<LocalDate, MutableList<PastAction>>()
        readableDatabase
            .rawQuery(
                "SELECT day,state FROM body_history WHERE day>=? AND day<? ORDER BY day,minute",
                bounds,
            )
            .use { rows ->
                while (rows.moveToNext()) {
                    val content = rows.getString(1)
                    if (!content.contains("\"context\"")) continue
                    val context = JSONObject(content).optJSONObject("context") ?: continue
                    val day = LocalDate.parse(rows.getString(0))
                    days[day] = DayContext(context.getInt("wake"), context.getBoolean("working"))
                    moments.add(PriorMoment(day, context))
                }
            }
        readableDatabase
            .rawQuery(
                "SELECT day,minute,result,effect FROM ai_reviews WHERE day>=? AND day<? ORDER BY id DESC",
                bounds,
            )
            .use { rows ->
                while (rows.moveToNext()) {
                    val day = LocalDate.parse(rows.getString(0))
                    val kind = ActionKind.valueOf(JSONObject(rows.getString(2)).getString("kind"))
                    actions
                        .getOrPut(day) { mutableListOf() }
                        .add(
                            PastAction(
                                rows.getInt(1),
                                kind,
                                null,
                                rows.getString(3)?.let(ActionEffect::valueOf),
                            )
                        )
                }
            }
        for (day in days.keys) {
            val reactions = responses(day)
            val offers = get("notices/$day")?.let { JSONObject(it) } ?: continue
            val list = actions.getOrPut(day) { mutableListOf() }
            for (id in offers.keys().asSequence()) {
                val kind = ActionKind.valueOf(offers.getString(id))
                val minute = id.split('-')[1].toInt()
                val answer = reactions[id]
                val at = list.indexOfFirst { it.kind == kind && it.minute == minute }
                if (at < 0) list.add(PastAction(minute, kind, answer))
                else list[at] = list[at].copy(response = answer)
            }
        }
        return PersonalHistory(days, moments, actions).also { priorCache = date to it }
    }

    internal fun offered(date: LocalDate, id: String, kind: ActionKind) {
        val key = "notices/$date"
        val value = get(key)?.let { JSONObject(it) } ?: JSONObject()
        put(key, value.put(id, kind.name).toString())
    }

    private var recentCache: Pair<LocalDate, List<BodyPoint>>? = null

    @Synchronized
    internal fun recentBody(date: LocalDate): List<BodyPoint> {
        recentCache
            ?.takeIf { it.first == date }
            ?.let {
                return it.second
            }
        return readableDatabase
            .rawQuery(
                "SELECT day,minute,state FROM body_history WHERE day BETWEEN ? AND ? ORDER BY day DESC,minute DESC",
                arrayOf(date.minusDays(6).toString(), date.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) add(
                        BodyPoint(
                            LocalDate.parse(rows.getString(0)),
                            rows.getInt(1),
                            rows.getString(2),
                        )
                    )
                }
            }
            .also { recentCache = date to it }
    }

    @Synchronized
    internal fun recordBody(point: BodyPoint) {
        if (priorCache?.first?.let { point.date < it } == true) priorCache = null
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO body_history(day,minute,state) VALUES (?,?,?)",
            arrayOf<Any>(point.date.toString(), point.minute, point.state),
        )
        recentCache =
            recentCache
                ?.takeIf { it.first == point.date }
                ?.let { (day, prior) ->
                    day to
                        (listOf(point) +
                                prior.filterNot { it.date == day && it.minute == point.minute })
                            .sortedWith(
                                compareByDescending<BodyPoint> { it.date }
                                    .thenByDescending { it.minute }
                            )
                }
    }

    internal fun logIntake(kind: IntakeKind, amount: Int, time: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL(
            "INSERT INTO intake (at_ms,kind,amount) VALUES (?,?,?)",
            arrayOf<Any>(time, kind.name, amount),
        )
        factsGeneration = Any()
    }

    internal fun removeIntake(id: Long) {
        writableDatabase.delete("intake", "id=?", arrayOf(id.toString()))
        factsGeneration = Any()
    }

    internal fun intake(from: Long, until: Long) =
        readableDatabase
            .rawQuery(
                "SELECT id,at_ms,kind,amount FROM intake WHERE at_ms>=? AND at_ms<=? ORDER BY at_ms DESC,id DESC",
                arrayOf(from.toString(), until.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) add(
                        IntakeLog(
                            rows.getLong(1),
                            IntakeKind.valueOf(rows.getString(2)),
                            rows.getInt(3),
                            rows.getLong(0),
                        )
                    )
                }
            }

    internal fun musicMillis(date: LocalDate): Long = get("music/$date")?.toLong() ?: 0L

    internal fun backgroundMusicMillis(date: LocalDate): Long =
        get("music-background/$date")?.toLong() ?: 0L

    internal fun addMusic(date: LocalDate, millis: Long, background: Long = 0L) {
        if (background == 0L) {
            put("music/$date", (musicMillis(date) + millis).toString())
            return
        }
        updateRange {
            put("music/$date", (musicMillis(date) + millis).toString())
            put("music-background/$date", (backgroundMusicMillis(date) + background).toString())
            Outcome()
        }
    }

    // Keep only action text for existing reminders. Measurements stay off the lock screen.
    internal fun saveAdvice(board: DailyBoard) {
        val upcoming = JSONObject()
        for (block in board.plan.blocks) {
            if (!block.notify) continue
            val text =
                board
                    .actions(block)
                    .filterNot { it.evidence == "N02" }
                    .joinToString("，") { it.title }
            if (text.isNotEmpty()) upcoming.put(block.cueKey(board.plan.date), text)
        }
        val serialized = upcoming.toString()
        if (get("next_advice") != serialized) put("next_advice", serialized)
    }

    private fun Block.cueKey(date: LocalDate) = "$date/$id/$start/$end"

    internal fun applyAdvice(date: LocalDate, cue: Cue): Cue {
        if (cue.apps.isNotEmpty()) return cue
        val block = cue.item ?: return cue
        val saved = get("next_advice") ?: return cue
        val hint = JSONObject(saved).optString(block.cueKey(date))
        if (hint.isEmpty()) return cue
        return cue.copy(
            body = if (block.kind == Kind.PAUSE) "$hint。${block.end.clock()} 继续工作。" else "$hint。"
        )
    }

    internal fun clearModelNotice() {
        val value = get("body_notices") ?: return
        val state = JSONObject(value)
        if (!state.has("queue") && !state.has("reviewAt") && !state.has("model")) return
        for (key in
            listOf(
                "model",
                "made",
                "due",
                "lastModel",
                "paused",
                "queue",
                "lastBatch",
                "reviewAt",
                "next",
            )) state.remove(key)
        put("body_notices", state.toString())
    }

    internal fun notificationState(date: LocalDate) = NoticeState.read(date, get("body_notices"))

    internal fun savedTimers() =
        get("action_timers")
            ?.let { text -> org.json.JSONArray(text).objects().map(ActionTimer::read) }
            .orEmpty()

    internal fun saveTimers(timers: List<ActionTimer>) =
        put("action_timers", org.json.JSONArray(timers.map { it.json() }).toString())

    internal fun saveNotificationState(state: NoticeState) {
        val value = state.encode()
        if (value != get("body_notices")) put("body_notices", value)
    }

    private fun get(name: String) =
        readableDatabase.rawQuery("SELECT value FROM option WHERE name=?", arrayOf(name)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun put(name: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO option VALUES (?,?)", arrayOf(name, value))
    }

    internal var bandTimelineGranted: Boolean
        get() = get("band_timeline") == "true"
        set(value) = put("band_timeline", value.toString())

    fun profile() = get("profile")?.let { profileFrom(JSONObject(it)) }

    internal var outdoorData: String?
        get() = get("outdoor_hourly")
        set(value) {
            if (value == null)
                writableDatabase.delete("option", "name=?", arrayOf("outdoor_hourly"))
            else put("outdoor_hourly", value)
        }

    fun save(profile: Profile) = put("profile", profile.json().toString())

    fun hasKey() = !get("api_key").isNullOrEmpty()

    fun key() = get("api_key")?.takeIf { it.isNotBlank() }?.let { Keeper.open(it) }

    fun saveKey(value: String) =
        put("api_key", if (value.isBlank()) "" else Keeper.seal(value.trim()))

    fun read(day: LocalDate): DayRecord? =
        readableDatabase
            .rawQuery(
                "SELECT changes,plan,signature,decision FROM days WHERE day=?",
                arrayOf(day.toString()),
            )
            .use {
                if (!it.moveToFirst()) null
                else
                    DayRecord(
                        changesFrom(JSONObject(it.getString(0))),
                        planFrom(JSONObject(it.getString(1))),
                        it.getString(2),
                        it.getString(3),
                    )
            }

    fun write(day: DayRecord) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO days VALUES (?,?,?,?,?)",
            arrayOf(
                day.plan.date.toString(),
                day.changes.json().toString(),
                day.plan.json().toString(),
                day.signature,
                day.decision,
            ),
        )
    }

    fun calendarEntries(from: LocalDate): List<DayOverride> =
        readableDatabase
            .rawQuery(
                "SELECT day,changes FROM days WHERE day>=? ORDER BY day",
                arrayOf(from.toString()),
            )
            .use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        val changes = changesFrom(JSONObject(rows.getString(1)))
                        if (changes.workday != null || changes.shift != null)
                            add(
                                DayOverride(
                                    LocalDate.parse(rows.getString(0)),
                                    changes.mode,
                                    changes.shift,
                                )
                            )
                    }
                }
            }

    fun updateRange(writeDays: () -> Outcome): Outcome {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val result = writeDays()
            if (result.error == null) db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    fun react(date: LocalDate, id: String, response: Response) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO reactions VALUES (?,?,?)",
            arrayOf(date.toString(), id, response.name),
        )
    }

    fun responses(date: LocalDate) =
        readableDatabase
            .rawQuery("SELECT item,action FROM reactions WHERE day=?", arrayOf(date.toString()))
            .use { rows ->
                buildMap {
                    while (rows.moveToNext()) put(
                        rows.getString(0),
                        Response.valueOf(rows.getString(1)),
                    )
                }
            }

    fun history(date: LocalDate): Pair<Int, Int> =
        readableDatabase
            .rawQuery(
                "SELECT action,COUNT(*) FROM reactions WHERE day>=? AND day<? AND item LIKE 'break-%' GROUP BY action",
                arrayOf(date.minusDays(14).toString(), date.toString()),
            )
            .use {
                var later = 0
                var done = 0
                while (it.moveToNext()) when (it.getString(0)) {
                    Response.LATER.name -> later = it.getInt(1)
                    Response.DONE.name -> done = it.getInt(1)
                }
                later to done
            }

    fun clear() {
        priorCache = null
        recentCache = null
        writableDatabase.apply {
            beginTransaction()
            try {
                execSQL("DELETE FROM reactions")
                execSQL("DELETE FROM intake")
                execSQL("DELETE FROM body_history")
                execSQL("DELETE FROM check_ins")
                execSQL("DELETE FROM ai_reviews")
                deleteBandTimeline()
                execSQL("DELETE FROM days")
                execSQL("DELETE FROM option")
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }
        factsGeneration = Any()
        facts = null
    }
}

/** Android Keystore key is local to this installation. */
internal object Keeper {
    private const val ALIAS = "dayplan.go"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                ALIAS,
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build()
                    )
                }
                .generateKey()
    }

    fun seal(value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    fun open(value: String): String {
        val raw = Base64.decode(value, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        return String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    }
}
