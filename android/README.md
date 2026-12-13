# OpenCode for Android

This is an Android client for the OpenCode server. The app uses a dark interface by default and can connect to an already-running server over HTTPS, or to a server on the same device over loopback HTTP.

The OpenCode server runtime is not yet bundled in the Android app. This build therefore connects to a server that is already running; it does not install or launch Termux. A native on-device server needs Android-compatible builds of the upstream runtime and its process/PTY dependencies.

The client permits cleartext HTTP only to `127.0.0.1` and `localhost`; remote server URLs must use HTTPS. The app stores the server URL and project directory but keeps the password in memory.

## Build the Android client

Open this `android/` directory in Android Studio and run the `app` configuration. The app requires Android 8.0 (API 26) or newer.

### Repeatable release signing

Release APKs are signed with a persistent upload key so new builds can update an existing installation. Create the key once, back up the keystore securely, and configure these GitHub Actions repository secrets:

- `ANDROID_KEYSTORE_BASE64`: one-line base64 encoding of the keystore file.
- `ANDROID_KEY_ALIAS`: the alias used when creating the key.
- `ANDROID_STORE_PASSWORD`: the keystore password.
- `ANDROID_KEY_PASSWORD`: the key password.

For example, create a keystore locally with `keytool -genkeypair -v -keystore opencode-release.jks -alias opencode -keyalg RSA -keysize 4096 -validity 10000`, then upload it with `base64 -w0 opencode-release.jks | gh secret set ANDROID_KEYSTORE_BASE64 --repo ItzRealMarlon/opencode-android`. Set the alias and passwords as repository secrets too; never commit the keystore or put its passwords in workflow files. Keep a secure backup: losing the key prevents updates to APKs signed with it.

Pull requests build an unsigned-for-release debug variant only to verify compilation. Signed release APKs are produced on `dev` after the signing secrets are configured. Each release build increments `versionCode` from the Actions run number.
