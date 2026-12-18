package com.beykus.beygram.kmp

internal actual fun platformYandexEnv(): YandexEnv = YandexEnv(
    clientId = System.getenv("OAUTH_CLIENT_ID").orEmpty(),
    clientSecret = System.getenv("OAUTH_CLIENT_SECRET").orEmpty(),
    mp3Salt = System.getenv("MP3_SALT").orEmpty(),
    signKey = System.getenv("SIGN_KEY").orEmpty(),
)
