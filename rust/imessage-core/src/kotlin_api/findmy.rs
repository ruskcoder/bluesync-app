//! Find My: where the people sharing with this account are, and where its devices are.
//!
//! Ported from OpenBubbles' `findmy_page.dart`, minus AirTag-style items: those live in the
//! end-to-end encrypted Search Party zone, which needs an iCloud Keychain this app never joins.

use std::{path::PathBuf, time::Duration};

use log::warn;
use serde::{Deserialize, Serialize};
use rustpush::{
    APSMessage, AnisetteProvider, IMClient, CircleClientSession, DefaultAnisetteProvider, IdmsMessage,
    LoginState, PersistAccountData, PushError, TokenProvider, TokenProviderState, VerifyBody,
    findmy::{FindMyFriendsClient, FindMyPhoneClient, Follow, FoundDevice, Location},
};
use tokio::sync::broadcast;

use super::{session::{Account, PhoneTarget, Session}, ImError, IncomingEvent, Result};
use crate::api::api;

/// The Apple Account session Find My signed in with, sealed by the keystore.
const ACCOUNT_FILE: &str = "findmy_account.bin";
/// The iCloud tokens that session earned. Presence of this is what makes a login unnecessary.
const TOKENS_FILE: &str = "findmy_tokens.bin";
/// Shares that have arrived and not been accepted yet.
const INVITES_FILE: &str = "findmy_invites.bin";

/// Someone's offer to share their location, kept until the user accepts it.
#[derive(Serialize, Deserialize, Clone)]
struct StoredInvite {
    handle: String,
    url: String,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct FindMyLocation {
    pub latitude: f64,
    pub longitude: f64,
    pub horizontal_accuracy: f64,
    pub timestamp_ms: i64,
    pub address: Option<String>,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct FindMyFriend {
    pub id: String,
    /// The first of these is who they are; there is always at least one from Apple.
    pub handles: Vec<String>,
    pub location: Option<FindMyLocation>,
    /// Apple is still asking their phone, so a location should arrive shortly.
    pub locating: bool,
    /// When they started sharing, in milliseconds since the epoch.
    pub created_ms: i64,
    /// When the share ends, in milliseconds since the epoch. Zero when it does not.
    pub expires_ms: i64,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct FindMyDevice {
    pub id: String,
    pub name: String,
    pub model: Option<String>,
    pub is_mac: bool,
    /// 0 to 1, as Apple reports it.
    pub battery_level: Option<f64>,
    pub location: Option<FindMyLocation>,
}

#[derive(uniffi::Record, Debug, Clone)]
pub struct FindMySnapshot {
    pub friends: Vec<FindMyFriend>,
    /// The people this account is sharing its own location with.
    pub followers: Vec<FindMyFriend>,
    pub devices: Vec<FindMyDevice>,
}

/// Apple was never reached, as opposed to answering with something unreadable.
fn unreachable(error: &PushError) -> bool {
    matches!(error, PushError::RequestError(error) if error.is_connect() || error.is_timeout())
}

/// Kept apart so that a dropped connection can be told from Apple turning the session down.
enum BuildError {
    Push(PushError),
    Other(ImError),
}

impl From<PushError> for BuildError {
    fn from(error: PushError) -> Self {
        Self::Push(error)
    }
}

impl From<ImError> for BuildError {
    fn from(error: ImError) -> Self {
        Self::Other(error)
    }
}

impl From<BuildError> for ImError {
    fn from(error: BuildError) -> Self {
        match error {
            BuildError::Push(error) => error.into(),
            BuildError::Other(error) => error,
        }
    }
}

/// Held between refreshes because each client carries a server context Apple expects back.
struct FindMyClients {
    friends: FindMyFriendsClient<DefaultAnisetteProvider>,
    phone: FindMyPhoneClient<DefaultAnisetteProvider>,
}

/// Everything Find My keeps on the session, including a 2FA exchange that is still in progress.
#[derive(Default)]
pub(crate) struct FindMyState {
    clients: Option<FindMyClients>,
    /// Fully signed in, so it holds the tokens the clients are built from.
    account: Option<Account>,
    /// Logged in with the password, but Apple wants a code before handing out any tokens.
    unverified: Option<Account>,
    circle: Option<CircleClientSession<DefaultAnisetteProvider>>,
    watch: Option<broadcast::Receiver<APSMessage>>,
    /// Set once Apple has texted a code, and required in order to verify it.
    sms_body: Option<VerifyBody>,
}

/// The phone numbers a code can be texted to, or none because Apple has already sent one.
#[derive(uniffi::Record, Debug, Clone)]
pub struct FindMySmsOptions {
    pub targets: Vec<PhoneTarget>,
    pub already_sent: bool,
}

fn location(location: &Location) -> Option<FindMyLocation> {
    // Apple sends a zeroed location for someone it has not heard from yet.
    if location.latitude == 0.0 && location.longitude == 0.0 {
        return None;
    }
    let address = location.address.as_ref().and_then(|address| {
        address
            .formatted_address_lines
            .as_ref()
            .map(|lines| lines.join(", "))
            .or_else(|| address.locality.clone())
    });
    Some(FindMyLocation {
        latitude: location.latitude,
        longitude: location.longitude,
        horizontal_accuracy: location.horizontal_accuracy,
        timestamp_ms: location.timestamp,
        address,
    })
}

fn friend(follow: &Follow) -> FindMyFriend {
    let handles = if follow.invitation_accepted_handles.is_empty() {
        follow.invitation_from_handles.clone()
    } else {
        follow.invitation_accepted_handles.clone()
    };
    FindMyFriend {
        id: follow.id.clone(),
        handles,
        location: follow.last_location.as_ref().and_then(location),
        locating: follow.locate_in_progress,
        created_ms: follow.create_timestamp,
        expires_ms: follow.expires,
    }
}

fn device(found: &FoundDevice) -> Option<FindMyDevice> {
    Some(FindMyDevice {
        id: found.id.clone()?,
        name: found
            .name
            .clone()
            .or_else(|| found.device_display_name.clone())
            .unwrap_or_else(|| "Device".to_string()),
        model: found.model_display_name.clone(),
        is_mac: found.is_mac.unwrap_or(false),
        battery_level: found.battery_level,
        location: found.location.as_ref().and_then(location),
    })
}

impl Session {
    /// Log the saved account back in, which is what fills in its tokens and the DSID every Find My
    /// URL is built from. Deliberately not `login_saved`: that also redoes the IDS sign-in, and
    /// iMessage's registration has no reason to be disturbed by opening a map.
    pub(crate) async fn find_my_login(&self, state: &mut FindMyState) -> Result<Account> {
        if let Some(account) = &state.account {
            return Ok(account.clone());
        }
        // iCloud tokens from an earlier sign-in need no login at all, and so no code.
        if self.find_my_path(TOKENS_FILE).exists() {
            let saved = api::read_gsa_account(self.dir.clone());
            let session = api::read_sealed::<PersistAccountData>(&self.find_my_path(ACCOUNT_FILE));
            if let (Some(mut persisted), Some((_, password))) = (session, saved) {
                // This file's own copy of the password is as old as the session is.
                persisted.hashed_password = password;
                let account =
                    api::restore_account_with(&self.dir, &self.anisette, &self.config, &self.conn, persisted).await?;
                state.account = Some(account.clone());
                return Ok(account);
            }
        }
        // Already logged in and waiting on a code. Every attachment asks this, so logging in again
        // for each would be a burst of logins.
        if state.unverified.is_some() {
            return Err(ImError::FindMyNeedsCode);
        }
        let account = api::restore_account(self.dir.clone(), &self.anisette, &self.config, &self.conn)
            .await
            .ok_or_else(|| ImError::msg("Sign in to an Apple Account to use Find My"))?;
        let login = account
            .lock()
            .await
            .relog(false)
            .await
            .map_err(|error| ImError::msg(format!("Could not sign in to your Apple Account: {error}")))?;

        match login {
            LoginState::LoggedIn => {
                state.account = Some(account.clone());
                Ok(account)
            }
            LoginState::NeedsDevice2FA | LoginState::NeedsSMS2FA => {
                state.unverified = Some(account);
                Err(ImError::FindMyNeedsCode)
            }
            other => Err(ImError::msg(format!("Apple wants another sign-in step: {other:?}"))),
        }
    }

    fn find_my_path(&self, name: &str) -> PathBuf {
        PathBuf::from(&self.dir).join(name)
    }

    /// Forget the saved iCloud tokens, so the next attempt signs in properly. The account file is
    /// left for that sign-in to replace: without tokens beside it, nothing reads it.
    fn forget_find_my_tokens(&self, state: &mut FindMyState) {
        state.account = None;
        let _ = std::fs::remove_file(self.find_my_path(TOKENS_FILE));
    }

    pub(crate) fn find_my_tokens(&self, account: &Account) -> std::sync::Arc<TokenProvider<DefaultAnisetteProvider>> {
        let saved: TokenProviderState =
            api::read_sealed(&self.find_my_path(TOKENS_FILE)).unwrap_or_default();
        let tokens_path = self.find_my_path(TOKENS_FILE);
        TokenProvider::new(
            account.clone(),
            self.config.config(),
            saved,
            Box::new(move |state| {
                if let Err(error) = api::write_sealed(&tokens_path, state) {
                    warn!("could not save Find My tokens: {error}");
                }
            }),
        )
    }

    async fn find_my_dsid(account: &Account) -> Result<String> {
        Ok(account
            .lock()
            .await
            .persisted
            .as_ref()
            .map(|persisted| persisted.dsid)
            .filter(|dsid| *dsid != 0)
            .ok_or_else(|| ImError::msg("Could not sign in to your Apple Account"))?
            .to_string())
    }

    fn stored_invites(&self) -> Vec<StoredInvite> {
        api::read_sealed(&self.find_my_path(INVITES_FILE)).unwrap_or_default()
    }

    fn store_invites(&self, invites: &Vec<StoredInvite>) -> Result<()> {
        Ok(api::write_sealed(&self.find_my_path(INVITES_FILE), invites)?)
    }

    /// File a share announcement, if this push is one. True means the push has been dealt with.
    pub(crate) async fn receive_find_my_invite(&self, client: &IMClient, message: APSMessage) -> bool {
        match rustpush::findmy::receive_mapping_packet(&client.identity, message).await {
            Ok(Some((handle, url))) => {
                let mut invites = self.stored_invites();
                invites.retain(|invite| invite.handle != handle);
                invites.push(StoredInvite { handle, url });
                if let Err(error) = self.store_invites(&invites) {
                    warn!("could not save a location share: {error}");
                }
                true
            }
            Ok(None) => false,
            Err(error) => {
                warn!("could not read a location share: {error}");
                false
            }
        }
    }

    async fn build_find_my(&self, account: Account) -> std::result::Result<FindMyClients, BuildError> {
        let tokens = self.find_my_tokens(&account);
        let dsid = Self::find_my_dsid(&account).await?;

        let config = self.config.config();
        let friends = FindMyFriendsClient::new(
            &*config,
            dsid.clone(),
            tokens.clone(),
            self.conn.clone(),
            self.anisette.clone(),
            false,
        )
        .await?;
        let phone = FindMyPhoneClient::new(
            &*config,
            dsid,
            self.conn.clone(),
            self.anisette.clone(),
            tokens,
        )
        .await?;

        // Both clients got what they asked for, so this session is worth coming back to.
        if let Some(persisted) = account.lock().await.persisted.as_ref() {
            if let Err(error) = api::write_sealed(&self.find_my_path(ACCOUNT_FILE), persisted) {
                warn!("could not save the Find My session: {error}");
            }
        }
        Ok(FindMyClients { friends, phone })
    }

    /// Turn a push into a sign-in event, if that is what it is.
    ///
    /// Apple sends these to every trusted device when someone signs in elsewhere. The code comes
    /// from the attestation provider, and the remote one this app uses cannot make one, so it is
    /// `None` here until a provider that can is in place.
    pub(crate) async fn sign_in_event(&self, message: APSMessage) -> Option<IncomingEvent> {
        let request = match self.idms.handle(message) {
            Ok(Some(IdmsMessage::RequestedSignIn(request)))
            | Ok(Some(IdmsMessage::CircleRequest(_, Some(request)))) => request,
            Ok(Some(IdmsMessage::TeardownSignIn(teardown))) => {
                return Some(IncomingEvent::SignInCancelled { txn_id: teardown.prevtxnid });
            }
            Ok(_) => return None,
            Err(error) => {
                warn!("could not read a sign-in push: {error}");
                return None;
            }
        };
        let code = self.anisette.lock().await.provider.get_2fa_code().await.ok();
        Some(IncomingEvent::SignInRequest {
            txn_id: request.txnid,
            title: request.aps.alert.title,
            body: request.aps.alert.body,
            latitude: request.akdata.lat,
            longitude: request.akdata.lng,
            code: code.map(|code| format!("{code:0>6}")),
        })
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl Session {
    /// Fetch the latest people and devices. [selected_friend] is who Apple should locate actively.
    pub async fn find_my_refresh(&self, selected_friend: Option<String>) -> Result<FindMySnapshot> {
        let mut state = self.find_my.lock().await;
        let state = &mut *state;
        // Building already fetches once, so only a client carried over needs refreshing.
        let fresh = state.clients.is_none();
        if fresh {
            let account = self.find_my_login(state).await?;
            match self.build_find_my(account).await {
                Ok(clients) => state.clients = Some(clients),
                Err(error) => {
                    if !matches!(&error, BuildError::Push(error) if unreachable(error)) {
                        self.forget_find_my_tokens(state);
                    }
                    return Err(error.into());
                }
            }
        }
        let held = &mut state.clients;
        let clients = held.as_mut().expect("built above");
        clients.friends.selected_friend = selected_friend;

        if !fresh {
            let config = self.config.config();
            let refreshed: std::result::Result<(), PushError> = async {
                clients.friends.refresh(&*config).await?;
                clients.phone.refresh(&*config).await
            }
            .await;
            if let Err(error) = refreshed {
                // A context Apple rejected stays rejected, so the next attempt starts clean. Being
                // offline says nothing about the session, and forgetting it costs a password login.
                if !unreachable(&error) {
                    *held = None;
                    self.forget_find_my_tokens(state);
                }
                return Err(error.into());
            }
        }

        let clients = held.as_ref().expect("still held");
        Ok(FindMySnapshot {
            friends: clients.friends.following.iter().map(friend).collect(),
            followers: clients.friends.followers.iter().map(friend).collect(),
            devices: clients.phone.devices.iter().filter_map(device).collect(),
        })
    }

    /// Who has offered to share their location and is waiting to be accepted.
    pub async fn find_my_invites(&self) -> Vec<String> {
        self.stored_invites().into_iter().map(|invite| invite.handle).collect()
    }

    /// Accept someone's offer: from here on they show up among the people sharing with this account.
    pub async fn find_my_accept(&self, handle: String) -> Result<()> {
        let mut state = self.find_my.lock().await;
        let state = &mut *state;
        let mut invites = self.stored_invites();
        let url = invites
            .iter()
            .find(|invite| invite.handle == handle)
            .map(|invite| invite.url.clone())
            .ok_or_else(|| ImError::msg("That location share is no longer available"))?;

        let account = self.find_my_login(state).await?;
        let tokens = self.find_my_tokens(&account);
        let dsid = Self::find_my_dsid(&account).await?;
        let config = self.config.config();
        // The daemon's client, the one OpenBubbles imports through; Apple keeps the result.
        let mut daemon = FindMyFriendsClient::new(
            &*config,
            dsid,
            tokens,
            self.conn.clone(),
            self.anisette.clone(),
            true,
        )
        .await?;
        daemon.import(&*config, &url).await?;

        invites.retain(|invite| invite.handle != handle);
        self.store_invites(&invites)?;
        // The clients held from before know nothing of this until they are built again.
        state.clients = None;
        Ok(())
    }

    /// Ask Apple to show a code on this account's trusted devices.
    pub async fn find_my_send_code(&self) -> Result<()> {
        let mut state = self.find_my.lock().await;
        let account = state
            .unverified
            .clone()
            .ok_or_else(|| ImError::msg("No verification is in progress"))?;
        // Subscribed first: the push answering this can land before the request returns.
        let watch = api::subscribe_conn(&self.conn);
        let (circle, _, _) = match api::send_2fa_to_devices(&account, &self.conn).await {
            Ok(sent) => sent,
            Err(error) => {
                // Too old a login to ask for a code on. The next refresh makes a new one.
                state.unverified = None;
                return Err(error.into());
            }
        };
        state.circle = Some(circle);
        state.watch = Some(watch);
        Ok(())
    }

    /// The numbers Apple will text a code to.
    pub async fn find_my_sms_options(&self) -> Result<FindMySmsOptions> {
        let mut state = self.find_my.lock().await;
        let account = state
            .unverified
            .clone()
            .ok_or_else(|| ImError::msg("No verification is in progress"))?;
        let (numbers, next) = api::get_2fa_sms_opts(&account).await?;
        if let Some(LoginState::NeedsSMS2FAVerification(body)) = next {
            state.sms_body = Some(body);
            return Ok(FindMySmsOptions { targets: Vec::new(), already_sent: true });
        }
        Ok(FindMySmsOptions {
            targets: numbers
                .into_iter()
                .map(|number| PhoneTarget {
                    id: number.id,
                    number: number.number_with_dial_code,
                    last_two_digits: number.last_two_digits,
                })
                .collect(),
            already_sent: false,
        })
    }

    /// Text a code to one of those numbers. Abandons any code already sent to devices.
    pub async fn find_my_send_sms(&self, target_id: u32) -> Result<()> {
        let mut state = self.find_my.lock().await;
        let account = state
            .unverified
            .clone()
            .ok_or_else(|| ImError::msg("No verification is in progress"))?;
        state.watch = None;
        let circle = state.circle.take();
        match api::send_2fa_sms(circle, &account, target_id).await? {
            LoginState::NeedsSMS2FAVerification(body) => {
                state.sms_body = Some(body);
                Ok(())
            }
            other => Err(ImError::msg(format!("Apple did not send a text: {other:?}"))),
        }
    }

    /// Finish the exchange with the code the user read off their device or a text.
    pub async fn find_my_submit_code(&self, code: String) -> Result<()> {
        let mut state = self.find_my.lock().await;
        let state = &mut *state;

        if let Some(body) = state.sms_body.clone() {
            let account = state
                .unverified
                .clone()
                .ok_or_else(|| ImError::msg("No verification is in progress"))?;
            account
                .lock()
                .await
                .verify_sms_2fa(code, body)
                .await
                .map_err(|error| ImError::msg(format!("That code did not work: {error}")))?;
            state.sms_body = None;
            state.account = state.unverified.take();
            return Ok(());
        }

        let (Some(circle), Some(watch)) = (state.circle.as_mut(), state.watch.as_mut()) else {
            return Err(ImError::msg("No verification is in progress"));
        };
        circle.send_code(&code).await?;

        // The same exchange as `api::verify_2fa`, without its IDS sign-in at the end.
        tokio::time::timeout(Duration::from_secs(30), async {
            loop {
                let message = watch
                    .recv()
                    .await
                    .map_err(|error| ImError::msg(format!("Lost the push connection: {error}")))?;
                if let Some(IdmsMessage::CircleRequest(request, _)) = self.idms.handle(message)? {
                    if circle.handle_circle_request(&request).await?.is_some() {
                        return Ok::<_, ImError>(());
                    }
                }
            }
        })
        .await
        .map_err(|_| ImError::msg("Apple did not confirm the code in time"))??;

        state.circle = None;
        state.watch = None;
        state.account = state.unverified.take();
        Ok(())
    }
}
