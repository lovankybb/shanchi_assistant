package com.shanchi.assistant.service

/**
 * Shared visual states and interaction callbacks supported by all floating assistant bubbles.
 */
enum class BubbleMode {
    IDLE,
    LISTENING,
    THINKING,
    AWAITING_CONFIRMATION,
    SPEAKING,
    ERROR
}

/**
 * Autonomous idle behaviors for [com.shanchi.assistant.core.model.BubbleDisplayMode.LIVELY].
 */
enum class LivelyBehavior {
    STROLL,
    TROT,
    HOP_STEP,
    LOOK_AROUND,
    SIT_REST,
    NAP,
    WAVE_GREET
}

interface AssistantBubbleController {
    fun setBubbleMode(nextMode: BubbleMode)
    fun setAudioLevel(level: Float)
    fun startAnimation()
    fun stopAnimation()

    /** Optional tactile press state for plush/elastic bubbles. */
    fun onPressChanged(pressed: Boolean) {}

    /** Optional drag delta in pixels so characters can lean slightly into movement. */
    fun onDragDelta(dx: Float, dy: Float) {}

    /** Optional normalized touch focus (`-1..1` from center) for head/body tilt toward finger. */
    fun onTouchFocus(normX: Float, normY: Float, active: Boolean) {}

    /** Optional playful reaction on single tap (hop, wink, sparkle). */
    fun triggerHappyReaction() {}

    /** Optional 3D locomotion control for top-roaming lively mascots. */
    fun setWalkMotion(walkSpeedNorm: Float, targetYawDeg: Float) {}

    /** Richer autonomous behavior and independent head-look control for 3D lively mascots. */
    fun setLivelyBehavior(
        behavior: LivelyBehavior,
        walkSpeedNorm: Float,
        targetYawDeg: Float,
        headLookYawDeg: Float = 0f
    ) {
        setWalkMotion(walkSpeedNorm, targetYawDeg)
    }

    /** Optional brief landing bounce/settle pulse after drag release. */
    fun triggerLandingSettle() {}
}
