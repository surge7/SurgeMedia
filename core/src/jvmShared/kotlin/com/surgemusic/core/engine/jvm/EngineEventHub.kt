package com.surgemusic.core.engine.jvm

import com.surgemusic.core.engine.EngineEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the engine event [events] SharedFlow plus the exactly-once terminal-event guards
 * (one ConcurrentHashMap keyset each for Completed/Failed). Terminal emissions go through
 * suspending [MutableSharedFlow.emit] — a slow collector delays the caller (the poll loop
 * skips a tick) but can never drop a Completed/Failed: the old tryEmit-and-drop left a
 * finished item DOWNLOADING forever once its guard was consumed, and the dropped event
 * was never re-sent. Progress/Added emissions stay best-effort [tryEmit] — the next poll
 * tick re-emits progress, and a lost Added is cosmetic.
 */
class EngineEventHub(extraBufferCapacity: Int = 256) {

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = extraBufferCapacity)

    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    /** Ids whose [EngineEvent.Completed] already fired this round — the exactly-once guard. */
    private val completed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Ids whose [EngineEvent.Failed] already fired this round — the exactly-once guard. */
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** True when [id]'s Completed already fired (stale-finished guard's fast return). */
    fun hasCompleted(id: String): Boolean = id in completed

    /** Exactly-once Completed, suspending until delivered. Returns false when [id]'s Completed already fired. */
    suspend fun emitCompleted(id: String): Boolean {
        if (!completed.add(id)) return false
        _events.emit(EngineEvent.Completed(id))
        return true
    }

    /** Exactly-once Failed, suspending if needed until delivered. Returns false when [id]'s Failed already fired. */
    suspend fun emitFailed(id: String, message: String): Boolean {
        if (!failed.add(id)) return false
        _events.emit(EngineEvent.Failed(id, message))
        return true
    }

    /** Progress/Added — best-effort; returns false (and drops) when the buffer is full. */
    fun tryEmit(event: EngineEvent): Boolean = _events.tryEmit(event)

    /** Clears both guards for [id] — [JLibTorrentEngine.start]'s reset re-arms a fresh round. */
    fun clear(id: String) {
        completed.remove(id)
        failed.remove(id)
    }

    /**
     * Clears only the Completed guard for [id] — used when an id's selection changes
     * (live [JLibTorrentEngine.setWantedFiles] and the add-window adoption of a latched
     * selection) so a fresh Completed becomes possible, while a previously-fired Failed
     * stays consumed (an errored torrent must not re-emit Failed).
     */
    fun clearCompleted(id: String) {
        completed.remove(id)
    }
}
