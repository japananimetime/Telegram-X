# Repositories & Branches

## Remotes (local clone `~/Projects/Telegram-X`)
```
fork    git@github.com:japananimetime/Telegram-X.git   # push here (HTTPS fallback if SSH fails)
origin  https://github.com/TGX-Android/Telegram-X.git   # upstream, read-only
```
Upstream `origin/main` was merged in on 2026-12-21 (upstream head of 2026-12-19), see [[Upstream Sync 2026-12]]. Earlier state: as of 2026-09-06 afc was 140 commits ahead and 160 behind.

## Repos
Since the 2026-12 upstream sync only **one** fork repo is needed:

| Repo | Branch | Role |
|---|---|---|
| `japananimetime/Telegram-X` | `all-features-combined` | the app |

`.gitmodules` on `all-features-combined` points every submodule at upstream, including `tdlib` (`TGX-Android/tdlib`, libraries in git-lfs) and `vkryl/td` (`TGX-Android/tdlib-utils`). `tgcalls`/`webrtc` get two local patches at setup time, see [[Build & Environment]].

Kept only for pre-sync branches (`core/upstream-2026-09` and older): `japananimetime/tdlib` (flat snapshots with plain-blob libraries, branches `tgx/tdlib-*`) and `japananimetime/tdlib-utils` (`tgx/td-richmessages-bindings`).

> **Trap:** `fork/main` still points its `tdlib` submodule at commit `a6b22173`, which exists in **no** public repo. `main` does not build from a fresh clone.

## Branch map (on `fork`)
| Branch | What it is |
|---|---|
| `all-features-combined` | **Product / integration branch.** Since 2026-12-21 it is the [[Upstream Sync 2026-12]] tree (upstream main 2026-12-19 + all fork features). Rule from CLAUDE.md: never commit here directly, merge feature branches in. |
| `parity-fixes/2026-06-14` | Last working branch, already fast-forwarded into afc (same head). |
| `main` | Old pile: 196 fork commits on top of a Jan-2026 upstream, diverged from afc (merge-base 2026-01-10). Superseded; keep for history only. |
| `core/tdlib`, `base/tdlib` | The clean core = upstream + TDLib upgrade; feature branches were rebased onto `core/tdlib`. |
| `feature/*` | One branch per feature: `rich-messages`, `mini-apps`, `mini-apps-hardened`, `stories`, `gifts`, `stars`, `premium-billing`, `quotes`, `saved-tags`, `profile-notes`, `playback-speed`, `disposable-voices`, `reactions-improvements`, `voice-transcription`, `native-video-calls`, `community-features` |
| `forum-topics-implementation`, `stories-implementation` | Older feature branches (note: no `feature/` prefix, unlike what the old CLAUDE.md table claims) |
| `fix/post-reconstruction-gaps` | Fix batch after the reconstruction |
| `backup/*` | Pre-migration snapshots of feature branches (`afc-pre-tdlib`, `afc-pre-p18`, `rich-messages-presplit`, ...) |
| `deprecated/*` | NTgCalls call stack; intentionally not merged, see [[DEPRECATED_BRANCHES]] |

afc history shape: 1 commit 2024-08, 5 in 2026-01, 134 in 2026-06 (the reconstruction rebased everything onto the core in June 2026, so blame dates are misleading).

## Day-to-day workflow (from CLAUDE.md)
```bash
git checkout all-features-combined && git pull fork all-features-combined
git checkout -b fix/<topic> 
# ... work, build, test ...
git checkout all-features-combined && git merge fix/<topic>
git push fork all-features-combined   # only when asked / ready
```
Commit messages on afc use `type(scope): summary [#mantis-id]`, e.g. `fix(stories): clamp stale story index [#864]`.

## Working-tree hygiene
- `local.properties`, `keystore/`, `.claude/` toolset are gitignored and machine-specific.
- After any `git submodule update`, re-run the native patch script (see [[Build & Environment]]) or group calls crash on join.
- Generated files in `vkryl/td` (`TdCompileAssert.kt`, `TdUnsupported.kt`, `TdEqualsTo.kt`) are rebuilt by `:app:generateResourcesAndThemes`; never hand-edit, add types in `buildSrc/.../config/TdlibEqualTypes.kt`.
