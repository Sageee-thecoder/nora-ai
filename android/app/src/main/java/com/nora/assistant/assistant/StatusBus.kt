package com.nora.assistant.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class RunState { OFF, WAKE, ACTIVE }

data class ChatLine(
    val role: String, // "you" | "nora" | "system"
    val text: String,
    val at: Long = System.currentTimeMillis(),
)

data class UiState(
    val runState: RunState = RunState.OFF,
    val score: Float = 0f,
    val notice: String = "",
    val error: String = "",
)

object StatusBus {
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private val _lines = MutableStateFlow<List<ChatLine>>(emptyList())
    val lines: StateFlow<List<ChatLine>> = _lines

    fun setState(s: RunState) {
        _ui.value = _ui.value.copy(runState = s)
    }

    fun setScore(v: Float) {
        _ui.value = _ui.value.copy(score = v)
    }

    fun notice(text: String) {
        _ui.value = _ui.value.copy(notice = text)
    }

    fun error(text: String) {
        _ui.value = _ui.value.copy(error = text)
    }

    fun line(role: String, text: String) {
        if (text.isBlank()) return
        _lines.value = (_lines.value + ChatLine(role, text)).takeLast(120)
    }

    fun clearLines() {
        _lines.value = emptyList()
    }
}
