# Open Absinthe

Computes Mac validation data from a stored hardware identity.

`src/emulator.rs` loads Apple's `IMDAppleServices` (OS X 10.8.5) into a Unicorn x86 emulator, shims
the IOKit and system calls it makes to describe "this machine" from the stored identity, and calls
its validation functions. [docs/NAC_ANDROID_PORT.md](../../../docs/NAC_ANDROID_PORT.md) explains how.

The binary is Apple's copyright and is not in this repository. It is embedded at compile time from
`IMDAppleServices.x86_64` next to this README (gitignored). The `emulator` feature compiles the
backend and needs that file; Gradle turns it on when the file is present. Without the feature, the
public interface (`nac::HardwareConfig`, `nac::ValidationCtx`, `AbsintheError`) has a stub behind it:
every validation call returns an "unavailable" error, and the app registers through a validation
relay instead.
