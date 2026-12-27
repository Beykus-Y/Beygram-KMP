package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Optional verified self-profile avatar placed beside the compact chat search,
 * as in the original ChatsScreen. No capability means the old search layout. */
val LocalCompactOwnProfileSlot = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }
