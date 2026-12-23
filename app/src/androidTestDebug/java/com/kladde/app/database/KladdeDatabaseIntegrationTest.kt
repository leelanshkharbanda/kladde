package com.kladde.app.database

import android.database.sqlite.SQLiteConstraintException
import androidx.room.testing.MigrationTestHelper
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultDataMissingException
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class KladdeDatabaseIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)

    @get:Rule
    val migrations =
        MigrationTestHelper(
            instrumentation,
            KladdeDatabase::class.java,
            emptyList(),
            SupportOpenHelperFactory(key),
        )

    @Test
    fun reopensUnicodeLinksAndSavedDayInStableOrderAndClosesReadersOnLock() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, db) = fixture.open(VaultOpenMode.CREATE)
                val sameTime = entry.copy(id = id(2), body = "Café")
                val reply = entry.copy(id = id(3), body = "A reply", parentId = entry.id)
                db.withTransaction {
                    seed(db)
                    db.entryDao().insert(sameTime)
                    db.entryDao().insert(reply)
                    db.searchDao().upsertDocument(sameTime.id, sameTime.body)
                }

                session.close()
                assertFalse(db.isOpen)
                assertTrue(runCatching { db.entryDao().getById(entry.id) }.exceptionOrNull() is IllegalStateException)
                assertFalse(db.isOpen)
                fixture.databaseFiles().values.forEach { bytes ->
                    assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(MARKER))
                }

                repeat(2) {
                    val (reopenedSession, reopened) = fixture.open(VaultOpenMode.EXISTING)
                    assertEquals("☕😀 @ana #tea Café $MARKER", reopened.entryDao().getById(entry.id)?.body)
                    assertEquals("2026-10-21", reopened.entryDao().getById(entry.id)?.localDay)
                    assertEquals(listOf(mention), reopened.peopleDao().getMentionsForEntry(entry.id))
                    assertEquals(entry.id, reopened.entryDao().getById(reply.id)?.parentId)
                    assertEquals(listOf(reply.id, sameTime.id, entry.id), reopened.entryDao().getFeedPage(10).map { it.id })
                    assertEquals(listOf(sameTime.id, entry.id), reopened.searchDao().matchEntryIds(match("cafe")))
                    reopenedSession.close()
                }
            }
        }

    @Test
    fun lockClosesRoomBeforeOtherResourcesAndConcurrentLockWaits() =
        runBlocking {
            Fixture().use { fixture ->
                val (initialSession, initialDb) = fixture.open(VaultOpenMode.CREATE)
                initialDb.withTransaction { seed(initialDb) }
                initialSession.close()
                val metadata = FileVaultMetadataStore(fixture.metadata)
                metadata.writeAtomic(WrappedVaultMetadata(fixture.generation, wrappedFixture, setupComplete = true))
                lateinit var db: KladdeDatabase
                val controller =
                    VaultController(
                        metadataStore = metadata,
                        keyWrapper = fixtureKeyWrapper,
                        credentialStatusProvider = { DeviceCredentialStatus.AVAILABLE },
                        openGeneration = { session, mode -> db = KladdeDatabaseFactory.openForSession(context, session, mode) },
                    )
                try {
                    repeat(4) { round ->
                        val session = (controller.unlock { AuthResult.Success } as VaultState.Open).session
                        val dao = db.entryDao()
                        val helper = db.openHelper
                        val subscribed = CompletableDeferred<Unit>()
                        session.scope.launch {
                            dao.observeById(entry.id).collect { subscribed.complete(Unit) }
                        }
                        withTimeout(5_000) { subscribed.await() }
                        val disposalStarted = CompletableDeferred<Unit>()
                        val releaseDisposal = CountDownLatch(1)
                        session.registerResource(
                            Closeable {
                                disposalStarted.complete(Unit)
                                check(releaseDisposal.await(5, TimeUnit.SECONDS))
                            },
                        )
                        assertFalse(db.inTransaction())
                        db.withTransaction {
                            assertTrue(helper.writableDatabase.inTransaction())
                            assertTrue(db.inTransaction())
                            val otherThread = CompletableDeferred<Boolean>()
                            Thread { otherThread.complete(db.inTransaction()) }.start()
                            assertFalse(withTimeout(5_000) { otherThread.await() })
                            dao.setBookmark(entry.id, time + round, time)
                        }
                        assertFalse(db.inTransaction())
                        val firstLock =
                            async(Dispatchers.IO) {
                                controller.lock()
                                controller.awaitClose()
                            }
                        try {
                            withTimeout(5_000) { disposalStarted.await() }
                            assertEquals(VaultState.Locked(fixture.generation), controller.state.value)
                            assertTrue(controller.curtainVisible.value)
                            assertFalse(firstLock.isCompleted)
                            assertFalse(db.isOpen)
                            assertFalse(db.inTransaction())
                            assertTrue(runCatching { dao.getById(entry.id) }.exceptionOrNull() is IllegalStateException)
                            assertThrows(IllegalStateException::class.java) { helper.writableDatabase }
                            assertThrows(IllegalStateException::class.java) { session.copyDbKey() }
                            val secondLockStarted = CompletableDeferred<Unit>()
                            val secondLock =
                                async(Dispatchers.IO) {
                                    secondLockStarted.complete(Unit)
                                    controller.lock()
                                    controller.awaitClose()
                                }
                            try {
                                withTimeout(5_000) { secondLockStarted.await() }
                                assertNull(
                                    withTimeoutOrNull(250) {
                                        secondLock.await()
                                        true
                                    },
                                )
                            } finally {
                                releaseDisposal.countDown()
                                secondLock.await()
                            }
                        } finally {
                            releaseDisposal.countDown()
                            firstLock.await()
                        }
                        assertTrue(runCatching { dao.getById(entry.id) }.exceptionOrNull() is IllegalStateException)
                        assertThrows(IllegalStateException::class.java) { helper.readableDatabase }
                        assertFalse(db.isOpen)
                    }
                } finally {
                    controller.lock()
                }
            }
        }

    @Test
    fun failedWriteRollsBackEntryRelationshipAndSearchAndTheNextWriteSucceeds() =
        runBlocking {
            Fixture().use { fixture ->
                val (_, db) = fixture.open(VaultOpenMode.CREATE)
                db.withTransaction { seed(db) }
                val changed = entry.copy(body = "new tokens")
                val failure =
                    runCatching {
                        db.withTransaction {
                            db.entryDao().update(changed)
                            db.peopleDao().clearMentions(entry.id)
                            db.searchDao().upsertDocument(entry.id, changed.body)
                            db.peopleDao().insertPerson(person.copy(id = id(4)))
                        }
                    }.exceptionOrNull()
                assertTrue(failure is SQLiteConstraintException)
                assertEquals(entry, db.entryDao().getById(entry.id))
                assertEquals(listOf(mention), db.peopleDao().getMentionsForEntry(entry.id))
                assertEquals(listOf(entry.id), db.searchDao().matchEntryIds(match("cafe")))
                assertEquals(emptyList<String>(), db.searchDao().matchEntryIds(match("new")))

                val orphan = changed.copy(id = id(5), parentId = id(9))
                assertTrue(runCatching { db.entryDao().insert(orphan) }.exceptionOrNull() is SQLiteConstraintException)
                assertNull(db.entryDao().getById(orphan.id))
                db.withTransaction {
                    db.entryDao().update(changed)
                    db.peopleDao().clearMentions(entry.id)
                    db.searchDao().upsertDocument(entry.id, changed.body)
                }
                assertEquals(changed, db.entryDao().getById(entry.id))
                assertEquals(emptyList<MentionEntity>(), db.peopleDao().getMentionsForEntry(entry.id))
                assertEquals(listOf(entry.id), db.searchDao().matchEntryIds(match("new")))
            }
        }

    @Test
    fun lockMidWithTransactionRollsBackAndPreservesOriginalFailure() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, db) = fixture.open(VaultOpenMode.CREATE)
                db.withTransaction { seed(db) }
                val original = IllegalStateException("sentinel transaction failure")
                val failure =
                    runCatching {
                        db.withTransaction {
                            db.entryDao().update(entry.copy(body = "rolled back on lock"))
                            db.peopleDao().clearMentions(entry.id)
                            db.searchDao().upsertDocument(entry.id, "rolled back on lock")
                            session.invalidate()
                            throw original
                        }
                    }.exceptionOrNull()
                assertTrue("Expected original exception, got: $failure", failure === original)
                session.close()
                assertFalse(db.isOpen)

                val (reopenedSession, reopened) = fixture.open(VaultOpenMode.EXISTING)
                assertEquals(entry, reopened.entryDao().getById(entry.id))
                assertEquals(listOf(mention), reopened.peopleDao().getMentionsForEntry(entry.id))
                assertEquals(listOf(entry.id), reopened.searchDao().matchEntryIds(match("cafe")))
                assertEquals(emptyList<String>(), reopened.searchDao().matchEntryIds(match("rolled")))
                reopenedSession.close()
            }
        }

    @Test
    fun lookupKeysFoldUnicodeWithoutChangingStoredSpelling() =
        runBlocking {
            val previous = Locale.getDefault()
            try {
                Locale.setDefault(Locale.forLanguageTag("tr-TR"))
                assertEquals("strasse", JournalRules.normalizeHandleKey("  @Straße  "))
                assertEquals("οσ", JournalRules.normalizeTagKey("  #Ος  "))
                assertEquals("ffi", JournalRules.normalizeHandleKey("@ＦＦＩ"))
                assertEquals("ffı", JournalRules.normalizeHandleKey("@FFı"))
                assertEquals("i\u0307", JournalRules.normalizeKey("İ"))
                assertEquals("café", JournalRules.normalizeTagKey("#CAFE\u0301"))
                assertEquals("cafe", JournalRules.normalizeTagKey("#Cafe"))
                assertThrows(IllegalArgumentException::class.java) { JournalRules.normalizeHandleKey("@   ") }

                Fixture().use { fixture ->
                    val (_, db) = fixture.open(VaultOpenMode.CREATE)
                    db.peopleDao().insertPerson(
                        person.copy(
                            handle = "Straße",
                            handleKey = JournalRules.normalizeHandleKey("@Straße"),
                            displayName = "Straße Journal",
                        ),
                    )
                    db.tagDao().insertTag(
                        TagEntity(id(4), "Ος", JournalRules.normalizeTagKey("#Ος"), createdMs = time, updatedMs = time),
                    )
                    val saved = db.peopleDao().getPersonByHandleKey(JournalRules.normalizeHandleKey("@STRASSE"))
                    assertEquals("Straße", saved?.handle)
                    assertEquals("Straße Journal", saved?.displayName)
                    assertEquals("Ος", db.tagDao().getTagByKey(JournalRules.normalizeTagKey("#ΟΣ"))?.name)
                }
            } finally {
                Locale.setDefault(previous)
            }
        }

    @Test
    fun checkedInV1SchemaCreatesAReadableEncryptedRoomFixture() =
        runBlocking {
            Fixture().use { fixture ->
                KladdeDatabaseFactory.ensureNativeLoaded()
                migrations.createDatabase(fixture.name, 1).use {
                    it.execSQL(
                        """INSERT INTO entry
                       (id, body, occurred_ms, zone_id, offset_sec, local_day, minute, revision, created_ms, updated_ms)
                       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                        arrayOf<Any>(entry.id, entry.body, time, "Asia/Kolkata", 19_800, "2026-10-21", 480, 1, time, time),
                    )
                }
                migrations.runMigrationsAndValidate(fixture.name, 1, true).close()
                val (_, db) = fixture.open(VaultOpenMode.EXISTING)
                assertEquals(entry, db.entryDao().getById(entry.id))
                assertNull(db.entryDao().getById(entry.id)?.mood)
                assertNull(db.entryDao().getById(entry.id)?.parentId)
                assertNull(db.entryDao().getById(entry.id)?.bookmarkedMs)
            }
        }

    @Test
    fun newerSchemaDoesNotOpenOrChangeOriginalFilesAndReportsUpdateRequired() =
        runBlocking {
            Fixture().use { fixture ->
                val (session, db) = fixture.open(VaultOpenMode.CREATE)
                db.withTransaction { seed(db) }
                session.close()
                SQLiteDatabase.openDatabase(fixture.file.path, key, null, SQLiteDatabase.OPEN_READWRITE, null).use {
                    it.version = KladdeDatabase.CURRENT_VERSION + 1
                }
                val before = fixture.databaseFiles()
                assertTrue(fixture.name in before)
                val metadata = File(context.cacheDir, "k04-${fixture.generation}.json")
                val metadataStore = FileVaultMetadataStore(metadata)
                metadataStore.writeAtomic(WrappedVaultMetadata(fixture.generation, wrappedFixture, setupComplete = true))
                val metadataBefore = metadata.readBytes()
                val controller =
                    VaultController(
                        metadataStore = metadataStore,
                        keyWrapper = fixtureKeyWrapper,
                        credentialStatusProvider = { DeviceCredentialStatus.AVAILABLE },
                        openGeneration = { openingSession, mode ->
                            KladdeDatabaseFactory.openForSession(context, openingSession, mode)
                        },
                    )
                try {
                    assertEquals(
                        VaultState.RecoveryRequired(RecoveryReason.DATABASE_UPDATE_REQUIRED, fixture.generation, false),
                        controller.unlock { AuthResult.Success },
                    )
                    assertTrue(controller.curtainVisible.value)
                    assertArrayEquals(metadataBefore, metadata.readBytes())
                    val after = fixture.databaseFiles()
                    assertEquals(before.keys, after.keys)
                    before.forEach { (name, bytes) -> assertArrayEquals(bytes, after.getValue(name)) }
                } finally {
                    controller.lock()
                    metadata.delete()
                    File(metadata.parentFile, "${metadata.name}.created").delete()
                }
            }
        }

    @Test
    fun missingExistingDatabaseIsNotCreated() =
        runBlocking {
            Fixture().use { fixture ->
                assertTrue(runCatching { fixture.open(VaultOpenMode.EXISTING) }.exceptionOrNull() is VaultDataMissingException)
                assertFalse(fixture.file.exists())
                val (_, db) = fixture.open(VaultOpenMode.CREATE)
                assertTrue(db.isOpen)
                assertEquals(0, db.entryDao().countAll())
            }
        }

    private suspend fun seed(db: KladdeDatabase) {
        db.entryDao().insert(entry)
        db.peopleDao().insertPerson(person)
        db.peopleDao().insertMentions(listOf(mention))
        db.searchDao().upsertDocument(entry.id, entry.body)
    }

    private inner class Fixture : Closeable {
        val generation = UUID.randomUUID().toString()
        val name = KladdeDatabase.fileNameForGeneration(generation)
        val file = context.getDatabasePath(name)
        val metadata = File(context.cacheDir, "k04-$generation.json")
        private val sessions = mutableListOf<VaultSession>()

        suspend fun open(mode: VaultOpenMode): Pair<VaultSession, KladdeDatabase> {
            val session = VaultSession(generation, key).also(sessions::add)
            return session to KladdeDatabaseFactory.openForSession(context, session, mode)
        }

        fun databaseFiles() =
            listOf("", "-wal", "-shm", "-journal")
                .map { File(file.path + it) }
                .filter(File::isFile)
                .associate { it.name to it.readBytes() }

        override fun close() {
            sessions.forEach(VaultSession::close)
            context.deleteDatabase(name)
            metadata.delete()
            File(metadata.parentFile, "${metadata.name}.created").delete()
            key.fill(0)
        }
    }

    private val wrappedFixture = WrappedSecret("fixture", "fixture")
    private val fixtureKeyWrapper =
        object : KeyWrapper {
            override fun ensureKey(alias: String) = error("The fixture has an existing vault")

            override fun hasKey(alias: String) = true

            override fun wrap(
                alias: String,
                plaintext: ByteArray,
            ) = error("The fixture has an existing vault")

            override fun unwrap(
                alias: String,
                wrapped: WrappedSecret,
            ) = key.copyOf()
        }
    private val time = Instant.parse("2026-10-21T02:30:00Z").toEpochMilli()
    private val entry =
        EntryEntity(
            id = id(1),
            body = "☕😀 @ana #tea Café $MARKER",
            occurredMs = time,
            zoneId = "Asia/Kolkata",
            offsetSec = 19_800,
            localDay = "2026-10-21",
            minute = 480,
            createdMs = time,
            updatedMs = time,
        )
    private val person = PersonEntity(id(8), "ana", "ana", "Ana", createdMs = time, updatedMs = time)
    private val mention = MentionEntity(entry.id, 4, 8, person.id)

    private fun match(query: String) = checkNotNull(JournalRules.buildSafeFtsQuery(query))

    private fun id(suffix: Int) = "10000000-0000-4000-8000-${suffix.toString().padStart(12, '0')}"

    private companion object {
        const val MARKER = "K04PrivateSyntheticMarker"
    }
}
