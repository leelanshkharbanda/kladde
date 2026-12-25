package com.kladde.app.memories

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.kladde.app.consent.JournalSource
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.LocalDate

internal class MemoriesRepository(
    private val db: KladdeDatabase,
    private val vault: VaultSession,
) {
    fun observe(anniversary: Anniversary) =
        db.invalidationTracker
            .createFlow("entry")
            .map {
                if (!vault.isOpen) throw CancellationException("Journal is locked")
                db
                    .entryDao()
                    .getOnThisDayEntries(anniversary.storedMonthDay, anniversary.currentYearStart.toString())
                    .also { if (!vault.isOpen) throw CancellationException("Journal is locked") }
            }.distinctUntilChanged()
}

internal class AnniversaryPhotos(
    val revision: Long,
    loading: Boolean,
) {
    var days by mutableStateOf<Map<LocalDate, AnniversaryPhotoPage>>(emptyMap())
        private set
    var isLoading by mutableStateOf(loading)
        private set

    fun clear() {
        days = emptyMap()
        isLoading = false
    }

    fun start() {
        days = emptyMap()
        isLoading = true
    }

    fun publish(page: AnniversaryPhotoPage) {
        if (page.photos.isNotEmpty()) days = days + (page.day.date to page)
    }

    fun finish() {
        isLoading = false
    }
}

@Composable
internal fun rememberAnniversaryPhotos(
    gallery: MediaStoreDayGallery,
    anniversary: Anniversary,
    isCurrent: () -> Boolean,
): AnniversaryPhotos {
    val status by gallery.observeAccess().collectAsState(initial = gallery.status())
    val current by rememberUpdatedState(isCurrent)
    val readable = status.access.allowsRead(JournalSource.PHOTOS)
    val photos = remember(gallery, anniversary, status) { AnniversaryPhotos(status.revision, readable) }
    DisposableEffect(photos) {
        val invalidation = gallery.onInvalidate(photos::clear)
        onDispose { invalidation.close() }
    }
    LaunchedEffect(photos) {
        if (!readable) return@LaunchedEffect
        val owner = DayOwnerToken()
        gallery.changesWhenReadable().collectLatest {
            photos.start()
            for ((index, date) in anniversary.priorLibraryDays().withIndex()) {
                coroutineContext.ensureActive()
                if (!current() || gallery.status().revision != photos.revision) {
                    photos.clear()
                    return@collectLatest
                }
                val request = DayRequest(date, anniversary.zone, owner, index.toLong())
                val active =
                    gallery.sampleAndPublish(request, limit = 3) { items, hasMore ->
                        if (current() && gallery.status().revision == photos.revision) {
                            photos.publish(AnniversaryPhotoPage(request, items, hasMore))
                        }
                    }
                if (!active) {
                    photos.clear()
                    return@collectLatest
                }
            }
            photos.finish()
        }
    }
    return photos
}
