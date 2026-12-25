package com.kladde.app.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class MediaLiveEvidenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val args = InstrumentationRegistry.getArguments()
    private val generation by lazy { UUID.fromString(checkNotNull(args.getString("fixture"))).toString() }
    private val source by lazy { File(context.cacheDir, "k05-$generation.png") }
    private val objects by lazy { File(context.noBackupFilesDir, "media/$generation") }
    private val owner = MediaOwner.Draft("synthetic-draft")
    private val marker by lazy { "K05-fixture-$generation" }
    private val image by lazy { makeImage() }

    @Test
    fun scenario() =
        runBlocking {
            assumeTrue(args.getString("fixture") != null)
            when (checkNotNull(args.getString("scenario"))) {
                "seed" -> {
                    vault(VaultOpenMode.CREATE) {
                        newDraft()
                        source.writeBytes(image)
                        val uri = Uri.fromFile(source)
                        import(checkNotNull(context.contentResolver.openInputStream(uri)))
                        check(source.delete())
                        check(runCatching { context.contentResolver.openInputStream(uri)?.close() }.isFailure)
                        status("source_deleted")
                        verifyOwned(1)
                    }
                }

                "verify" -> {
                    vault(VaultOpenMode.EXISTING) { verifyOwned(1) }
                }

                "deny" -> {
                    vault(VaultOpenMode.EXISTING) {
                        val rejected = runCatching { import("unapproved MIME fixture".byteInputStream()) }
                        check(rejected.exceptionOrNull() is UnsupportedMediaTypeException)
                        verifyOwned(1)
                    }
                }

                "stop" -> {
                    vault(VaultOpenMode.EXISTING) {
                        val step = PublishStep.valueOf(checkNotNull(args.getString("step")))
                        media.onPublishStep = {
                            if (it == step) {
                                if (step == PublishStep.COMMITTED) {
                                    val committed = checkNotNull(objects.list()).sorted()
                                    check(committed.size == 2)
                                    status("committed-files:${fingerprint(committed.joinToString("\n"))}")
                                }
                                status("await_force_stop:$step")
                                CountDownLatch(1).await()
                                error("Host did not stop the fixture process")
                            }
                        }
                        import(image.inputStream())
                        error("Publish interruption was not reached")
                    }
                }

                "recover" -> {
                    vault(VaultOpenMode.EXISTING) {
                        val step = PublishStep.valueOf(checkNotNull(args.getString("step")))
                        val expected = if (step == PublishStep.COMMITTED) 2 else 1
                        verifyOwned(expected)
                        import(image.inputStream())
                        verifyOwned(expected + 1)
                    }
                }

                "timing" -> {
                    try {
                        vault(VaultOpenMode.CREATE) {
                            newDraft()
                            val start = SystemClock.elapsedRealtimeNanos()
                            var firstProgress = 0L
                            media.onPublishStep = {
                                if (it == PublishStep.STAGING) firstProgress = SystemClock.elapsedRealtimeNanos() - start
                            }
                            import(image.inputStream())
                            val result = SystemClock.elapsedRealtimeNanos() - start
                            check(firstProgress in 1..result)
                            status("timing:${image.size}:$firstProgress:$result")
                            verifyOwned(1)
                        }
                    } finally {
                        context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                        objects.deleteRecursively()
                    }
                }

                else -> {
                    error("Unknown synthetic scenario")
                }
            }
            Unit
        }

    private suspend fun KladdeDatabase.newDraft() {
        draftDao().upsert(DraftEntity(owner.id, "new", payloadVersion = 1, payload = marker, revision = 1, updatedMs = 1))
    }

    private suspend fun KladdeDatabase.import(input: java.io.InputStream) {
        val stored = media.importImage(owner, input, 128, 128, "image/png")
        check(stored.byteCount == image.size.toLong())
    }

    private suspend fun KladdeDatabase.verifyOwned(expected: Int) {
        val links = draftDao().getDraftMedia(owner.id)
        check(links.map { it.position } == (0 until expected).toList())
        check(links.map { it.mediaId }.toSet().size == expected)
        check(draftDao().getById(owner.id)?.payload == marker)
        for (link in links) {
            val ready =
                media.openMedia(link.mediaId) as? MediaReadResult.Ready
                    ?: throw IOException("Owned synthetic attachment unavailable")
            check(ready.byteCount == image.size.toLong())
            check(ready.stream.use { it.readBytes().contentEquals(image) })
        }
        repeat(2) { check(media.reconcile() == MediaReconciliation(0, emptyList())) }
        check(objects.list()?.toSet() == links.map { it.mediaId }.toSet())
        val ids = links.map { it.mediaId }
        val first = fingerprint(ids.first())
        val ordered = fingerprint(ids.joinToString("\n"))
        val sorted = fingerprint(ids.sorted().joinToString("\n"))
        status("owned:$expected:$first:$ordered:$sorted")
    }

    private suspend fun vault(
        mode: VaultOpenMode,
        action: suspend KladdeDatabase.() -> Unit,
    ) {
        // Test-only deterministic secret allows a fresh instrumentation process to reopen this fixture.
        val key = MessageDigest.getInstance("SHA-256").digest("synthetic fixture $generation".encodeToByteArray())
        try {
            VaultSession(generation, key).use { session ->
                KladdeDatabaseFactory.openForSession(context, session, mode).action()
            }
        } finally {
            key.fill(0)
        }
    }

    private fun makeImage(): ByteArray =
        ByteArrayOutputStream().use { output ->
            val random = Random(427)
            val image =
                Bitmap.createBitmap(
                    IntArray(128 * 128) { random.nextInt() or 0xff000000.toInt() },
                    128,
                    128,
                    Bitmap.Config.ARGB_8888,
                )
            try {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                image.recycle()
            }
            output.toByteArray().withPngMarker(marker).also { check(it.size in 8193..262144) }
        }

    private fun fingerprint(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun status(value: String) =
        InstrumentationRegistry.getInstrumentation().sendStatus(
            1,
            Bundle().apply { putString("K05_EVIDENCE", value) },
        )
}
