# Chat profiles and shared items

This branch is the safety companion to #25, not an app-entry merge. Mount `ScopedProfileWorkspace`
only for the visible profile. Back must dispose it, and account/chat revision changes discard the
prior profile, pending external confirmation and all tab results. The staged integration may
supply callbacks to open the **original message** and explicitly confirmed HTTPS URLs.
With no callbacks the rows are informational, not dead link/play buttons. No local paths, new
download grants, browser calls, or background file loads are issued by profile tabs.

The gateway requires an authorized account and an exact TDLib chat match. Shared media and counts
are withheld for unknown, secret, or protected chat scopes. Folder/group members require a fresh
TDLib visibility decision, including `canGetMembers` and `hasHiddenMembers` for supergroups.
No member photo download is granted through the profile path; only the chat's standard avatar
may use its existing safe loader. Media results are clipped, bounded and omit foreign-chat,
non-saveable, restricted, ephemeral, spoiler, edited/deleted and unspecified message kinds.
Edited results stay withheld conservatively during their tracked revision; existing chat history
and its ordinary viewer are unchanged. Raw TDLib counts may include unrendered entries, so the
scoped live screen does not display them as counts of eligible previews.

Links are only TDLib URL entities parsing as conservative HTTPS DNS names, with no userinfo,
special scheme, custom port, numeric hosts or password-like URLs. The UI shows the verified
host in a confirmation dialog before any external callback; it neither resolves nor opens a URL
by itself. A Safe HTTPS decision is syntactic, not an endorsement of the destination.

Verification here is credential-free, with typed TDLib fixture and existing Android/Desktop
smoke. No user chats, real group membership, live device, desktop installer or external browser
was accessed for this branch.
