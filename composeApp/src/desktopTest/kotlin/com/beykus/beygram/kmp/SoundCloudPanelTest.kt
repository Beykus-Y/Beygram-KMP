package com.beykus.beygram.kmp

import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class SoundCloudPanelTest {
    @Test fun soundCloudTabSitsNextToYandexAndOpensAnonymousSearch() = runDesktopComposeUiTest(900, 900) {
        setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val session = MusicSession(null, scope)
                MusicCatalogPanel(session)
            }
        }
        onNodeWithTag("musicTabYandex").assertExists()
        onNodeWithTag("musicTabSoundCloud").performClick()
        onNodeWithText("Музыка SoundCloud").assertExists()
        onNodeWithTag("soundCloudQuery").assertExists()
        onNodeWithText("Найти").assertExists()
        // No manual token input is offered.
        onNodeWithText("Токен").assertDoesNotExist()
    }
}
