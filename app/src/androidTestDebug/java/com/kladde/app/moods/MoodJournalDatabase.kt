package com.kladde.app.moods

import android.content.Context
import androidx.room.Room
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.media.MediaRepository
import com.kladde.app.vault.VaultSession
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.UUID

internal class MoodJournalDatabase(
    private val context: Context,
) : Closeable {
    private val generation = UUID.randomUUID().toString()
    private val name = "moods-$generation.db"
    private var session: VaultSession? = null
    private var database: KladdeDatabase? = null

    suspend fun reopen(): KladdeDatabase {
        closeHandles()
        val opened = Room.databaseBuilder(context, KladdeDatabase::class.java, name).build()
        val fixtureKey = ByteArray(32).also(SecureRandom()::nextBytes)
        val fixtureSession = VaultSession(generation, fixtureKey)
        fixtureKey.fill(0)
        try {
            opened.media = MediaRepository.openForSession(context, opened, fixtureSession)
        } catch (failure: Exception) {
            fixtureSession.close()
            opened.close()
            close()
            throw failure
        }
        session = fixtureSession
        database = opened
        return opened
    }

    private fun closeHandles() {
        session?.close()
        database?.close()
        session = null
        database = null
    }

    override fun close() {
        closeHandles()
        context.deleteDatabase(name)
        File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
    }
}
