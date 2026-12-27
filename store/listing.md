# BlueSync: Play Store listing

Paste-ready text for Play Console → Grow users → Store presence → Main store listing.
Limits: app name 30, short description 80, full description 4000.

## App name

BlueSync

## Short description

iMessage on Android: chats, groups and FaceTime. Requires a Mac for setup.

## Full description

Message and call your friends on iPhone, right from your Android phone.

- Use iMessage from your Android device
- Your messages go straight to Apple, and the Mac is only needed once
- Reply to messages, react with tapbacks, edit and unsend
- See typing indicators, delivered and read receipts
- Send photos, videos, files, voice messages and Genmoji
- Create and manage group chats: name them, add and remove people
- Call your friends on FaceTime, with voice or video
- Answer FaceTime calls and join group calls already in progress
- Sync your older messages from iCloud
- Search every chat and export transcripts
- Pin your favourite conversations
- Light and dark themes, built natively for Android

Requirements:
- An Apple Account
- One-time access to a Mac to activate the app

Not affiliated with or supported by Apple. iMessage and FaceTime are trademarks of Apple Inc.

Links:
- Source code: https://github.com/ruskcoder/bluesync-app
- Privacy policy: https://github.com/ruskcoder/bluesync-app/blob/main/PRIVACY.md

Sensitive permissions:
- Microphone and camera: only for FaceTime calls, voice messages, video and scanning the setup code.
- Location: only when you choose to share your location in a chat.
- Contacts: to show your contacts' names and photos in chats.
- Calls: so FaceTime calls ring and show like normal phone calls.

iMessage on Android. Requires a Mac for setup.

## Release notes (first release)

First release on Google Play: iMessage chats, groups, FaceTime calls and iCloud message sync.

## Store settings

- App or game: App
- Category: Communication
- Tags (pick up to 5): Messaging, Chat, Video calling, Group chat, SMS & MMS
- Free or paid: Free
- Contains ads: No
- Privacy policy URL: **needed** (the app handles Apple Account sign-in and message content, so Play requires one)

## Graphics

| Asset | Play requirement | File |
| --- | --- | --- |
| App icon | 512 × 512 PNG, ≤ 1 MB | `out/icon-512.png` |
| Feature graphic | 1024 × 500 PNG/JPG, ≤ 15 MB | `out/feature-graphic.png` |
| Phone screenshots | 2–8, 9:16, 1080 × 1920 | `out/screenshots/*.png` |

## Updating the screenshots

Save each phone screenshot as `shots/<id>.png`: `01-chats`, `02-thread`, `03-groups`, `04-calls`,
`06-media`, `07-search`, `08-style`. Then run `python render.py screens`. A slide with
no screenshot yet shows its dashed placeholder. Headlines and captions live in `src/screenshot.html`.
