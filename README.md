# Lean Launcher

A lightweight Android home screen that works "less than realtime": it draws
from its own saved state first and asks the system only when it has to.

## How it starts

1. **App list from disk.** `apps.idx` holds the last-seen list (package,
   activity, label, package update time). The first frame shows every app's
   name with a placeholder: a tinted rounded square with the first letter.
2. **Icons, cheapest first.** Each visible cell asks the icon cache:
   memory, then the cache file, then the system (`LauncherApps`). An icon
   fetched from the system is written to the cache file at once.
3. **System check in the background.** The live app list is read off the main
   thread. The grid and `apps.idx` change only if something actually changed.

## Icon cache file (`icons.pack`)

One contiguous, append-only file of PNG records:
`magic | key | version | length | CRC32 | PNG`.

- The index is rebuilt at start by walking record headers, so there's no
  second file to fall out of step.
- A record cut short by a crash is dropped and the file truncated.
- A damaged record (CRC mismatch) is fetched from the system again.
- Updated apps get a new record; the version (package update time) tells a
  stale icon from a current one.
- Uninstalled apps get a tombstone. The file is compacted once dead bytes pass
  256 KB and outweigh the live ones.

## Low memory

`onTrimMemory` at `BACKGROUND` or worse (and `onLowMemory`) drops every icon
bitmap and the badge map. Cells fall back to placeholders, and the visible ones
reload from `icons.pack` and `badges.dat`, never from the system. `UI_HIDDEN`
only trims the memory cache to half.

The long-press menu has **Drop icons from memory (test)** to force this, and
**Icon cache stats** to show how many icons came from memory, the file and the
system.

## Badges

`BadgeListener` (a notification listener) counts each app's notifications,
skipping ongoing ones and group summaries. The counts are saved to
`badges.dat` and drawn on top of the icon, so a badge never touches the icon
cache. Turn it on with **Badge access** in the long-press menu.

## Build

GitHub Actions builds a debug APK on every push to `main` and publishes it as
a private pre-release (`build-N`). Builds share a debug key, so each one
installs over the last.

Plain Java, no libraries. minSdk 26, targetSdk 37.
