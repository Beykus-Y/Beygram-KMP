# Folder and global search safety

This follow-up builds on #14 without changing that branch or the application routes. It adds user-initiated folder paging and account-bound search requests. It does not join public chats, mark search hits read, or mount new UI while the chat workspace is hidden.

- A folder is loaded only after explicit selection or an explicit page action. `LoadChats` advances the native list; each `GetChats` reconciles the cumulative loaded prefix up to 250 rows. A short successful page is not end-of-list; a native 404 or the window cap closes paging. Per-list positions and pin order remain independent.
- Logout invalidates the search/folder request epoch, cancels pending work, and clears cached rows, cursors and search results. Publishing a title, preview or avatar grant checks the exact active epoch.
- Global message preview needs verified, eligible non-secret chat metadata and a saveable non-ephemeral, unrestricted message. Unknown/protected/ephemeral results do not leak a preview or request sender names. Inputs/results, author hydration, and in-memory result accumulation are bounded.
- The drop-in search host clears stale query results, stops hidden or offline network work, and disposes search state on close. It is not yet attached to the live chat navigation. Mount only inside the visible signed-in workspace; opening a result must not silently join, send, pin or alter any message.
- Fake TDLib checks cover delayed results after account change, fail-closed hidden previews, and short/advance/end pagination. No actual account or server is involved.
