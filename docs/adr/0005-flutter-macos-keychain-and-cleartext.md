# ADR 0005: Flutter Token Storage (macOS Keychain) and Debug-Only Cleartext HTTP

- **Status:** Accepted
- **Date:** 2026-12-09
- **Context:** The Flutter client stores only the opaque rotating refresh token in platform secure storage (`flutter_secure_storage`) while keeping the short-lived JWT access token strictly in memory (`InMemoryAccessTokenStore`). On macOS, `flutter_secure_storage` defaults to Apple's Data Protection keychain (`usesDataProtectionKeychain: true`), which fails with `errSecMissingEntitlement (-34018)` on unsigned or ad-hoc signed local/CI macOS builds that lack a provisioning profile and `keychain-access-groups` entitlement. On Android, local emulator development connects to `http://10.0.2.2:8080`.

## Decisions

1. **macOS Legacy/Login Keychain (`usesDataProtectionKeychain: false`)**
   - `SecureRefreshTokenStorage` (`app/lib/core/storage/token_storage.dart`) configures `MacOsOptions(usesDataProtectionKeychain: false)` so refresh tokens persist in the macOS login keychain without requiring paid Apple Developer provisioning entitlements during local and integration-test builds.
   - Access tokens are never written to secure storage (`InMemoryAccessTokenStore` only). If a signed Mac App Store / Notarized distribution build is introduced later with `keychain-access-groups`, this option can be flipped via a single constructor constant.

2. **Debug-Only Android Cleartext Traffic**
   - `android:usesCleartextTraffic="true"` is placed exclusively in `app/android/app/src/debug/AndroidManifest.xml` (removed from `app/android/app/src/main/AndroidManifest.xml`), so release Android builds enforce HTTPS-only transport while debug emulator builds can reach `http://10.0.2.2:8080`.
