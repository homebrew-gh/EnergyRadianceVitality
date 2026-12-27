package com.erv.app.local

import java.io.Closeable

/** A result row. Only used while the query runs. */
interface SqlRow {
    fun text(column: Int): String?
    fun long(column: Int): Long?
}

/**
 * The little of SQLite the app's storage needs. Android's own database is behind it in the app, and
 * SQLite over JDBC in the unit tests, so the tests run the same statements on a real database file.
 */
interface Sql : Closeable {
    /** Arguments are String, Long, Int or null. */
    fun exec(sql: String, vararg args: Any?)
    fun <T> query(sql: String, vararg args: Any?, row: (SqlRow) -> T): List<T>

    /** Everything in [block] is stored, or nothing. One transaction runs at a time. */
    fun <T> transaction(block: () -> T): T
}
