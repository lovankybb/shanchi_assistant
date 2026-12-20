package com.shanchi.assistant.voice.wakeword

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.shanchi.assistant.core.model.AssistantConfig
import com.shanchi.assistant.core.model.AssistantState
import com.shanchi.assistant.core.model.BubbleStyle
import com.shanchi.assistant.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class WakeWordController(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val modelManager: WakeWordModelManager,
    private val beepPlayer: WakeWordBeepPlayer,
    private val engine: VoskWakeWordEngine,
    private val assistantState: StateFlow<AssistantState>,
    private val onAcquireAudioFocus: (() -> Unit)? = null,
    private val onReleaseAudioFocus: (() -> Unit)? = null,
    private val onTriggerCommand: () -> Unit
) {
    sealed interface WakeWordState {
        data object Disabled : WakeWordState
        data object PermissionRequired : WakeWordState
        data class ModelMissing(val missingLangs: List<WakeWordModelLang>) : WakeWordState
        data object LoadingModel : WakeWordState
        data class Listening(val phrases: List<String>) : WakeWordState
        data class WakeTriggered(val phrase: String) : WakeWordState
        data object PausedForAssistant : WakeWordState
        data class Error(val message: String) : WakeWordState
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controllerMutex = Mutex()
    private val reconcileChannel = Channel<Unit>(Channel.CONFLATED)

    private val _state = MutableStateFlow<WakeWordState>(WakeWordState.Disabled)
    val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _isAppForeground = MutableStateFlow(false)
    val isAppForeground: StateFlow<Boolean> = _isAppForeground.asStateFlow()

    @Volatile
    private var latestConfig: AssistantConfig = AssistantConfig()

    @Volatile
    private var latestAssistantState: AssistantState = assistantState.value

    @Volatile
    private var appForeground: Boolean = false

    @Volatile
    private var overlayServiceActive: Boolean = false

    @Volatile
    private var wakeServiceActive: Boolean = false

    @Volatile
    private var manualPause: Boolean = false

    @Volatile
    private var calibrationActive: Boolean = false

    @Volatile
    private var isTriggering: Boolean = false

    @Volatile
    private var wakeTriggerCancelled: Boolean = false

    @Volatile
    private var activeEngineError: String? = null

    @Volatile
    private var assistantErrorSinceMs: Long = 0L

    @Volatile
    private var released: Boolean = false

    private var errorCooldownJob: Job? = null

    init {
        if (assistantState.value is AssistantState.Error) {
            assistantErrorSinceMs = monotonicNowMs()
            scheduleErrorCooldown()
        }

        scope.launch {
            settingsRepository.configFlow.collect { config ->
                latestConfig = config
                activeEngineError = null
                requestReconcile()
            }
        }

        scope.launch {
            modelManager.installStates.collect {
                activeEngineError = null
                requestReconcile()
            }
        }

        scope.launch {
            assistantState.collect { nextState ->
                val previousState = latestAssistantState
                latestAssistantState = nextState

                if (nextState !is AssistantState.Idle && nextState !is AssistantState.Error) {
                    manualPause = false
                }

                if (nextState is AssistantState.Error) {
                    if (previousState !is AssistantState.Error) {
                        assistantErrorSinceMs = monotonicNowMs()
                        scheduleErrorCooldown()
                    }
                } else {
                    assistantErrorSinceMs = 0L
                    errorCooldownJob?.cancel()
                    errorCooldownJob = null
                }

                if (nextState is AssistantState.Idle) {
                    activeEngineError = null
                }

                requestReconcile()
            }
        }

        scope.launch {
            for (signal in reconcileChannel) {
                if (released) break
                controllerMutex.withLock {
                    reconcileLocked()
                }
            }
        }

        requestReconcile()
    }

    fun setAppForeground(foreground: Boolean) {
        if (appForeground == foreground) return
        appForeground = foreground
        _isAppForeground.value = foreground
        if (foreground) {
            activeEngineError = null
        }
        requestReconcile()
    }

    fun setOverlayServiceActive(active: Boolean) {
        if (overlayServiceActive == active) return
        overlayServiceActive = active
        requestReconcile()
    }

    fun setWakeServiceActive(active: Boolean) {
        if (wakeServiceActive == active) return
        wakeServiceActive = active
        requestReconcile()
    }

    fun notifyPermissionChanged() {
        activeEngineError = null
        requestReconcile()
    }

    suspend fun pauseAndReleaseMic() {
        manualPause = true
        controllerMutex.withLock {
            engine.stopAndRelease()
            if (!released) {
                reconcileLocked()
            }
        }
    }

    suspend fun pauseForCalibration() {
        calibrationActive = true
        controllerMutex.withLock {
            engine.stopAndRelease()
            if (!released) {
                reconcileLocked()
            }
        }
    }

    fun resumeAfterCalibration() {
        calibrationActive = false
        requestReconcile()
    }

    fun cancelPendingWake() {
        wakeTriggerCancelled = true
    }

    fun release() {
        if (released) return
        released = true
        errorCooldownJob?.cancel()
        errorCooldownJob = null
        reconcileChannel.close()
        scope.cancel()
        engine.release()
    }

    private fun requestReconcile() {
        if (!released) {
            reconcileChannel.trySend(Unit)
        }
    }

    private fun scheduleErrorCooldown() {
        errorCooldownJob?.cancel()
        errorCooldownJob = scope.launch {
            delay(ASSISTANT_ERROR_COOLDOWN_MS)
            requestReconcile()
        }
    }

    private suspend fun reconcileLocked() {
        if (released) {
            engine.stopAndRelease()
            return
        }

        val config = latestConfig
        if (!config.wakeWordEnabled) {
            engine.stopAndRelease()
            _state.value = WakeWordState.Disabled
            return
        }

        if (!hasRecordAudioPermission()) {
            engine.stopAndRelease()
            _state.value = WakeWordState.PermissionRequired
            return
        }

        val missing = modelManager.missingLangs(config.wakeWordModelMode)
        if (missing.isNotEmpty()) {
            engine.stopAndRelease()
            _state.value = WakeWordState.ModelMissing(missing)
            return
        }

        if (isTriggering) {
            return
        }

        if (!hasActiveListeningSurface()) {
            engine.stopAndRelease()
            _state.value = WakeWordState.Disabled
            return
        }

        if (manualPause || calibrationActive || !isAssistantReadyForWake()) {
            engine.stopAndRelease()
            _state.value = WakeWordState.PausedForAssistant
            return
        }

        activeEngineError?.let { errorMsg ->
            engine.stopAndRelease()
            _state.value = WakeWordState.Error(errorMsg)
            return
        }

        val requiredLangs = modelManager.requiredLangs(config.wakeWordModelMode)
        val modelDirs = requiredLangs.mapNotNull { modelManager.getModelDir(it) }
        if (modelDirs.size != requiredLangs.size) {
            engine.stopAndRelease()
            _state.value = WakeWordState.ModelMissing(modelManager.missingLangs(config.wakeWordModelMode))
            return
        }

        val phrases = requiredLangs.map { lang ->
            when (lang) {
                WakeWordModelLang.VN -> AssistantConfig.WAKE_PHRASE_VI
                WakeWordModelLang.EN -> AssistantConfig.WAKE_PHRASE_EN
            }
        }

        val extraVn = config.customVnWakeVariants
        val extraEn = config.customEnWakeVariants
        val minPeak = config.wakeMinAudioPeak.toDouble()

        if (engine.isRunningFor(modelDirs, phrases, extraVn, extraEn, minPeak)) {
            _state.value = WakeWordState.Listening(phrases)
            return
        }

        _state.value = WakeWordState.LoadingModel
        engine.start(
            modelDirs = modelDirs,
            phrases = phrases,
            extraVnVariants = extraVn,
            extraEnVariants = extraEn,
            minAudioPeak = minPeak,
            onWakeDetected = { phrase -> handleWakeDetected(phrase) },
            onError = { message -> handleEngineError(message) }
        )

        if (released) {
            engine.stopAndRelease()
            return
        }

        val err = activeEngineError
        if (err != null) {
            engine.stopAndRelease()
            _state.value = WakeWordState.Error(err)
            return
        }

        if (!isStillEligibleToListen()) {
            engine.stopAndRelease()
            reconcileStatusWithoutStarting()
            return
        }

        if (engine.isRunningFor(modelDirs, phrases, extraVn, extraEn, minPeak)) {
            _state.value = WakeWordState.Listening(phrases)
        }
    }

    private fun reconcileStatusWithoutStarting() {
        val config = latestConfig
        _state.value = when {
            !config.wakeWordEnabled -> WakeWordState.Disabled
            !hasRecordAudioPermission() -> WakeWordState.PermissionRequired
            modelManager.missingLangs(config.wakeWordModelMode).isNotEmpty() ->
                WakeWordState.ModelMissing(modelManager.missingLangs(config.wakeWordModelMode))
            !hasActiveListeningSurface() -> WakeWordState.Disabled
            manualPause || calibrationActive || !isAssistantReadyForWake() -> WakeWordState.PausedForAssistant
            else -> WakeWordState.Disabled
        }
    }

    private fun handleWakeDetected(phrase: String) {
        if (released) return
        scope.launch {
            var shouldTrigger = false
            var beepEnabled = true
            var bubbleStyle = BubbleStyle.CORGI

            controllerMutex.withLock {
                if (!released && !isTriggering && isStillEligibleToListen()) {
                    isTriggering = true
                    wakeTriggerCancelled = false
                    beepEnabled = latestConfig.wakeWordBeepEnabled
                    bubbleStyle = latestConfig.bubbleStyle
                    _state.value = WakeWordState.WakeTriggered(phrase)
                    engine.stopAndRelease()
                    shouldTrigger = true
                }
            }

            if (!shouldTrigger) return@launch

            var triggeredCommand = false
            try {
                onAcquireAudioFocus?.invoke()
                if (beepEnabled) {
                    beepPlayer.playWakeBeep(bubbleStyle)
                }
                if (!released && !manualPause && !wakeTriggerCancelled) {
                    triggeredCommand = true
                    withContext(Dispatchers.Main.immediate) {
                        onTriggerCommand()
                    }
                }
            } finally {
                if (!triggeredCommand) {
                    onReleaseAudioFocus?.invoke()
                }
                controllerMutex.withLock {
                    isTriggering = false
                    reconcileLocked()
                }
            }
        }
    }

    private fun handleEngineError(message: String) {
        activeEngineError = message
        if (!released) {
            _state.value = WakeWordState.Error(message)
            requestReconcile()
        }
    }

    private fun isStillEligibleToListen(): Boolean {
        val config = latestConfig
        return !released &&
            config.wakeWordEnabled &&
            hasRecordAudioPermission() &&
            modelManager.missingLangs(config.wakeWordModelMode).isEmpty() &&
            hasActiveListeningSurface() &&
            !manualPause &&
            !calibrationActive &&
            isAssistantReadyForWake() &&
            activeEngineError == null
    }

    private fun hasActiveListeningSurface(): Boolean =
        appForeground || overlayServiceActive || wakeServiceActive

    private fun isAssistantReadyForWake(): Boolean = when (latestAssistantState) {
        is AssistantState.Idle -> true
        is AssistantState.Error ->
            assistantErrorSinceMs != 0L &&
                (monotonicNowMs() - assistantErrorSinceMs) >= ASSISTANT_ERROR_COOLDOWN_MS
        else -> false
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        private const val ASSISTANT_ERROR_COOLDOWN_MS = 1_500L
    }
}
