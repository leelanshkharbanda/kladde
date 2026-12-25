package com.kladde.app.maps

import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeDayMapPreview(
    status: Flow<SourceStatus>,
    readPoints: () -> Flow<List<MapPoint>>,
): Flow<List<MapPoint>> =
    status
        .map { it.access == SourceAccess.READY }
        .distinctUntilChanged()
        .flatMapLatest { ready ->
            if (!ready) {
                flowOf(emptyList())
            } else {
                flow { emitAll(readPoints()) }.catch { failure ->
                    if (failure is CancellationException || failure !is Exception) throw failure
                    emit(emptyList())
                }
            }
        }.buffer(0)
