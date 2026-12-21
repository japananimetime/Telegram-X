# Upstream Sync 2026-12

Upstream Telegram X `main` (head of 2026-12-19) merged into the fork. Since 2026-12-21 this tree **is** `all-features-combined` (`212a4800a` at the time of the push). Tracker: MantisBT #1111. Previous sync: [[Upstream Sync 2026-09]].

## Branches
| Branch | Content |
|---|---|
| `sync/upstream-2026-12` | the merge, Java compile fixes, native call code ported to upstream's new tgcalls/webrtc |
| `feature/communities-management`, `feature/community-collapsed-row` | see [[Communities]] |
| `fix/topic-open-at-message` | open a topic at a found message: retry the positioned load before falling back to the end (#1108) |
| `fix/call-bluetooth-release` | release the Bluetooth call device after a call (#1116) |
| `fix/tdlib-submodule-url` | `tdlib` submodule now upstream `TGX-Android/tdlib` |

Also carried over from the old base: topic search, GIF-search exit, the "only you" marker on ephemeral messages, the "not a member" marker in discussion groups.

## What changed underneath
- **TDLib**: official, from upstream `TGX-Android/tdlib` (git-lfs). The community API is official, so the fork snapshot and `td-communities.patch` are gone. The app's TDLib database is upgraded on first start; going back to an older build needs a fresh login.
- **Calls**: upstream's new tgcalls dropped the broadcast/streaming mode. `BuildTgCalls.cmake` and `app/jni/tgvoip/CMakeLists.txt` lost the Streaming sources and the FFmpeg/vpx link; `group_call.cpp` / `tgvoip.cpp` were adapted (`setConnectionMode` takes one argument, `webrtc::VideoSinkInterface`, `AndroidContext(env, nullptr, nullptr, isScreencast)`); the Java capturer is `org.telegram.messenger.voip.VideoCapturerDevice`.
- **Build**: JDK 25, NDK 30, Rust, `-Pabi=` instead of per-ABI tasks, see [[Build & Environment]].
- `GetForumTopics` has a longer signature (`chatId, query, 0, false, false, offsetDate, offsetMessageId, offsetTopicId, limit`).

## Verified
- Debug builds for `x86_64` (emulator) and `arm64` (phone) pass; the app upgrades in place and keeps the login.
- On the phone: a 1:1 voice call, topic search, both markers.
- In the emulator sandbox: topics, communities management, the collapsed community row.

## Not verified / left
- Video calls, camera switch, group video, screen share with the ported call code; a release build; a fresh clone + `git submodule update` of the pushed branch.
- The x86 GIF decoder fix (#1112) was not carried over: upstream rewrote `gif.cpp`, and the crash has not been re-checked on the new code.
- Behaviour points that were resolved in favour of one side during the merge and deserve a look: `UpgradedGiftController`, `GroupCallService`, the forum toggle in `ProfileController`, `InputView` `ignoreDraft`, quotes in `TGMessageText`, `GiftResaleController`.
