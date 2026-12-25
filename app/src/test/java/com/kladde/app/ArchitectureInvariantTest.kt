package com.kladde.app

import com.kladde.app.database.KladdeDatabase
import com.kladde.app.navigation.KladdeRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Executable enforcement of architecture, privacy, data-schema, and build invariants
 * previously maintained only as unstructured prose in AGENTS.md and docs/.
 */
class ArchitectureInvariantTest {
    private val projectRoot: File
        get() = File(System.getProperty("kladde.projectRoot") ?: "..").canonicalFile

    private val mainJavaRoot: File
        get() = File(projectRoot, "app/src/main/java/com/kladde/app")

    private val testJavaRoot: File
        get() = File(projectRoot, "app/src/test/java/com/kladde/app")

    private fun mainKotlinFiles(): List<File> = mainJavaRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun testKotlinFiles(): List<File> = testJavaRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun childElements(parent: Element): List<Element> =
        (0 until parent.childNodes.length)
            .map { parent.childNodes.item(it) }
            .filterIsInstance<Element>()

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun mainSourceNeverLogsToAndroidLogStdoutStderrOrPrintStackTrace() {
        val pattern = Regex("""\bLog\.(v|d|i|w|e|wtf)\s*\(|\bprintln\s*\(|\bSystem\.(out|err)\b|\.printStackTrace\s*\(""")
        val violations =
            mainKotlinFiles()
                .mapNotNull { file ->
                    val hits =
                        file.readLines().mapIndexedNotNull { idx, line ->
                            if (pattern.containsMatchIn(line)) "${file.relativeTo(projectRoot)}:${idx + 1}" else null
                        }
                    hits.takeIf { it.isNotEmpty() }
                }.flatten()
        assertTrue(
            "Production code must not log via android.util.Log, println, System.out/err, or printStackTrace: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun networkClientsAreRestrictedToConsentGatedOptInPackagesWithoutCleartextOrWebView() {
        val allowedPackages = setOf("cloudspeech", "links", "maps", "weather")
        val networkPattern = Regex("""\b(okhttp3|OkHttpClient|HttpURLConnection|openConnection|KladdeHttpClient|KladdeHttpTransport)\b""")
        val cleartextOrWebViewPattern = Regex("""http://|\bWebView\b|\bCookieManager\b""")
        val files = mainKotlinFiles()

        val appGradle = File(projectRoot, "app/build.gradle.kts").readText()
        assertFalse(
            "app/build.gradle.kts must not depend on libs.okhttp directly; confine OkHttp to :core-network",
            appGradle.contains("libs.okhttp"),
        )

        val unauthorizedNetwork =
            files
                .filter { file ->
                    val topPackage = file.relativeTo(mainJavaRoot).path.substringBefore(File.separatorChar)
                    topPackage !in allowedPackages && networkPattern.containsMatchIn(file.readText())
                }.map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Network usage is restricted to opt-in packages $allowedPackages; found in: $unauthorizedNetwork",
            unauthorizedNetwork.isEmpty(),
        )

        val cleartextOrWebView =
            files
                .filter { cleartextOrWebViewPattern.containsMatchIn(it.readText()) }
                .map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Cleartext http:// URLs, WebView, and CookieManager are forbidden in production code: $cleartextOrWebView",
            cleartextOrWebView.isEmpty(),
        )

        for (pkg in allowedPackages) {
            val pkgFiles =
                files.filter {
                    it.relativeTo(mainJavaRoot).path.substringBefore(File.separatorChar) == pkg
                }
            assertTrue(
                "Opt-in network package '$pkg' must gate outbound requests through SourceConsentGate",
                pkgFiles.any { it.readText().contains("SourceConsentGate") },
            )
        }
    }

    @Test
    fun externalDeviceSourcesGateThroughConsentAndNeverReadContacts() {
        val sourcePackages = setOf("gallery", "events", "health", "visits")
        val files = mainKotlinFiles()
        for (pkg in sourcePackages) {
            val pkgFiles =
                files.filter {
                    it.relativeTo(mainJavaRoot).path.substringBefore(File.separatorChar) == pkg
                }
            assertTrue(
                "External device-source package '$pkg' must gate reads through SourceConsentGate",
                pkgFiles.any { it.readText().contains("SourceConsentGate") },
            )
        }

        val contactsPattern = Regex("""\b(ContactsContract|READ_CONTACTS)\b""")
        val contactsViolations =
            files
                .filter { contactsPattern.containsMatchIn(it.readText()) }
                .map { it.relativeTo(projectRoot).path }
        assertTrue(
            "People are private journal profiles; ContactsContract/READ_CONTACTS are forbidden: $contactsViolations",
            contactsViolations.isEmpty(),
        )
    }

    @Test
    fun mutablePendingIntentsAreRestrictedAndInlineRepliesRequireDeviceAuth() {
        val allowedMutableFiles =
            setOf(
                "reminders/ReminderScheduler.kt",
                "visits/AndroidVisitBackgroundDelivery.kt",
            )
        val mutableViolations =
            mainKotlinFiles()
                .filter { file ->
                    val rel = file.relativeTo(mainJavaRoot).path.replace(File.separatorChar, '/')
                    rel !in allowedMutableFiles && file.readText().contains("FLAG_MUTABLE")
                }.map { it.relativeTo(projectRoot).path }
        assertTrue(
            "PendingIntent.FLAG_MUTABLE is restricted to $allowedMutableFiles; found in: $mutableViolations",
            mutableViolations.isEmpty(),
        )

        val reminderScheduler = File(mainJavaRoot, "reminders/ReminderScheduler.kt").readText()
        assertTrue(
            "Inline reminder reply actions must call setAuthenticationRequired(true)",
            reminderScheduler.contains("setAuthenticationRequired(true)"),
        )
    }

    @Test
    fun clipboardWritesMarkDataSensitive() {
        val clipboardFiles = mainKotlinFiles().filter { it.readText().contains("setPrimaryClip") }
        assertTrue("Expected at least one clipboard writer", clipboardFiles.isNotEmpty())
        val violations =
            clipboardFiles
                .filterNot { it.readText().contains("EXTRA_IS_SENSITIVE") }
                .map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Every ClipboardManager.setPrimaryClip call must mark ClipDescription.EXTRA_IS_SENSITIVE: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun unencryptedSharedPreferencesStayRestrictedToReminderScheduleMetadata() {
        val allowed = setOf("reminders/ReminderStore.kt")
        val violations =
            mainKotlinFiles()
                .filter { file ->
                    val rel = file.relativeTo(mainJavaRoot).path.replace(File.separatorChar, '/')
                    rel !in allowed && file.readText().contains("getSharedPreferences")
                }.map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Unencrypted SharedPreferences are restricted to $allowed; store private preferences in encrypted Room: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun fakesAndStubsStayOutOfProductionSource() {
        val violations =
            mainKotlinFiles()
                .filter { file ->
                    val name = file.nameWithoutExtension
                    name.startsWith("Fake") || name.endsWith("Fake") || name.startsWith("Stub") || name.endsWith("Stub")
                }.map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Fakes and stubs belong in test/debug sources, not app/src/main: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun concurrencyUsesCoroutinesInsteadOfThreadLocalOrCountDownLatch() {
        val pattern = Regex("""\b(ThreadLocal|CountDownLatch)\b""")
        val violations =
            mainKotlinFiles()
                .filter { pattern.containsMatchIn(it.readText()) }
                .map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Use standard coroutine cancellation instead of ThreadLocal/CountDownLatch: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun networkBroadCatchesPropagateCancellationException() {
        val networkPackages = setOf("cloudspeech", "links", "maps", "weather")
        val broadCatch = Regex("""catch\s*\([^)]*:\s*(Exception|Throwable)\s*\)""")
        val cancellationCatch = Regex("""catch\s*\([^)]*:\s*CancellationException\s*\)""")
        val violations = mutableListOf<String>()

        for (file in mainKotlinFiles()) {
            val topPackage = file.relativeTo(mainJavaRoot).path.substringBefore(File.separatorChar)
            if (topPackage !in networkPackages) continue
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                if (broadCatch.containsMatchIn(line)) {
                    val window = lines.subList(maxOf(0, idx - 4), idx).joinToString("\n")
                    if (!cancellationCatch.containsMatchIn(window)) {
                        violations += "${file.relativeTo(projectRoot)}:${idx + 1}"
                    }
                }
            }
        }
        assertTrue(
            "Broad catch(Exception/Throwable) in opt-in network packages must rethrow CancellationException first: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun destructiveRoomMigrationFallbackIsDisabled() {
        val violations =
            mainKotlinFiles()
                .filter { it.readText().contains("fallbackToDestructiveMigration") }
                .map { it.relativeTo(projectRoot).path }
        assertTrue(
            "Room destructive migration fallback must remain disabled: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun roomSchemaSnapshotsCoverAllVersionsTablesIndexesAndFts() {
        val schemaDir = File(projectRoot, "app/schemas/com.kladde.app.database.KladdeDatabase")
        for (v in 1..KladdeDatabase.CURRENT_VERSION) {
            assertTrue("Missing Room schema snapshot $v.json", File(schemaDir, "$v.json").isFile)
        }
        val latest =
            Json
                .parseToJsonElement(
                    File(schemaDir, "${KladdeDatabase.CURRENT_VERSION}.json").readText(),
                ).jsonObject["database"]!!
                .jsonObject

        assertEquals(KladdeDatabase.CURRENT_VERSION, latest["version"]!!.jsonPrimitive.content.toInt())

        val entities = latest["entities"]!!.jsonArray.map { it.jsonObject }
        val tableNames = entities.map { it["tableName"]!!.jsonPrimitive.content }.toSet()
        val requiredTables =
            setOf(
                "entry",
                "entry_place",
                "draft",
                "draft_media",
                "capture_receipt",
                "profile",
                "person",
                "mention",
                "note_category",
                "person_note",
                "tag",
                "entry_tag",
                "tag_span",
                "media",
                "entry_media",
                "transcript",
                "visit",
                "reminder",
                "search_map",
                "entry_fts",
                "vault_preference",
            )
        assertTrue(
            "Missing core journal tables: ${requiredTables - tableNames}",
            tableNames.containsAll(requiredTables),
        )

        val unindexedFks = mutableListOf<String>()
        var ftsVerified = false

        for (entity in entities) {
            val table = entity["tableName"]!!.jsonPrimitive.content
            val pk = entity["primaryKey"]!!.jsonObject["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
            val indexPrefixes =
                entity["indices"]?.jsonArray.orEmpty().map { idx ->
                    idx.jsonObject["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
                } + listOf(pk)

            for (fk in entity["foreignKeys"]?.jsonArray.orEmpty()) {
                val cols = fk.jsonObject["columns"]!!.jsonArray.map { it.jsonPrimitive.content }
                val covered = indexPrefixes.any { prefix -> prefix.size >= cols.size && prefix.take(cols.size) == cols }
                if (!covered) {
                    unindexedFks += "$table(${cols.joinToString(",")})"
                }
            }

            if (table == "entry") {
                val expectedEntryIndices =
                    setOf(
                        listOf("local_day", "occurred_ms", "id"),
                        listOf("parent_id", "occurred_ms", "id"),
                        listOf("bookmarked_ms", "id"),
                        listOf("mood", "local_day", "id"),
                    )
                assertTrue(
                    "entry table missing required feed/filter indexes: ${expectedEntryIndices - indexPrefixes.toSet()}",
                    indexPrefixes.toSet().containsAll(expectedEntryIndices),
                )
            }

            if (table == "entry_fts") {
                assertEquals("FTS4", entity["ftsVersion"]?.jsonPrimitive?.content)
                assertEquals(
                    "unicode61",
                    entity["ftsOptions"]
                        ?.jsonObject
                        ?.get("tokenizer")
                        ?.jsonPrimitive
                        ?.content,
                )
                ftsVerified = true
            }
        }

        assertTrue("Foreign keys without a covering child-side index: $unindexedFks", unindexedFks.isEmpty())
        assertTrue("entry_fts FTS4 unicode61 definition missing from schema", ftsVerified)
    }

    @Test
    fun manifestPermissionsExportedComponentsAndHardeningMatchPrivacyContract() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val manifest = parseXml(File(projectRoot, "app/src/main/AndroidManifest.xml"))

        val allowedPermissions =
            setOf(
                "android.permission.RECORD_AUDIO",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
                "android.permission.READ_CALENDAR",
                "android.permission.health.READ_STEPS",
                "android.permission.health.READ_SLEEP",
                "android.permission.health.READ_EXERCISE",
                "android.permission.health.READ_HEALTH_DATA_HISTORY",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_BACKGROUND_LOCATION",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.INTERNET",
            )
        val declaredPermissions =
            childElements(manifest)
                .filter { it.tagName == "uses-permission" }
                .map { it.getAttributeNS(androidNs, "name") }
                .toSet()

        assertEquals(
            "Manifest permissions changed; review against privacy contract before updating allowlist",
            allowedPermissions,
            declaredPermissions,
        )

        val app = childElements(manifest).single { it.tagName == "application" }
        assertEquals("false", app.getAttributeNS(androidNs, "usesCleartextTraffic"))
        assertEquals("false", app.getAttributeNS(androidNs, "allowBackup"))
        assertEquals("@xml/data_extraction_rules", app.getAttributeNS(androidNs, "dataExtractionRules"))
        assertEquals("@xml/backup_rules", app.getAttributeNS(androidNs, "fullBackupContent"))
        assertEquals("", app.getAttributeNS(androidNs, "backupAgent"))

        val receivers = childElements(app).filter { it.tagName == "receiver" }
        assertTrue("Expected declared broadcast receivers", receivers.isNotEmpty())
        for (receiver in receivers) {
            val name = receiver.getAttributeNS(androidNs, "name")
            assertEquals("Receiver $name must not be exported", "false", receiver.getAttributeNS(androidNs, "exported"))
            assertFalse(
                "Receiver $name must not be directBootAware",
                receiver.getAttributeNS(androidNs, "directBootAware") == "true",
            )
        }

        val providers = childElements(app).filter { it.tagName == "provider" }
        assertTrue("Expected declared content providers", providers.isNotEmpty())
        for (provider in providers) {
            val name = provider.getAttributeNS(androidNs, "name")
            assertEquals("Provider $name must not be exported", "false", provider.getAttributeNS(androidNs, "exported"))
            assertEquals("Provider $name must use scoped URI grants", "true", provider.getAttributeNS(androidNs, "grantUriPermissions"))
        }

        val expectedExported =
            mapOf(
                ".MainActivity" to "",
                ".widget.NewEntryTile" to "android.permission.BIND_QUICK_SETTINGS_TILE",
                ".consent.ViewHealthPermissionUsage" to "android.permission.START_VIEW_PERMISSION_USAGE",
            )
        val actualExported =
            childElements(app)
                .filter { it.tagName in setOf("activity", "activity-alias", "service", "receiver", "provider") }
                .filter { it.getAttributeNS(androidNs, "exported") == "true" }
                .associate { it.getAttributeNS(androidNs, "name") to it.getAttributeNS(androidNs, "permission") }
        assertEquals(
            "Exported manifest components changed; review privacy surface before updating allowlist",
            expectedExported,
            actualExported,
        )
    }

    @Test
    fun backupAndExtractionRulesExcludeAllNineStorageRoots() {
        val expectedDomains =
            setOf(
                "root",
                "file",
                "database",
                "sharedpref",
                "external",
                "device_root",
                "device_file",
                "device_database",
                "device_sharedpref",
            )

        fun assertAllExcluded(
            parent: Element,
            label: String,
        ) {
            val rules = childElements(parent)
            assertEquals("$label must declare exactly 9 exclude rules", expectedDomains.size, rules.size)
            assertTrue("$label must only contain <exclude> tags", rules.all { it.tagName == "exclude" })
            assertTrue("$label must exclude path='.'", rules.all { it.getAttribute("path") == "." })
            assertEquals(expectedDomains, rules.map { it.getAttribute("domain") }.toSet())
        }

        val legacy = parseXml(File(projectRoot, "app/src/main/res/xml/backup_rules.xml"))
        assertEquals("full-backup-content", legacy.tagName)
        assertAllExcluded(legacy, "backup_rules.xml")

        val modern = parseXml(File(projectRoot, "app/src/main/res/xml/data_extraction_rules.xml"))
        assertEquals("data-extraction-rules", modern.tagName)
        val sections = childElements(modern)
        assertEquals(listOf("cloud-backup", "device-transfer"), sections.map { it.tagName }.sorted())
        sections.forEach { assertAllExcluded(it, "data_extraction_rules.xml/${it.tagName}") }
    }

    @Test
    fun mainActivityAndThemeEnforceWindowAndKeyboardPrivacy() {
        val mainActivity = File(mainJavaRoot, "MainActivity.kt").readText()
        assertTrue("MainActivity must call setRecentsScreenshotEnabled(false)", mainActivity.contains("setRecentsScreenshotEnabled(false)"))
        assertTrue("MainActivity must apply FLAG_SECURE", mainActivity.contains("FLAG_SECURE"))

        val theme = File(mainJavaRoot, "design/KladdeTheme.kt").readText()
        assertTrue(
            "KladdeTheme must set IME_FLAG_NO_PERSONALIZED_LEARNING on text input",
            theme.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"),
        )
    }

    @Test
    fun routesCarryOnlyOpaqueIdentifiersNeverPrivateContent() {
        val allowedProperties = setOf("entryId", "mediaId", "rootId", "personId", "tagId", "localDay", "scope", "targetId")
        val routesSource = File(projectRoot, "core-domain/src/main/kotlin/com/kladde/app/navigation/KladdeRoutes.kt").readText()
        val dataClassParams = Regex("""data class\s+(\w+)\s*\(([^)]*)\)""").findAll(routesSource)
        val violations = mutableListOf<String>()
        var routeClassCount = 0
        for (match in dataClassParams) {
            routeClassCount++
            val routeName = match.groupValues[1]
            val params = Regex("""val\s+(\w+)\s*:""").findAll(match.groupValues[2]).map { it.groupValues[1] }.toList()
            for (param in params) {
                if (param !in allowedProperties) {
                    violations += "$routeName.$param"
                }
            }
        }
        assertTrue("Expected data-class routes in KladdeRoutes.kt", routeClassCount > 0)
        assertTrue(
            "KladdeRoute properties must be opaque IDs in $allowedProperties (no text/names/URIs/keys): $violations",
            violations.isEmpty(),
        )
        // Reference KladdeRoute directly so compile fails if the sealed interface moves or breaks.
        assertEquals("Home", KladdeRoute.Home::class.java.simpleName)
    }

    @Test
    fun thirdPartyReferenceMediaIsNeverPackagedInMainApp() {
        val forbiddenNames =
            setOf(
                "zeitgeist_compose.png",
                "zeitgeist_daydetail.png",
                "zeitgeist_map.png",
                "zeitgeist_person_profile.png",
                "zeitgeist_profile.png",
                "zeitgeist_timeline.png",
                "01-day-overview.png",
                "02-journal.png",
                "03-people.png",
                "04-mood-calendar.png",
                "05-tags.png",
                "06-unfolded-day.png",
                "zeitgeist-unfold.mp4",
                "zeitgeist-unfolded-day.mp4",
                "Slab_Anna.jpg",
                "Slab_Feed.jpg",
                "Slab_Mood.jpg",
                "Slab_Tag.jpg",
                "Slab_Today.jpg",
                "iPad_Anna.jpg",
                "iPad_Feed.jpg",
                "iPad_Mood.jpg",
                "iPad_Tag.jpg",
                "iPad_Today.jpg",
            )
        val forbiddenHashes =
            setOf(
                "41d570f61b4e0d98e7d3a6e8608c192f4b4a626851a1e32ff7d9afdb82c75b91",
                "59282f293224827a6b3e6c96fd057e383684f52ff17d2cf50c34ec61402a5ba2",
                "5aa1e81d14224c5cd831b624b2e79077209ea9078e4c842d53f71aeafe4be3d5",
                "ba910006762cbd4d0c70d71561f6a3ee3a8a6516d9a342cf144a12abc1514782",
                "82857fbbfa25e5564b2fa5edea192fe1fef2ccb2dc766fb39bc6112b0be0185c",
                "9cc86198c83ee6aa7a927d29e8843aada8327b93f48499fb8b06c7df232f4376",
                "d7a3d78c3812e0b072297d8bf4d75239804622d02cca2104e6c62a325db9855f",
                "24e3218e412e197ce3ac96674d5c141b951eb8139dd698daea4b33372d4e0ccd",
                "b99b31edb0a4592e8fcbf23889b0f17e52d2c165a87b5a70d500b2ddc3fb12ed",
                "36a48f86c3982959c52b1443fadf526c53498c98788cae43144f836324356051",
                "29659c8fd3355970481cb46a97c9da59163d41949e5cf70b80faa0c7d9cd7354",
                "7b9dbab21277b4452b019ff2bd4ca2cface65d8f04369d3474d75972d3727895",
                "93a2bb4ed1b54f7bdd8150d367f3dde3f1d493b4abbe1654a48f5e7ec2a2c638",
                "e13597bbeb8ef6ff91d9c7e82e9474b61199a63a4bcae33084228659ec3d5e1f",
                "2eaf1aa9ea8b3f62b6965aab88eafc8adb0c0e7863a92cb9b3f71a71eb7a4c83",
                "a610b49f113d170e61b43b85d5f79e5c8a1e9e6ae33e0af3b48b9269a6cc465c",
                "7d3cb17bc7193c68614ecf397956f06d2b679588cf4d68ed65633c685d6fefbf",
                "1551659b4895c16196075fd242d4e51fe885cb78b5b2af73afee1e68110471fd",
                "0cfdd99cf2dc3a686ea8ead417d62fb3174b6785a1503a13d60b3ec902a96515",
                "5b59fb03cf63fd315e67c33734b0d738115ec6897faae1facd6c88579fde11c3",
                "1223fbc2c420de209a69dea12cfc8c99245da971f5599d51b4d944bc7a783e50",
                "c2550e2cddbaa5865f15b1ae41854ef2860988de744c674a2cb4a8555aee074f",
                "6294a6793eb5974df816a6c4e877a0083c115cadbd30ba2ea521382f2c3972e8",
                "a36a9a3544a27fb95a997b8600671db8721776463255b3f5cb10b0df77f4f84f",
            )
        assertFalse(
            "docs/reference/ must stay removed from the repository tree",
            File(projectRoot, "docs/reference").exists(),
        )
        val mainDir = File(projectRoot, "app/src/main")
        val violations =
            mainDir
                .walkTopDown()
                .filter { it.isFile }
                .mapNotNull { file ->
                    when {
                        file.name in forbiddenNames -> "${file.relativeTo(projectRoot)} (forbidden reference filename)"

                        file.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp", "mp4") &&
                            sha256(file) in forbiddenHashes -> "${file.relativeTo(projectRoot)} (matches reference SHA-256)"

                        else -> null
                    }
                }.toList()
        assertTrue("Third-party reference media must never enter app/src/main: $violations", violations.isEmpty())
    }

    @Test
    fun roomDaosNeverUseInsertReplaceOnCascadeParentEntities() {
        val schemaFile = File(projectRoot, "app/schemas/com.kladde.app.database.KladdeDatabase/${KladdeDatabase.CURRENT_VERSION}.json")
        val entities =
            Json
                .parseToJsonElement(schemaFile.readText())
                .jsonObject["database"]!!
                .jsonObject["entities"]!!
                .jsonArray
                .map { it.jsonObject }
        val cascadeParentTables = mutableSetOf<String>()
        for (entity in entities) {
            for (fk in entity["foreignKeys"]?.jsonArray.orEmpty()) {
                if (fk.jsonObject["onDelete"]?.jsonPrimitive?.content == "CASCADE") {
                    cascadeParentTables += fk.jsonObject["table"]!!.jsonPrimitive.content
                }
            }
        }
        val tableRegex = Regex("""tableName\s*=\s*"([^"]+)"""")
        val classRegex = Regex("""\bdata\s+class\s+(\w+)""")
        val tableToEntity = mutableMapOf<String, String>()
        for (file in mainKotlinFiles()) {
            val content = file.readText()
            var pos = content.indexOf("@Entity")
            while (pos >= 0) {
                val end = content.indexOf("data class", pos)
                if (end > pos) {
                    val header = content.substring(pos, minOf(content.length, end + 60))
                    val tbl = tableRegex.find(header)?.groupValues?.get(1)
                    val cls = classRegex.find(header)?.groupValues?.get(1)
                    if (tbl != null && cls != null) tableToEntity[tbl] = cls
                }
                pos = content.indexOf("@Entity", pos + 7)
            }
        }
        val cascadeParentClasses = cascadeParentTables.mapNotNull { tableToEntity[it] }.toSet()
        assertTrue("Expected CASCADE parent entities from Room schema", cascadeParentClasses.isNotEmpty())
        val replaceRegex = Regex("""@Insert\s*\([^)]*OnConflictStrategy\.REPLACE[^)]*\)\s*(?:suspend\s+)?fun\s+\w+\s*\(([^)]*)\)""")
        val violations = mutableListOf<String>()
        for (file in mainKotlinFiles()) {
            for (match in replaceRegex.findAll(file.readText())) {
                val params = match.groupValues[1]
                for (cls in cascadeParentClasses) {
                    if (Regex("""\b$cls\b""").containsMatchIn(params)) {
                        violations += "${file.relativeTo(projectRoot)}: @Insert(REPLACE) on CASCADE-parent $cls (use @Upsert instead)"
                    }
                }
            }
        }
        assertTrue("Destructive @Insert(REPLACE) on CASCADE parent (use @Upsert): $violations", violations.isEmpty())
    }

    @Test
    fun roomQueriesNeverStartWithLeadingWithCte() {
        val queryRegex = Regex("""@Query\s*\(\s*("{1,3})(.*?)\1\s*\)""", RegexOption.DOT_MATCHES_ALL)
        val leadingWith = Regex("""^WITH\b""", RegexOption.IGNORE_CASE)
        val violations = mutableListOf<String>()
        for (file in mainKotlinFiles()) {
            for (match in queryRegex.findAll(file.readText())) {
                val sql =
                    match.groupValues[2]
                        .trim()
                        .trimStart('|')
                        .trim()
                if (leadingWith.containsMatchIn(sql)) {
                    violations +=
                        "${file.relativeTo(
                            projectRoot,
                        )}: @Query starts with WITH CTE; wrap in outer SELECT so Android routes reads to the WAL reader pool"
                }
            }
        }
        assertTrue("Leading-WITH CTE queries are misrouted to the WAL writer pool: $violations", violations.isEmpty())
    }

    @Test
    fun readOnlyWithTransactionCountNeverExceedsRatchet() {
        val writeHints =
            Regex(
                """\b(insert|upsert|update|delete|put|clear|replace|remove|set|write|save|create|record|mark|retire|attach|detach|publish|discard|enqueue|drain|commit|execute|execSQL|rebuildAll|addReference|applyPlacement|savePlacement)\w*\s*\(""",
                RegexOption.IGNORE_CASE,
            )
        // Multi-query read snapshots still awaiting single-query / reader-connection migration in Phase 3.
        val allowedLegacyFiles =
            mapOf(
                "day/DayRepository.kt" to 1,
                "entries/EntriesRepository.kt" to 5,
                "feed/FeedRepository.kt" to 3,
                "media/MediaRepository.kt" to 1,
                "people/PeopleRepository.kt" to 1,
                "speech/LocalTranscriptions.kt" to 1,
                "tagging/TaggingRepository.kt" to 1,
                "tags/TagsRepository.kt" to 1,
            )
        val actualCounts = mutableMapOf<String, Int>()
        for (file in mainKotlinFiles()) {
            val rel = file.relativeTo(mainJavaRoot).path.replace(File.separatorChar, '/')
            val lines = file.readLines()
            for (i in lines.indices) {
                if (lines[i].contains("database.withTransaction {")) {
                    var depth = 0
                    val sb = StringBuilder()
                    for (j in i until minOf(lines.size, i + 45)) {
                        val line = lines[j]
                        sb.appendLine(line)
                        depth += line.count { it == '{' } - line.count { it == '}' }
                        if (depth <= 0 && j > i) break
                    }
                    if (!writeHints.containsMatchIn(sb.toString())) {
                        actualCounts[rel] = (actualCounts[rel] ?: 0) + 1
                    }
                }
            }
        }
        val regressions =
            actualCounts.entries.mapNotNull { (rel, count) ->
                val maxAllowed = allowedLegacyFiles[rel] ?: 0
                if (count > maxAllowed) "$rel has $count read-only database.withTransaction calls (ratchet max=$maxAllowed)" else null
            }
        assertTrue(
            "New read-only database.withTransaction calls reserve the WAL writer lock; use a single SELECT or useReaderConnection: $regressions",
            regressions.isEmpty(),
        )
    }

    @Test
    fun suspendCancellableCoroutinesGuardResumeWithIsActive() {
        val violations = mutableListOf<String>()
        for (file in mainKotlinFiles()) {
            val text = file.readText()
            if (!text.contains("suspendCancellableCoroutine")) continue
            val callsResume = text.contains("continuation.resume(") || text.contains("continuation.resumeWithException(")
            if (callsResume && !text.contains("continuation.isActive")) {
                violations += "${file.relativeTo(projectRoot)}: continuation.resume/resumeWithException without continuation.isActive guard"
            }
        }
        assertTrue(
            "Every suspendCancellableCoroutine callback must check continuation.isActive before resuming: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun chooserSheetCallersNeverNestVerticalScroll() {
        val violations = mutableListOf<String>()
        for (file in mainKotlinFiles()) {
            if (file.name == "KladdeChooserSheet.kt") continue
            val text = file.readText()
            var idx = text.indexOf("KladdeChooserSheet")
            while (idx >= 0) {
                val window = text.substring(idx, minOf(text.length, idx + 1200))
                if (window.contains(".verticalScroll(")) {
                    violations +=
                        "${file.relativeTo(
                            projectRoot,
                        )}: nested .verticalScroll() inside KladdeChooserSheet (KladdeChooserSheet already scrolls)"
                }
                idx = text.indexOf("KladdeChooserSheet", idx + 18)
            }
        }
        assertTrue("Nested .verticalScroll() inside KladdeChooserSheet crashes at runtime: $violations", violations.isEmpty())
    }

    @Test
    fun junitUnitTestsNeverInferNonUnitExpressionBody() {
        val exprFun = Regex("""fun\s+(\w+)\s*\([^)]*\)\s*=\s*(.+)""")
        val violations = mutableListOf<String>()
        for (file in testKotlinFiles()) {
            val lines = file.readLines()
            for (i in lines.indices) {
                if (lines[i].trim().startsWith("@Test") && i + 1 < lines.size) {
                    val next = lines[i + 1].trim()
                    val match = exprFun.find(next)
                    if (match != null && !next.contains(": Unit")) {
                        val rhs = match.groupValues[2].trim()
                        val allowed = rhs.startsWith("runTest") || rhs.startsWith("runBlocking")
                        if (!allowed) {
                            violations +=
                                "${file.relativeTo(projectRoot)}:${i + 2}: @Test fun ${match.groupValues[1]}() uses '=' without ': Unit'"
                        }
                    }
                }
            }
        }
        assertTrue(
            "JUnit 4 @Test methods with '=' bodies must declare ': Unit' (or return runTest/runBlocking) to prevent InvalidTestClassError: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun packageTwoCycleCountNeverExceedsRatchet() {
        val importRegex = Regex("""^import\s+com\.kladde\.app\.([\w.]+)""", RegexOption.MULTILINE)
        val pkgAdj = mutableMapOf<String, MutableSet<String>>()
        val allPkgs = mutableSetOf<String>()
        for (file in mainKotlinFiles()) {
            val rel = file.relativeTo(mainJavaRoot).path.replace(File.separatorChar, '/')
            val srcPkg = if ('/' in rel) rel.substringBefore('/') else "<root>"
            allPkgs += srcPkg
            for (match in importRegex.findAll(file.readText())) {
                val dstPkg = match.groupValues[1].substringBefore('.')
                if (dstPkg != srcPkg) {
                    pkgAdj.getOrPut(srcPkg) { mutableSetOf() } += dstPkg
                }
            }
        }
        val sortedPkgs = allPkgs.sorted()
        val cycles = mutableSetOf<String>()
        for (i in sortedPkgs.indices) {
            for (j in i + 1 until sortedPkgs.size) {
                val a = sortedPkgs[i]
                val b = sortedPkgs[j]
                if (b in pkgAdj[a].orEmpty() && a in pkgAdj[b].orEmpty()) {
                    cycles += "$a <-> $b"
                }
            }
        }
        val ratchetMax = 17
        assertTrue(
            "Top-level package 2-cycle count (${cycles.size}) exceeded ratchet ($ratchetMax). Break cycles before adding cross-package imports: $cycles",
            cycles.size <= ratchetMax,
        )
    }

    @Test
    fun mainActivitySizeNeverExceedsRatchet() {
        val lines = File(mainJavaRoot, "MainActivity.kt").readLines().size
        val ratchetMax = 1400
        assertTrue(
            "MainActivity.kt ($lines lines) exceeded ratchet ($ratchetMax); put screen route wiring in *RouteHosts.kt",
            lines <= ratchetMax,
        )
    }

    @Test
    fun dependenciesAndBuildContractForbidTrackingAnalyticsAndWrongSdk() {
        val catalog = File(projectRoot, "gradle/libs.versions.toml").readText().lowercase()
        val forbiddenTokens =
            listOf(
                "firebase",
                "crashlytics",
                "analytics",
                "billing",
                "ads",
                "sentry",
                "mixpanel",
                "amplitude",
                "coil",
                "glide",
                "uniffi",
            )
        val found = forbiddenTokens.filter { Regex("""\b$it\b""").containsMatchIn(catalog) }
        assertTrue("Forbidden dependencies in libs.versions.toml: $found", found.isEmpty())

        val gradle = File(projectRoot, "app/build.gradle.kts").readText()
        assertTrue("compileSdk must stay pinned to 37", gradle.contains("compileSdk = 37"))
        assertTrue("minSdk must stay pinned to 37", gradle.contains("minSdk = 37"))
        assertTrue("targetSdk must stay pinned to 37", gradle.contains("targetSdk = 37"))
        assertTrue("localeFilters must include en, de, es", gradle.contains("""listOf("en", "de", "es")"""))
    }
}
