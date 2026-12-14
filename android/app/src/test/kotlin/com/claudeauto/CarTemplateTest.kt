package com.claudeauto

import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.constraints.ActionsConstraints
import androidx.car.app.navigation.model.NavigationTemplate
import com.claudeauto.car.carAction
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds every action strip the car screen can show (idle, listening, review, permission) and
 * runs it through the Car App Library's own validation, the same check that crashed the app on
 * the head unit ("Background color can only be set for primary actions").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarTemplateTest {
    private val icon = CarIcon.APP_ICON
    private fun a(title: String?, primary: Boolean, api: Int) = carAction(icon, title, primary, api) {}

    private fun strips(api: Int): Map<String, List<Action>> = mapOf(
        "permission" to listOf(a("Approve", true, api), a("Deny", false, api)),
        "listening" to listOf(a("Done", true, api), a("Cancel", false, api)),
        "review" to listOf(a("Send", true, api), a("Add", false, api), a("Cancel", false, api)),
        "idle" to listOf(a(null, true, api), a(null, false, api), a(null, false, api)),
    )

    @Test fun everyStripPassesTheHostRules() {
        for (api in listOf(2, 3, 4, 5, 6, 7, 8)) {
            for ((name, actions) in strips(api)) {
                try {
                    ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(actions)
                    val strip = ActionStrip.Builder().apply { actions.forEach { addAction(it) } }.build()
                    NavigationTemplate.Builder()
                        .setActionStrip(strip)
                        .setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build())
                        .build()
                } catch (e: Exception) {
                    throw AssertionError("car API $api, '$name' strip rejected: ${e.message}", e)
                }
            }
        }
    }

    /** The exact button the 1.0.0 build made: colour without FLAG_PRIMARY. It must be rejected. */
    @Test fun oldButtonIsRejected() {
        val old = Action.Builder().setIcon(icon).setTitle("Send")
            .setBackgroundColor(androidx.car.app.model.CarColor.createCustom(0xFFD97757.toInt(), 0xFFD97757.toInt()))
            .setOnClickListener {}.build()
        val rejected = runCatching { ActionsConstraints.ACTIONS_CONSTRAINTS_NAVIGATION.validateOrThrow(listOf(old)) }.isFailure
        org.junit.Assert.assertTrue("the old button should fail the host rules", rejected)
    }
}
