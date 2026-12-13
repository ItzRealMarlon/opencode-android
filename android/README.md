# OpenCode for Android

This is an Android client for the real OpenCode server. To develop without a PC, run that server locally on the phone with Termux and Debian proot; the Android app then connects to `http://127.0.0.1:4096`. The server can read and modify files in the selected project directory and run its normal tools there.

## Run OpenCode locally on Android

Install Termux from F-Droid or its official GitHub releases. In Termux, run:

```sh
pkg update -y
pkg install -y proot-distro
termux-setup-storage
proot-distro install debian
proot-distro login debian
```

In the Debian shell, install Bun and OpenCode:

```sh
apt update
apt install -y curl unzip
curl -fsSL https://bun.sh/install | bash
export PATH="$HOME/.bun/bin:$PATH"
bun install -g @opencode/cli@latest
cd /storage/emulated/0/Documents
```

Type `exit` to return to the Termux shell. Grant Termux shared-storage access when Android asks, then allow external commands from Termux:

```sh
mkdir -p ~/.termux
grep -qxF 'allow-external-apps = true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
termux-reload-settings
```

In Android settings, grant OpenCode the **Run commands in Termux** permission. In the app, enter the project directory (or leave it blank to use Documents) and tap **Start local server in Termux**. If the server has a password configured, enter it in the app. Do not bind the unauthenticated server to `0.0.0.0`.

The client permits cleartext HTTP only to `127.0.0.1` and `localhost`; remote server URLs must use HTTPS. The app itself stores the URL but keeps the password in memory.

## Build the Android client

Open this `android/` directory in Android Studio and run the `app` configuration. The app requires Android 8.0 (API 26) or newer.

The OpenCode server is not embedded in this APK. Termux/proot supplies the Android-compatible Linux runtime for the upstream Bun server; the app starts that local server and talks to it over loopback.
