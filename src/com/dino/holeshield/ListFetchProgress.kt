package com.dino.holeshield

import java.util.LinkedHashMap

/** In-memory progress for the current gravity update, keyed by configured URL. */
class ListFetchProgress {
    enum class State { QUEUED, FETCHING, DOWNLOADED, FAILED, SKIPPED }

    private val states: MutableMap<String, State> = LinkedHashMap()

    @Synchronized
    fun set(url: String, state: State) {
        states[url] = state
    }

    @Synchronized
    fun snapshot(): MutableMap<String, State> = LinkedHashMap(states)

    @Synchronized
    fun clear() {
        states.clear()
    }
}
