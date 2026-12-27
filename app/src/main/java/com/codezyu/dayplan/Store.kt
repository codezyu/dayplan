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
    SQLiteOpenHelper(ctx, databaseName, null, 3) {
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
    }

    private fun createIntake(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE intake (id INTEGER PRIMARY KEY, at_ms INTEGER NOT NULL, kind TEXT NOT NULL, amount INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        if (from < 2) createIntake(db)
        if (from < 3) createBodyHistory(db)
    }

    private fun createBodyHistory(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE body_history(day TEXT NOT NULL, minute INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(day,minute))"
        )
    }

    internal fun recentBody(date: LocalDate): List<BodyPoint> =
        readableDatabase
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

    internal fun recordBody(point: BodyPoint) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO body_history(day,minute,state) VALUES (?,?,?)",
            arrayOf(point.date.toString(), point.minute, point.state),
        )
    }

    internal fun logIntake(kind: IntakeKind, amount: Int, time: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL(
            "INSERT INTO intake (at_ms,kind,amount) VALUES (?,?,?)",
            arrayOf(time, kind.name, amount),
        )
    }

    internal fun removeIntake(id: Long) {
        writableDatabase.delete("intake", "id=?", arrayOf(id.toString()))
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

    internal fun addMusic(date: LocalDate, millis: Long) =
        put("music/$date", (musicMillis(date) + millis).toString())

    // Keep only action text for existing reminders. Measurements stay off the lock screen.
    internal fun saveAdvice(board: DailyBoard) {
        val upcoming = JSONObject()
        for (block in board.plan.blocks) {
            if (!block.notify) continue
            val text = board.actions(block).joinToString("，") { it.title }
            if (text.isNotEmpty()) upcoming.put(block.cueKey(board.plan.date), text)
        }
        val serialized = upcoming.toString()
        if (get("next_advice") != serialized) put("next_advice", serialized)
    }

    private fun Block.cueKey(date: LocalDate) = "$date/$id/$start/$end"

    internal fun applyAdvice(date: LocalDate, cue: Cue): Cue {
        val block = cue.item ?: return cue
        val saved = get("next_advice") ?: return cue
        val hint = JSONObject(saved).optString(block.cueKey(date))
        if (hint.isEmpty()) return cue
        return cue.copy(
            body = if (block.kind == Kind.PAUSE) "$hint。${block.end.clock()} 继续工作。" else "$hint。"
        )
    }

    private fun get(name: String) =
        readableDatabase.rawQuery("SELECT value FROM option WHERE name=?", arrayOf(name)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun put(name: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO option VALUES (?,?)", arrayOf(name, value))
    }

    fun profile() = get("profile")?.let { profileFrom(JSONObject(it)) }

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
        writableDatabase.apply {
            beginTransaction()
            try {
                execSQL("DELETE FROM reactions")
                execSQL("DELETE FROM intake")
                execSQL("DELETE FROM body_history")
                execSQL("DELETE FROM days")
                execSQL("DELETE FROM option")
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }
    }
}

/** Android Keystore key is local to this installation. */
private object Keeper {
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
