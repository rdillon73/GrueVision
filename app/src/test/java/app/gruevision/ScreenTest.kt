// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Touches the real screen on a simulated phone, without a camera or a model. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h873dp-xxhdpi", application = android.app.Application::class)
class ScreenTest {
    @get:Rule val compose = createComposeRule()

    private var photos = 0
    private var infos = 0
    private val opened = mutableListOf<String>()

    private var accepted = 0
    private var state by mutableStateOf(
        UiState(
            Phase.READY, "A chair is very close.",
            timing = PhotoTiming(9.84, 14.21, onGpu = false, fasterAnswers = true),
        )
    )

    @Before
    fun showScreen() = compose.setContent {
        val browser = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        CompositionLocalProvider(LocalUriHandler provides browser) {
            Screen(
                state = state,
                cameraAllowed = true, busy = false, canSpeak = true,
                onReadNotice = {}, onAcceptNotice = { accepted++ },
                onPhoto = { photos++ }, onAskStart = {}, onAskEnd = {}, onMore = {}, onRepeat = {},
                onStop = {}, onAllowCamera = {}, onChooseModel = {}, onRetry = {},
                onInfo = { infos++ }, 
                onFasterAnswers = { state = state.copy(fasterAnswers = it) }, version = "1.2.3", cameraView = {},
            )
        }
    }

    @Test
    fun `touching the camera view or the caption takes a photo`() {
        compose.onNodeWithContentDescription("Camera view", substring = true)
            .performTouchInput { click(Offset(centerX, height * 0.3f)) }
        compose.onNodeWithText("A chair is very close.").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(2, photos)
    }

    @Test
    fun `the safety notice hides everything else until it is accepted`() {
        state = UiState(Phase.NOTICE)
        compose.onNodeWithContentDescription("Camera view", substring = true).assertDoesNotExist()
        compose.onNodeWithText("not liable", substring = true).assertExists()
        compose.onNodeWithText("Never use it on its own", substring = true).performTouchInput { click() }
        assertEquals(0, accepted)
        compose.onNodeWithText("I understand").assertIsDisplayed().performClick()
        assertEquals(1, accepted)
        assertEquals(0, photos)
    }

    @Test
    fun `the information button shows the credits and links, and takes no photo`() {
        compose.onNodeWithContentDescription("Information about the app").performTouchInput { click() }
        assertEquals(1, infos)
        assertEquals(0, photos)
        for (text in listOf(
            "GrueVision 1.2.3", "Designed by Dr. Roberto Dillon", "Copyright 2027 by Adsumsoft",
        )) compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("CC BY-NC 4.0", substring = true).assertIsDisplayed()
        compose.onNodeWithText(
            "Last photo: first words after 9.8 seconds. Finished after 14.2 seconds. " +
                "Used the main processor, with faster answers."
        ).assertExists()

        compose.onNodeWithText("Project on GitHub").performScrollTo().performClick()
        compose.onNodeWithText("Adsumsoft website").performScrollTo().performClick()
        assertEquals(
            listOf("https://github.com/rdillon73/GrueVision", "https://adsumsoft.nicepage.io"), opened
        )

        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Designed by Dr. Roberto Dillon").assertDoesNotExist()
    }

    @Test
    fun `faster answers can be switched on and off`() {
        compose.onNodeWithContentDescription("Information about the app").performClick()
        val switch = compose.onNodeWithText("Faster answers")
        switch.performScrollTo().assertIsOff().performClick().assertIsOn()
        assertEquals(true, state.fasterAnswers)
        switch.performClick().assertIsOff()
    }

    @Test
    fun `lists the libraries that are really in the app`() {
        compose.onNodeWithContentDescription("Information about the app").performClick()
        compose.onNodeWithText("Open-source licenses").performScrollTo().performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("androidx.camera: camera-camera2", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val text = RuntimeEnvironment.getApplication().assets.open("open_source_licenses.txt")
            .reader().readText()
        for (expected in listOf("com.google.ai.edge.litertlm: litertlm-android", "Apache License", "Abseil", "LibYuv")) {
            assertTrue(expected, expected in text)
        }
    }
}
