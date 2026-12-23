package com.kladde.app.visits

internal enum class VisitCollectionStatus {
    OFF,
    NEEDS_FOREGROUND_PERMISSION,
    NEEDS_BACKGROUND_PERMISSION,
    LOCATION_UNAVAILABLE,
    BATTERY_RESTRICTED,
    SINK_UNAVAILABLE,
    PASSIVE_ONLY,
}

internal data class VisitCollectionAccess(
    val optedIn: Boolean,
    val deviceUnlockedSinceBoot: Boolean,
    val hasCoarseForeground: Boolean,
    val hasBackground: Boolean,
    val passiveAvailable: Boolean,
    val batteryRestricted: Boolean,
) {
    val status: VisitCollectionStatus get() =
        when {
            !optedIn || !deviceUnlockedSinceBoot -> VisitCollectionStatus.OFF
            !hasCoarseForeground -> VisitCollectionStatus.NEEDS_FOREGROUND_PERMISSION
            !hasBackground -> VisitCollectionStatus.NEEDS_BACKGROUND_PERMISSION
            !passiveAvailable -> VisitCollectionStatus.LOCATION_UNAVAILABLE
            batteryRestricted -> VisitCollectionStatus.BATTERY_RESTRICTED
            else -> VisitCollectionStatus.PASSIVE_ONLY
        }
}

internal data class VisitRegistrationToken(
    val generation: String,
    val admissionRevision: Long,
)

internal fun acceptsPassiveVisit(
    active: VisitCollectionAccess,
    registered: VisitRegistrationToken?,
    callback: VisitRegistrationToken,
): Boolean = active.status == VisitCollectionStatus.PASSIVE_ONLY && registered != null && registered == callback
