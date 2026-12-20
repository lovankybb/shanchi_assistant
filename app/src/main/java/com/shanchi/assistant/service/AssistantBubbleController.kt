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

interface AssistantBubbleController {
    fun setBubbleMode(nextMode: BubbleMode)
    fun setAudioLevel(level: Float)
    fun startAnimation()
    fun stopAnimation()

    /** Optional tactile press state for plush/elastic bubbles. */
    fun onPressChanged(pressed: Boolean) {}

    /** Optional drag delta in pixels so characters can lean slightly into movement. */
    fun onDragDelta(dx: Float, dy: Float) {}

    /** Optional playful reaction on single tap (hop, wink, sparkle). */
    fun triggerHappyReaction() {}

    /** Optional 3D locomotion control for top-roaming lively mascots. */
    fun setWalkMotion(walkSpeedNorm: Float, targetYawDeg: Float) {}
}
