package com.erv.app.local

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/** The app was stopped: nothing after this statement happened. */
class Killed : Error("killed")

/** [Sql] on real SQLite. [beforeWrite] runs before each statement that writes, and may stop it. */
class TestSql(file: File, var beforeWrite: (String) -> Unit = {}) : Sql {
    // A stopped app loses nothing the system already has, so the tests needn't wait for the disk.
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite:${file.path}").also { c -> c.createStatement().use { it.execute("PRAGMA synchronous = OFF") } }
    private var depth = 0

    @Synchronized
    override fun exec(sql: String, vararg args: Any?) {
        beforeWrite(sql)
        db.prepareStatement(sql).use { it.bind(args); it.execute() }
    }

    @Synchronized
    override fun <T> query(sql: String, vararg args: Any?, row: (SqlRow) -> T): List<T> = db.prepareStatement(sql).use { s ->
        s.bind(args)
        val out = ArrayList<T>()
        s.executeQuery().use { r -> while (r.next()) out += row(Row(r)) }
        out
    }

    @Synchronized
    override fun <T> transaction(block: () -> T): T {
        if (depth++ == 0) db.autoCommit = false
        try {
            val result = block()
            if (depth == 1) { beforeWrite("COMMIT"); db.commit() }
            return result
        } catch (e: Throwable) {
            if (depth == 1) db.rollback()
            throw e
        } finally {
            if (--depth == 0) db.autoCommit = true
        }
    }

    override fun close() = db.close()

    private fun PreparedStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, a -> setObject(i + 1, a) }

    private class Row(private val r: ResultSet) : SqlRow {
        override fun text(column: Int): String? = r.getString(column + 1)
        override fun long(column: Int): Long? = r.getLong(column + 1).takeUnless { r.wasNull() }
    }
}
