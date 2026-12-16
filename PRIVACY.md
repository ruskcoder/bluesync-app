# BlueSync Privacy Policy

Effective December 16, 2026

BlueSync is an independent, open-source messaging app for Android. This policy explains what
happens to your information when you use it. The source code is public at
https://github.com/ruskcoder/bluesync-app, so everything below can be checked.

## The short version

- BlueSync has no servers of its own and no accounts of its own. The developer does not collect,
  receive, sell or share your data.
- Your messages, contacts, photos and settings are stored on your phone.
- To send and receive messages, BlueSync talks directly to Apple's services with your Apple Account.
- There are no ads, analytics or tracking.

## Information that goes to Apple

To use iMessage and FaceTime, BlueSync signs in to Apple with the Apple Account email and password
you enter, and registers your phone with Apple. Your password goes straight to Apple and is not
stored by BlueSync. Apple then receives what any iMessage or FaceTime client sends: your account
identifiers, the messages, attachments, reactions and calls you send, receipts and typing
indicators, and, if you choose to sync them, your older messages from iCloud. Apple handles this
under its own privacy policy: https://www.apple.com/legal/privacy/

BlueSync is not affiliated with or supported by Apple.

## Information stored on your phone

Conversations, attachments, contacts you have messaged, call history, drafts and settings are kept
in the app's private storage on your device. They leave the phone only when you send something, when
you export a backup or transcript yourself, or as described in this policy. Uninstalling the app or
clearing its data deletes them.

## Device permissions

BlueSync asks for permissions only for the features that need them:

- **Contacts**: to show names and photos and to start conversations. Read on the phone, not uploaded
  anywhere.
- **Microphone and camera**: for voice messages, photos, video, FaceTime calls and scanning the
  setup code.
- **Location**: only when you choose to share your location in a chat. It is sent to the people in
  that chat through Apple.
- **Photos and videos**: to pick media to send.
- **Notifications, calls and background running**: so messages and calls arrive while the app is
  closed.

## Other services the app can contact

Only when you use the feature that needs them:

- **Map tiles** from OpenStreetMap (tile.openstreetmap.org), to draw a shared location. The map
  server sees which tiles are requested and your IP address.
- **Link previews**: when you send a link, the app fetches that web page to build a preview, as a
  browser would.
- **Speech models** from Hugging Face, downloaded once if you turn on voice message transcription.
  Transcription itself runs on your phone.
- **Activation and registration relays**: if you set up with a relay or activation code, the app
  contacts the relay named by that code to obtain device validation data.
- **BlueSync for web**: if you link a browser, messages pass through a relay in encrypted form; the
  relay cannot read them.

## Children

BlueSync is not directed at children under 13.

## Changes

If this policy changes, the new version will be posted at this address with a new effective date.

## Contact

Questions about this policy: open an issue at https://github.com/ruskcoder/bluesync-app/issues
