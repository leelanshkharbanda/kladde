package com.kladde.app.importer

import android.content.Context
import android.content.ContextWrapper
import android.os.StatFs
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.vault.syncDirectory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

internal class DetachedRestoreContext private constructor(
    base: Context,
    private val scratch: File,
    val generation: String,
) : ContextWrapper(base.applicationContext) {
    private val databaseName = KladdeDatabase.fileNameForGeneration(generation)

    override fun getApplicationContext(): Context = this

    override fun getNoBackupFilesDir(): File = File(scratch, "vault").also { it.mkdirs() }

    override fun getDatabasePath(name: String): File {
        check(name == databaseName) { "Restore uses its own isolated database" }
        return File(File(scratch, "db").also { it.mkdirs() }, databaseName)
    }

    // The caller first closes/checkpoints the detached DB; the selected vault is never moved.
    internal fun installFilesInto(target: Context) {
        val source = getDatabasePath(databaseName)
        check(!File(source.path + "-wal").let { it.exists() && it.length() > 0L })
        moveNew(source, target.getDatabasePath(databaseName))
        val originals = File(noBackupFilesDir, "media/$generation")
        if (originals.exists()) moveNew(originals, File(target.noBackupFilesDir, "media/$generation"))
    }

    private fun moveNew(
        source: File,
        target: File,
    ) {
        check(!target.exists())
        val parent = Files.createDirectories(target.toPath().parent)
        Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
        syncDirectory(parent)
        parent.parent?.let(::syncDirectory)
        source.toPath().parent?.let(::syncDirectory)
    }

    fun discard() {
        Files.walk(scratch.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    companion object {
        private val running = mutableSetOf<String>()

        @Synchronized
        fun create(base: Context): DetachedRestoreContext {
            val parent = File(base.noBackupFilesDir, "restore-staging-v1").apply { mkdirs() }
            if (!parent.isDirectory || StatFs(parent.absolutePath).availableBytes < 32L * 1024 * 1024) {
                throw RestoreRejected(RestoreIssue.NO_STAGING_SPACE)
            }
            val dir = Files.createTempDirectory(parent.toPath(), "stage-").toFile()
            running.add(dir.absolutePath)
            return DetachedRestoreContext(base, dir, UUID.randomUUID().toString())
        }

        @Synchronized
        fun sweepAbandoned(base: Context) {
            val parent = File(base.noBackupFilesDir, "restore-staging-v1")
            for (dir in parent.listFiles().orEmpty()) {
                val path = dir.toPath()
                if (!dir.name.startsWith("stage-") || dir.absolutePath in running) continue
                Files.walk(path).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
                }
            }
        }

        @Synchronized
        fun release(storage: DetachedRestoreContext) {
            try {
                storage.discard()
            } finally {
                running.remove(storage.scratch.absolutePath)
            }
        }
    }
}
