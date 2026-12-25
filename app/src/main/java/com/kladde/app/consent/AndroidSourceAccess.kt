package com.kladde.app.consent

import android.Manifest.permission
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.health.connect.HealthConnectManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings

internal class AndroidSourceAccess(
    private val context: Context,
) {
    fun check(source: JournalSource): SourceAccess =
        when (source) {
            JournalSource.PHOTOS -> {
                when {
                    granted(permission.READ_MEDIA_IMAGES) -> SourceAccess.READY
                    granted(permission.READ_MEDIA_VISUAL_USER_SELECTED) -> SourceAccess.PARTIAL
                    else -> SourceAccess.UNAVAILABLE
                }
            }

            JournalSource.VISITS -> {
                when {
                    !granted(permission.ACCESS_COARSE_LOCATION) && !granted(permission.ACCESS_FINE_LOCATION) -> {
                        SourceAccess.UNAVAILABLE
                    }

                    granted(permission.ACCESS_BACKGROUND_LOCATION) -> {
                        SourceAccess.READY
                    }

                    else -> {
                        SourceAccess.PARTIAL
                    }
                }
            }

            JournalSource.MAPS, JournalSource.WEATHER, JournalSource.LINK_PREVIEWS, JournalSource.CLOUD_TRANSCRIPTION -> {
                if (online()) SourceAccess.READY else SourceAccess.UNAVAILABLE
            }

            else -> {
                val available = !source.isHealth || healthAvailable()
                if (available && minimumPermissions(source).all(::granted)) {
                    SourceAccess.READY
                } else {
                    SourceAccess.UNAVAILABLE
                }
            }
        }

    fun minimumPermissions(source: JournalSource): Array<String> =
        when (source) {
            JournalSource.PHOTOS -> {
                arrayOf(
                    permission.READ_MEDIA_IMAGES,
                    permission.READ_MEDIA_VISUAL_USER_SELECTED,
                )
            }

            JournalSource.CALENDAR -> {
                arrayOf(permission.READ_CALENDAR)
            }

            JournalSource.HEALTH_STEPS -> {
                arrayOf("android.permission.health.READ_STEPS")
            }

            JournalSource.HEALTH_SLEEP -> {
                arrayOf("android.permission.health.READ_SLEEP")
            }

            JournalSource.HEALTH_WORKOUTS -> {
                arrayOf("android.permission.health.READ_EXERCISE")
            }

            JournalSource.HEALTH_HISTORY -> {
                arrayOf("android.permission.health.READ_HEALTH_DATA_HISTORY")
            }

            JournalSource.VISITS -> {
                arrayOf(permission.ACCESS_COARSE_LOCATION)
            }

            else -> {
                emptyArray()
            }
        }

    fun requestablePermissions(source: JournalSource): Array<String> =
        if (source.isHealth && !healthAvailable()) emptyArray() else minimumPermissions(source)

    fun settingsIntent(source: JournalSource) =
        if (source.isHealth) {
            Intent(HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, context.packageName)
        } else {
            appSettingsIntent()
        }

    fun appSettingsIntent() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun healthAvailable() = context.getSystemService(HealthConnectManager::class.java) != null

    private fun online(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}

internal val JournalSource.isHealth: Boolean get() =
    when (this) {
        JournalSource.HEALTH_STEPS, JournalSource.HEALTH_SLEEP, JournalSource.HEALTH_WORKOUTS,
        JournalSource.HEALTH_HISTORY,
        -> true

        else -> false
    }

internal val JournalSource.isNetwork: Boolean get() =
    when (this) {
        JournalSource.MAPS, JournalSource.WEATHER, JournalSource.LINK_PREVIEWS,
        JournalSource.CLOUD_TRANSCRIPTION,
        -> true

        else -> false
    }
