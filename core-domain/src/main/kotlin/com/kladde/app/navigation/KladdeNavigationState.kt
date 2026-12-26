package com.kladde.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class SavedNavigation(
    val stack: List<KladdeRoute>,
    val pending: KladdeRoute?,
)

data class VisibleNavigation(
    val route: KladdeRoute? = null,
    val canGoBack: Boolean = false,
)

class KladdeNavigationState(
    serialized: String? = null,
) {
    private val saved =
        serialized
            ?.takeIf { it.length <= 16_384 }
            ?.let { runCatching { Json.decodeFromString<SavedNavigation>(it) }.getOrNull() }
    private val stack = mutableListOf<KladdeRoute>(KladdeRoute.Home)
    private val homeReset = MutableStateFlow(0L)
    val homeRevision = homeReset.asStateFlow()
    private val visit = MutableStateFlow(0L)
    val routeVisit = visit.asStateFlow()

    init {
        saved
            ?.stack
            .orEmpty()
            .take(63)
            .filter(RouteSanitizer::isValid)
            .forEach(::push)
    }

    private var pending = saved?.pending?.takeIf(RouteSanitizer::isValid)
    private var privateVisible = false

    private val state = MutableStateFlow(VisibleNavigation(canGoBack = pending != null))
    val visible = state.asStateFlow()

    fun setPrivateVisible(visible: Boolean) {
        privateVisible = visible
        if (visible) {
            pending?.let {
                push(it)
                visit.value++
            }
            pending = null
        }
        publish()
    }

    fun receive(route: KladdeRoute) {
        if (!RouteSanitizer.isValid(route)) return
        if (privateVisible) push(route) else pending = route
        publish()
    }

    fun cancelPendingCapture() {
        if (pending == KladdeRoute.Composer || pending == KladdeRoute.Home) {
            pending = null
            publish()
        }
    }

    fun navigate(route: KladdeRoute) {
        if (privateVisible) receive(route)
    }

    fun moveDay(
        from: KladdeRoute.DayDetail,
        to: KladdeRoute.DayDetail,
    ) {
        if (!privateVisible || stack.last() != from || !RouteSanitizer.isValid(to)) return
        stack[stack.lastIndex] = to
        visit.value++
        publish()
    }

    fun back() {
        if (!privateVisible) {
            pending = null
        } else if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            visit.value++
        }
        publish()
    }

    fun resetAfterRestore() {
        pending = null
        push(KladdeRoute.Home)
        visit.value++
        publish()
    }

    /** Actual live route instances, not saved navigation or a history of discarded visits. */
    fun activeDayRoutes(): List<KladdeRoute.DayDetail> =
        if (privateVisible) stack.filterIsInstance<KladdeRoute.DayDetail>() else emptyList()

    fun hasActiveMemoriesRoute(): Boolean = privateVisible && KladdeRoute.OnThisDay in stack

    fun save(): String = Json.encodeToString(SavedNavigation(stack.drop(1), pending))

    private fun push(route: KladdeRoute) {
        if (route == KladdeRoute.Home) {
            if (stack.size > 1) visit.value++
            stack.subList(1, stack.size).clear()
            homeReset.value++
            return
        }
        if (stack.last() == route) return
        if (stack.size == 64) stack.removeAt(1)
        stack.add(route)
        visit.value++
    }

    private fun publish() {
        state.value =
            if (privateVisible) {
                VisibleNavigation(stack.last(), stack.size > 1)
            } else {
                VisibleNavigation(canGoBack = pending != null)
            }
    }
}

class GuardedPicker<T> {
    private sealed interface Slot<out T> {
        data object Idle : Slot<Nothing>

        class Pending<T>(
            val accept: (T) -> Unit,
        ) : Slot<T>

        data object Abandoned : Slot<Nothing>

        class Ready(
            val complete: () -> Unit,
        ) : Slot<Nothing>
    }

    private var slot: Slot<T> = Slot.Idle

    fun begin(accept: (T) -> Unit): Boolean {
        if (slot != Slot.Idle) return false
        slot = Slot.Pending(accept)
        return true
    }

    fun receive(result: T) {
        slot =
            when (val current = slot) {
                is Slot.Pending -> Slot.Ready { current.accept(result) }
                Slot.Abandoned -> Slot.Idle
                else -> current
            }
    }

    fun completeIfVisible(visible: Boolean) {
        if (!visible) return
        val ready = slot as? Slot.Ready ?: return
        slot = Slot.Idle
        ready.complete()
    }

    fun clear() {
        slot =
            when (slot) {
                is Slot.Pending, Slot.Abandoned -> Slot.Abandoned
                else -> Slot.Idle
            }
    }

    fun launchFailed() {
        if (slot is Slot.Pending) slot = Slot.Idle
    }
}
