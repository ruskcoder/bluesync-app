# BlueSync

An Android messaging app, written in Kotlin and Jetpack Compose, that works for iMessage.

The protocol runs in a Rust core behind a UniFFI surface (`rust/imessage-core`), with a native
Compose client on top: conversations, replies, tapbacks, edits, unsends, typing indicators,
receipts, groups, attachments, and iMessage games through an OpenPigeon extension host.

This is an independent project. It is not affiliated with, endorsed by, or supported by Apple, and
it can stop working whenever Apple changes its services.

## What this repository does not contain

Apple only registers a client that presents validation data derived from genuine Apple hardware.
The component that computes that data on the phone, from a Mac's identifiers scanned once, is
`open-absinthe` under `rust/rustpush/`: it runs Apple's `IMDAppleServices` binary in an x86 emulator.
Its source is here; **the binary is Apple's and is not**, and neither are the FairPlay certificates
rustpush signs in with. Without the binary, `open-absinthe` builds as a stub
([docs/NAC_ANDROID_PORT.md](docs/NAC_ANDROID_PORT.md) explains how the backend works).

A build made from these sources alone therefore compiles, runs, and does everything else, but cannot
validate by itself: it registers through a **validation relay code** instead, which points at an
agent on a Mac or iPhone that produces validation data on request. See
[docs/IMESSAGE_SETUP.md](docs/IMESSAGE_SETUP.md).

## Linking with a QR code

Install the BlueBubbles desktop app on a Mac, open **Settings → Device → Share Activation Code**,
then scan the QR code from BlueSync's setup screen. The code is read once; afterwards the Mac does
not need to stay on.

## Building

```bash
git clone --recurse-submodules https://github.com/ruskcoder/bluesync-app
```

```bash
./gradlew assembleDebug
```

The first build cross-compiles the Rust core, which takes a while. It needs the Rust toolchain with
the Android targets, `cargo-ndk`, NDK 28.2.13676358, and `protoc` on `PATH`; the details, including
a note for Windows, are in [docs/IMESSAGE_SETUP.md](docs/IMESSAGE_SETUP.md). After changing anything
under `rust/`, rebuild it explicitly:

```bash
./gradlew assembleDebug -PbuildRust
```

## Layout

| Path | What it is |
| --- | --- |
| `app/` | The Android app. |
| `rust/imessage-core/` | The UniFFI layer the app calls into. |
| `rust/` | The Rust protocol core, including `open-absinthe`, the on-device validation backend. |
| `rust/nac-tests/` | Checks the validation backend against a published reference identity. |
| `docs/` | Setup guide and the implementation plan. |

## Credits

BlueSync stands on the work of the [BlueBubbles](https://bluebubbles.app) team and community, whose
tooling makes iMessage on Android possible, including the desktop Mac app used to link BlueSync.

## Contributing

Run this once after cloning, so the pre-commit guard is active:

```bash
git config core.hooksPath .githooks
```

## License

This repository is distributed under the Server Side Public License v1: see [LICENSE](LICENSE).
Third-party components keep their own terms; see [NOTICE.md](NOTICE.md) and the license files
under `rust/`.
