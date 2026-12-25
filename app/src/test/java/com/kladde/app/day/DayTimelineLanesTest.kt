package com.kladde.app.day

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DayTimelineLanesTest {
    @Test fun invalidatingOldPhotoReadDoesNotRemoveOtherLane() {
        val day = DayTimeline.open(LocalDate.parse("2026-10-21"), ZoneId.of("UTC"))
        val lanes = DayTimelineLanes(day)
        val photoFirst = lanes.load(DaySource.LIBRARY_PHOTOS)
        val weather = lanes.load(DaySource.WEATHER)
        val forecast = DaySourceState.Ready(DaySourceValue.Weather(11.0, 18.0))
        assertTrue(lanes.publish(weather, forecast))
        assertTrue(lanes.invalidate(photoFirst))
        assertFalse(lanes.publish(photoFirst, DaySourceState.Empty))
        val photosAgain = lanes.load(DaySource.LIBRARY_PHOTOS)
        assertFalse(lanes.publish(photoFirst, DaySourceState.Denied))
        assertTrue(lanes.publish(photosAgain, DaySourceState.Empty))
        assertFalse(lanes.invalidate(photoFirst))
        assertEquals(DaySourceState.Empty, lanes.timeline.value.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(forecast, lanes.timeline.value.sourceState(DaySource.WEATHER))
        assertEquals(day.request, lanes.timeline.value.request)
    }

    @Test fun disablingOrDenyingCalendarPreservesLibraryPhotoLane() {
        val date = LocalDate.parse("2026-10-21")
        val day = DayTimeline.open(date, ZoneId.of("UTC"))
        val lanes = DayTimelineLanes(day)

        val photoTicket = lanes.load(DaySource.LIBRARY_PHOTOS)
        val calendarTicket = lanes.load(DaySource.CALENDAR)
        val photoRow =
            DaySourceRow(
                id = DaySourceId(DaySource.LIBRARY_PHOTOS, "media", "101"),
                time = DayEventTime.At(java.time.Instant.parse("2026-10-21T08:00:00Z")),
                label = "Photo",
            )
        val eventRow =
            DaySourceRow(
                id = DaySourceId(DaySource.CALENDAR, "7", "23:100"),
                time =
                    DayEventTime.Span(
                        java.time.Instant.parse("2026-10-21T09:00:00Z"),
                        java.time.Instant.parse("2026-10-21T10:00:00Z"),
                    ),
                label = "Standup",
            )
        val photosReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(photoRow)))
        val calendarReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(eventRow)))

        assertTrue(lanes.publish(photoTicket, photosReady))
        assertTrue(lanes.publish(calendarTicket, calendarReady))
        assertEquals(
            2,
            lanes.timeline.value
                .timed()
                .size,
        )

        lanes.deny(DaySource.CALENDAR)
        assertEquals(DaySourceState.Denied, lanes.timeline.value.sourceState(DaySource.CALENDAR))
        assertEquals(photosReady, lanes.timeline.value.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(
            1,
            lanes.timeline.value
                .timed()
                .size,
        )

        lanes.disable(DaySource.CALENDAR)
        assertEquals(DaySourceState.Disabled, lanes.timeline.value.sourceState(DaySource.CALENDAR))
        assertEquals(photosReady, lanes.timeline.value.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(
            1,
            lanes.timeline.value
                .timed()
                .size,
        )
    }

    @Test fun healthLanesCoexistWithPhotosAndCalendarAndDropIndependently() {
        val date = LocalDate.parse("2026-10-21")
        val day = DayTimeline.open(date, ZoneId.of("UTC"))
        val lanes = DayTimelineLanes(day)

        val photoTicket = lanes.load(DaySource.LIBRARY_PHOTOS)
        val calendarTicket = lanes.load(DaySource.CALENDAR)
        val stepsTicket = lanes.load(DaySource.STEPS)
        val sleepTicket = lanes.load(DaySource.SLEEP)
        val workoutsTicket = lanes.load(DaySource.WORKOUTS)

        val photoRow =
            DaySourceRow(
                id = DaySourceId(DaySource.LIBRARY_PHOTOS, "media", "101"),
                time = DayEventTime.At(java.time.Instant.parse("2026-10-21T08:00:00Z")),
                label = "Photo",
            )
        val eventRow =
            DaySourceRow(
                id = DaySourceId(DaySource.CALENDAR, "7", "23:100"),
                time =
                    DayEventTime.Span(
                        java.time.Instant.parse("2026-10-21T09:00:00Z"),
                        java.time.Instant.parse("2026-10-21T10:00:00Z"),
                    ),
                label = "Standup",
            )
        val sleepRow =
            DaySourceRow(
                id = DaySourceId(DaySource.SLEEP, "health_connect", "night-1"),
                time = DayEventTime.At(java.time.Instant.parse("2026-10-21T07:00:00Z")),
            )
        val workoutRow =
            DaySourceRow(
                id = DaySourceId(DaySource.WORKOUTS, "health_connect", "run-1"),
                time =
                    DayEventTime.Span(
                        java.time.Instant.parse("2026-10-21T07:30:00Z"),
                        java.time.Instant.parse("2026-10-21T08:15:00Z"),
                    ),
            )

        val photosReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(photoRow)))
        val calendarReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(eventRow)))
        val stepsReady = DaySourceState.Ready(DaySourceValue.Steps(8420L))
        val sleepReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(sleepRow)))
        val workoutsReady = DaySourceState.Ready(DaySourceValue.Rows(listOf(workoutRow)))

        assertTrue(lanes.publish(photoTicket, photosReady))
        assertTrue(lanes.publish(calendarTicket, calendarReady))
        assertTrue(lanes.publish(stepsTicket, stepsReady))
        assertTrue(lanes.publish(sleepTicket, sleepReady))
        assertTrue(lanes.publish(workoutsTicket, workoutsReady))
        assertEquals(
            4,
            lanes.timeline.value
                .timed()
                .size,
        )

        // Revoking sleep drops only sleep, leaving steps, workouts, calendar, and photos intact.
        lanes.deny(DaySource.SLEEP)
        assertEquals(DaySourceState.Denied, lanes.timeline.value.sourceState(DaySource.SLEEP))
        assertEquals(stepsReady, lanes.timeline.value.sourceState(DaySource.STEPS))
        assertEquals(workoutsReady, lanes.timeline.value.sourceState(DaySource.WORKOUTS))
        assertEquals(calendarReady, lanes.timeline.value.sourceState(DaySource.CALENDAR))
        assertEquals(photosReady, lanes.timeline.value.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(
            3,
            lanes.timeline.value
                .timed()
                .size,
        )

        // A stale steps ticket cannot overwrite a newer load or disabled state.
        val staleSteps = lanes.load(DaySource.STEPS)
        lanes.disable(DaySource.STEPS)
        assertFalse(lanes.publish(staleSteps, DaySourceState.Ready(DaySourceValue.Steps(9999L))))
        assertEquals(DaySourceState.Disabled, lanes.timeline.value.sourceState(DaySource.STEPS))
        assertEquals(workoutsReady, lanes.timeline.value.sourceState(DaySource.WORKOUTS))
        assertEquals(calendarReady, lanes.timeline.value.sourceState(DaySource.CALENDAR))
        assertEquals(photosReady, lanes.timeline.value.sourceState(DaySource.LIBRARY_PHOTOS))
    }
}
