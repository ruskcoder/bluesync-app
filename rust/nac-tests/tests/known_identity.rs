//! The emulator, measured against a known-good identity.
//!
//! Apple's code reads a dozen properties to describe "this machine", and a missing one is silent:
//! the emulator does not fault, it just produces a shorter blob that Apple refuses as an
//! unsupported device. Genuine validation data is 517 bytes, so the length alone catches it.
//!
//! Needs Unicorn and network access to Apple's two unauthenticated validation endpoints:
//!
//! ```text
//! UNICORN_LIB_DIR=<dir containing unicorn.lib/.dll> cargo test --test known_identity -- --nocapture
//! ```

use open_absinthe::nac::{HardwareConfig, ValidationCtx};

/// The published reference identity (a MacBookAir8,1), so this test needs no real Mac.
fn reference_identity() -> HardwareConfig {
    HardwareConfig {
        product_name: "MacBookAir8,1".into(),
        io_mac_address: [56,249,211,108,168,50],
        platform_serial_number: "FVFYL0E8JK78".into(),
        platform_uuid: "79463C0B-E460-53A1-AB04-B16E4BF99F1C".into(),
        root_disk_uuid: "E5F0081D-1456-404C-B0E5-9D088F59483A".into(),
        board_id: "Mac-827FAC58A8FDFA22".into(),
        os_build_num: "22G513".into(),
        platform_serial_number_enc: vec![174,232,68,44,106,68,45,120,90,34,141,83,4,72,69,70,254],
        platform_uuid_enc: vec![99,24,202,44,42,191,178,238,244,247,151,177,168,91,150,49,233],
        root_disk_uuid_enc: vec![198,3,221,206,180,243,17,212,104,154,233,104,173,165,146,97,81],
        rom: vec![159,61,252,178,39,191],
        rom_enc: vec![143,255,155,68,131,72,222,32,70,89,184,16,126,105,60,244,89],
        mlb: "FV9902207HVKN2RA1".into(),
        mlb_enc: vec![223,143,17,250,82,106,115,5,140,239,47,209,68,205,187,193,21],
    }
}

fn apple_cert() -> Vec<u8> {
    let mut body = Vec::new();
    std::io::Read::read_to_end(
        &mut ureq::get("http://static.ess.apple.com/identity/validation/cert-1.0.plist")
            .call().expect("fetching validation cert").into_reader(),
        &mut body,
    ).unwrap();
    let v: plist::Value = plist::from_bytes(&body).expect("cert plist");
    v.as_dictionary().unwrap()["cert"].as_data().unwrap().to_vec()
}

fn apple_session_info(request: Vec<u8>) -> Vec<u8> {
    let mut dict = plist::Dictionary::new();
    dict.insert("session-info-request".into(), plist::Value::Data(request));
    let mut body = Vec::new();
    plist::to_writer_xml(&mut body, &plist::Value::Dictionary(dict)).unwrap();

    // This host serves a chain that does not verify against the public roots — rustpush itself
    // carries Apple's root to talk to it, and the reference implementation simply skips
    // verification. A test that posts one opaque, non-secret blob can do the same.
    let tls = native_tls::TlsConnector::builder()
        .danger_accept_invalid_certs(true)
        .build().unwrap();
    let agent = ureq::AgentBuilder::new().tls_connector(std::sync::Arc::new(tls)).build();

    let mut reply = Vec::new();
    std::io::Read::read_to_end(
        &mut agent.post("https://identity.ess.apple.com/WebObjects/TDIdentityService.woa/wa/initializeValidation")
            .send_bytes(&body).expect("initializeValidation").into_reader(),
        &mut reply,
    ).unwrap();
    let v: plist::Value = plist::from_bytes(&reply).expect("session-info plist");
    v.as_dictionary().unwrap()["session-info"].as_data().unwrap().to_vec()
}

#[test]
fn validation_data_is_full_length() {
    let hw = reference_identity();

    let cert = apple_cert();
    println!("cert: {} bytes", cert.len());

    let mut request = Vec::new();
    let mut ctx = ValidationCtx::new(&cert, &mut request, &hw).expect("nac_init");
    assert!(!request.is_empty(), "nac_init produced no session-info request");
    println!("session-info request: {} bytes", request.len());

    let session_info = apple_session_info(request);
    println!("session-info reply: {} bytes", session_info.len());
    ctx.key_establishment(&session_info).expect("nac_key_establishment");
    let data = ctx.sign().expect("nac_sign");

    println!("validation data: {} bytes, first 16: {:02x?}", data.len(), &data[..16.min(data.len())]);
    assert_eq!(
        data.len(), 517,
        "expected 517 bytes; {} means the emulated code could not read one of the hardware          identifiers and built validation data without it",
        data.len(),
    );
}
