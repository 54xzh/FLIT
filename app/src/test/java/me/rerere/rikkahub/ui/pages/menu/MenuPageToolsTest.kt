package me.rerere.rikkahub.ui.pages.menu

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.context.LocalNavController
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp")
class MenuPageToolsTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var navController: NavHostController

    private fun setMenuContent() {
        compose.setContent {
            MaterialTheme {
                val nav = rememberNavController()
                navController = nav
                CompositionLocalProvider(LocalNavController provides nav) {
                    NavHost(
                        navController = nav,
                        startDestination = Screen.Menu,
                    ) {
                        composable<Screen.Menu> {
                            MenuStatsContent(
                                uiState = MenuUiState.Loading,
                                innerPadding = PaddingValues(),
                                revealImmediately = true,
                            )
                        }
                        composable<Screen.MediaCreationSessions> {
                            Text("Media Creation Sessions Destination")
                        }
                        composable<Screen.Translator> {
                            Text("Translator Destination")
                        }
                        composable<Screen.ImageGen> {
                            Text("Legacy Image Gen Destination")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `tools section renders above statistics header`() {
        setMenuContent()

        val mediaBounds = compose.onNodeWithText("Media Creation")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val statsBounds = compose.onNodeWithText("Statistics")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Expected Media Creation (${mediaBounds.top}) to render above Statistics (${statsBounds.top})",
            mediaBounds.top < statsBounds.top,
        )
    }

    @Test
    fun `tapping media creation navigates to MediaCreationSessions`() {
        setMenuContent()

        compose.onNodeWithText("Media Creation").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Media Creation Sessions Destination").assertIsDisplayed()
    }

    @Test
    fun `tapping legacy image gen navigates to ImageGen`() {
        setMenuContent()

        compose.onNodeWithText("Image Gen (Legacy)").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Legacy Image Gen Destination").assertIsDisplayed()
    }
}
