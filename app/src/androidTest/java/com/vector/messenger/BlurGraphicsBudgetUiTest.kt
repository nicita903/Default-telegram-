package com.vector.messenger

import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.messenger.design.LocalGraphicsBudget
import com.vector.messenger.design.backdropBlurAvailable
import com.vector.messenger.design.backdropScrim
import com.vector.messenger.design.glassBlurRadius
import com.vector.messenger.design.useLightweightEffects
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.LocalAppearance
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class BlurGraphicsBudgetUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun blurAndScrimFollowAppearanceWhenGraphicsBudgetDrops() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val reduced = mutableStateOf(false)
        val appearance = mutableStateOf(AppearanceSettings(glassBlur = 3))
        var blur = false
        var scrim = 0f
        var radius = 0f
        var lightweight = false
        compose.setContent {
            CompositionLocalProvider(LocalGraphicsBudget provides reduced, LocalAppearance provides appearance.value) {
                val available = backdropBlurAvailable()
                val alpha = backdropScrim()
                val selected = glassBlurRadius()
                val simplify = useLightweightEffects()
                SideEffect {
                    blur = available
                    scrim = alpha
                    radius = selected.value
                    lightweight = simplify
                }
            }
        }
        compose.runOnIdle {
            assertTrue(blur)
            assertEquals(24f, radius, 0f)
            reduced.value = true
        }
        compose.runOnIdle {
            assertTrue(lightweight)
            assertTrue(blur)
            assertEquals(.62f, scrim, 0f)
            assertEquals(24f, radius, 0f)
            appearance.value = appearance.value.copy(glassBlur = 0)
        }
        compose.runOnIdle {
            assertFalse(blur)
            assertEquals(.92f, scrim, 0f)
            appearance.value = appearance.value.copy(glassBlur = 1)
        }
        compose.runOnIdle {
            assertTrue(blur)
            assertEquals(8f, radius, 0f)
        }
    }
}
