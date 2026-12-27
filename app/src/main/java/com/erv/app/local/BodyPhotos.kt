package com.erv.app.local

import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Body photos by their id: filed by hash with the recordings, or in the old folder before the move. */
class BodyPhotos internal constructor(private val oldFolder: File, private val stores: LocalStores?) {
    private val hashes = ConcurrentHashMap(stores?.db?.photos().orEmpty())

    /** Where the photo is. The file doesn't exist when there is no such photo. */
    fun file(id: String): File = if (stores == null) File(oldFolder, "$id.jpg") else stores.db.details.file(hashes[id] ?: "no-photo")

    suspend fun add(id: String, input: InputStream) {
        if (stores == null) {
            oldFolder.mkdirs()
            val file = file(id)
            try {
                file.outputStream().use { input.copyTo(it) }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            return
        }
        val hash = stores.db.details.copyIn(input)
        stores.write { it.putPhoto(id, hash) }
        hashes[id] = hash
    }

    suspend fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        if (stores == null) return ids.forEach { file(it).delete() }
        // The file itself goes the next time ERV starts, unless something else has the same content.
        stores.write { db -> ids.forEach(db::deletePhoto) }
        hashes.keys.removeAll(ids.toSet())
    }

    suspend fun clear() =
        if (stores == null) oldFolder.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() } else delete(hashes.keys.toList())
}
