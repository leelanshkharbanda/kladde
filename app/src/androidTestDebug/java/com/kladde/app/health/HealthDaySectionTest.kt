package com.kladde.app.health

import android.health.connect.datatypes.ExerciseSessionType
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.design.KladdeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class HealthDaySectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun grantedWorkoutsAppearWhileMissingStepsAndSleepStayOmitted() {
        val workout =
            WorkoutRecord(
                id = "run-1",
                time = HealthInterval(Instant.parse("2026-10-21T07:00:00Z"), Instant.parse("2026-10-21T07:45:00Z")),
                exerciseType = ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING,
            )
        composeRule.setContent {
            KladdeTheme {
                HealthDaySection(
                    snapshot =
                        HealthDaySnapshot(
                            steps = HealthResult.Missing,
                            sleep = HealthResult.Unavailable(HealthProblem.DENIED),
                            workouts = HealthResult.Ready(HealthValue.Workouts(listOf(workout))),
                        ),
                    zone = ZoneOffset.UTC,
                    use24Hours = true,
                )
            }
        }

        composeRule.onNodeWithText("1 workout").assertIsDisplayed()
        composeRule.onNodeWithText("Running", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("0 steps").assertDoesNotExist()
        composeRule.onNodeWithText("Sleep permission is off", substring = true).assertIsDisplayed()
    }

    @Test
    fun revokingHealthDropsHealthDataAndKeepsManualMoods() {
        val sleepInterval = HealthInterval(Instant.parse("2026-10-20T23:00:00Z"), Instant.parse("2026-10-21T07:00:00Z"))
        val awakeInterval = HealthInterval(Instant.parse("2026-10-21T03:00:00Z"), Instant.parse("2026-10-21T03:30:00Z"))
        val summary =
            SleepSummary(
                id = "night-1",
                time = sleepInterval,
                stages =
                    listOf(
                        SleepStage(HealthInterval(sleepInterval.start, awakeInterval.start), SleepKind.ASLEEP),
                        SleepStage(awakeInterval, SleepKind.AWAKE),
                        SleepStage(HealthInterval(awakeInterval.end, sleepInterval.end), SleepKind.ASLEEP),
                    ),
            )
        val snapshot =
            mutableStateOf(
                HealthDaySnapshot(
                    steps = HealthResult.Ready(HealthValue.Steps(4200)),
                    sleep = HealthResult.Ready(HealthValue.Sleep(listOf(summary))),
                    workouts = HealthResult.Disabled,
                ),
            )

        composeRule.setContent {
            KladdeTheme {
                Column {
                    BasicText("Manual mood: Good")
                    HealthDaySection(snapshot = snapshot.value, zone = ZoneOffset.UTC, use24Hours = true)
                }
            }
        }

        composeRule.onNodeWithText("Woke up", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Slept 7 hr, 30 min", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Manual mood: Good").assertIsDisplayed()

        composeRule.runOnIdle {
            snapshot.value = HealthDaySnapshot()
        }

        composeRule.onNodeWithText("Woke up", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Slept 7 hr, 30 min", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Manual mood: Good").assertIsDisplayed()
    }

    @Test
    fun historyRestrictionExplainsThirtyDayBoundary() {
        composeRule.setContent {
            KladdeTheme {
                HealthDaySection(
                    snapshot =
                        HealthDaySnapshot(
                            steps = HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE),
                        ),
                    zone = ZoneOffset.UTC,
                    use24Hours = true,
                )
            }
        }

        composeRule.onNodeWithText("30 days", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("0 steps").assertDoesNotExist()
    }
}
