package com.kladde.app.people

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.JournalRules
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.CompactCountBadge
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.pressScale
import com.kladde.app.media.MediaRepository
import com.kladde.app.settings.ownerAvatar
import kotlinx.coroutines.flow.Flow

@Composable
internal fun PeopleDirectoryScreen(
    repository: PeopleRepository,
    media: MediaRepository,
    onOpenPerson: (String) -> Unit,
    onClose: () -> Unit,
    position: PeopleDirectoryPosition = remember { PeopleDirectoryPosition() },
) {
    var adding by remember { mutableStateOf(false) }
    BackHandler(enabled = !adding, onBack = onClose)
    val directory = remember(repository) { repository.observeDirectory("") }
    PeopleDirectoryContent(directory, media, onOpenPerson, onClose, onAdd = { adding = true }, position = position)
    if (adding) {
        PersonEditorDialog(
            repository = repository,
            existing = null,
            currentAvatar = null,
            pendingPhoto = null,
            onClearPendingPhoto = {},
            onPickPhoto = null,
            onOpenExisting = { existingId ->
                adding = false
                onOpenPerson(existingId)
            },
            onSaved = { createdId ->
                adding = false
                onOpenPerson(createdId)
            },
            onDeleted = null,
            onDismiss = { adding = false },
        )
    }
}

@Composable
internal fun PeopleDirectoryContent(
    directory: Flow<List<PersonDirectoryRow>>,
    media: MediaRepository,
    onOpenPerson: (String) -> Unit,
    onClose: () -> Unit,
    onAdd: () -> Unit,
    position: PeopleDirectoryPosition = remember { PeopleDirectoryPosition() },
) {
    val query = position.query
    val allPeople by directory.collectAsState(initial = null)
    val filtered =
        remember(allPeople, query) {
            filterPeopleDirectory(allPeople.orEmpty(), query, JournalRules::normalizeKey)
        }
    val colors = KladdeTheme.colors

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val identityWidth =
            minOf(maxWidth, KladdeSpacing.maxContentWidth) -
                KladdeSpacing.screenGutter * 2 - 32.dp - 44.dp - 14.dp - 24.dp
        val stackIdentities = LocalDensity.current.fontScale >= 1.3f && identityWidth < 200.dp
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
            SheetHeader(
                title = stringResource(R.string.people_title),
                onClose = onClose,
                trailing = {
                    FloatingIconButton(
                        onClick = onAdd,
                        contentDescription = stringResource(R.string.people_add),
                    ) {
                        DesignGlyph(DesignIcon.Add)
                    }
                },
            )
            OutlinedTextField(
                value = query,
                onValueChange = position::updateQuery,
                placeholder = { Text(stringResource(R.string.people_search_hint)) },
                leadingIcon = { DesignGlyph(DesignIcon.Search, size = 18.dp, color = colors.secondaryText) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            TextButton(onClick = { position.updateQuery("") }) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    } else {
                        null
                    },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 6.dp),
            )
            when {
                allPeople == null -> {
                    Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                allPeople.orEmpty().isEmpty() -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            stringResource(R.string.people_empty_title),
                            Modifier.semantics { heading() },
                            style = KladdeTheme.typography.section.copy(color = colors.mainText),
                        )
                        BasicText(
                            stringResource(R.string.people_empty_body),
                            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                        )
                        KladdePrimaryButton(stringResource(R.string.people_add), onAdd)
                    }
                }

                filtered.isEmpty() -> {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            stringResource(R.string.people_no_matches),
                            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        state = position.scroll,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding =
                            PaddingValues(
                                horizontal = KladdeSpacing.screenGutter,
                                vertical = 10.dp,
                            ),
                    ) {
                        items(filtered, key = { it.person.id }) { row ->
                            PersonDirectoryRow(row, media, stackIdentities) { onOpenPerson(row.person.id) }
                            KladdeHairline()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonDirectoryRow(
    row: PersonDirectoryRow,
    media: MediaRepository,
    stacked: Boolean,
    onClick: () -> Unit,
) {
    val person = row.person
    val colors = KladdeTheme.colors
    val avatar by ownerAvatar(media, person.avatarId)
    val (bg, fg) = remember(person.id) { personAvatarColors(person.id) }
    val source = remember { MutableInteractionSource() }
    val countLabel = pluralStringResource(R.plurals.people_entry_count, row.entryCount, row.entryCount)
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .pressScale(source, tick = true)
                .clip(shape)
                .clickable(interactionSource = source, role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = "${person.preferredLabel()}, @${person.handle}, $countLabel"
                }.padding(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (stacked) 6.dp else 0.dp),
    ) {
        val named = !person.displayName.isNullOrBlank()
        val name: @Composable (Modifier) -> Unit = { modifier ->
            BasicText(
                person.preferredLabel(),
                modifier,
                style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
            )
        }
        val handle: @Composable () -> Unit = {
            BasicText("@${person.handle}", style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText))
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AvatarBadge(
                label = person.preferredLabel(),
                size = 44.dp,
                backgroundColor = bg,
                textColor = fg,
                portrait = avatar?.let { remember(it) { BitmapPainter(it) } },
            )
            if (stacked) {
                if (named) name(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
            } else {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    name(Modifier)
                    if (named) handle()
                }
            }
            if (row.entryCount > 0) {
                CompactCountBadge(
                    label = row.entryCount.toString(),
                    backgroundColor = colors.chipBackground,
                    contentColor = colors.mainText,
                )
            }
            DesignGlyph(DesignIcon.Chevron, size = 14.dp, color = colors.secondaryText)
        }
        if (stacked) {
            if (named) handle() else name(Modifier)
        }
    }
}
