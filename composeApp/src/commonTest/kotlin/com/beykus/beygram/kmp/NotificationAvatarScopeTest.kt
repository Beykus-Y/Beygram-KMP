package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.notifications.NotificationAvatarKey
import com.beykus.beygram.kmp.notifications.NotificationPayload
import com.beykus.beygram.kmp.notifications.notificationAvatarKey
import com.beykus.beygram.kmp.notifications.notificationWithAvatar
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NotificationAvatarScopeTest {
    @Test fun onlyExactVisibleAvatarGrantCanAttachCachedBytes() {
        val ref = ChatMediaRef(42, 77, ChatMediaKind.Avatar, 100, canDownload = true, revision = 1L)
        val original = NotificationPayload(
            groupId = 11, chatId = 42, totalCount = 1, notices = emptyList(),
            metadataReady = true, avatar = ref,
        )
        val oldBytes = byteArrayOf(1, 2, 3)
        val cache = mapOf(assertNotNull(notificationAvatarKey(original, true, 4L)) to oldBytes)
        assertContentEquals(oldBytes, notificationWithAvatar(original, true, 4L, cache).avatarBytes)

        // Same chat and file number in a new account is not a cache hit.
        assertNull(notificationWithAvatar(original, true, 5L, cache).avatarBytes)
        // No cache hit even while a replacement avatar is still downloading.
        assertNull(notificationWithAvatar(original.copy(avatar = ref.copy(fileId = 78)), true, 4L, cache).avatarBytes)
        assertNull(notificationWithAvatar(original.copy(avatar = ref.copy(revision = 2L)), true, 4L, cache).avatarBytes)

        // Reject metadata/protection/authorization changes, even if a stale payload carries its own bytes.
        for (blocked in listOf(
            original.copy(avatar = null),
            original.copy(avatar = ref.copy(canDownload = false)),
            original.copy(avatar = ref.copy(chatId = 99L)),
            original.copy(metadataReady = false),
            original.copy(isSecret = true),
            original.copy(hasProtectedContent = true),
        )) {
            assertNull(notificationWithAvatar(blocked.copy(avatarBytes = oldBytes), true, 4L, cache).avatarBytes)
            assertNull(notificationAvatarKey(blocked, true, 4L))
        }
        assertNull(notificationWithAvatar(original.copy(avatarBytes = oldBytes), false, 4L, cache).avatarBytes)

        val freshRef = ref.copy(revision = 2L)
        val fresh = original.copy(avatar = freshRef)
        val freshBytes = byteArrayOf(4, 5)
        assertContentEquals(
            freshBytes, notificationWithAvatar(
                fresh, true, 5L, cache + (NotificationAvatarKey(5L, freshRef) to freshBytes),
            ).avatarBytes,
        )
    }
}
