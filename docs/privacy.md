# Handheld Forge privacy policy

Last updated: November 29, 2026

Short version: Handheld Forge doesn't collect anything about you. No account, no analytics, no ads, no tracking.

## What the app does with data

- **Downloads.** When you make a boot drive, the app downloads the system you picked straight from its publisher: Bazzite (download.bazzite.gg), SteamOS (steamdeck-images.steamos.cloud), CachyOS (iso.cachyos.org and cachyos.org), Ventoy (github.com and api.github.com), or with Labs on, Batocera (updates.batocera.org and mirrors.o2switch.fr) or SystemRescue (system-rescue.org). Like any download, those servers see your IP address and the app's name and version. Their own privacy policies apply to them. The app sends them nothing else.
- **The list of systems.** Once a day, when you open it, the app reads its list of systems from raw.githubusercontent.com. Nothing is sent except the app's name and version. On the desktop, Check for updates reads it again.
- **App updates.** On Android, when you tap Update, the app asks api.github.com for the list of releases and, if you choose to install, downloads the new version from GitHub. Nothing is sent except the app's name and version. It never looks for app updates on its own. On the desktop, Check for updates reads the newest version number from raw.githubusercontent.com and gets the code from github.com.
- **Files you pick.** If you choose a file from your phone, the app reads only that file, and only to write it to your USB drive. It never leaves your phone.
- **USB drives.** The app reads and writes the USB drive you choose, and nothing else.
- **Downloads cache.** Downloaded images are kept in the app's own storage only until a drive is made from them (unless you turn on Keep), or for 14 days unused. Clearing the app's storage or uninstalling deletes them.

The app has no servers of its own and no way to receive data from you. Nothing is shared with or sold to anyone.

## Permissions

- Internet and network state: to download the system and to check you're on Wi-Fi first.
- Notifications and foreground service: to show progress and keep working while a drive is being made.
- USB: Android asks you before the app can use a drive.
- Install apps: only so the Update button can hand a new version of Handheld Forge to Android's installer. Android asks you to allow it first.

## Children

The app isn't aimed at children and collects nothing from anyone.

## Changes and contact

Changes to this policy are published here, in the app's public source code: https://github.com/Ravenor907/Handheld-Forge. Questions: open an issue at https://github.com/Ravenor907/Handheld-Forge/issues.
