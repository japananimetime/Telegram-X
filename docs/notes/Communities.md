# Communities

Telegram **communities** group supergroups, channels and bots under one umbrella (a community is a channel-type object on the server). On `all-features-combined` since the [[Upstream Sync 2026-12]].

## TDLib support
The community API is **official** in the TDLib pinned since the 2026-12 sync; the app uses no fork patch. Functions in use: `getJoinedCommunities`, `getCommunityFullInfo`, `createCommunity`, `deleteCommunity`, `setCommunityName`, `addCommunityChat`, `removeCommunityChat`, `getCommunityAddChatRequests`, `processCommunityAddChatRequest(s)`, `getCommunityAdministrators`, `setCommunityMemberAdministratorRights`, `getCommunityBannedMembers`, `toggleCommunityMemberIsBanned`, `setCommunityPermissions`, `setCommunityNotificationSettings`, `toggleCommunityAreChatsCollapsed`.

Things learned against the live server:
- There is no `setCommunityChatIsHidden`. Who can see a chat is chosen in `addCommunityChat`; calling it again for a chat already in the community returns `#400: PEER_LINK_NOT_MODIFIED`, so the app offers no Hide/Show afterwards.
- `setCommunityMemberAdministratorRights` with all rights false dismisses the administrator.
- `setCommunityPermissions` needs `canBanMembers`.
- `Community.areChatsCollapsed` is only stored: TDLib has no chat list for it, the client hides the chats itself (see below).

History: before the sync these calls came from a temporary `td-communities.patch` in the fork `japananimetime/tdlib` (call sites were marked `FORK-TDLIB`). Patch, marker and fork snapshot are no longer used.

Not done yet: community photo, search inside a community, per-member joined chats, paging/search of the banned list.

## App code
| File | Role |
|---|---|
| `ui/CommunityController.java` | community screen: photo/name/role, rename, chats (tap = open / remove), administrators and banned lists, permissions, notifications, "show as one entry", delete, entry to requests |
| `ui/CommunityMembersController.java` | administrators (edit rights, dismiss) and banned members (unban) |
| `ui/CommunityAddChatController.java` | pick a chat to add; with no community id it creates a new community |
| `ui/CommunitiesController.java` | "My communities" (drawer → Communities), `getJoinedCommunities` |
| `ui/CommunityAddChatRequestsController.java` | pending add-chat requests: approve/decline, all at once |
| `ui/ProfileController.java` | "Community" row (supergroups, channels, bots in a community); ⋮ Create community / Add to community / Remove from community for owned chats & editable bots |
| `ui/SharedMembersController.java` | member long-press → "Ban from community" when the chat is in a community and you have `can_ban_members` |
| `telegram/TdlibCache.java` | upstream cache + fork `subscribeToCommunityUpdates` / `unsubscribeFromCommunityUpdates` |
| `data/DoubleTextWrapper.java` | `setPhoto(ChatPhotoInfo)` for non-chat avatars (community photo) |
| `telegram/CollapsedCommunities.java` | which communities are collapsed (`areChatsCollapsed`) and which chats they hide; one `getJoinedCommunities` + one `getCommunityFullInfo` per collapsed community, then updates only |

Gotchas: `createCommunity` on a **basic group upgrades it to a supergroup** (the create dialog warns). Adding a chat you can't approve yourself becomes a request to the community admins. There is no server call to list community members, so bans and promotions are issued from a chat's member list; banning from the community also removes the person from its chats.

## Collapsed community = one row in the main chat list
TDLib only stores `Community.areChatsCollapsed`: chat positions do not change and there is no chat list for it, so the client hides the chats itself.

* `Tdlib.collapsedCommunities()` (lazy) publishes an immutable `State`: collapsed community ids + sorted hidden chat ids. A community counts only when `haveAccess`, the flag is set and the user is creator/admin/member, and only once its full info (the chat ids) is known.
* Hiding happens in `TdlibChatListSlice.setHiddenChatIds` (TDLib thread), not in the adapter: the slice already translates list indexes for the adapter. While something is hidden the slice is "source list minus hidden chats, same order" and maps an index as `sourceIndex - hiddenBefore`. It does **not** use the binary search by stored order that `ChatFilter` slices use: stored orders go stale, because the source list reports nothing when an order changes without an index change. With nothing hidden the slice takes its old code path.
* `ChatsAdapter` keeps the rows in `chats` right after the Archive row (`headerCount()` replaces the old `hasArchive ? i + 1 : i`). A row is a `TGChat` in community mode (`isCommunity()`, `chat == null` like the archive row) and reports `isPinnedOrSpecial() == true`, so it sits in the pinned block and the gap / scroll-to-top math in `ChatsController` needs no change.
* Only `ChatsController` for `ChatListMain` without `ChatFilter` and without a picker does this (`needCollapsedCommunities()`). Archive, folders, search and pickers still show every chat.
* Row content: name, photo or letters, titles of its chats that are in the main list (unread ones highlighted, like Archive), time of the newest message, badge = number of chats with unread messages (muted style when all of them are muted). Tap opens `CommunityController`, long-press offers "Show chats separately".
* "Select all" and pinned-chat reordering skip / preserve hidden chats (`ChatsController.isCollapsedChat`).
