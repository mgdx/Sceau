# Google Play listing and declarations

Ready-to-paste answers for Play Console, first publication of `io.github.mgdx.sceau` (decision D59). Build, signing and upload of the bundle: `docs/release.md` §7. Keep these answers in sync with the app: any new permission, network access or stored data changes them.

## 1. Create the app

| Field | Value |
|---|---|
| App name | `Sceau` |
| Default language | English (United States) – en-US |
| App or game | App |
| Free or paid | Free (cannot be changed to paid later) |

## 2. Store listing

Main store listing, then *Manage translations* → add at least French (France) – fr-FR. The other 43 languages of `fastlane/metadata/android/` can be added the same way; all texts are within Play's limits (title 30, short description 80, full description 4000 characters).

| Field | Source |
|---|---|
| App name | `fastlane/metadata/android/<locale>/title.txt` |
| Short description | `…/short_description.txt` |
| Full description | `…/full_description.txt`. Play renders `<b>` but not every HTML tag: check the preview, and if the `<ul>`/`<li>` lists show as raw tags, replace each `<li>` with `• ` and remove `<ul>`/`</ul>`/`</li>` in the pasted text |
| App icon | `…/images/icon.png` (512 × 512, 32-bit PNG) |
| Feature graphic | `…/images/featureGraphic.png` (1024 × 500, PNG without alpha) |
| Phone screenshots | `…/images/phoneScreenshots/1_home.png` to `5_introduction.png` (1080 × 2160, in this order) |

The listing must not suggest an official app: no national emblem, flag, or photo of a real document in any image or text. The description already states that Sceau is not affiliated with ANTS or BSI; the screenshots only show the specimen of demo mode.

## 3. Store settings

| Field | Value |
|---|---|
| Category | Tools |
| Tags | at most 5, among those offered: identity, security, tools… |
| Email address | **public**: choose an address you accept to publish (an alias is fine) |
| Website | `https://github.com/mgdx/Sceau` |
| Phone number | leave empty |
| External marketing | off |

## 4. App content (Policy → App content)

| Declaration | Answer | Why |
|---|---|---|
| Privacy policy | `https://github.com/mgdx/Sceau/blob/master/PRIVACY.md` | `PRIVACY.md` in this repository, in English and French |
| App access | All functionality is available without special access | no account, no login. Reading requires a physical document, which cannot be provided to reviewers |
| Ads | No, my app does not contain ads | |
| Content rating | IARC questionnaire, category “All other app types”; answer **No** to every question (violence, sexuality, language, controlled substances, gambling, user interaction or sharing, location sharing, digital purchases, unrestricted Internet) | expected rating: PEGI 3 / Everyone |
| Target audience | 18 and over only | the app is meant for adults checking an identity document; avoids the Families policy |
| News app | No | |
| Data safety | see §5 | |
| Government apps | No, not developed by or on behalf of a government | |
| Financial features | My app doesn't provide any financial features | |
| Health apps | My app does not have any health features | |
| Advertising ID | No | no `AD_ID` permission in the merged manifest |

## 5. Data safety form

1. **Does your app collect or share any of the required user data types?** → **No.**

   Google's definition: data processed only on the device, never transmitted off it, is not “collected”. Sceau reads the chip into memory, wipes it, and has no network permission. Imported Master Lists are public certificates, not user data.

2. Since nothing is collected, the questions on encryption in transit and on deletion requests are not asked. The listing then shows “No data collected” and “No data shared with third parties”.

3. If Google later asks for details about “Photos” or “Personal info”: Sceau displays them **ephemerally** (in memory only, for the time of the display), which Google's form excludes from collection.

## 6. Countries and release

- Countries / regions: all (Google excludes embargoed countries by itself).
- Devices: no restriction. `android.hardware.nfc` is `required="false"`: Play also offers the app on phones without NFC, where it says so when opened.
- Closed test required before production (personal developer account): at least 12 testers opted in without interruption for 14 days. Testers join the Google group https://groups.google.com/g/sceau-tester, then opt in at https://play.google.com/apps/testing/io.github.mgdx.sceau. Call for testers: https://github.com/mgdx/Sceau/issues/5 (close it once the app is in production).

## 7. After the first release

- Record the fingerprint of Google's app signing certificate (*Test and release* → *App integrity*) in `README.md`, next to the release key's.
- Add the Google Play badge in `README.md`, next to the F-Droid one, and the Play link in the “Installing” section.
