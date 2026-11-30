package com.sonora.player.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.sonora.player.data.SortMode
import com.sonora.player.model.Song

// ------------------------------------------------------------------------------------------------
// Sorting
// ------------------------------------------------------------------------------------------------

/**
 * The songs of a playlist in the chosen order. [ids] is the saved (custom) order, [added] holds the
 * time each song was added. Songs added before times were recorded count as older than any timed
 * one, and keep their saved order among themselves.
 */
internal fun sortPlaylistSongs(
    ids: List<Long>,
    songsById: Map<Long, Song>,
    mode: SortMode,
    added: Map<Long, Long>
): List<Song> = when (mode) {
    SortMode.CUSTOM -> ids.mapNotNull { songsById[it] }
    SortMode.NAME -> ids.mapNotNull { songsById[it] }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    SortMode.DATE -> ids.withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<Long>> { added[it.value] ?: 0L }
                .thenByDescending { it.index }
        )
        .mapNotNull { songsById[it.value] }
}

/** The list of playlists in the chosen order. [names] is the saved (custom) order. */
internal fun sortPlaylistNames(
    names: List<String>,
    mode: SortMode,
    created: Map<String, Long>
): List<String> = when (mode) {
    SortMode.CUSTOM -> names
    SortMode.NAME -> names.sortedWith(String.CASE_INSENSITIVE_ORDER)
    SortMode.DATE -> names.withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<String>> { created[it.value] ?: 0L }
                .thenByDescending { it.index }
        )
        .map { it.value }
}

/** Moves the entry [from] to the position currently held by [to]. */
internal fun <T> moveItem(items: List<T>, from: T, to: T): List<T> {
    val i = items.indexOf(from)
    val j = items.indexOf(to)
    if (i < 0 || j < 0 || i == j) return items
    val result = items.toMutableList()
    val moved = result.removeAt(i)
    result.add(j, moved)
    return result
}

@Composable
internal fun SortMenuButton(
    current: SortMode,
    description: String,
    tint: Color,
    onSelect: (SortMode) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = description, tint = tint)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.label) },
                    onClick = {
                        open = false
                        onSelect(mode)
                    },
                    trailingIcon = {
                        if (mode == current) Icon(Icons.Default.Check, contentDescription = "Selected")
                    }
                )
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Drag to reorder (for a LazyColumn whose items have stable keys)
// ------------------------------------------------------------------------------------------------

/**
 * Drives drag-and-drop reordering. The dragged row follows the finger; whenever its centre moves
 * into a neighbouring row, [onMove] is called with the two list indices so the caller can swap them
 * in its own data. [onFinished] is called when the finger lifts (the place to save the new order).
 */
@Stable
internal class DragReorderState(val listState: LazyListState) {
    var onMove: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> }
    var onFinished: () -> Unit = {}

    var draggedKey by mutableStateOf<Any?>(null)
        private set
    var dragOffset by mutableFloatStateOf(0f)
        private set

    // Index we expect the dragged row to have once the list has laid out after our last move.
    private var pendingIndex = -1

    fun onDragStart(key: Any) {
        draggedKey = key
        dragOffset = 0f
        pendingIndex = -1
    }

    fun onDrag(deltaY: Float) {
        if (draggedKey == null) return
        dragOffset += deltaY
        checkSwap()
    }

    fun onDragEnd() {
        if (draggedKey == null) return
        draggedKey = null
        dragOffset = 0f
        pendingIndex = -1
        onFinished()
    }

    fun afterAutoScroll(consumed: Float) {
        dragOffset += consumed
        checkSwap()
    }

    /** Pixels to scroll per frame while the dragged row is near the top or bottom edge, else 0. */
    fun autoScrollDelta(thresholdPx: Float, speedPx: Float): Float {
        val key = draggedKey ?: return 0f
        val layout = listState.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
        val top = item.offset + dragOffset
        val bottom = top + item.size
        return when {
            top < layout.viewportStartOffset + thresholdPx -> -speedPx
            bottom > layout.viewportEndOffset - thresholdPx -> speedPx
            else -> 0f
        }
    }

    private fun checkSwap() {
        val key = draggedKey ?: return
        val items = listState.layoutInfo.visibleItemsInfo
        val dragged = items.firstOrNull { it.key == key } ?: return

        // Wait until the list has caught up with the previous move before deciding on another.
        if (pendingIndex != -1) {
            if (dragged.index != pendingIndex) return
            pendingIndex = -1
        }

        val center = dragged.offset + dragOffset + dragged.size / 2f
        val target = items.firstOrNull {
            it.key != key && center >= it.offset && center <= it.offset + it.size
        } ?: return
        if (target.index == dragged.index) return

        // Keep the row under the finger: it will sit in the target's slot after the move.
        val newOffset = if (target.index > dragged.index) {
            target.offset + target.size - dragged.size
        } else {
            target.offset
        }
        dragOffset += dragged.offset - newOffset
        pendingIndex = target.index
        onMove(dragged.index, target.index)
    }
}

@Composable
internal fun rememberDragReorderState(
    listState: LazyListState,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onFinished: () -> Unit
): DragReorderState {
    val state = remember(listState) { DragReorderState(listState) }
    state.onMove = onMove
    state.onFinished = onFinished

    // Scroll the list by itself while a row is held near the top or bottom edge.
    val density = LocalDensity.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    val speedPx = with(density) { 10.dp.toPx() }
    LaunchedEffect(state.draggedKey) {
        if (state.draggedKey == null) return@LaunchedEffect
        while (true) {
            val delta = state.autoScrollDelta(thresholdPx, speedPx)
            if (delta != 0f) {
                val consumed = state.listState.scrollBy(delta)
                state.afterAutoScroll(consumed)
            }
            withFrameNanos { }
        }
    }
    return state
}

/** The held row floats above the others and follows the finger; the rest animate into place. */
internal fun LazyItemScope.reorderModifier(state: DragReorderState, key: Any): Modifier =
    if (state.draggedKey == key) {
        Modifier.zIndex(1f).graphicsLayer { translationY = state.dragOffset }
    } else {
        Modifier.animateItem()
    }

/** The grip shown on each row while the list is in custom order. Drag it up or down. */
@Composable
internal fun ReorderHandle(state: DragReorderState, key: Any, tint: Color) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .pointerInput(key) {
                detectDragGestures(
                    onDragStart = { state.onDragStart(key) },
                    onDragEnd = { state.onDragEnd() },
                    onDragCancel = { state.onDragEnd() },
                    onDrag = { change, amount ->
                        change.consume()
                        state.onDrag(amount.y)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Default.DragHandle, contentDescription = "Drag to reorder", tint = tint)
    }
}
