package com.erv.app.local

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import java.io.File
import java.io.IOException

/** [Sql] on Android's own SQLite. */
class AndroidSql(file: File) : Sql {
    // Android's own handler deletes a damaged database. This one leaves the file for ErvData to set aside.
    private val db = run {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
        ) { /* nothing is deleted */ }
    }

    init {
        // On disk before a save counts as done, also when the battery dies.
        db.execSQL("PRAGMA synchronous = FULL")
    }

    override fun exec(sql: String, vararg args: Any?) = db.execSQL(sql, args)

    override fun <T> query(sql: String, vararg args: Any?, row: (SqlRow) -> T): List<T> =
        db.rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { cursor ->
            val at = CursorRow(cursor)
            val out = ArrayList<T>()
            while (cursor.moveToNext()) out += row(at)
            out
        }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()

    private class CursorRow(private val cursor: Cursor) : SqlRow {
        override fun text(column: Int): String? = cursor.getString(column)
        override fun long(column: Int): Long? = if (cursor.isNull(column)) null else cursor.getLong(column)
    }

    companion object {
        fun isFull(e: Throwable): Boolean = generateSequence(e) { it.cause }.any {
            it is SQLiteFullException || (it is IOException && it.message.orEmpty().let { m -> "ENOSPC" in m || "No space left" in m })
        }
    }
}
