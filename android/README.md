# OpenCode for Android

This is an Android app for OpenCode. It includes an app-managed local server runtime (no Termux), uses a dark interface by default, and can also connect to an existing server over HTTPS.

On the first local-server start, the app downloads a pinned Debian Linux root filesystem and Bun, verifies their SHA-256 hashes, installs the matching OpenCode CLI and development tools, then starts the server in a foreground service on loopback. This needs an internet connection and substantial free space (allow about 1 GB); later starts reuse the installed runtime. 64-bit ARM and x86_64 devices are supported.

Use **Import project** to copy a folder selected through Android's system picker into app storage. The local server works on that copy at `/workspace`; **Export changes** copies files back to the selected folder. Remote server URLs must use HTTPS; cleartext HTTP is allowed only for loopback. The app stores the server URL and project folder selection but keeps the password in memory.

## Build the Android client

The app requires Android 8.0 (API 26) or newer. Generate the Android-native PRoot executable before building; the script downloads pinned PRoot and talloc sources, verifies their checksums, and cross-compiles both supported ABIs with the Android NDK:

```sh
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018" bash scripts/build-proot.sh
./gradlew :app:assembleDebug
```

The GitHub Actions workflow runs these steps for debug and release builds.

### Repeatable release signing

Release APKs are signed with a persistent upload key so new builds can update an existing installation. Create the key once, back up the keystore securely, and configure these GitHub Actions repository secrets:

- `ANDROID_KEYSTORE_BASE64`: one-line base64 encoding of the keystore file.
- `ANDROID_KEY_ALIAS`: the alias used when creating the key.
- `ANDROID_STORE_PASSWORD`: the keystore password.
- `ANDROID_KEY_PASSWORD`: the key password.

For example, create a keystore locally with `keytool -genkeypair -v -keystore opencode-release.jks -alias opencode -keyalg RSA -keysize 4096 -validity 10000`, then upload it with `base64 -w0 opencode-release.jks | gh secret set ANDROID_KEYSTORE_BASE64 --repo ItzRealMarlon/opencode-android`. Set the alias and passwords as repository secrets too; never commit the keystore or put its passwords in workflow files. Keep a secure backup: losing the key prevents updates to APKs signed with it.

Pull requests build an unsigned-for-release debug variant only to verify compilation. Signed release APKs are produced on `dev` after the signing secrets are configured. Each release build increments `versionCode` from the Actions run number.
