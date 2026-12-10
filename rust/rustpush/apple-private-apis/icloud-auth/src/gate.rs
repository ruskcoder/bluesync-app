//! Decides whether the saved password may be sent to Apple again.
//!
//! Apple locks an account that keeps being signed in to with a password it has refused, and refuses
//! the right password too while the account is locked. So one refusal of the saved password is the
//! last: nothing sends it again until the user signs in. The verdict is kept on disk, because the
//! app is restarted far more often than a password changes.

use std::{path::{Path, PathBuf}, sync::Mutex, time::{Duration, SystemTime}};

use log::{error, warn};
use serde::{Deserialize, Serialize};

use crate::{Error, LoginState};

const FILE: &str = "signin_gate.plist";

/// Between saved logins that worked. Tokens outlive this, so asking sooner means something is looping.
const SUCCESS_WAIT: u64 = 5 * 60;
const UNREACHABLE_WAIT: u64 = 60;
const UNREACHABLE_MAX: u64 = 60 * 60;
const REFUSED_WAIT: u64 = 60 * 60;
const REFUSED_MAX: u64 = 24 * 60 * 60;

#[derive(Serialize, Deserialize, Default, Clone)]
struct Gate {
    /// Apple refused the password or the account itself.
    refused: Option<String>,
    until: Option<SystemTime>,
    failures: u32,
}

struct Loaded {
    path: Option<PathBuf>,
    gate: Gate,
}

static GATE: Mutex<Loaded> = Mutex::new(Loaded {
    path: None,
    gate: Gate { refused: None, until: None, failures: 0 },
});

/// Read the verdict kept in `dir`. Call before any saved login.
pub fn open(dir: &Path) {
    let path = dir.join(FILE);
    let mut loaded = GATE.lock().unwrap();
    if loaded.path.as_ref() != Some(&path) {
        loaded.gate = plist::from_file(&path).unwrap_or_default();
        loaded.path = Some(path);
    }
}

/// The saved credential has been replaced, so what Apple thought of the old one no longer matters.
pub fn clear(dir: &Path) {
    let path = dir.join(FILE);
    let _ = std::fs::remove_file(&path);
    let mut loaded = GATE.lock().unwrap();
    loaded.path = Some(path);
    loaded.gate = Gate::default();
}

/// `asked` is true when the user tapped something that can only mean signing in with the saved
/// password, which is worth one try before a wait is over but never after a refusal.
pub(crate) fn check(asked: bool) -> Result<(), Error> {
    let loaded = GATE.lock().unwrap();
    if let Some(reason) = &loaded.gate.refused {
        return Err(Error::SavedSignInRefused(reason.clone()));
    }
    if asked {
        return Ok(());
    }
    if let Some(left) = loaded.gate.until.and_then(|until| until.duration_since(SystemTime::now()).ok()) {
        // Never longer than the longest wait there is: the clock was moved back since.
        if left <= Duration::from_secs(REFUSED_MAX) {
            return Err(Error::SavedSignInWaiting(left.as_secs() / 60 + 1));
        }
    }
    Ok(())
}

pub(crate) fn record(result: &Result<LoginState, Error>) {
    let mut loaded = GATE.lock().unwrap();
    let gate = &mut loaded.gate;
    let wait = match result {
        Ok(state) => {
            gate.failures = 0;
            // A login that wants a code is already held back by whoever is waiting for the code.
            if matches!(state, LoginState::LoggedIn) { SUCCESS_WAIT } else { 0 }
        }
        Err(Error::AuthSrpWithMessage(code, message)) if is_credential_refusal(*code, message) => {
            error!("Apple refused the saved sign-in ({code}); it will not be tried again");
            gate.refused = Some(format!("{message} ({code})"));
            0
        }
        Err(error) => {
            let (base, max) = match error {
                Error::ReqwestError(_) | Error::GsaUnreadable { .. } | Error::ErrorGettingAnisette(_) => (UNREACHABLE_WAIT, UNREACHABLE_MAX),
                _ => (REFUSED_WAIT, REFUSED_MAX),
            };
            let wait = (base << gate.failures.min(10)).min(max);
            gate.failures = gate.failures.saturating_add(1);
            warn!("Saved sign-in failed, not trying again for {wait}s: {error}");
            wait
        }
    };
    gate.until = Some(SystemTime::now() + Duration::from_secs(wait));
    if let Some(path) = &loaded.path {
        if let Err(error) = plist::to_file_xml(path, &loaded.gate) {
            error!("could not save the sign-in gate: {error}");
        }
    }
}

/// Wrong password (-20101, -22406) and locked or disabled account (-20209, -20283, -20751).
///
/// Apple has more codes than these, so the wording counts too. Getting this wrong towards a refusal
/// costs the user one sign-in; the other way costs them their account.
fn is_credential_refusal(code: i64, message: &str) -> bool {
    let message = message.to_lowercase();
    matches!(code, -20101 | -22406 | -20209 | -20283 | -20751)
        || ["password", "locked", "disabled", "security reasons", "incorrect"].iter().any(|word| message.contains(word))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_refusal_outlives_a_restart_until_cleared() {
        let dir = std::env::temp_dir().join(format!("signin-gate-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        clear(&dir);
        assert!(check(false).is_ok());

        // A wait holds the background off, but not a user who asked.
        record(&Ok(LoginState::LoggedIn));
        assert!(matches!(check(false), Err(Error::SavedSignInWaiting(_))));
        assert!(check(true).is_ok());

        record(&Err(Error::AuthSrpWithMessage(-20209, "Account locked".into())));
        assert!(matches!(check(true), Err(Error::SavedSignInRefused(_))));

        // As a new process would find it.
        *GATE.lock().unwrap() = Loaded { path: None, gate: Gate::default() };
        open(&dir);
        assert!(matches!(check(true), Err(Error::SavedSignInRefused(_))));

        clear(&dir);
        assert!(check(false).is_ok());

        // An outage is not a refusal, and its wait grows.
        record(&Err(Error::GsaUnreadable { status: 503, detail: String::new() }));
        assert!(check(true).is_ok());
        assert!(check(false).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
