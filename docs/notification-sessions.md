# Notifications: session & privacy contract

- TDLib notification updates are scoped to a verified `GetMe` and an authorization generation. Unknown
  chat metadata produces neutral fields. Sender lookups only decorate their own user ID, and a late
  lookup cannot publish into another generation. Chat privacy changes, deletions, and edits invalidate
  old previews; secret/protected/disappearing results never expose message text, names, title, or photos.
- OS notifications and message previews are opt-in. The shared core's TDLib options only bound native
  update counts. Android background delivery, account selection and choice UI remain host integration work.
- Android supports the current attached gateway only. A non-persisted token is linked to its exact
  verified session, and opening requires a currently published and known-safe chat, group, notice and
  topic. Old presses and restarted-process requests do not adopt the new session. Swipe dismissal is
  local only. There is no inline reply action, mutable pending intent, remote dismissal, credential,
  or other state-changing Telegram operation from notifications.
- Desktop uses one fixed argv with end-of-options, no shell and no platform route to an external
  executable except the existing `notify-send` launcher. The tray can only raise or close the app.
- Current evidence: synthetic desktop TDLib wire and policy fixtures plus Android ordinary build/startup
  CI. No signed-in account/device handoff, push service, or real Telegram messages were used. This
  companion deliberately does not install a NotificationsWorkspaceHost or wire Android activity routing
  into the app; do not describe the feature as live until the host is integrated and tested.
