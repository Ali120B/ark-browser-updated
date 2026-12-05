# Firefox Sync sign-in

Latch uses Mozilla Application Services for sign-in and Firefox Sync. This build uses the existing public Firefox for Android OAuth client and its Mozilla-hosted redirect URI, so Latch does not need to own a domain or run a webhook server.

## Shared Firefox client

The public client ID is `a2270f727f45f648` and the registered callback is `https://accounts.firefox.com/oauth/success/a2270f727f45f648`. Both values are public; they are configured in the root `gradle.properties` and can be overridden in `local.properties` for development. The Android app does not use or contain an OAuth client secret.

Firefox Accounts identifies this client as **Firefox for Android**, not Latch. That service name and branding belong to Mozilla's shared client. A Latch-specific Connected Services entry would require Mozilla to register a separate Latch client. Since this setup uses a shared client, Mozilla could change its configuration or access at any time.

The client metadata is published by Mozilla at <https://oauth.accounts.firefox.com/v1/client/a2270f727f45f648>. The app's callback handler checks the registered HTTPS host and exact path before accepting the OAuth code and state.

## Configure another local client

The build reads `fxa.clientId` and `fxa.redirectUri` from the root `local.properties` first, then from Gradle properties. If changing these values for development, use a client and redirect URI that Mozilla has configured together:

```properties
fxa.clientId=<public client ID>
fxa.redirectUri=<exact registered redirect URI>
```

Do not include a client secret, account password, access token, refresh token, or Sync key in source control, screenshots, or issue comments.

## What Sync includes

- Open tabs sync both ways.
- Pins sync in a dedicated `Latch Pins` bookmark folder. Spaces and their tabs and pins stay local.
- Passwords use Mozilla Application Services' logins engine.
- Browsing history, private tabs, and Fire-mode data are not uploaded.
- Account state is encrypted with Android Keystore-backed encryption.

Latch requests `profile` and `https://identity.mozilla.com/apps/oldsync`. Mozilla defines `oldsync` as full access to Firefox Sync data; the app uses that access for the listed Sync features.

## References

- [Firefox for Android's public OAuth client metadata](https://oauth.accounts.firefox.com/v1/client/a2270f727f45f648)
- [Mozilla's OAuth scope reference](https://mozilla.github.io/ecosystem-platform/reference/oauth-details)
- [Mozilla Application Services OAuth flow](https://mozilla.github.io/application-services/book/rust-docs/fxa_client/enum.FxaEvent.html)
