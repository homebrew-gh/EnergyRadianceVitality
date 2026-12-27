package com.erv.app.local

import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * GPS points and heart rate of a workout in progress, on disk as they arrive. A log belongs to one
 * recording, named by its key, and is dropped when another begins. It is not dropped when its
 * recording is taken for saving: if the app is stopped before the workout is in the log book, the
 * workout is still open and finds all of it again.
 */
interface LiveLog {
    /** What log [id] holds for [key]; null when it holds nothing for it. */
    fun read(id: String, key: String): List<String>?
    fun begin(id: String, key: String)
    fun add(id: String, sample: String)
    fun drop(id: String)
    /** Which recording log [id] belongs to. */
    fun key(id: String): String?
}

/** [LiveLog] in the database. Samples are written in batches, at most [everySeconds] after they came. */
class DbLiveLog(
    private val db: LocalDb,
    private val everySeconds: Long = 3,
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
) : LiveLog {
    /** What is still to be written, in the order it came. */
    private sealed class Step(val id: String) {
        class Begin(id: String, val key: String) : Step(id)
        class Add(id: String, val sample: String) : Step(id)
        class Drop(id: String) : Step(id)
    }

    private val waiting = ArrayList<Step>()
    private val next = HashMap<String, Long>()
    private var planned = false

    override fun read(id: String, key: String): List<String>? = onWorker { flushNow(); if (db.live(id) == key) db.samples(id) else null }
    override fun key(id: String): String? = onWorker { flushNow(); db.live(id) }
    override fun begin(id: String, key: String) { wait(Step.Begin(id, key)); worker.execute { quietly { flushNow() } } }
    override fun drop(id: String) { wait(Step.Drop(id)); worker.execute { quietly { flushNow() } } }

    override fun add(id: String, sample: String) {
        if (wait(Step.Add(id, sample))) worker.schedule({ quietly { flushNow() } }, everySeconds, TimeUnit.SECONDS)
    }

    /** True when nobody has planned a write yet. */
    private fun wait(step: Step): Boolean = synchronized(waiting) {
        waiting += step
        (!planned).also { if (step is Step.Add) planned = true }
    }

    fun flush() = onWorker { flushNow() }

    private fun flushNow() {
        val batch = synchronized(waiting) { planned = false; waiting.toList().also { waiting.clear() } }
        if (batch.isEmpty()) return
        try {
            db.sql.transaction {
                for (step in batch) when (step) {
                    is Step.Begin -> { db.deleteLive(step.id); db.putLive(step.id, "samples", step.key); next[step.id] = 0 }
                    is Step.Drop -> { db.deleteLive(step.id); next.remove(step.id) }
                    is Step.Add -> {
                        val seq = next.getOrPut(step.id) { db.samples(step.id).size.toLong() }
                        db.addSample(step.id, seq, step.sample)
                        next[step.id] = seq + 1
                    }
                }
            }
        } catch (e: Exception) {
            // Tried again with the next ones; what was written so far of this batch was undone.
            next.clear()
            synchronized(waiting) { waiting.addAll(0, batch) }
            throw e
        }
    }

    private fun <T> onWorker(work: () -> T): T = worker.submit(work).get()
    private fun quietly(work: () -> Unit) {
        try { work() } catch (e: Exception) { runCatching { Log.w("ErvLiveLog", "Could not save samples yet (${e.javaClass.simpleName})") } }
    }
}
