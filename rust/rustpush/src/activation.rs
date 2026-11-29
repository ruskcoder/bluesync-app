use keystore::{KeystoreAccessRules, KeystoreDigest, KeystorePadding, KeystorePublicKey, KeystoreSignKey, RsaKey};
use openssl::{hash::MessageDigest, nid::Nid, pkey::{PKey, Params}, rsa::{Padding, Rsa}, sign::Signer, x509::{X509, X509Name, X509Req}};
use plist::{Data, Value};
use rand::{seq::SliceRandom, thread_rng};
use rasn::types::Oid;
use regex::Regex;
use reqwest::Version;
use serde::Serialize;
use x509_cert::{attr::AttributeTypeAndValue, der::{Decode, Encode, EncodePem, asn1::{BitString, Null, SetOfVec, Utf8StringRef}, pem::LineEnding}, name::{Name, RdnSequence, RelativeDistinguishedName}, request::{CertReq, CertReqInfo}, spki::{AlgorithmIdentifier, ObjectIdentifier, SubjectPublicKeyInfo}};

use crate::{OSConfig, PushError, util::{KeyPair, KeyPairNew, REQWEST, get_nested_value, plist_to_buf, plist_to_string}};

#[derive(Serialize)]
#[serde(rename_all = "PascalCase")]
pub struct ActivationInfo {
    pub activation_randomness: String,
    pub activation_state: &'static str,
    pub build_version: String,
    pub device_cert_request: Data,
    pub device_class: String,
    pub product_type: String,
    pub product_version: String,
    pub serial_number: String,
    #[serde(rename = "UniqueDeviceID")]
    pub unique_device_id: String
}

#[derive(Serialize)]
#[serde(rename_all = "PascalCase")]
struct ActivationRequest {
    activation_info_complete: bool,
    #[serde(rename = "ActivationInfoXML")]
    activation_info_xml: Data,
    fair_play_cert_chain: Data,
    fair_play_signature: Data
}

macro_rules! include_cert {
    ($name:literal) => {
        (include_bytes!(concat!("../certs/fairplay/", $name, ".crt")), include_bytes!(concat!("../certs/fairplay/", $name, ".pem")))
    };
}

const FAIRPLAY_KEYS: &[(&'static [u8], &'static [u8])] = &[
    include_cert!("4056631661436364584235346952193"),
    include_cert!("4056631661436364584235346952194"),
    include_cert!("4056631661436364584235346952195"),
    include_cert!("4056631661436364584235346952196"),
    include_cert!("4056631661436364584235346952197"),
    include_cert!("4056631661436364584235346952198"),
    include_cert!("4056631661436364584235346952199"),
    include_cert!("4056631661436364584235346952200"),
    include_cert!("4056631661436364584235346952201"),
    include_cert!("4056631661436364584235346952208"),
];

fn fairplay_sign(key: &[u8], data: &[u8]) -> Result<Vec<u8>, PushError> {
    let key = PKey::private_key_from_der(key)?;

    let mut signer = Signer::new(MessageDigest::sha1(), &key)?;
    signer.set_rsa_padding(Padding::PKCS1)?;
    Ok(signer.sign_oneshot_to_vec(data)?)
}

pub async fn activate(os_config: &dyn OSConfig) -> Result<KeyPairNew<RsaKey>, PushError> {
    let key = RsaKey::overwrite(&format!("activation:{}", os_config.get_serial_number()), 1024, KeystoreAccessRules {
        signature_padding: vec![KeystorePadding::PKCS1],
        digests: vec![KeystoreDigest::Sha1],
        can_sign: true,
        ..Default::default()
    })?;

    let public_key = SubjectPublicKeyInfo::from_der(&key.get_public_key()?).unwrap();
    let request = CertReqInfo {
        version: x509_cert::request::Version::V1,
        subject: RdnSequence(vec![
            RelativeDistinguishedName(SetOfVec::from_iter([
                AttributeTypeAndValue {
                    oid: ObjectIdentifier::new("2.5.4.3").unwrap(),
                    value: Utf8StringRef::new("Client Push Certificate").unwrap().into(),
                }
            ]).unwrap())
        ]),
        public_key,
        attributes: SetOfVec::new(),
    };

    let req_info = request.to_der().unwrap();

    let sign = key.sign(KeystoreDigest::Sha1, KeystorePadding::PKCS1, &req_info)?;

    let result = CertReq {
        info: request,
        algorithm: AlgorithmIdentifier {
            oid: ObjectIdentifier::new("1.2.840.113549.1.1.5").unwrap(),
            parameters: Some(Null.into()),
        },
        signature: BitString::from_bytes(&sign).unwrap(),
    };
    
    let csr = result.to_pem(LineEnding::LF).unwrap();

    let activation = os_config.build_activation_info(csr.into_bytes());
    let activation_bytes = plist_to_buf(&activation)?;

    #[derive(Serialize)]
    #[serde(rename_all = "kebab-case")]
    struct FormBody {
        activation_info: String,
    }

    // Note on cert expiry: do NOT gate on it. The embedded chain is expired by the calendar — the
    // leaf lapsed Oct 2024 and the "Apple iPhone Device CA" above it back in 2014 — yet activation
    // worked for years, so albert does not check the chain's notAfter at all. Expiry is a red herring
    // here; what kills a cert is Apple refusing its identity server-side (SIGNATURE_VERIFICATION_FAILED).

    // Apple keeps only some of the certs accepted at a time and burns the rest; a dead one is refused
    // with SIGNATURE_VERIFICATION_FAILED. Signing with a single random cert therefore makes sign-in
    // fail at random whenever it draws a dead one, while other attempts (and other accounts) that draw
    // a good cert succeed. Try each cert, in random order, until Apple accepts one; only give up once
    // every one has been refused, or a refusal is not about the signature (a bad device identity, a
    // rate limit), which another cert would not fix.
    let mut order: Vec<usize> = (0..FAIRPLAY_KEYS.len()).collect();
    order.shuffle(&mut thread_rng());

    let mut last_err: Option<PushError> = None;
    for idx in order {
        let (fair_play_cert_chain, fair_play_key) = FAIRPLAY_KEYS[idx];

        let fair_play_signature = fairplay_sign(fair_play_key, &activation_bytes)?;

        let request = ActivationRequest {
            activation_info_complete: true,
            activation_info_xml: activation_bytes.clone().into(),
            fair_play_cert_chain: fair_play_cert_chain.to_vec().into(),
            fair_play_signature: fair_play_signature.into(),
        };

        let response = REQWEST
            .post(format!("https://albert.apple.com/deviceservices/deviceActivation?device={}", os_config.get_activation_device()))
            .header("User-Agent", os_config.get_normal_ua("ApplePushService/4.0"))
            .form(&FormBody { activation_info: plist_to_string(&request)? })
            .send().await?;
        let status = response.status();
        let body = response.text().await?;

        // A rejected activation still comes back as a page, just without a certificate in it. Log
        // what Apple said and carry its reason in the error, or every rejection reads the same.
        let rejected = |why: &str| {
            log::error!("albert activation {why} (HTTP {status}): {body}");
            PushError::AlbertCertParseError(albert_reason(&body).unwrap_or_else(|| format!("HTTP {status}, {why}")))
        };

        let protocol = Regex::new(r"(?s)<Protocol>(.*?)</Protocol>").unwrap();
        let Some(captures) = protocol.captures(&body) else {
            return Err(rejected("returned no Protocol"))
        };

        let parsed: Value = plist::from_bytes(captures[1].trim().as_bytes())?;

        let Some(certificate) = get_nested_value(&parsed, &["device-activation", "activation-record", "DeviceCertificate"]).and_then(|v| v.as_data()) else {
            let err = rejected("returned no DeviceCertificate");
            // Only another cert can fix a signature rejection; anything else fails the same way
            // with every cert, so there is no point burning through the rest of the set.
            let signature_rejection = matches!(&err, PushError::AlbertCertParseError(reason) if reason.contains("SIGNATURE_VERIFICATION_FAILED"));
            last_err = Some(err);
            if signature_rejection {
                continue;
            }
            break;
        };

        return Ok(KeyPairNew {
            cert: X509::from_pem(certificate)?.to_der()?,
            private: key
        });
    }

    // Every cert was refused. If that was a signature rejection, the whole embedded set is dead —
    // Apple has burned these identities — so point the maintainer at replacing the certs, not at the
    // code or the activation payload, which are not the problem.
    let err = last_err.unwrap_or_else(|| PushError::AlbertCertParseError("no FairPlay certs available".to_string()));
    match err {
        PushError::AlbertCertParseError(reason) if reason.contains("SIGNATURE_VERIFICATION_FAILED") =>
            Err(PushError::AlbertCertParseError(format!(
                "{reason} — every embedded FairPlay cert was refused, so Apple no longer accepts this \
                 set (it has been revoked/blocked, not expired). Replace certs/fairplay with a current one"
            ))),
        err => Err(err),
    }
}

/// The human-readable reason in a rejected activation, if Apple gave one. Albert answers a refusal
/// with a plist or page carrying an error string under one of a few keys, and the HTML pages put it
/// in the title.
fn albert_reason(body: &str) -> Option<String> {
    // The device-services error page prints `ErrorKey: <SetFontStyle ...>KEY</SetFontStyle>`.
    let error_key = Regex::new(r"ErrorKey:\s*(?:<[^>]*>)?\s*([A-Z0-9_]+)").unwrap();
    if let Some(key) = error_key.captures(body).map(|c| c[1].to_string()) {
        return Some(match key.as_str() {
            "SIGNATURE_VERIFICATION_FAILED" => "the FairPlay certificate this build signs with is no longer accepted (SIGNATURE_VERIFICATION_FAILED)".to_string(),
            _ => key,
        });
    }
    let keyed = Regex::new(r"(?s)<key>(?:ErrorMessage|ErrorDescription|ErrorTitle|Error|message|title)</key>\s*<string>([^<]+)</string>").unwrap();
    let title = Regex::new(r"(?is)<title>([^<]+)</title>").unwrap();
    keyed.captures(body).or_else(|| title.captures(body))
        .map(|c| c[1].trim().to_string())
        .filter(|s| !s.is_empty())
}

