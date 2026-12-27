<div align="center">

<img src="docs/readme/logo.png" alt="BlueSync" width="420">

### iMessage and FaceTime on Android

Chat with your iPhone friends in blue bubbles, join their group chats and answer their FaceTime calls.<br>
It talks straight to Apple, and you only need a Mac once, for setup.

[![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-00A838?logo=android&logoColor=white)](#get-started)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack_Compose-7F52FF?logo=kotlin&logoColor=white)](#project-layout)
[![Rust](https://img.shields.io/badge/core-Rust-B7410E?logo=rust&logoColor=white)](#how-it-works)
[![No tracking](https://img.shields.io/badge/tracking-none-555555)](#privacy)
[![License: SSPL v1](https://img.shields.io/badge/license-SSPL_v1-2B6FF0)](LICENSE)
[![Stars](https://img.shields.io/github/stars/ruskcoder/bluesync-app?label=stars&color=E3A008)](https://github.com/ruskcoder/bluesync-app)

**[Get started](#get-started)** · **[Features](#features)** · **[How it works](#how-it-works)** · **[Q&A](#qa)** · **[Build it](#building-from-source)** · **[Web client](https://bluesync.ruskcoder.dev/)**

<img src="docs/readme/tour.webp" alt="A tour of BlueSync: chats, replies and reactions, group chats, FaceTime calls, media, search and themes" width="820">

</div>

## Screenshots

<div align="center">
<table>
<tr>
<td align="center"><a href="docs/readme/01-chats.webp"><img src="docs/readme/01-chats.webp" alt="Chat list with pinned conversations" width="200"></a><br><b>Chats</b><br><sub>pinned faces on top</sub></td>
<td align="center"><a href="docs/readme/02-thread.webp"><img src="docs/readme/02-thread.webp" alt="A conversation with replies and tapbacks" width="200"></a><br><b>Conversations</b><br><sub>replies · tapbacks · receipts</sub></td>
<td align="center"><a href="docs/readme/04-calls.webp"><img src="docs/readme/04-calls.webp" alt="FaceTime call history" width="200"></a><br><b>FaceTime</b><br><sub>voice · video · groups</sub></td>
<td align="center"><a href="docs/readme/08-style.webp"><img src="docs/readme/08-style.webp" alt="Appearance settings" width="200"></a><br><b>Appearance</b><br><sub>bubbles · colors · wallpapers</sub></td>
</tr>
</table>
</div>

<details>
<summary><b>More screenshots</b>: group chats, media, search</summary>
<br>
<div align="center">
<table>
<tr>
<td align="center"><a href="docs/readme/03-groups.webp"><img src="docs/readme/03-groups.webp" alt="A group chat" width="200"></a><br><b>Group chats</b></td>
<td align="center"><a href="docs/readme/06-media.webp"><img src="docs/readme/06-media.webp" alt="Photos and a transcribed voice message" width="200"></a><br><b>Photos and voice messages</b></td>
<td align="center"><a href="docs/readme/07-search.webp"><img src="docs/readme/07-search.webp" alt="Search results across chats" width="200"></a><br><b>Search</b></td>
</tr>
</table>
</div>
</details>

<sub>All names and messages shown are from the app's built-in demo.</sub>

## Get started

> [!TIP]
> Just looking? Open the app and tap **Try without signing in**. You get a demo with sample chats and
> calls, and don't need a Mac or an Apple Account.

**You'll need** an arm64 phone on Android 7.0 or newer, an Apple Account, and a Mac for a few minutes.

1. Install BlueSync. There is no public download at the moment: testers get it through Google Play, and anyone can [build it from source](#building-from-source).
2. On a Mac, install [OpenBubbles](https://github.com/OpenBubbles) and open **Settings → Device → Share Activation Code**.
3. In BlueSync, scan the QR code, or paste the code by hand.
4. Sign in with the Apple Account you use for iMessage, and enter the verification code.
5. Let BlueSync run in the background, so messages arrive while it's closed.

The code is read once. After that the Mac can be switched off.

> [!IMPORTANT]
> Signing in needs BlueSync **1.11 or newer**. Apple refuses sign-ins from earlier versions.

<details>
<summary><b>Moving from another phone?</b></summary>
<br>

Create a backup on the old phone under **Settings → Storage and data → Backup and restore**, then
choose **Restore from a backup** on the new phone's setup screen. The backup carries the Mac's
identity and your Apple Account, so there is no code to scan. Keep the file private.

</details>

<details>
<summary><b>Messages arriving late?</b></summary>
<br>

Some phones stop apps in the background. Open **Settings → Connection** in BlueSync, check **Battery
optimization**, and use **Reconnect now** to replace the connection to Apple.

</details>

## Features

| | | |
| :---: | :---: | :---: |
| **Conversations**<br><sub>replies, tapbacks, edit, unsend</sub> | **Groups**<br><sub>name them, add and remove people</sub> | **FaceTime**<br><sub>voice, video, group calls</sub> |
| **Media**<br><sub>photos, video, files, Genmoji</sub> | **Voice messages**<br><sub>transcribed on your phone</sub> | **iCloud history**<br><sub>bring in older messages</sub> |
| **Search**<br><sub>every chat, jump to the match</sub> | **Web client**<br><sub>end-to-end encrypted</sub> | **Games**<br><sub>through OpenPigeon</sub> |

Open a section for the full list:

<details>
<summary><b>Messaging</b></summary>

- Replies, tapbacks, edits, unsends and mentions
- Typing indicators, and delivered, read and played receipts
- Bubble and full-screen message effects
- Polls, stickers, Genmoji and link previews
- Send later, drafts and forwarding
- Reply and mark as read from the notification
- Transcript export, for one chat or all of them

</details>

<details>
<summary><b>FaceTime</b></summary>

- Voice and video calls with iPhones
- Group calls, including ones already in progress
- Screen sharing
- Floating video you can resize
- Optional call recording, saved to an album on your phone
- Call history with missed and declined calls

</details>

<details>
<summary><b>Photos, video and voice</b></summary>

- Photos, videos and files, with a built-in viewer and photo markup
- Voice messages with a waveform
- Transcription with a speech model that runs on the phone

</details>

<details>
<summary><b>Look and feel</b></summary>

- Compact, Rounded and Glass bubble styles
- Light and dark themes, accent colors and wallpapers
- Pinned conversations in a grid above the list
- A home screen widget and floating chat bubbles

</details>

<details>
<summary><b>Apple services</b></summary>

- Older messages from Messages in iCloud
- Find My: your devices, and people who share with you

</details>

<details>
<summary><b>Privacy and backup</b></summary>

- App lock, and an option to hide message text in notifications
- Blocked contacts
- Encrypted backup and restore

</details>

<details>
<summary><b>Web and games</b></summary>

- Link a browser at [bluesync.ruskcoder.dev](https://bluesync.ruskcoder.dev/) from **Settings → Web**. Your phone does the sending, so it has to stay connected.
- Send and play iMessage games by installing [OpenPigeon](https://github.com/OpenBubbles/OpenPigeon) alongside BlueSync.

</details>

## How it works

```mermaid
flowchart LR
    Mac["Your Mac"] -. "QR code, once" .-> App
    subgraph Phone["Your Android phone"]
        App["BlueSync app<br>Kotlin + Compose"] <--> Core["Protocol core<br>Rust"]
    end
    Core <--> Apple["Apple<br>iMessage + FaceTime"]
    Apple <--> Friends["Your friends' iPhones"]
    App <-. "optional, encrypted" .-> Web["Web client"]
```

Apple only registers a client that can present validation data derived from genuine Apple hardware.
BlueSync reads a Mac's identifiers once from the QR code, then computes that data on the phone. From
there the Rust core speaks to Apple directly, with no BlueSync server carrying your messages. Signing in
also uses a third-party *anisette* server, which supplies device data Apple asks for and never sees
your Apple Account or password.

[docs/NAC_ANDROID_PORT.md](docs/NAC_ANDROID_PORT.md) covers the validation backend in detail.

## Privacy

- No ads, analytics or tracking, and no BlueSync account.
- Messages, contacts and settings are stored on your phone.
- Messages go to Apple from your phone, under your own Apple Account.
- If you link a browser, messages pass through a relay that can't read them.

The [privacy policy](PRIVACY.md) lists every service the app can contact, and when.

## Q&A

<details>
<summary><b>Does the Mac have to stay on?</b></summary>
<br>
No. The activation code is read once and the Mac isn't contacted again. The exception is a
<i>relay</i> code, which points at a Mac or iPhone that has to be reachable whenever your phone
registers.
</details>

<details>
<summary><b>I don't have a Mac. Can I still use it?</b></summary>
<br>
You need access to one for a few minutes, and it can be borrowed. Without one you can still try the
demo.
</details>

<details>
<summary><b>Can I use my phone number for iMessage?</b></summary>
<br>
No. Apple doesn't accept phone number registration from this app, so people reach you at your Apple
Account's email address.
</details>

<details>
<summary><b>Is this made by Apple?</b></summary>
<br>
No. BlueSync is independent and isn't affiliated with, endorsed by or supported by Apple. It can stop
working whenever Apple changes its services.
</details>

<details>
<summary><b>Something broke. Where do I report it?</b></summary>
<br>
<a href="https://github.com/ruskcoder/bluesync-app/issues">Open an issue</a> with your BlueSync
version and what you were doing. You can save logs from <b>Settings → Help</b>; read through them
before posting them publicly.
</details>

## Building from source

> [!NOTE]
> This repository leaves out Apple's `IMDAppleServices` binary and the FairPlay certificates used for
> sign-in, because they aren't ours to publish. A build from these sources alone compiles and runs,
> but can't validate by itself: it needs a **registration relay code** in place of a Mac's QR code.

You need JDK 17, the Rust toolchain with the `aarch64-linux-android` target, `cargo-ndk`, NDK
28.2.13676358, and `protoc` on your `PATH`.

```bash
git clone --recurse-submodules https://github.com/ruskcoder/bluesync-app
```

```bash
./gradlew assembleDebug
```

The first build cross-compiles the Rust core, which takes a while. Later builds reuse it, so after
changing anything under `rust/`, rebuild it explicitly:

```bash
./gradlew assembleDebug -PbuildRust
```

### Project layout

| Path | What it is |
| --- | --- |
| [`app/`](app) | The Android app, in Kotlin and Jetpack Compose |
| [`rust/imessage-core/`](rust/imessage-core) | The UniFFI layer the app calls into |
| [`rust/rustpush/`](rust/rustpush) | The protocol core, including `open-absinthe`, the on-device validation backend |
| [`rust/nac-tests/`](rust/nac-tests) | Checks the validation backend against a published reference identity |
| [`docs/`](docs) | Technical notes and the images on this page |
| [`store/`](store) | Store listing, and the script that renders its artwork and this page's |

## Contributing

Issues and pull requests are welcome. Run this once after cloning, so the pre-commit guard is active:

```bash
git config core.hooksPath .githooks
```

## Credits

BlueSync stands on the work of the [BlueBubbles](https://bluebubbles.app) and
[OpenBubbles](https://github.com/OpenBubbles) teams and communities, whose tooling and protocol work
make iMessage on Android possible.

- The protocol core is a modified copy of [rustpush](https://github.com/OpenBubbles/rustpush), by the
  OpenBubbles developers.
- The on-device validation backend is ported from [pypush](https://github.com/JJTech0130/pypush), and
  runs on the [Unicorn](https://github.com/unicorn-engine/unicorn) CPU emulator.

[NOTICE.md](NOTICE.md) lists what was taken from where, and what was changed.

## License

Distributed under the Server Side Public License v1: see [LICENSE](LICENSE). Third-party components
keep their own terms; see [NOTICE.md](NOTICE.md) and the license files under `rust/`.

<div align="center">
<br>
<a href="#get-started"><b>Get started</b></a> · <a href="https://github.com/ruskcoder/bluesync-app/issues"><b>Report a problem</b></a>
</div>
