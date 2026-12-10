package com.vector.messenger.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMacrobenchmarkApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val APP = "com.vector.messenger"

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMacrobenchmarkApi::class)
class DefaultBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun coldStartup() = startup(StartupMode.COLD)
    @Test fun warmStartup() = startup(StartupMode.WARM)

    private fun startup(mode: StartupMode) = benchmark.measureRepeated(
        APP, listOf(StartupTimingMetric()), CompilationMode.Ignore(), startupMode = mode, iterations = 5,
        setupBlock = { pressHome() },
    ) { openFixture("chats") }

    @Test fun chatList500() = frames("chats") { swipeList("chat_list") }
    @Test fun chatList1000() = frames("large-chats") { swipeList("chat_list", 16) }
    @Test fun conversation1000() = frames("conversation") { swipeList("message_list") }
    @Test fun composerBackdrop() = frames("conversation") { swipeList("message_list") }
    @Test fun incomingBurst() = frames("incoming") { swipeList("message_list", 15) }
    @Test fun automaticPagination() = frames("paging") { swipeList("message_list", 16) }
    @Test fun largeHistoryPagination() = frames("large-history", iterations = 3) { swipeList("message_list", 48) }
    @Test fun composerBackdropDisabled() = frames("conversation", effect = "composer-blur-off") { swipeList("message_list") }
    @Test fun appearanceScrolling() = frames("appearance") { swipeList("performance_fixture") }
    @Test fun unifiedMenuSettingsNavigation() = frames("unified-menu", iterations = 3) {
        repeat(3) {
            requireNode("fixture_open_menu").click()
            requireNode("menu_settings_appearance").click()
            check(device.wait(Until.hasObject(By.text("01. CHAT APPEARANCE")), 5000))
            swipeList("performance_fixture", 2)
            device.pressBack()
            requireNode("menu_settings_notifications").click()
            requireNode("fixture_alerts")
            for (scope in listOf("Groups", "Channels", "Private")) {
                requireNotNull(device.wait(Until.findObject(By.text(scope)), 5000)).click()
            }
            device.pressBack()
            requireNode("module_menu")
            swipeList("module_menu", 1)
            device.pressBack()
        }
    }
    @Test fun rapidAdaptiveInput() = typing(false)
    @Test fun rapidMessageInput() = typing(true)
    @Test fun photoHeavyScrolling() = frames("photos") { swipeList("message_list") }
    @Test fun linksAndActiveDocuments() = frames("links-documents") {
        repeat(3) {
            swipeList("message_list", 3)
            swipeList("message_list", 3, towardHistory = false)
        }
    }
    @Test fun contactProfileScrollAndCategorySwipes() = frames("contact-profile", iterations = 5) {
        val profile = requireNode("contact_profile").visibleBounds
        val x = profile.centerX()
        repeat(3) {
            val pager = requireNode("contact_profile_pager").visibleBounds
            device.swipe(pager.right - pager.width() / 6, pager.centerY(), pager.left + pager.width() / 6, pager.centerY(), 24)
            device.swipe(pager.left + pager.width() / 6, pager.centerY(), pager.right - pager.width() / 6, pager.centerY(), 24)
            device.swipe(x, profile.bottom - profile.height() / 6, x, profile.top + profile.height() / 4, 36)
            device.swipe(x, profile.top + profile.height() / 4, x, profile.bottom - profile.height() / 6, 36)
        }
    }
    @Test fun myProfileScrollingAndSwitching() = frames("my-profile") {
        repeat(3) {
            swipeList("personal_profile_grid", 2)
            val grid = requireNode("personal_profile_grid").visibleBounds
            device.swipe(grid.right - grid.width() / 6, grid.centerY(), grid.left + grid.width() / 6, grid.centerY(), 24)
            device.swipe(grid.left + grid.width() / 6, grid.centerY(), grid.right - grid.width() / 6, grid.centerY(), 24)
        }
    }
    @Test fun myProfileNavigationAndStoryViewer() = frames("my-profile", iterations = 3) {
        repeat(4) {
            swipeList("personal_profile_grid", 1)
            val grid = requireNode("personal_profile_grid").visibleBounds
            device.click(grid.left + grid.width() / 4, grid.centerY())
            val viewer = requireNode("personal_story_viewer").visibleBounds
            device.click(viewer.centerX(), viewer.centerY())
            device.swipe(viewer.right - viewer.width() / 5, viewer.centerY(), viewer.left + viewer.width() / 5, viewer.centerY(), 24)
            device.pressBack()
            device.pressBack()
            requireNotNull(device.wait(Until.findObject(By.text("Open fixture profile")), 5000)).click()
        }
    }
    @Test fun animatedMedia() = frames("animations") {
        swipeList("message_list", 3)
        android.os.SystemClock.sleep(1200)
        swipeList("message_list", 3, towardHistory = false)
    }

    @Test fun viewerZoomAndPaging() = frames("photos") {
        repeat(3) {
            val list = requireNode("message_list").visibleBounds
            device.click(list.centerX(), list.bottom - list.height() / 4)
            val viewer = requireNode("media_viewer").visibleBounds
            repeat(2) { device.click(viewer.centerX(), viewer.centerY()) }
            device.pressBack()
            requireNode("message_list")
            device.click(list.centerX(), list.bottom - list.height() / 4)
            requireNode("media_viewer")
            device.swipe(viewer.right - viewer.width() / 5, viewer.centerY(), viewer.left + viewer.width() / 5, viewer.centerY(), 32)
            device.pressBack()
            requireNode("message_list")
        }
    }

    @Test fun openAndCloseConversation() = frames("chats", iterations = 1) {
        repeat(100) {
            requireNotNull(device.wait(Until.findObject(By.text("Fixture chat 1")), 5000)).click()
            requireNode("message_list")
            device.pressBack()
            requireNode("chat_list")
        }
    }

    @Test fun keyboardTransitions() = frames("conversation", iterations = 1) {
        repeat(50) {
            requireNode("message_composer").click()
            check(device.wait(Until.hasObject(By.pkg(imePackage())), 5000)) { "Keyboard did not appear" }
            device.pressBack()
            check(device.wait(Until.gone(By.pkg(imePackage())), 5000)) { "Keyboard did not close" }
        }
    }

    @Test fun contextMenu() = frames("context", iterations = 1) {
        repeat(50) {
            requireNotNull(device.wait(Until.findObject(By.textStartsWith("Fixture message")), 5000)).longClick()
            check(device.wait(Until.hasObject(By.text("Copy")), 5000)) { "Message menu did not open" }
            device.pressBack()
            requireNode("message_list")
        }
    }

    @Test fun sustainedScrolling() = frames("conversation", iterations = 2) {
        val end = android.os.SystemClock.elapsedRealtime() + 60_000
        do {
            swipeList("message_list", 2)
            swipeList("message_list", 2, towardHistory = false)
        } while (android.os.SystemClock.elapsedRealtime() < end)
    }

    private fun typing(messageComposer: Boolean) = frames("conversation", messageComposer = messageComposer, prepare = {
        if (messageComposer) requireNotNull(device.wait(Until.findObject(By.desc("Show keyboard")), 5000)).click()
        else requireNode("message_composer").click()
        check(device.wait(Until.hasObject(By.pkg(imePackage())), 5000)) { "Keyboard did not appear" }
    }) {
        repeat(8) {
            device.executeShellCommand("input text benchmark%sdraft%s$it")
            device.pressKeyCode(android.view.KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun frames(
        scenario: String, iterations: Int = 5, messageComposer: Boolean = false, effect: String = "default",
        prepare: MacrobenchmarkScope.() -> Unit = {}, measure: MacrobenchmarkScope.() -> Unit,
    ) = benchmark.measureRepeated(
        APP, listOf(FrameTimingMetric()), CompilationMode.Ignore(), iterations = iterations,
        setupBlock = { killProcess(); openFixture(scenario, messageComposer, effect); prepare() },
        measureBlock = measure,
    )
}

internal fun MacrobenchmarkScope.openFixture(scenario: String, messageComposer: Boolean = false, effect: String = "default") {
    startActivityAndWait(Intent().setClassName(APP, "$APP.performance.PerformanceFixtureActivity")
        .putExtra("scenario", scenario).putExtra("messageComposer", messageComposer).putExtra("effect", effect))
    requireNode("performance_fixture")
}

private fun MacrobenchmarkScope.requireNode(tag: String) =
    requireNotNull(device.wait(Until.findObject(By.res(tag)), 5000)) { "Missing fixture node: $tag" }

private fun MacrobenchmarkScope.imePackage() =
    device.executeShellCommand("settings get secure default_input_method").trim().substringBefore('/')

private fun MacrobenchmarkScope.swipeList(tag: String, count: Int = 8, towardHistory: Boolean = true) {
    val bounds = requireNode(tag).visibleBounds
    val lower = bounds.bottom - bounds.height() / 5
    val upper = bounds.top + bounds.height() / 4
    val down = tag == "message_list" && towardHistory
    repeat(count) { device.swipe(bounds.centerX(), if (down) upper else lower, bounds.centerX(), if (down) lower else upper, 32) }
}
