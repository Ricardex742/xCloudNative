package com.xcloud.tclnative.catalog

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Start background catalog requests only while the catalog can use their result. */
class CatalogWorkGate(foreground: Boolean = true) {
    private data class State(val open: Boolean, val foreground: Boolean, val loadingArt: Boolean = false)
    private val state = MutableStateFlow(State(true, foreground))
    fun pause() { state.update { it.copy(open = false) } }
    fun resume() { state.update { it.copy(open = true) } }
    fun setForeground(value: Boolean) { state.update { it.copy(foreground = value) } }
    // A visible loading screen still consumes title art from an already
    // running lookup. It never opens the gate for new bulk requests.
    fun setLoadingArt(value: Boolean) { state.update { it.copy(loadingArt = value) } }
    suspend fun awaitMetadata() { state.first { it.foreground && (it.open || it.loadingArt) } }
    suspend fun await() { state.first { it.open && it.foreground } }
}
