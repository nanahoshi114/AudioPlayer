package com.nanahoshi.audioplayer.ui.player

internal fun shouldDismissNowPlayingSwipe(
    dragOffsetPx: Float,
    velocityYPx: Float,
    thresholdPx: Float,
    velocityThresholdPx: Float,
    minDragForFlingPx: Float,
): Boolean = dragOffsetPx > 0f && (dragOffsetPx >= thresholdPx ||
    (dragOffsetPx >= minDragForFlingPx && velocityYPx >= velocityThresholdPx))

internal fun dampenedSwipeOffset(rawOffsetPx: Float): Float = rawOffsetPx.coerceAtLeast(0f) * 0.85f
