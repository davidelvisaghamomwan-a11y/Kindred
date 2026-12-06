package com.example

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.content.ContextCompat
import coil.Coil
import coil.ImageLoaderFactory
import com.example.data.D1ApiException
import com.example.security.configureAppCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class StartupCrashDiagnosticTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivity_fullComposeLaunch_rendersStartupScreenWithoutCrash() {
        composeTestRule.waitForIdle()
        assertStartupScreenRendered(composeTestRule)
    }

    @Test
    fun kindredApplication_providesSingletonCoilImageLoaderAcrossActivityRecreations() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(app is ImageLoaderFactory)
        val firstLoader = Coil.imageLoader(app)
        val secondActivity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val secondLoader = Coil.imageLoader(secondActivity)
        assertSame(firstLoader, secondLoader)
    }

    @Test
    fun launcherIcons_andMonochromeLayer_inflateCleanly() {
        val app = RuntimeEnvironment.getApplication()
        assertNotNull(ContextCompat.getDrawable(app, R.mipmap.ic_launcher))
        assertNotNull(ContextCompat.getDrawable(app, R.mipmap.ic_launcher_round))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_foreground))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_background))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_monochrome))
    }

    @Test
    fun appCheckInitializer_repeatedCallsAreIdempotentAndDoNotThrow() {
        val app = RuntimeEnvironment.getApplication()
        configureAppCheck(app, null)
        configureAppCheck(app, null)
    }

    @Test
    fun d1ApiException_preservesHttpStatusAndCode() {
        val err = D1ApiException(503, "D1_UNAVAILABLE", "Database unavailable")
        assertEquals(503, err.httpStatus)
        assertEquals("D1_UNAVAILABLE", err.errorCode)
        assertEquals("Database unavailable", err.message)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], qualifiers = "w360dp-h800dp-xhdpi")
class StartupAndroid12LaunchTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun mainActivity_android12_rendersCleanlyWithoutCrash() {
        composeTestRule.waitForIdle()
        assertStartupScreenRendered(composeTestRule)
    }
}

/**
 * MainActivity renders the auth screen when Firebase is configured and a dedicated
 * "Firebase Configuration Missing" notice when it is not. Unit tests run without
 * app/google-services.json (the Gradle plugin is set to WARN), so Firebase options are
 * absent and the notice is the correct startup screen there. Assert the launch reached
 * one of those two terminal states without crashing, rather than assuming the auth one.
 */
private fun assertStartupScreenRendered(composeTestRule: ComposeTestRule) {
    val authWordmark = composeTestRule.onAllNodesWithTag("auth_brand_wordmark").fetchSemanticsNodes()
    val configNotice = composeTestRule.onAllNodesWithText("Firebase Configuration Missing").fetchSemanticsNodes()
    assertTrue(
        "MainActivity launch rendered neither the auth wordmark nor the Firebase configuration notice",
        authWordmark.isNotEmpty() || configNotice.isNotEmpty()
    )
}
