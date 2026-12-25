package com.kladde.app.settings

import android.content.Context
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceCapture
import com.kladde.app.backup.AndroidBackupCaptureBoundary
import com.kladde.app.calendar.CalendarCursor
import com.kladde.app.cloudspeech.CloudSpeechController
import com.kladde.app.cloudspeech.VaultTranscriptAttemptStore
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.detail.DetailRepository
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.events.CalendarSelections
import com.kladde.app.reminders.ReminderRepository
import com.kladde.app.reminders.ReminderScheduler
import com.kladde.app.reminders.VaultInlineReplyStore
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchUiState
import com.kladde.app.speech.VaultSpeech
import com.kladde.app.vault.VaultSession
import com.kladde.app.visits.VaultVisitStore
import com.kladde.app.visits.VisitCollectionStatus
import com.kladde.app.weather.WeatherClient
import com.kladde.app.weather.WeatherSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.Closeable
import java.time.LocalDate

internal data class OwnerSettingsState(
    val settings: JournalSettings,
    val saving: Boolean = false,
    val error: Int? = null,
)

internal class OwnerSettingsSession(
    val vault: VaultSession,
    val database: KladdeDatabase,
    val repository: SettingsRepository,
    initial: JournalSettings,
    val sourceConsent: SourceConsentGate,
    val calendarSelections: CalendarSelections,
    context: Context,
    initialInlineRepliesEnabled: Boolean = false,
) {
    val voiceNotes =
        VaultVoiceNotes(database.media, vault).also { notes ->
            vault.registerResource(Closeable { context.mainExecutor.execute(notes::endPresentation) })
        }
    val voiceCapture = VoiceCapture(context, vault, voiceNotes).also(vault::registerResource)
    private val speechLazy: Lazy<VaultSpeech> =
        lazy {
            VaultSpeech(
                context = context,
                vault = vault,
                database = database,
                isExternalAttemptActive = { mediaId, attemptId ->
                    cloudSpeechLazy.isInitialized() && cloudSpeechLazy.value.isAttemptActive(mediaId, attemptId)
                },
            )
        }
    val speech: VaultSpeech by speechLazy
    private val cloudSpeechLazy: Lazy<CloudSpeechController> =
        lazy {
            CloudSpeechController(
                consent = sourceConsent,
                store =
                    VaultTranscriptAttemptStore(
                        database = database,
                        vault = vault,
                        isExternalAttemptActive = { mediaId ->
                            speechLazy.isInitialized() && speechLazy.value.transcriptions.hasActiveAttempt(mediaId)
                        },
                    ),
                scope = vault.scope,
                isVaultOpen = { vault.isOpen },
                isExternalAttemptActive = { mediaId ->
                    speechLazy.isInitialized() && speechLazy.value.transcriptions.hasActiveAttempt(mediaId)
                },
            ).also(vault::registerResource)
        }
    val cloudSpeech: CloudSpeechController by cloudSpeechLazy
    val weather: WeatherSession by lazy {
        WeatherSession(sourceConsent, WeatherClient()).also(vault::registerResource)
    }
    val state = MutableStateFlow(OwnerSettingsState(initial))
    val visitStatus = MutableStateFlow<VisitCollectionStatus?>(null)
    val visits by lazy { VaultVisitStore(database, vault) }
    val inlineReplies by lazy { VaultInlineReplyStore(database, vault) }
    val inlineRepliesEnabled = MutableStateFlow(initialInlineRepliesEnabled)
    private val appContext = context.applicationContext
    val reminders =
        ReminderRepository(database.daySourceDao(), onSynced = { current ->
            ReminderScheduler.syncSchedules(appContext, current)
        })
    val backupCaptures: AndroidBackupCaptureBoundary by lazy {
        AndroidBackupCaptureBoundary(
            context = appContext,
            database = database,
            vault = vault,
            visits = { if (sourceConsent.status(JournalSource.VISITS).enabled) visits else null },
            inlineReplies = { if (inlineRepliesEnabled.value) inlineReplies else null },
        )
    }
    val search by lazy { SearchUiState(vault) }
    val searchRepository by lazy { SearchRepository(database, vault) }
    val detailRepository by lazy { DetailRepository(database, vault) }
    val calendar by lazy { CalendarCursor(LocalDate.now()) }
    val calendarFilters by lazy { SearchUiState(vault) }
    val anniversaryDate = MutableStateFlow<LocalDate?>(null)
    val newComposer by lazy {
        ComposerController(
            VaultComposerDrafts(EntriesRepository(database)),
            CoroutineScope(vault.scope.coroutineContext + Dispatchers.Main.immediate),
        )
    }
}
