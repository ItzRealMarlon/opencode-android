# OpenCode for Android

This is an Android client for the OpenCode server. The app uses a dark interface by default and can connect to an already-running server over HTTPS, or to a server on the same device over loopback HTTP.

The OpenCode server runtime is not yet bundled in the Android app. This build therefore connects to a server that is already running; it does not install or launch Termux. A native on-device server needs Android-compatible builds of the upstream runtime and its process/PTY dependencies.

The client permits cleartext HTTP only to `127.0.0.1` and `localhost`; remote server URLs must use HTTPS. The app stores the server URL and project directory but keeps the password in memory.

## Build the Android client

Open this `android/` directory in Android Studio and run the `app` configuration. The app requires Android 8.0 (API 26) or newer.
