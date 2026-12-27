# Compact chat timeline date chapters — Android 0.0.9.0

Reference is read-only Beykus-Y/BeyGram@776251b25e893456757954c0369eefd44b9913b8. 
Production `FloatingMessageDate.kt:104–168`, `ChatTimelineList.kt:146–160`, `DesignPresets.kt`:
a calendar chapter belongs to the first known message of the day, not to an extra lazy-list index.
The initial incomplete page must not assert the beginning of a day. Production uses a matte 7%-accent face,
13sp semibold label, 12/6dp inset, 8dp vertical separation, 5dp accent dot and 1dp rails when 
width >=310dp and font scale <=1.3, style-specific 4dp (Classic) / 17dp (M3, Glass) corner radius.
The actual [reference StylePreview screenshot](https://github.com/Beykus-Y/BeyGram/actions/runs/50903413908/artifacts/17482683031)
is the appearance preview (Anna, Today, message and reply/media sample, 360dp×780dp @2x); its 11sp
decorative date chip is not the production timeline's chapter. The KMP implementation follows production source,
not that preview-only chip.

KMP uses the already returned TDLib Message.date via TextRow.sentAtEpochSeconds, a single local-calendar context per
projection and chronological visible rows, with no new native calls, account/secret metadata lookup, archive storage or
media permissions. Internally stable local-day keys are distinct from the user-readable label. Unknown/malformed
time and deleted/memory-only rows cannot manufacture chapters; missing date breaks evidence. Same-direction compact
groups break across date/unknown boundaries. Initial date is shown only after a real empty older history page proves
the beginning (lost on disjoint/ clipped windows); disabled paging alone isn't proof. Same lazy keys, indices, pin/search
jumps and composer callbacks remain; only compact rows wrap the dates. Wide layout unchanged.

## Tests and evidence

- Original production electronic chapter geometry; compact three styles/light-dark test verifies actual row position,
  1dp rails at ordinary dimensions/hidden at 200% font, no click action, stable scrolling by message id.
- Native fixture renders actual App on a 720×1560 desktop Compose surface with explicit density 2 (360dp×780dp),
  original editorial debug fixture's seven Russian message texts, two real native timestamp days, no pretend unread
  marker. It exercises incomplete/complete native history and chat switch; rendered PNG is captured from the active root,
  not a fabricated drawing. Exact visual CI artifact and actual pixel review pending.
- Calendar tests include timezone day transition, year crossing, unknown and deleted rows. Timeline tests cover
  invalidation after cap/gap and historical windows. Local compile/runtime not claimed; exact CI pending.

## Remaining differences

This is date chapters, not floating-scroll-date overlay, sender-name/group avatars, unread separator, actual quote
rendering, service bubbles, original wallpapers/transitions, or complete screen pixel parity. The original fixture's
unread boundary is deliberately not simulated. Real group author labels require safe owner-scoped TDLib sender/user
metadata currently absent from TextRow. Unknown author names and protected metadata are never fabricated. No physical
Android, live Telegram or protected content was used.
