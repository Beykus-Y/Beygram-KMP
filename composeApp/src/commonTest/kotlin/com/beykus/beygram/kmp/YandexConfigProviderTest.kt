package com.beykus.beygram.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YandexConfigProviderTest {
    @Test fun envOverridesBuildAndBlankFallsBack() {
        val build = YandexEnv(
            clientId = "build-client-id",
            clientSecret = "build-client-secret",
            mp3Salt = "build-salt",
            signKey = "build-sign",
        )
        val env = YandexEnv(clientId = "env-client-id", clientSecret = " ", mp3Salt = "", signKey = "env-sign")
        val config = mergeYandexMusicConfig(build, env)
        assertEquals("env-client-id", config.clientId)
        assertEquals("build-client-secret", config.clientSecret)
        assertEquals("build-salt", config.mp3Salt)
        assertEquals("env-sign", config.signKey)
        assertTrue(config.isOAuthConfigured)
        assertTrue(config.isDownloadInfoConfigured)
        assertTrue(config.isSigningConfigured)
        assertFalse(config.toString().contains("client-secret"))
        assertFalse(config.toString().contains("build-salt"))
    }

    @Test fun emptyValuesAreNotConfiguredAndHaveNoRealDefaults() {
        val config = mergeYandexMusicConfig(YandexEnv(), YandexEnv())
        assertFalse(config.isOAuthConfigured)
        assertFalse(config.isDownloadInfoConfigured)
        assertFalse(config.isSigningConfigured)
        assertEquals("", config.clientId)
        assertEquals("", config.clientSecret)
        assertEquals("", config.mp3Salt)
        assertEquals("", config.signKey)
    }
}
