package com.kladde.app.feed

import androidx.lifecycle.ViewModel
import com.kladde.app.database.EntryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class FeedPosition : ViewModel() {
    private var generation: String? = null
    private var last: FeedAnchor? = null

    fun read(generation: String): FeedAnchor? = last.takeIf { this.generation == generation }

    fun save(
        generation: String,
        position: FeedAnchor?,
    ) {
        this.generation = generation
        last = position
    }
}

internal sealed interface FeedRequest {
    data object Refresh : FeedRequest

    data class Jump(
        val day: String,
    ) : FeedRequest

    data class Latest(
        val boundary: FeedCursor,
    ) : FeedRequest

    data class Extend(
        val direction: FeedDirection,
        val boundary: FeedCursor,
    ) : FeedRequest
}

internal sealed interface FeedPicker {
    class Loading : FeedPicker

    data object Failed : FeedPicker

    data class Ready(
        val days: List<String>,
    ) : FeedPicker
}

internal data class FeedState(
    val window: FeedWindow? = null,
    val anchor: FeedAnchor? = null,
    val scrollRevision: Int = 0,
    val pending: FeedRequest? = null,
    val failed: FeedRequest? = null,
)

internal class FeedController(
    private val repository: FeedRepository,
) {
    val state = MutableStateFlow(FeedState())
    val picker = MutableStateFlow<FeedPicker?>(null)
    private val work = Mutex()

    suspend fun load(
        request: FeedRequest,
        visibleAnchor: () -> FeedAnchor?,
    ) {
        val openedPicker = if (request is FeedRequest.Jump) picker.value as? FeedPicker.Ready ?: return else null
        work.withLock {
            if (openedPicker != null && picker.value !== openedPicker) return@withLock
            val old = state.value
            if (request is FeedRequest.Extend && old.window?.edge(request.direction) != request.boundary) return@withLock
            if (request is FeedRequest.Latest && old.window?.edge(FeedDirection.Newer) != request.boundary) return@withLock
            state.value = old.copy(pending = request, failed = null)
            state.value =
                try {
                    when (request) {
                        FeedRequest.Refresh -> {
                            old.withLoad(repository.read(visibleAnchor()))
                        }

                        is FeedRequest.Latest -> {
                            old.withLoad(repository.read(null))
                        }

                        is FeedRequest.Jump -> {
                            val result = repository.jump(request.day)
                            when {
                                picker.value !== openedPicker -> {
                                    old
                                }

                                result != null -> {
                                    picker.value = null
                                    old.withLoad(result)
                                }

                                else -> {
                                    val days = repository.days()
                                    if (picker.value !== openedPicker) {
                                        old
                                    } else {
                                        picker.value = FeedPicker.Ready(days)
                                        old.copy(failed = request)
                                    }
                                }
                            }
                        }

                        is FeedRequest.Extend -> {
                            old.copy(window = repository.extend(checkNotNull(old.window), request.direction))
                        }
                    }.copy(pending = null)
                } catch (cancelled: CancellationException) {
                    state.value = old
                    throw cancelled
                } catch (_: Exception) {
                    if (openedPicker != null && picker.value !== openedPicker) {
                        old
                    } else {
                        old.copy(pending = null, failed = request)
                    }
                }
        }
    }

    suspend fun openPicker() {
        val load = FeedPicker.Loading()
        picker.value = load
        val result =
            try {
                FeedPicker.Ready(repository.days())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                FeedPicker.Failed
            }
        if (picker.value === load) picker.value = result
    }

    private fun FeedState.withLoad(result: FeedLoad) =
        copy(window = result.window, anchor = result.anchor, scrollRevision = scrollRevision + 1, failed = null)
}

internal fun FeedWindow.edge(direction: FeedDirection): FeedCursor? =
    when (direction) {
        FeedDirection.Newer -> rows.firstOrNull()?.takeIf { hasNewer }
        FeedDirection.Older -> rows.lastOrNull()?.takeIf { hasOlder }
    }?.feedCursor

internal sealed interface FeedItem {
    val key: String
    val anchor: FeedCursor?

    data object Newer : FeedItem {
        override val key = "newer"
        override val anchor = null
    }

    data class Header(
        val row: EntryEntity,
        val day: FeedDaySummary,
    ) : FeedItem {
        override val key = "day-${day.day}"
        override val anchor get() = row.feedCursor
    }

    data class Post(
        val row: EntryEntity,
    ) : FeedItem {
        override val key = row.id
        override val anchor get() = row.feedCursor
    }
}

internal fun FeedWindow.items(): List<FeedItem> =
    buildList {
        if (hasNewer) add(FeedItem.Newer)
        var previousDay: String? = null
        for (row in rows) {
            if (previousDay != row.localDay) {
                add(FeedItem.Header(row, days.getValue(row.localDay)))
                previousDay = row.localDay
            }
            add(FeedItem.Post(row))
        }
    }

internal fun List<FeedItem>.visibleAnchor(
    index: Int,
    offset: Int,
): FeedAnchor? =
    when (val first = getOrNull(index)) {
        FeedItem.Newer -> (getOrNull(index + 1) as? FeedItem.Header)?.let { FeedAnchor(it.anchor, 0, true) }
        else -> first?.anchor?.let { FeedAnchor(it, offset, first is FeedItem.Header) }
    }

internal fun List<FeedItem>.indexOfAnchor(anchor: FeedAnchor?): Int {
    if (anchor == null) return 0
    val key = if (anchor.atHeader) "day-${anchor.cursor.day}" else anchor.cursor.id
    return indexOfFirst { it.key == key }.coerceAtLeast(0)
}
