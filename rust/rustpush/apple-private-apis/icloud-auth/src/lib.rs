pub mod anisette;
mod client;
pub mod gate;
use std::fmt::Display;

pub use client::{AppleAccount, PersistAccountData, FetchedToken, LoginState, TrustedPhoneNumber, AuthenticationExtras, VerifyBody, CircleSendMessage, GenerateVerificationTokenRequest};
pub use omnisette::{LoginClientInfo, default_provider, ArcAnisetteClient, DefaultAnisetteProvider};



use thiserror::Error;
#[derive(Debug, Error)]
pub enum Error {
    #[error("Failed to parse the response")]
    Parse,
    #[error("Failed to authenticate.")]
    AuthSrp,
    #[error("Failed to have a happy birthday!.")]
    HappyBirthdayError,
    #[error("Apple refused the saved sign-in, so it will not be tried again: {0}. Unlock your Apple Account if it is locked, then sign in again with your current password.")]
    SavedSignInRefused(String),
    #[error("Waiting before signing in to Apple again. Try again in {0} min.")]
    SavedSignInWaiting(u64),
    #[error("The saved password could not be read. Sign in again.")]
    NoSavedPassword,
    #[error("Bad 2fa code.")]
    Bad2faCode,
    #[error("{1} ({0})")]
    AuthSrpWithMessage(i64, String),
    #[error("Please login to appleid.apple.com to fix this account")]
    ExtraStep(String),
    #[error("Apple's servers did not answer the sign-in (HTTP {status}): {detail}")]
    GsaUnreadable { status: u16, detail: String },
    #[error("Failed to parse a plist {0}")]
    PlistError(#[from] plist::Error),
    #[error("Request failed {0}")]
    ReqwestError(#[from] reqwest::Error),
    #[error("Failed getting anisette data {0}")]
    ErrorGettingAnisette(#[from] omnisette::AnisetteError),
    #[error("Disable Advanced Data Protection")]
    FailedGetting2FAConfig,
    #[error("Serde Error")]
    SerdeError(#[from] serde_json::Error),
    #[error("Disable hardware authentication keys and try again!")]
    HardwareKeyError,
    #[error("Bad GSA token header: {0}")]
    BadTokenHeader(String),
    #[error("Bad SPD {0}!")]
    BadSpd(String),
}