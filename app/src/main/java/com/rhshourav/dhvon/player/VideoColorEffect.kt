// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.player

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/** True when both values are at their defaults: then no layer paint at all is used. */
fun isNeutralVideoColor(contrast: Float, blackOffset: Float): Boolean = contrast == 1.0f && blackOffset == 0.0f

/**
 * Picture tuning as a colour-matrix layer paint for a video TextureView (ExoPlayer's PlayerView and LibVLC's layout alike):
 * out = contrast · (in − 0.5) + 0.5 + blackOffset. A negative [blackOffset] pushes washed-out grey shadows down to true pixel-off black.
 * The compositor applies it, so it needs no decoder / GL-effect hook, updates instantly (also while paused) and costs nothing when neutral (null).
 *
 * contrast 0.80 .. 1.40, blackOffset -0.15 .. +0.08.
 */
fun buildTextureViewColorPaint(contrast: Float, blackOffset: Float): Paint? {
    if (isNeutralVideoColor(contrast, blackOffset)) return null
    val translate = (0.5f * (1f - contrast) + blackOffset) * 255f
    val cm = ColorMatrix(
        floatArrayOf(
            contrast, 0f,       0f,       0f, translate,
            0f,       contrast, 0f,       0f, translate,
            0f,       0f,       contrast, 0f, translate,
            0f,       0f,       0f,       1f, 0f,
        )
    )
    return Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
}
