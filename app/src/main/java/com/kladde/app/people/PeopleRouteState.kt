package com.kladde.app.people

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.kladde.app.vault.VaultSession
import java.time.LocalDate

internal enum class PersonDetailTab { ENTRIES, NOTES }

internal enum class PersonActivityPanel { DATES, GRID }

internal class PeopleDirectoryPosition {
    var query by mutableStateOf("")
        private set
    var scroll by mutableStateOf(LazyListState())
        private set

    fun updateQuery(value: String) {
        if (value == query || value.length > 64) return
        query = value
        scroll = LazyListState()
    }
}

internal class PersonDetailPosition {
    var selectedDay by mutableStateOf<LocalDate?>(null)
    var tab by mutableStateOf(PersonDetailTab.ENTRIES)
    var activityPanel by mutableStateOf<PersonActivityPanel?>(null)
    val entriesScroll = LazyListState()
}

internal class PeopleNavigationState {
    var directory = PeopleDirectoryPosition()
        private set
    private val details = linkedMapOf<String, PersonDetailPosition>()

    fun detail(personId: String): PersonDetailPosition {
        val position = details.remove(personId) ?: PersonDetailPosition()
        details[personId] = position
        if (details.size > 64) details.remove(details.keys.first())
        return position
    }

    fun closeDirectory() {
        directory.updateQuery("")
        directory = PeopleDirectoryPosition()
    }

    fun clear() {
        closeDirectory()
        for (position in details.values) {
            position.selectedDay = null
            position.tab = PersonDetailTab.ENTRIES
            position.activityPanel = null
        }
        details.clear()
    }
}

@Composable
internal fun rememberPeopleNavigation(vault: VaultSession?): PeopleNavigationState? {
    val navigation = remember(vault) { vault?.let { PeopleNavigationState() } }
    DisposableEffect(navigation) { onDispose { navigation?.clear() } }
    return navigation
}
