package com.kladde.app.audio

import android.content.Context
import com.kladde.app.entries.DraftId
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable

internal sealed interface VoiceCaptureState {
    data object Idle : VoiceCaptureState

    data object Starting : VoiceCaptureState

    data class Recording(
        val elapsedMs: Long,
    ) : VoiceCaptureState

    data class Review(
        val durationMs: Long,
        val interrupted: Boolean,
        val saveFailed: Boolean = false,
    ) : VoiceCaptureState

    data object Saving : VoiceCaptureState

    data object Failed : VoiceCaptureState

    val hasUnkeptOutcome: Boolean
        get() = this is Review || this == Failed
}

internal data class VoiceCaptureView(
    val draft: DraftId? = null,
    val state: VoiceCaptureState = VoiceCaptureState.Idle,
) {
    fun forDraft(id: DraftId?): VoiceCaptureState = if (draft == id) state else VoiceCaptureState.Idle
}

internal interface VoiceRecording {
    enum class Read { ACTIVE, IDLE, ENDED, ERROR, FULL }

    fun read(): Read

    fun durationMs(): Long

    fun finish(keep: Boolean): VoiceTake?
}

internal class VoiceCapture(
    app: Context,
    private val vault: VaultSession,
    val notes: VaultVoiceNotes,
    private val openRecording: (() -> Unit, (VoiceRecording, () -> Unit) -> Boolean) -> VoiceRecording =
        { onSilenced, activate -> AndroidVoiceRecorder.start(app, onSilenced, activate) },
) : Closeable {
    private val monitor = Any()
    private val view = MutableStateFlow(VoiceCaptureView())
    val state = view.asStateFlow()
    private var status: VoiceCaptureState
        get() = view.value.state
        set(value) {
            view.value = if (value == VoiceCaptureState.Idle) VoiceCaptureView() else view.value.copy(state = value)
        }
    private var recorder: VoiceRecording? = null
    private var take: VoiceTake? = null
    private var pending = 0L

    fun start(draft: DraftId) {
        val ticket =
            synchronized(monitor) {
                if (!vault.isOpen || status == VoiceCaptureState.Saving) return
                if (view.value.draft != null && view.value.draft != draft) clear()
                if (status != VoiceCaptureState.Idle && status != VoiceCaptureState.Failed) return
                view.value = VoiceCaptureView(draft, VoiceCaptureState.Starting)
                ++pending
            }
        vault.scope.launch {
            val active =
                try {
                    openRecording({ finish(ticket, keep = true, interrupted = true) }) { candidate, activate ->
                        synchronized(monitor) {
                            if (!vault.isOpen || pending != ticket || status != VoiceCaptureState.Starting) {
                                false
                            } else {
                                activate()
                                recorder = candidate
                                status = VoiceCaptureState.Recording(0)
                                true
                            }
                        }
                    }
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    fail(ticket)
                    if (error !is Exception && error !is OutOfMemoryError) throw error
                    return@launch
                }
            try {
                while (currentCoroutineContext().isActive) {
                    when (active.read()) {
                        VoiceRecording.Read.ERROR -> {
                            finish(ticket, keep = true, interrupted = true)
                            break
                        }

                        VoiceRecording.Read.FULL -> {
                            finish(ticket, keep = true, interrupted = false)
                            break
                        }

                        VoiceRecording.Read.ENDED -> {
                            break
                        }

                        VoiceRecording.Read.IDLE -> {
                            delay(16)
                        }

                        VoiceRecording.Read.ACTIVE -> {
                            val duration = active.durationMs()
                            synchronized(monitor) {
                                if (recorder === active && duration >= ((status as? VoiceCaptureState.Recording)?.elapsedMs ?: 0) + 200) {
                                    status = VoiceCaptureState.Recording(duration)
                                }
                            }
                        }
                    }
                }
            } catch (oom: OutOfMemoryError) {
                finish(ticket, keep = true, interrupted = true)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                finish(ticket, keep = true, interrupted = true)
            } finally {
                active.finish(keep = false)
            }
        }
    }

    fun stop(draft: DraftId) =
        synchronized(monitor) {
            if (view.value.draft == draft) finish(keep = true, interrupted = false)
        }

    fun interrupt(): Boolean =
        synchronized(monitor) {
            finish(keep = true, interrupted = true)
            status.hasUnkeptOutcome
        }

    fun interrupt(draft: DraftId) =
        synchronized(monitor) {
            if (view.value.draft == draft) interrupt()
        }

    private fun finish(
        ticket: Long? = null,
        keep: Boolean,
        interrupted: Boolean,
    ): Boolean =
        synchronized(monitor) {
            if (ticket != null && pending != ticket) return@synchronized false
            if (status != VoiceCaptureState.Starting && status !is VoiceCaptureState.Recording) return@synchronized false
            pending++
            val active = recorder
            recorder = null
            val captured = active?.finish(keep)
            take = captured
            status =
                when {
                    captured != null -> VoiceCaptureState.Review(captured.durationMs, interrupted)
                    keep -> VoiceCaptureState.Failed
                    else -> VoiceCaptureState.Idle
                }
            true
        }

    fun cancel(draft: DraftId) =
        synchronized(monitor) {
            if (view.value.draft == draft) clear()
        }

    suspend fun preview(draft: DraftId): MemoryVoiceSource {
        val current =
            synchronized(monitor) {
                check(view.value.draft == draft)
                checkNotNull(take)
            }
        return notes.open(current)
    }

    suspend fun attach(draft: DraftId): Boolean {
        val selected: Pair<VoiceTake, VoiceCaptureState.Review> =
            synchronized(monitor) {
                if (view.value.draft != draft) return false
                val prior = status as? VoiceCaptureState.Review ?: return false
                val clip = take ?: return false
                status = VoiceCaptureState.Saving
                clip to prior
            }
        try {
            notes.attach(draft, selected.first)
        } catch (error: Exception) {
            synchronized(monitor) {
                if (take === selected.first) status = selected.second.copy(saveFailed = true)
            }
            if (error is CancellationException) throw error
            return false
        }
        synchronized(monitor) {
            if (take === selected.first) {
                take = null
                selected.first.close()
                status = VoiceCaptureState.Idle
            }
        }
        return true
    }

    private fun fail(ticket: Long) {
        synchronized(monitor) {
            if (pending == ticket) status = VoiceCaptureState.Failed
        }
    }

    override fun close() = synchronized(monitor) { clear() }

    private fun clear() {
        pending++
        recorder?.finish(keep = false)
        recorder = null
        take?.close()
        take = null
        status = VoiceCaptureState.Idle
    }
}
