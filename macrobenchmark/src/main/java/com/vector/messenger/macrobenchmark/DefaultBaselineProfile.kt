package com.vector.messenger.macrobenchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DefaultBaselineProfile {
    @get:Rule val profile = BaselineProfileRule()

    @Test fun startupAndChat() = profile.collect(
        packageName = "com.vector.messenger",
        includeInStartupProfile = true,
        // Exclude the fixture implementation from the shipping profile.
        filterPredicate = { !it.contains("PerformanceFixtureActivity") },
    ) {
        openFixture("chats")
        val chat = checkNotNull(device.wait(Until.findObject(By.text("Fixture chat 1")), 5000))
        chat.click()
        val list = checkNotNull(device.wait(Until.findObject(By.res("message_list")), 5000)).visibleBounds
        repeat(5) {
            device.swipe(list.centerX(), list.top + list.height() / 4, list.centerX(), list.bottom - list.height() / 4, 25)
        }
        device.wait(Until.findObject(By.res("message_composer")), 5000)?.click()
        device.pressBack()
        device.pressBack()
    }
}
