# Mozilla Accounts and Firefox Sync

Latch uses Mozilla Application Services for sign-in and Firefox Sync. The current implementation syncs open tabs, passwords, and pins in a `Latch Pins` bookmark folder. Latch browsing history stays on the device. Private browsing data is not synced.

## Before enabling Sync in a release

Latch needs its own Mozilla-approved OAuth client. Do not ship another browser's client ID. The current Mozilla integration guide says access is available to Mozilla groups on request and directs relying parties to request credentials through Mozilla's Jira. Since Latch is an independent project, ask whether it qualifies before planning around approval.

The current FxA guide lists stage and production redirect URLs, a webhook URL, a technical contact, expected traffic, and integration type as required registration details. Latch is an Android app without a webhook server, so ask FxA whether a native-app exception or another arrangement is available. Do not submit a made-up webhook URL.

Ask Mozilla to:

- Register the service display name as **Latch** and confirm what icon users will see in Firefox Accounts' Connected Services list. The server-side registration controls this label; changing strings inside the app cannot change it.
- Register a separate **native Android** client for the Latch project: <https://github.com/Ali120B/latch-browser>.
- Approve the exact production redirect URI that the app will intercept. The URI in the app must exactly match Mozilla's registration. The current app uses the Mozilla FxA release environment.
- Confirm the required scopes. The app requests `profile` and `https://identity.mozilla.com/apps/oldsync`. Mozilla documents `oldsync` as full access to Firefox Sync data, so state the app's actual use (tabs, passwords, and the `Latch Pins` folder) and ask FxA to confirm that access is appropriate.
- Explain the supported flow for a native app. Do not put an OAuth client secret in the Android app or repository; a secret included in an APK cannot be kept private. Ask FxA to confirm the native client and token-exchange requirements for Application Services.

### Request draft

Open a request in Mozilla's FXA Jira project using the contact information and process linked from the [FxA integration guide](https://mozilla.github.io/ecosystem-platform/relying-parties/tutorials/integration-with-fxa). Fill in the real contact, privacy-policy URL, expected sign-in volume, and any details Mozilla asks for before submitting.

```text
Service display name: Latch
Integration type: Native Android browser using GeckoView and Mozilla Application Services
Project: https://github.com/Ali120B/latch-browser
Platform: Android
Requested scopes: profile; https://identity.mozilla.com/apps/oldsync
Purpose: Let users sync Firefox tabs, passwords, and a dedicated Latch Pins bookmark folder between Latch and their Firefox devices. Latch does not sync browsing history or private-session data.
Redirect URLs: Please confirm the exact staging and production redirect URLs supported for this native client. The app can be configured to intercept the approved URI.
Webhook: Latch is a client-side Android app and currently has no webhook service. Is an exception or another supported arrangement available?
Native OAuth: Please confirm the supported public-client/token-exchange setup. No client secret can be kept confidential in an Android APK.
Technical contact: <project contact email>
Privacy policy: <public privacy policy URL>
Expected traffic: <honest estimate>
Service icon: <attach Latch icon if requested>
```

Use a project contact address rather than putting personal contact details in a public issue. Mozilla's approval and exact client requirements are theirs to confirm; do not publish credentials or assume a request will be accepted.

## Configure a local build

The app reads `fxa.clientId` and `fxa.redirectUri` as Gradle properties, falling back to the root `local.properties`. They are intentionally blank by default, which keeps Sync unavailable until Latch has approved values.

After Mozilla provides the native client's public ID and exact redirect URI, add them to the untracked root `local.properties`:

```properties
fxa.clientId=<Latch client ID>
fxa.redirectUri=<exact URI approved by Mozilla>
```

Then build/install the app and check that **Settings → Sync** appears and that sign-in returns to Latch. The callback must match the registered URI exactly. For CI, pass those same public values as Gradle properties (for example, `-Pfxa.clientId=… -Pfxa.redirectUri=…`). Never put a client secret, account password, access token, refresh token, or sync key in source control, build logs, screenshots, or issue comments.

## User-facing behavior

- Sign-in is optional. Sync is hidden when either required OAuth value is absent.
- Synced tabs are available from the Sync screen.
- Pins use a dedicated `Latch Pins` bookmark folder; Latch keeps its Spaces and their tabs/pins local.
- Passwords use Mozilla Application Services' logins engine and encrypted account state is stored using Android Keystore-backed encryption.
- History, private tabs, and Fire-mode data are not uploaded.

## References

- [Mozilla's FxA integration guide](https://mozilla.github.io/ecosystem-platform/relying-parties/tutorials/integration-with-fxa) explains the request process, required integration details, and client credentials.
- [Mozilla's OAuth scope reference](https://mozilla.github.io/ecosystem-platform/reference/oauth-details) defines `https://identity.mozilla.com/apps/oldsync` as full access to Firefox Sync data.
