package me.rerere.rikkahub.data.migration

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppStartupGateTest {

    @Test
    fun `SkillUuidMigration does not invoke conversationDAOProvider when KEY_DONE is true`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_skill_migration_done", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(SkillUuidMigration.KEY_DONE, true).commit()

        val daoResolved = AtomicBoolean(false)
        val migration = SkillUuidMigration(
            context = context,
            conversationDAOProvider = {
                daoResolved.set(true)
                error("ConversationDAO / AppDatabase must not be resolved when KEY_DONE is true")
            },
        )

        assertFalse("Constructor must not resolve ConversationDAO", daoResolved.get())

        migration.migrateIfNeeded(prefs)

        assertFalse("migrateIfNeeded must not resolve ConversationDAO when KEY_DONE is true", daoResolved.get())
    }

    @Test
    fun `already-migrated launch reaches Ready without resolving SkillUuidMigration or AppDatabase`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_startup_gate_done", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(SkillUuidMigration.KEY_DONE, true).commit()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val migrationResolved = AtomicBoolean(false)
            val gate = AppStartupGate(
                scope = scope,
                isMigrationDone = { SkillUuidMigration.isDone(prefs) },
                runMigration = {
                    migrationResolved.set(true)
                    error("SkillUuidMigration / AppDatabase must not be resolved on already-migrated launch")
                },
            )

            gate.start()
            withTimeout(5_000) {
                gate.awaitReady()
            }

            assertEquals(StartupState.Ready, gate.state.value)
            assertFalse(
                "Already-migrated launch must skip SkillUuidMigration construction",
                migrationResolved.get(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `upgrade launch suspends dependent startup tasks until migration completes`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val migrationStarted = CompletableDeferred<Unit>()
            val allowMigrationFinish = CompletableDeferred<Unit>()
            val dependentTaskRan = AtomicBoolean(false)
            val migrationCompleted = AtomicBoolean(false)
            val dependentFinished = CompletableDeferred<Unit>()

            val gate = AppStartupGate(
                scope = scope,
                isMigrationDone = { false },
                runMigration = {
                    migrationStarted.complete(Unit)
                    allowMigrationFinish.await()
                    migrationCompleted.set(true)
                },
            )

            gate.start()
            withTimeout(5_000) { migrationStarted.await() }
            assertEquals(StartupState.Migrating, gate.state.value)

            val dependentJob = scope.launch {
                gate.awaitReady()
                assertTrue("Dependent task must not run before migration completes", migrationCompleted.get())
                dependentTaskRan.set(true)
                dependentFinished.complete(Unit)
            }

            // Give dependentJob a chance to attempt proceeding while migration is still blocked.
            delay(50)
            assertFalse("Dependent task should remain suspended while migration is running", dependentTaskRan.get())
            assertTrue(dependentJob.isActive)

            allowMigrationFinish.complete(Unit)
            withTimeout(5_000) { dependentFinished.await() }

            assertEquals(StartupState.Ready, gate.state.value)
            assertTrue(dependentTaskRan.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `failed migration keeps dependent tasks suspended until retry succeeds`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val attempts = AtomicInteger(0)
            val dependentRan = AtomicBoolean(false)
            val dependentFinished = CompletableDeferred<Unit>()

            val gate = AppStartupGate(
                scope = scope,
                isMigrationDone = { false },
                runMigration = {
                    if (attempts.incrementAndGet() == 1) {
                        throw IllegalStateException("Simulated storage error")
                    }
                },
            )

            val dependentJob = scope.launch {
                gate.awaitReady()
                dependentRan.set(true)
                dependentFinished.complete(Unit)
            }

            gate.start()
            val failedState = withTimeout(5_000) {
                gate.state.first { it is StartupState.Failed }
            }
            assertTrue(failedState is StartupState.Failed)
            assertFalse("Dependent task must remain suspended after failed migration", dependentRan.get())
            assertTrue(dependentJob.isActive)

            gate.retry()
            withTimeout(5_000) { dependentFinished.await() }

            assertEquals(StartupState.Ready, gate.state.value)
            assertEquals(2, attempts.get())
            assertTrue(dependentRan.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Koin startup gate skips SkillUuidMigration and ConversationDAO when KEY_DONE is true`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(SkillUuidMigration.APP_MIGRATIONS_PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(SkillUuidMigration.KEY_DONE, true).commit()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val daoBuilt = AtomicBoolean(false)
        val migrationBuilt = AtomicBoolean(false)

        val koinApp = koinApplication {
            modules(
                module {
                    single<Context> { context }
                    single<ConversationDAO> {
                        daoBuilt.set(true)
                        error("AppDatabase / ConversationDAO must not be resolved on already-migrated launch")
                    }
                    single {
                        migrationBuilt.set(true)
                        SkillUuidMigration(
                            context = get(),
                            conversationDAOProvider = { get() },
                        )
                    }
                    single {
                        val ctx = get<Context>()
                        AppStartupGate(
                            scope = scope,
                            isMigrationDone = {
                                val p = ctx.getSharedPreferences(
                                    SkillUuidMigration.APP_MIGRATIONS_PREFS,
                                    Context.MODE_PRIVATE,
                                )
                                SkillUuidMigration.isDone(p)
                            },
                            runMigration = {
                                val p = ctx.getSharedPreferences(
                                    SkillUuidMigration.APP_MIGRATIONS_PREFS,
                                    Context.MODE_PRIVATE,
                                )
                                get<SkillUuidMigration>().migrateIfNeeded(p)
                            },
                        )
                    }
                }
            )
        }

        try {
            val gate = koinApp.koin.get<AppStartupGate>()
            gate.start()
            withTimeout(5_000) { gate.awaitReady() }

            assertEquals(StartupState.Ready, gate.state.value)
            assertFalse("SkillUuidMigration must not be constructed when KEY_DONE is true", migrationBuilt.get())
            assertFalse("ConversationDAO / AppDatabase must not be resolved when KEY_DONE is true", daoBuilt.get())
        } finally {
            koinApp.close()
            scope.cancel()
        }
    }
}
