# Profiles and shared media

Isolated layer for the profile screen and chat shared media.

## Gateway (`composeApp`, commonMain)

Package `com.beykus.beygram.kmp.profiles`:

- `ProfileGateway` — public contract:
  - `chatProfile(chatId)` — loads a private user with `GetUser` + `GetUserFullInfo`, a basic group with
    `GetBasicGroup` + `GetBasicGroupFullInfo`, or a supergroup/channel with `GetSupergroup` +
    `GetSupergroupFullInfo`. Groups also get a member preview.
  - `loadMembers(chatId, offset, limit)` — basic group members or `GetSupergroupMembers` (recent filter).
  - `sharedMediaCounts(chatId)` — `GetChatMessageCount` for Photos/Videos, Files, Music, Links.
  - `sharedMedia(chatId, kind, fromMessageId, limit)` — `SearchChatMessages` with
    `SearchMessagesFilterPhotoAndVideo`, `SearchMessagesFilterDocument`,
    `SearchMessagesFilterAudio` and `SearchMessagesFilterUrl`.
- `TdProfileGateway` — internal TDLib adapter. Raw TDLib objects stay inside it.

Entry point on the wrapper (one added function, no interface change):

```kotlin
val profiles = (gateway as TdGateway).profiles()
```

## UI (`design-ui`, commonMain)

Package `com.beykus.beygram.kmp.ui.profile`:

- `ProfileScreen(profile, selectedTab, tabState, onBack, onTabSelected, onLoadMore, onMemberClick, onItemClick)`
  shows the avatar, name, status / members / admins line, `@username`, bio, member preview for groups,
  and tabs for Shared Media: photo grid (`Media`), files list (`Files`), audio list (`Music`), links list (`Links`).
- UI models: `UiProfile`, `UiProfileMember`, `UiSharedMediaTab`, `UiSharedMediaItem`, `UiSharedMediaTabState`.

## Bridge helpers (`composeApp`, commonMain)

File `ProfileWorkspace.kt`:

- `ProfileInfo.toUiProfile()`
- `ProfileMember.toUiMember()`
- `SharedMediaCounts.toUiCounts()`
- `UiSharedMediaTab.toSharedMediaKind()` / `SharedMediaKind.toUiTab()`
- `SharedMediaPage.appendTo(tabState)`

## Integration points in the main UI

1. Add an `onOpenProfile` callback to the chat header. On click, load `profiles.chatProfile(chatId)`,
   map it with `toUiProfile()` and `sharedMediaCounts().toUiCounts()`, then show `ProfileScreen`.
2. For tabs, call `profiles.sharedMedia(chatId, tab.toSharedMediaKind(), fromMessageId)`, map the
   page with `appendTo(tabState)` and store `page.nextFromMessageId` to load the next page on
   `onLoadMore`. Re-request the first page when the user switches tabs.
3. `onMemberClick` can open the member's user profile via `profiles.chatProfile(memberChatId)` or the
   existing navigation callback. `onItemClick` can jump to `messageId` in the chat feed.
4. Avatars and photo previews use the existing `LocalChatMediaLoader`; the profile gateway issues
   media refs through the same media allowlist as the chat feed.
