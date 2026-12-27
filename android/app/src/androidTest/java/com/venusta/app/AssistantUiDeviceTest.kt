package com.venusta.app

import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.assistant.FinanceAssistantInferenceLocation
import com.venusta.app.assistant.FinanceAssistantSettingsStore
import com.venusta.app.sync.SyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AssistantUiDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun assistantIsFullScreenAndComposerRemainsVisibleWithIme() {
        compose.onNodeWithText("Ask, or add an entry…").performClick()
        compose.onNodeWithContentDescription("Close assistant").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add entry").assertIsNotDisplayed()

        val composer = compose.onNode(hasSetTextAction())
        composer.performClick()
        composer.assertIsFocused()
        compose.waitUntil(timeoutMillis = 5_000) { imeIsVisible(compose.activity.findViewById(android.R.id.content)) }
        assertTrue("The software keyboard should be visible", imeIsVisible(compose.activity.findViewById(android.R.id.content)))
        composer.assertIsDisplayed()
    }

    @Test
    fun privateServerSpendingQueryReturnsNewGroundedAnswer() {
        // Issue #11: this test needs a signed-in server with server AI chosen in the assistant settings.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(
            "Sign in to a Venusta server and choose Private server in the assistant settings before this device test",
            SyncManager.get(context).isSignedIn() &&
                FinanceAssistantSettingsStore(context).load().inferenceLocation == FinanceAssistantInferenceLocation.PRIVATE_SERVER
        )
        compose.onNodeWithText("Ask, or add an entry…").performClick()
        val authoritativeBefore = compose.onAllNodesWithText("Numbers checked", substring = true).fetchSemanticsNodes().size
        val emptyBefore = compose.onAllNodesWithText("returned an empty response", substring = true).fetchSemanticsNodes().size

        compose.onNode(hasSetTextAction()).performClick().performTextInput("How much did I spend this cycle?")
        compose.onNodeWithContentDescription("Send").performClick()

        compose.waitUntil(timeoutMillis = 120_000) {
            compose.onAllNodesWithText("Numbers checked", substring = true).fetchSemanticsNodes().size > authoritativeBefore
        }
        assertEquals(
            emptyBefore,
            compose.onAllNodesWithText("returned an empty response", substring = true).fetchSemanticsNodes().size
        )
    }

    private fun imeIsVisible(root: View): Boolean = ViewCompat.getRootWindowInsets(root)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
}
