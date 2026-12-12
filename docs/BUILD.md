# Building ProManage

## Backend

Requirements: JDK 21, Maven 3.9+, Docker (integration tests use Testcontainers).

```bash
cd backend
mvn -B clean verify -Dapi.version=1.44
# Postgres dispatcher variant
mvn -B clean verify -Dapi.version=1.44 -Dapp.outbox.dispatcher=postgres
```

`TESTCONTAINERS_RYUK_DISABLED=true` is only needed on machines where the Ryuk
sidecar cannot start (for example a restricted Docker Desktop). Do not add it to
CI or to committed configuration.

Container image:

```bash
docker build -t promanage-backend:local backend
```

The image runs as a non-root user. The production compose file runs it with a
read-only root filesystem and all capabilities dropped.

## Flutter app

Requirements: Flutter 3.50.1 (Dart 3.14.0). Verify with `flutter --version`.

```bash
cd app
flutter pub get
flutter analyze
flutter test
```

The API base URL is a compile-time value:

```bash
flutter build macos --release --dart-define=API_BASE_URL=https://api.promanage.example
```

Without `--dart-define`, the app uses `http://127.0.0.1:8080` on desktop and
`http://10.0.2.2:8080` on Android (the emulator host loopback). Cleartext HTTP is
allowed only in the Android debug manifest.

### macOS

Requirements: Xcode with command line tools, CocoaPods.

```bash
flutter build macos --release
open build/macos/Build/Products/Release/promanage_app.app
```

The refresh token is stored in the Keychain (`flutter_secure_storage`). A
release build needs a signing identity and the Keychain entitlement; see
`app/macos/Runner/*.entitlements`.

### Windows

Requirements: Visual Studio 2022 with "Desktop development with C++", Windows 10
SDK. Build on a Windows machine:

```powershell
flutter build windows --release
```

Credentials use Windows Credential Manager through `flutter_secure_storage`.

### Linux

Requirements:

```bash
sudo apt-get install -y clang cmake ninja-build pkg-config libgtk-3-dev libsecret-1-dev libjsoncpp-dev
```

`libsecret-1-dev` is required by `flutter_secure_storage`.

```bash
flutter build linux --release
```

### Android

Requirements: Android SDK, JDK 21, an emulator or device.

```bash
flutter build apk --release --dart-define=API_BASE_URL=http://10.0.2.2:8080
adb install -r build/app/outputs/flutter-apk/app-release.apk
```

- Emulator host loopback is `10.0.2.2`; a physical device needs the machine's LAN
  address or a public HTTPS URL.
- Cleartext HTTP is allowed only in the debug manifest. A release build needs
  HTTPS.
- Push notifications are not implemented; `PushSender` is the integration point
  (see `docs/PHASE6-PLAN.md` and ADR 0013).

### Web

Web is not a target platform. The backend does not send CORS headers
(ADR 0014), and the chat socket rejects browser origins unless
`APP_WS_ALLOWED_ORIGINS` lists them.

## CI

`.github/workflows/` runs the backend matrix (Redis and Postgres dispatchers),
Flutter analyze/test, desktop builds (macOS, Windows, Linux), the Android APK,
security scans (Gitleaks, Trivy) and a fresh-volume Compose smoke test. These
jobs have not been executed yet because the repository has not been pushed.
