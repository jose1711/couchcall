# Security notes and audit

Self-review done on 2026-12-10. It is **not** an independent or complete audit; in particular the
third-party protocol libraries were only spot-checked.

## What was checked

- Known vulnerabilities of all Go modules in the build (OSV database): none after updating
  `golang.org/x/{crypto,net,text}` and `pion/dtls`. Abseil and webrtc-audio-processing were not
  checked against a vulnerability database.
- Source of this repository for credentials, phone numbers and account identifiers: none found.
- `meowcaller` and `hypermeow`: hard-coded network hosts are WhatsApp/Meta ones (plus
  documentation links), no execution of external programs.
- App surface: one exported activity (the launcher), no services, receivers or providers, backups
  disabled. Camera is used only during a video call or while taking a contact picture, the
  microphone only during a call. Leaving the app hangs up and stops the core.

## Fixed during the review

- Vulnerable dependency versions updated.
- Core logging is `info` by default, verbose logging has to be switched on.
- Contact pictures are fetched only over HTTPS (redirects included), size limited, with a
  sanitised file name.
- Account identifiers, call IDs, numbers and URLs are removed from the log unless debug logging
  is switched on.
- Names, history and pictures are deleted when a different account is linked. Data from versions
  which did not record the owner is kept only if a device is still linked at the upgrade.
- A cached profile picture is deleted when WhatsApp says it was removed or is no longer shared
  (checked once a day for shown contacts).
- Binaries no longer contain local build paths.
- The PC test client saved received video without being asked; now only with `-record`.

## Known risks

- **Account ban** – unofficial client, see the warning in the README.
- **Device keys are stored unencrypted** in the app's private storage (`device.db`). Anyone with
  root on the TV, or physical access to an unlocked developer setup, can obtain them. Unlink the
  device in WhatsApp if the TV is sold or lost.
- Contact names of the whole address book are synchronised to the TV by WhatsApp. To hide numbers
  that cannot be called, **all saved numbers** are checked with the WhatsApp server (cached for a
  week), not only the contacts chosen for the TV. Pictures and "about" texts are requested for the
  shown contacts only.
- After unlinking, data stays on the TV until another account is linked. Uninstall the app to
  remove it.
- Third-party code with full access to the linked account: `meowcaller` (young project, parts of
  its video path are marked unvalidated by its authors) and `hypermeow` (a fork of `whatsmeow`).
- `meowcaller` skips certificate verification on the DTLS connection to media relays. Call media
  is additionally encrypted end to end (SRTP).
- The APK is signed with a debug key and meant for sideloading your own build.
- Network debugging on a TV is itself a risk; switch it off when you do not need it.

## Reporting

Open an issue. Do not include logs with phone numbers or account identifiers.
