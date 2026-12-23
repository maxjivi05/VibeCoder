package com.coding.assistant

import android.content.Context
import com.coding.assistant.agent.Effort
import com.coding.assistant.voice.SpeechModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Settings(
    val customInstructions: String = "",
    val askBeforeEdits: Boolean = true,
    val autoCommit: Boolean = false,
    val sandbox: Boolean = false,
    val allowNpu: Boolean = true,
    val contextLimit: Int = 0,
    val effort: Effort = Effort.MEDIUM,
    val speechModel: SpeechModel = SpeechModel.FAST,
    val onboarded: Boolean = false,
)

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("vibe_settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        Settings(
            customInstructions = prefs.getString(INSTRUCTIONS, "").orEmpty(),
            askBeforeEdits = prefs.getBoolean(ASK, true),
            autoCommit = prefs.getBoolean(COMMIT, false),
            sandbox = prefs.getBoolean(SANDBOX, false),
            allowNpu = prefs.getBoolean(NPU, true),
            contextLimit = prefs.getInt(CONTEXT, 0),
            effort = Effort.named(prefs.getString(EFFORT, null)),
            speechModel = SpeechModel.named(prefs.getString(SPEECH, null)),
            onboarded = prefs.getBoolean(ONBOARDED, false),
        ),
    )
    val state: StateFlow<Settings> = _state
    val value: Settings get() = _state.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(_state.value)
        prefs.edit()
            .putString(INSTRUCTIONS, next.customInstructions)
            .putBoolean(ASK, next.askBeforeEdits)
            .putBoolean(COMMIT, next.autoCommit)
            .putBoolean(SANDBOX, next.sandbox)
            .putBoolean(NPU, next.allowNpu)
            .putInt(CONTEXT, next.contextLimit)
            .putString(EFFORT, next.effort.name)
            .putString(SPEECH, next.speechModel.name)
            .putBoolean(ONBOARDED, next.onboarded)
            .apply()
        _state.value = next
    }

    fun claimNotificationPrompt(): Boolean {
        if (prefs.getBoolean(NOTIFY, false)) return false
        prefs.edit().putBoolean(NOTIFY, true).apply()
        return true
    }

    private companion object {
        const val NOTIFY = "notification_prompt_shown"
        const val INSTRUCTIONS = "custom_instructions"
        const val ASK = "ask_before_edits"
        const val COMMIT = "auto_commit"
        const val SANDBOX = "sandbox"
        const val NPU = "allow_npu"
        const val CONTEXT = "context_limit"
        const val EFFORT = "effort"
        const val SPEECH = "speech_model"
        const val ONBOARDED = "onboarded"
    }
}
