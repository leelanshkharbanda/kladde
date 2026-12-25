package com.kladde.app.visits

import android.Manifest.permission
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.net.Uri
import android.os.BadParcelableException
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal object AndroidVisitBackgroundDelivery {
    private const val ACTION = "com.kladde.app.visits.PASSIVE_DELIVERY"
    private const val SCHEME = "kladde-visit"
    private val registrationChanges = Mutex()
    private var inProcess: PassiveVisitRegistration? = null

    /** Called only by the visible, authenticated opt-in owner; cannot bootstrap a grant. */
    @SuppressLint("MissingPermission")
    suspend fun register(
        context: Context,
        gate: SourceConsentGate,
        grant: CaptureGrant,
        presentingUnlockedVault: () -> Boolean,
        previouslyOwned: PassiveVisitRegistration?,
        rememberRegistration: (PassiveVisitRegistration) -> Boolean,
    ): PassiveVisitRegistration? =
        registrationChanges.withLock {
            val app = context.applicationContext

            fun allowed(): Boolean {
                val source = gate.status(JournalSource.VISITS)
                return grant.kind == CaptureKind.VISIT && presentingUnlockedVault() &&
                    source.enabled && source.access == SourceAccess.READY &&
                    app.passiveVisitAccess(true).status == VisitCollectionStatus.PASSIVE_ONLY
            }
            if (!allowed() || !AndroidCaptureInboxHost.isAdmitted(app, grant) || !allowed()) return null
            val manager = app.getSystemService(LocationManager::class.java) ?: return null
            val token = VisitRegistrationToken(grant.generation, grant.revision)
            val current = inProcess ?: previouslyOwned
            if (current?.token != token) current?.let { unregister(app, it) }
            val registration =
                current?.takeIf { it.token == token }
                    ?: PassiveVisitRegistration(token, SystemClock.elapsedRealtimeNanos())
            if (!rememberRegistration(registration)) return null
            val target =
                PendingIntent.getBroadcast(app, 0, callback(app, registration), PendingIntent.FLAG_MUTABLE)
                    ?: return null
            val request =
                LocationRequest
                    .Builder(LocationRequest.PASSIVE_INTERVAL)
                    .setMinUpdateIntervalMillis(2 * 60 * 1_000L)
                    .build()
            return try {
                if (!allowed() || !AndroidCaptureInboxHost.isAdmitted(app, grant) || !allowed()) {
                    target.cancel()
                    return null
                }
                manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, request, target)
                if (!allowed() || !AndroidCaptureInboxHost.isAdmitted(app, grant) || !allowed()) {
                    unregister(app, registration)
                    null
                } else {
                    registration.also { inProcess = it }
                }
            } catch (cancelled: CancellationException) {
                unregister(app, registration)
                throw cancelled
            } catch (_: SecurityException) {
                unregister(app, registration)
                null
            } catch (_: IllegalArgumentException) {
                unregister(app, registration)
                null
            }
        }

    fun isRegistered(
        context: Context,
        registration: PassiveVisitRegistration,
    ): Boolean {
        val app = context.applicationContext
        return PendingIntent.getBroadcast(
            app,
            0,
            callback(app, registration),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
        ) != null
    }

    fun unregister(
        context: Context,
        registration: PassiveVisitRegistration,
    ) {
        val app = context.applicationContext
        val target =
            PendingIntent.getBroadcast(
                app,
                0,
                callback(app, registration),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
            ) ?: return
        try {
            app.getSystemService(LocationManager::class.java)?.removeUpdates(target)
        } catch (_: SecurityException) {
            // Cancellation below also retires the exact Android callback.
        } finally {
            target.cancel()
        }
    }

    fun parse(
        context: Context,
        intent: Intent,
    ): PassiveVisitRegistration? {
        if (intent.action != ACTION || intent.component?.packageName != context.packageName ||
            intent.component?.className != PassiveVisitBroadcast::class.java.name
        ) {
            return null
        }
        val uri = intent.data ?: return null
        val parts = uri.pathSegments
        if (uri.scheme != SCHEME || uri.authority != context.packageName || parts.size != 3 ||
            uri.query != null || uri.fragment != null || parts[0].length != 36
        ) {
            return null
        }
        val generation =
            try {
                UUID.fromString(parts[0]).toString()
            } catch (_: IllegalArgumentException) {
                return null
            }
        val revision = parts[1].toLongOrNull()?.takeIf { it >= 0 && it.toString() == parts[1] } ?: return null
        val after = parts[2].toLongOrNull()?.takeIf { it > 0 && it.toString() == parts[2] } ?: return null
        if (generation != parts[0]) return null
        return PassiveVisitRegistration(VisitRegistrationToken(generation, revision), after)
    }

    private fun callback(
        context: Context,
        registration: PassiveVisitRegistration,
    ): Intent =
        Intent(context, PassiveVisitBroadcast::class.java)
            .setAction(ACTION)
            .setData(
                Uri
                    .Builder()
                    .scheme(SCHEME)
                    .authority(context.packageName)
                    .appendPath(registration.token.generation)
                    .appendPath(registration.token.admissionRevision.toString())
                    .appendPath(registration.afterNanos.toString())
                    .build(),
            )
}

internal class PassiveVisitBroadcast : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val app = context.applicationContext
        val registration = AndroidVisitBackgroundDelivery.parse(app, intent) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result =
                    withTimeoutOrNull(3_000L) {
                        if (!app.passiveVisitAccess(true).deviceUnlockedSinceBoot) return@withTimeoutOrNull null
                        val owned = PrivateVisitRegistration(app.noBackupFilesDir, registration.token.generation)
                        if (!owned.isCurrent(registration)) return@withTimeoutOrNull PassiveDeliveryResult.STOP_PROVIDER
                        acceptPassiveVisitDelivery(
                            registration = registration,
                            access = { app.passiveVisitAccess(owned.isCurrent(registration)) },
                            exactGrantAdmitted = { AndroidCaptureInboxHost.isAdmitted(app, it) },
                            readPlatformFix = {
                                intent
                                    .getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java)
                                    ?.passiveObservation()
                            },
                            elapsedRealtimeNanos = SystemClock::elapsedRealtimeNanos,
                            now = Instant::now,
                            enqueue = { grant, id, body ->
                                if (owned.isCurrent(registration)) {
                                    AndroidCaptureInboxHost.enqueue(app, grant, id, body)
                                } else {
                                    CaptureAdmission.Inactive
                                }
                            },
                        )
                    }
                if (result == null || result == PassiveDeliveryResult.STOP_PROVIDER) {
                    AndroidVisitBackgroundDelivery.unregister(app, registration)
                }
            } catch (_: BadParcelableException) {
                // Android supplied no usable candidate.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AndroidVisitBackgroundDelivery.unregister(app, registration)
            } finally {
                pending.finish()
            }
        }
    }
}

internal fun Location.passiveObservation(): PassiveObservation? {
    if (!hasAccuracy() || isMock || time <= 0 || elapsedRealtimeNanos <= 0) return null
    val fix = VisitFix.coarse(latitude, longitude, accuracy) ?: return null
    return PassiveObservation(elapsedRealtimeNanos, Instant.ofEpochMilli(time), ZoneId.systemDefault(), fix)
}

internal fun Context.passiveVisitAccess(optedIn: Boolean) =
    VisitCollectionAccess(
        optedIn = optedIn,
        deviceUnlockedSinceBoot = getSystemService(UserManager::class.java)?.isUserUnlocked == true,
        hasCoarseForeground = checkSelfPermission(permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        hasBackground = checkSelfPermission(permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED,
        passiveAvailable =
            getSystemService(LocationManager::class.java)
                ?.let { it.isLocationEnabled && it.hasProvider(LocationManager.PASSIVE_PROVIDER) } == true,
        batteryRestricted =
            getSystemService(PowerManager::class.java)?.isPowerSaveMode == true ||
                getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true,
    )
