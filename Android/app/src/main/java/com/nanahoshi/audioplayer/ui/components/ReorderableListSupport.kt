package com.nanahoshi.audioplayer.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import com.nanahoshi.audioplayer.data.reconcileReorderedIds
import kotlinx.coroutines.delay

private const val REORDER_COMMIT_TIMEOUT_MS = 600L

@Stable
internal class OptimisticReorderListState<T>(
    initialItems: List<T>,
    private val keyOf: (T) -> Long,
) {
    var items by mutableStateOf(initialItems)
        internal set
    var isDragging by mutableStateOf(false)
        internal set
    internal var pendingOrder by mutableStateOf<List<Long>?>(null)

    private var awaitingIntermediateSource = false
    private var enabledState = true
    private var latestSource: List<T> = initialItems
    private var commitCallback: (List<Long>) -> Unit = {}

    internal fun clearPending() {
        pendingOrder = null
        awaitingIntermediateSource = false
    }

    internal fun updateHost(sourceItems: List<T>, enabled: Boolean, onCommit: (List<Long>) -> Unit) {
        latestSource = sourceItems
        enabledState = enabled
        commitCallback = onCommit
    }

    fun onDragStarted() {
        if (!enabledState) return
        isDragging = true
    }

    fun onMove(fromIndex: Int, toIndex: Int): Boolean {
        if (!enabledState) return false
        val current = items
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return false
        items = current.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        return true
    }

    fun onDragStopped() {
        if (!isDragging) return
        isDragging = false
        if (!enabledState) {
            clearPending()
            items = latestSource
            return
        }
        val finalIds = items.map(keyOf)
        val sourceIds = latestSource.map(keyOf)
        val baselineIds = pendingOrder ?: sourceIds
        if (finalIds != baselineIds) {
            awaitingIntermediateSource = finalIds == sourceIds
            pendingOrder = finalIds
            commitCallback(finalIds)
        } else if (pendingOrder == null) {
            items = latestSource
        }
    }

    internal fun syncWithSource(sourceItems: List<T>, enabled: Boolean) {
        if (!enabled) {
            isDragging = false
            clearPending()
            items = sourceItems
            return
        }
        if (isDragging) {
            val sourceById = sourceItems.associateBy(keyOf)
            val targetIds = reconcileReorderedIds(sourceItems.map(keyOf), items.map(keyOf))
            items = targetIds.mapNotNull(sourceById::get)
            return
        }
        val pending = pendingOrder
        if (pending != null) {
            val sourceIds = sourceItems.map(keyOf)
            val membershipChanged = sourceIds.size != pending.size || sourceIds.toSet() != pending.toSet()
            if (membershipChanged) {
                clearPending()
                items = sourceItems
            } else if (sourceIds == pending) {
                if (!awaitingIntermediateSource) {
                    clearPending()
                    items = sourceItems
                } else {
                    val sourceById = sourceItems.associateBy(keyOf)
                    items = pending.mapNotNull(sourceById::get)
                }
            } else {
                awaitingIntermediateSource = false
                val sourceById = sourceItems.associateBy(keyOf)
                items = pending.mapNotNull(sourceById::get)
            }
            return
        }
        items = sourceItems
    }
}

/** 为基于异步 Flow 的重排列表提供同步乐观顺序，仅在松手时提交最终 ID 序列。 */
@Composable
internal fun <T> rememberOptimisticReorderList(
    sourceItems: List<T>,
    keyOf: (T) -> Long,
    enabled: Boolean,
    onCommit: (List<Long>) -> Unit,
): OptimisticReorderListState<T> {
    val currentOnCommit by rememberUpdatedState(onCommit)
    val state = remember { OptimisticReorderListState(sourceItems, keyOf) }
    state.updateHost(sourceItems, enabled) { currentOnCommit(it) }

    LaunchedEffect(sourceItems, enabled, state.isDragging, state.pendingOrder) {
        state.syncWithSource(sourceItems, enabled)
    }
    LaunchedEffect(state.pendingOrder) {
        val pending = state.pendingOrder ?: return@LaunchedEffect
        delay(REORDER_COMMIT_TIMEOUT_MS)
        if (state.pendingOrder == pending) {
            state.clearPending()
        }
    }
    return state
}

internal fun LazyItemScope.reorderableAnimateModifier(reduceMotion: Boolean): Modifier =
    if (reduceMotion) Modifier else Modifier.animateItem(placementSpec = spring(stiffness = Spring.StiffnessMediumLow))

/** 拖拽排序行共用表面：提供遵守系统减动效设置的浮起阴影、圆角与背景。 */
@Composable
internal fun ReorderableRowSurface(
    isDragging: Boolean,
    reduceMotion: Boolean,
    color: Color = if (isDragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
    content: @Composable () -> Unit,
) {
    val elevation by animateDpAsState(
        targetValue = if (isDragging) 6.dp else 0.dp,
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "reorderElevation",
    )
    Surface(
        shape = if (isDragging) MaterialTheme.shapes.medium else RectangleShape,
        shadowElevation = elevation,
        color = color,
        content = content,
    )
}
