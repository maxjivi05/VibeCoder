package com.coding.assistant.ui

import com.coding.assistant.agent.AgentLoop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TaskGuard(private val agent: AgentLoop, private val scope: CoroutineScope) {
    private val _pending = MutableStateFlow<(() -> Unit)?>(null)
    val pending: StateFlow<(() -> Unit)?> = _pending

    fun run(action: () -> Unit) {
        if (agent.state.value.busy) _pending.value = action else action()
    }

    fun dismiss() {
        _pending.value = null
    }

    fun stopThen(action: () -> Unit) {
        scope.launch {
            agent.stopAndWait()
            withContext(Dispatchers.Main) { action() }
        }
    }
}
