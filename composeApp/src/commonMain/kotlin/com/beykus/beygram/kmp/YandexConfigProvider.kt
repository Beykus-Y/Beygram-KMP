package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.YandexMusicConfig

/** Values readable from the runtime environment on hosts that support it (desktop JVM). */
internal data class YandexEnv(
    val clientId: String = "",
    val clientSecret: String = "",
    val mp3Salt: String = "",
    val signKey: String = "",
)

internal expect fun platformYandexEnv(): YandexEnv

/**
 * Yandex Music credentials for this build/process. Values come from the generated [YandexBuildConfig] (baked at build
 * time from OAUTH_CLIENT_ID, OAUTH_CLIENT_SECRET, MP3_SALT, SIGN_KEY) and, on desktop, runtime environment variables
 * as a fallback. Nothing is persisted and no real value has a default.
 */
fun yandexMusicConfig(): YandexMusicConfig = mergeYandexMusicConfig(
    build = YandexEnv(
        clientId = YandexBuildConfig.OAUTH_CLIENT_ID,
        clientSecret = YandexBuildConfig.OAUTH_CLIENT_SECRET,
        mp3Salt = YandexBuildConfig.MP3_SALT,
        signKey = YandexBuildConfig.SIGN_KEY,
    ),
    env = platformYandexEnv(),
)

internal fun mergeYandexMusicConfig(build: YandexEnv, env: YandexEnv): YandexMusicConfig = YandexMusicConfig(
    clientId = env.clientId.ifBlank { build.clientId },
    clientSecret = env.clientSecret.ifBlank { build.clientSecret },
    mp3Salt = env.mp3Salt.ifBlank { build.mp3Salt },
    signKey = env.signKey.ifBlank { build.signKey },
)
