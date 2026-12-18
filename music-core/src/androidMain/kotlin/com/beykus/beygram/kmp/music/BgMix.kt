package com.beykus.beygram.kmp.music

actual fun openBgMix(factory: BgMixFactory): BgMixEngine? = factory.open(AudioTarget.ANDROID)
