# Compact chat typography — source mapping

Reference: Android Stable 0.0.9.0, [776251b](https://github.com/Beykus-Y/BeyGram/tree/776251b25e893456757954c0369eefd44b9913b8). Original is read-only. This is a compact chat correction, not a global Material theme or font replacement.

| Role | Original runtime evidence | KMP compact |
|---|---|---|
| Style base | `ui/theme/Type.kt` Material2Typography, Material3Typography, LiquidGlassTypography, each uses `FontFamily.Default` / Android Roboto with `bodyLarge` tracking 0 / +0.5 / −0.05sp and line height 24 / 24 / 21sp | Scoped `CompactChatTypography.kt`. Explicit default family and weight. Prevents M3 tracking leaking into M2 and Glass; retains M3's intentional tracking. |
| Plain/caption body | `PlainMessageWithMeta.kt`, `FormattedMessageText.kt`, `MessageLineSpacing.kt` and default `LocalMessageTextSize`: 16sp with default Normal 1.375, i.e. 22sp; explicit platform family | Same 16/22sp and source tracking, both measured plain and existing caption/extra-body path. |
| Time | `MessageBubbleLayout.kt::BubbleMeta`: 12sp Medium; existing accent 16dp sent/read | 12sp Medium, existing measured same-line fit/baseline or separate row and 16dp check mark. Explicit 16sp line box for the compact 12sp timestamp; wide remains 11/13. |
| Thread header | `ChatTopBar.kt`: 17sp SemiBold title, 13sp status; style inherited | Same sizes and source-family/tracking; keep existing accessible 21/16sp compact line boxes, width allocation, overflow and 48dp hit targets. |
| Composer | `FormattingTextField.kt`: bare editor TextStyle 16/24sp, no inherited body tracking; placeholder Text explicit 16/24sp | 16/24sp, default family/normal weight/zero editor tracking, placeholder follows source style base. |
| List | `ChatsScreen.kt`: header line height headerSize+3, `DesignPresets.kt` source 22/24/26sp title+tracking; rows 16sp title, 12sp time, 14sp subtitle, 12sp badge | Same sizes/weights and style tracking, existing compact row line boxes and measured truncation retained. |
| Date chapter | `FloatingMessageDate.kt::ChatEditorialDateLabel`: 13sp SemiBold inherited source style | Same base text style; native day keys, boundary proof, rails, color contrast and scroll unchanged. |

The old KMP theme provides default Material typography for all three styles. M2 and Glass inherited M3 tracking; Linux also resolves the default family to different system fonts than Android. Android's Default/Signature styles use Source Sans 3, but those styles are not among KMP's three; no font asset copied or redistributed. Wide view explicitly retains its former LocalTextStyle and editor TextStyle.

Verification gates (fresh CI required):
- `CompactThreadParityTest`: exact three style bases, actual composed body/time/title/status layout style, measured bubble positions, inline/fallback time, light/dark images, 320dp / 200% font and wide regression. Existing `CompactNativeHistoryDateAppTest` produces the original editorial seven-message 720×1560 fixture with genuine gateway timing/guard tests.
- `CompactChatTypographyAndroidTest`: same authored seven-message text fixture in actual Android App with offline gateway; asserts Android layout input (family, size, tracking, weight), captures Android Compose pixels, then checks large-font action targets and no message/time overlap; script requires exact instrumentation method success and nonempty PNG in `media-proof-android`. Existing native list and date proof remains active.
- System-font glyph shapes are platform-dependent. A Linux fixture or decorative original screenshot is not an Android physical-device pixel proof. No live Telegram account/device access, no full chat feature/typography settings parity claimed.
