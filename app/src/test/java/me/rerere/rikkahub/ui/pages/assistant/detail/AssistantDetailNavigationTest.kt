package me.rerere.rikkahub.ui.pages.assistant.detail

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp")
class AssistantDetailNavigationTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var rootNavController: NavHostController
    private lateinit var nestedNavController: NavHostController

    private fun setDetailContent(
        assistant: Assistant = Assistant(name = "Atlas"),
        startRoute: String? = null,
    ) {
        compose.setContent {
            MaterialTheme {
                val root = rememberNavController()
                rootNavController = root
                CompositionLocalProvider(LocalNavController provides root) {
                    NavHost(
                        navController = root,
                        startDestination = "assistant_list",
                    ) {
                        composable("assistant_list") {
                            Text("Assistant List")
                        }
                        composable("assistant_detail") {
                            val nested = rememberNavController()
                            nestedNavController = nested
                            AssistantDetailScaffold(
                                assistant = assistant,
                                startRoute = startRoute,
                                navController = nested,
                                homeContent = { onProfile, onModel, onPrompts, onContext, onLorebooks, onTools, onMemory, onUi, onAdvanced ->
                                    Column {
                                        Text("Home Screen")
                                        Button(onClick = onProfile) { Text("Open Profile") }
                                        Button(onClick = onContext) { Text("Open Context") }
                                        Button(onClick = onLorebooks) { Text("Open Home Lorebooks") }
                                        Button(onClick = onModel) { Text("Open Model") }
                                        Button(onClick = onPrompts) { Text("Open Prompts") }
                                        Button(onClick = onTools) { Text("Open Tools") }
                                        Button(onClick = onMemory) { Text("Open Memory") }
                                        Button(onClick = onUi) { Text("Open UI") }
                                        Button(onClick = onAdvanced) { Text("Open Advanced") }
                                    }
                                },
                                profileContent = { Text("Profile Screen") },
                                modelContent = { Text("Model Screen") },
                                promptsContent = { Text("Prompts Screen") },
                                contextManagementContent = { onLorebooks, onModels ->
                                    Column {
                                        Text("Context Screen")
                                        Button(onClick = onLorebooks) { Text("Open Lorebooks") }
                                        Button(onClick = onModels) { Text("Open Context Models") }
                                    }
                                },
                                lorebooksContent = { Text("Lorebooks Screen") },
                                toolsContent = { Text("Tools Screen") },
                                memoryContent = { Text("Memory Screen") },
                                uiContent = { Text("UI Screen") },
                                advancedContent = { Text("Advanced Screen") },
                            )
                        }
                    }

                    LaunchedEffect(Unit) {
                        root.navigate("assistant_detail")
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tapBackButton() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
    }

    @Test
    fun `back button on profile pops to home and shows localized title`() {
        setDetailContent()

        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)

        compose.onNodeWithText("Open Profile").performClick()
        compose.waitForIdle()

        assertEquals(AssistantDetailRoutes.PROFILE, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Profile").assertIsDisplayed()

        tapBackButton()

        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Home Screen").assertIsDisplayed()
    }

    @Test
    fun `back button on lorebooks pops one level at a time through context management and home`() {
        setDetailContent()

        compose.onNodeWithText("Open Context").performClick()
        compose.waitForIdle()
        assertEquals(AssistantDetailRoutes.CONTEXT_MANAGEMENT, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Context Management").assertIsDisplayed()

        compose.onNodeWithText("Open Lorebooks").performClick()
        compose.waitForIdle()
        assertEquals(AssistantDetailRoutes.LOREBOOKS, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Lorebooks").assertIsDisplayed()

        // First tap pops Lorebooks -> Context Management
        tapBackButton()
        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.CONTEXT_MANAGEMENT, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Context Management").assertIsDisplayed()

        // Second tap pops Context Management -> Home
        tapBackButton()
        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Home Screen").assertIsDisplayed()

        // Third tap exits AssistantDetailPage -> root list
        tapBackButton()
        assertEquals("assistant_list", rootNavController.currentDestination?.route)
        compose.onNodeWithText("Assistant List").assertIsDisplayed()
    }

    @Test
    fun `direct lorebooks navigation from home pops back to home`() {
        setDetailContent()

        compose.onNodeWithText("Open Home Lorebooks").performClick()
        compose.waitForIdle()
        assertEquals(AssistantDetailRoutes.LOREBOOKS, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Lorebooks").assertIsDisplayed()

        tapBackButton()
        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Home Screen").assertIsDisplayed()
    }

    @Test
    fun `deep link to memory shows memory title and pops to home before exiting root`() {
        setDetailContent(startRoute = AssistantDetailRoutes.MEMORY)

        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.MEMORY, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Memory").assertIsDisplayed()

        // First tap pops Memory -> Home
        tapBackButton()
        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)
        compose.onNodeWithText("Home Screen").assertIsDisplayed()

        // Second tap exits AssistantDetailPage -> root list
        tapBackButton()
        assertEquals("assistant_list", rootNavController.currentDestination?.route)
        compose.onNodeWithText("Assistant List").assertIsDisplayed()
    }

    @Test
    fun `back button on home exits directly to root`() {
        setDetailContent()

        assertEquals("assistant_detail", rootNavController.currentDestination?.route)
        assertEquals(AssistantDetailRoutes.HOME, nestedNavController.currentDestination?.route)

        tapBackButton()

        assertEquals("assistant_list", rootNavController.currentDestination?.route)
        compose.onNodeWithText("Assistant List").assertIsDisplayed()
    }

    @Test
    fun `default back button without custom onClick still pops LocalNavController`() {
        compose.setContent {
            MaterialTheme {
                val root = rememberNavController()
                rootNavController = root
                CompositionLocalProvider(LocalNavController provides root) {
                    NavHost(
                        navController = root,
                        startDestination = "first",
                    ) {
                        composable("first") { Text("First Screen") }
                        composable("second") { BackButton() }
                    }
                    LaunchedEffect(Unit) {
                        root.navigate("second")
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals("second", rootNavController.currentDestination?.route)

        tapBackButton()

        assertEquals("first", rootNavController.currentDestination?.route)
        compose.onNodeWithText("First Screen").assertIsDisplayed()
    }
}
