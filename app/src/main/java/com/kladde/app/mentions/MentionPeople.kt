package com.kladde.app.mentions

import com.kladde.app.database.JournalRules
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.ProfileAndPeopleDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal fun PersonEntity.toMentionPerson(): MentionPerson =
    MentionPerson(
        id = id,
        handle = handle,
        handleKey = handleKey,
        displayName = displayName,
        avatarId = avatarId,
        displayNameKey = displayName?.takeIf { it.isNotBlank() }?.let(JournalRules::normalizeKey),
    )

internal fun observeMentionPeople(dao: ProfileAndPeopleDao): Flow<List<MentionPerson>> =
    dao
        .observeAllPeople()
        .map { rows -> rows.map(PersonEntity::toMentionPerson) }
        .flowOn(Dispatchers.Default)
