package com.shanchi.assistant.service

import android.content.Context
import android.util.AttributeSet
import com.shanchi.assistant.core.model.BubbleStyle

/**
 * Convenience wrapper for the Corgi animated bubble backed by [MascotBubbleView].
 */
class CorgiBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : MascotBubbleView(context, BubbleStyle.CORGI, attrs)
