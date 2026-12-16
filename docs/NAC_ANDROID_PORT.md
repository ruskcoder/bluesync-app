# NAC emulation on Android

## Current status

The off-Mac NAC implementation now cross-compiles and packages successfully for Android arm64.
The debug APK contains:

- `lib/arm64-v8a/libimessage_core.so`, rebuilt with the Rust `open-absinthe` emulator port.
- `lib/arm64-v8a/libunicorn.so`, built directly with the Android NDK toolchain for an arm64 host
  and the x86 guest backend needed by `IMDAppleServices.x86_64`.

ELF inspection confirms both libraries are AArch64 shared objects and that `libimessage_core.so`
declares `libunicorn.so` as a runtime dependency. `assembleDebug`, zip alignment verification, and
APK signature verification all pass.

## Build design

`open-absinthe` pins `unicorn-engine` 2.1.5 with only `arch_x86` and `dynamic_linkage`. A small
vendored `unicorn-engine-sys` shim keeps the upstream 2.1.5 FFI declarations and links the prebuilt
library directly. This avoids three unreliable host-build layers on Windows/Android:

- bindgen and host libclang discovery;
- a native `pkg-config` executable;
- cross-compiling Unicorn's QEMU-derived C core through Cargo's generic CMake driver.

The Gradle build defaults to `arm64-v8a` and fails early if a requested ABI lacks a matching
`libunicorn.so`. Add a separately NDK-built Unicorn library before enabling another ABI.

Rebuild Rust and the APK with:

```powershell
.\gradlew.bat assembleDebug -PbuildRust
```

Ordinary APK builds reuse the checked native libraries:

```powershell
.\gradlew.bat assembleDebug
```

## The identity keys Apple's code actually asks for

The first on-device registration failed with `ICLOUD_UNSUPPORTED_DEVICE`, and the cause was in this
emulator rather than in the endpoint being called. The emulated binary reads the machine's identity
through `IORegistryEntryCreateCFProperty`, and it asks for the NVRAM-backed values by their
*fully-qualified* names:

```
4D1EDE05-38C7-4A6A-9CC6-4BCCA8B38C14:ROM
4D1EDE05-38C7-4A6A-9CC6-4BCCA8B38C14:MLB
```

They were registered here as bare `ROM` and `MLB`, so every one of those lookups returned NULL. The
failure is silent: the emulator does not fault, `sign()` returns successfully, and the only symptom
is that Apple refuses the device.

The full list the binary requests, captured by instrumenting the reference implementation:

```
board-id                product-name            IOPlatformSerialNumber
IOPlatformUUID          Gq3489ugfi              Fyp98tpgj
kbjfrfpoJU              IOMACAddress            oycqAZloTNDm
abKPld1EcMni            4D1EDE05-…:ROM          4D1EDE05-…:MLB
```

Note the types, which are not uniform: `board-id` and `product-name` carry a trailing NUL, while
`MLB` does not. `IOPlatformSerialNumber` and `IOPlatformUUID` are CFStrings; the rest are CFData.

Two structural rules also matter, and both were wrong here. Property lookups must fall back to one
flat identity table regardless of which IORegistry entry was opened — the reference returns a fixed
handle for every path and ignores the entry entirely. And `IOServiceGetMatchingService` must return
a usable service for *any* matching class, not NULL for unrecognised ones.

## `CFStringGetMaximumSizeForEncoding` must return the length, not the worst case

The second defect, hidden behind the first. Returning CoreFoundation's true worst case for UTF-8
(`4n + 1`) inflates the validation data to **773 bytes**, because Apple's code sizes a buffer with
this call and then treats that size as the length of the field it embeds. Across the three strings
in an identity — serial (12) and two UUIDs (36 each) — that is 255 bytes of padding. Returning `n`
reproduces genuine output.

This one couples to `CFStringGetCString`: with the buffer now sized to exactly the string length,
refusing to write unless a trailing NUL also fits would fail the call outright. The buffer comes
from the zero-filling allocator and is already terminated, so the NUL is written only where it fits.

## Verifying the emulator without a device

Validation data is **517 bytes**. That is the same length `config_from_activation_payload` keys off
when sniffing a raw blob, and it is the cheapest possible integrity check — `generate_validation_data`
now warns when the length differs, because a short blob means an identifier was dropped.

The measurement that proves it, run against the public reference implementation (pypush's
`emulated/jelly.py` + `nac.py`, driving this same `IMDAppleServices.x86_64` under Unicorn):

| missing identifier | validation data |
| --- | --- |
| none (baseline) | **517 bytes** |
| `4D1EDE05-…:ROM` | 389 bytes |
| `4D1EDE05-…:MLB` | 389 bytes |
| `board-id` | 389 bytes |
| `product-name` | 389 bytes |
| `IOPlatformSerialNumber` | 389 bytes |
| `oycqAZloTNDm` (rom_enc) | 389 bytes |
| `abKPld1EcMni` (mlb_enc) | 389 bytes |
| `IOMACAddress` | 517 bytes — the only non-fatal one |
| `Gq3489ugfi` (serial_enc) | hard failure, `nac_init` returns `-44006` |

So **389 is the signature of a dropped identifier**, whichever one it is, and only a missing
`Gq3489ugfi` announces itself as an error. This matters beyond the emulator shims: if the scanned
Mac's identity itself lacks a field — an Apple Silicon machine may carry no `board-id` and no NVRAM
`ROM`/`MLB` — the result is the same 389-byte blob even with every shim correct.
`generate_validation_data` therefore also logs which `HardwareConfig` fields came through empty.

Reproducing this needs no Apple account and no device — only `pip install unicorn` and network
access to Apple's unauthenticated `id-validation-cert` and `id-initialize-validation` endpoints. It
is the fastest way to check a change to the shims, since the alternative is a full cross-compile and
an on-device registration attempt.

`rust/nac-tests/tests/known_identity.rs` runs the open-absinthe emulator the same way, against the reference's
published identity, and asserts 517. Python's `unicorn` wheel ships a Windows `unicorn.dll` and
import library, which is the easiest thing to point it at:

```powershell
$lib = "$env:APPDATA\Python\Python313\site-packages\unicorn\lib"
$env:UNICORN_LIB_DIR = $lib; $env:PATH = "$lib;$env:PATH"
cargo test --test known_identity -- --nocapture
```

When it disagrees with the reference, two environment variables narrow it down without a debugger:
`ABSINTHE_TRACE_KEYS=1` logs every IORegistry lookup and what was served for it, and
`ABSINTHE_TRACE_CALLS=1` logs every stub call in order. Diffing the latter against the same trace
from the reference is how the string-sizing bug was isolated — the call sequences were identical
across all 248 calls, which ruled out control flow and left a returned value as the only
explanation.

## End-to-end verification: done

**Confirmed working 2026-08-24.** With both emulator defects fixed, registration succeeds on an
arm64 device against a hardware identity scanned once from an `OABS` QR — no Mac reachable, no
relay. The off-Mac model is proven end to end.

If it ever regresses, read the two log lines first: the 517-byte warning from
`generate_validation_data`, and the empty-`HardwareConfig`-field warning next to it. A short blob is
the emulator or the stored identity, and no amount of endpoint or delegate juggling will help.

## Distribution note

`IMDAppleServices.x86_64` is Apple proprietary code and is currently embedded in the Rust library.
The APK should be treated as a personal interoperability build, not redistributed. Unicorn and its
Rust bindings are GPL-2.0; their license is preserved with the vendored binding shim.
