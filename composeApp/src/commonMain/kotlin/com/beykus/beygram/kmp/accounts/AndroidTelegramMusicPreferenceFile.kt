package com.beykus.beygram.kmp.accounts

/** Android private preferences: use the same opaque installed slot for both
 * stores. Retain the legacy primary filenames; never combine resume, recent
 * records or the recent store's owner-keyed transaction journal across slots. */
internal fun androidTelegramMusicPreferenceFile(slot: String, recent: Boolean): String {
    return musicSlotPreferenceFile(slot, if (recent) "telegram_music_recent_v1" else "telegram_music_resume_v1")
}

internal fun androidTelegramPlaylistPreferenceFile(slot: String): String =
    musicSlotPreferenceFile(slot, "telegram_music_playlists_v1")

private fun musicSlotPreferenceFile(slot: String, base: String): String {
    require(slot == LEGACY_ACCOUNT_ID || validSecondaryAccountId(slot))
    return if (slot == LEGACY_ACCOUNT_ID) base else "${base}_$slot"
}
