# qcy-srv: tag-based Android release CI

## Release format

One **universal APK** per stable tag, signed with the same long-lived release key:

- Tag: `v0.1.0`, `v0.1.1`, `v0.2.0`, etc. (strict `vMAJOR.MINOR.PATCH`)
- GitHub Release: `qcy-srv-v0.1.0-universal.apk` and `SHA256SUMS`
- `applicationId`: `cz.pitriss.qcysrv` (unchanged)
- `versionName`: taken from Git tag, e.g. `0.1.0`
- `versionCode`: `major * 1000000 + minor * 1000 + patch`, e.g. `1000`
- No ABI split and no Android App Bundle required for GitHub Releases.

The job runs only on Git tag pushes, **not** on ordinary branch pushes. The
release is created as a draft and published only after the APK was built,
signed and verified. `gh release create --verify-tag` does not generate tags.

## Release signing secrets

Generate a release keystore **locally**, never in CI. A key generated anew by
CI would break Android's upgrade signature compatibility. Store the keystore
safely outside the repository and keep an offline backup. Use an interactive
`keytool` command so passwords do not enter shell history:

```bash
keytool -genkeypair -v -keystore "$HOME/qcy-srv-release.jks" -storetype PKCS12 -alias qcy-release -keyalg RSA -keysize 3072 -validity 10000
```

Configure these four repository **Settings > Secrets and variables > Actions > Repository secrets**:

| Secret | Content |
| --- | --- |
| `QCY_RELEASE_KEYSTORE_BASE64` | Output of `base64 -w0 "$HOME/qcy-srv-release.jks"` |
| `QCY_RELEASE_STORE_PASSWORD` | Keystore password |
| `QCY_RELEASE_KEY_PASSWORD` | Private-key password (same as store password for PKCS12) |
| `QCY_RELEASE_KEY_ALIAS` | `qcy-release` |

Never commit the `.jks`, passwords, or a copy of the Base64 secret. The workflow
decodes the keystore into the runner's temporary directory and deletes it on exit.

**Important:** The currently installed `qcy-srv-debug.apk` is signed by a
different key. A production APK cannot overwrite that installation unless its
signature happens to match. Before uninstalling the debug APK, export any local
app data / EQ backups you need. Later release APKs signed with this same key can
upgrade one another without uninstalling.

## CI stages

1. Validate tag and calculate Android version values.
2. Install JDK 21, Android SDK and Gradle 8.9.
3. Run `test-protocol.sh` plus targeted ANC and BLE retry Java tests.
4. Build `:app:assembleRelease`. `ci/release-version.init.gradle` injects the
   tag's version via AGP `finalizeDsl`, without modifying local debug settings.
5. Require exactly one release APK, align it, sign it with `apksigner`, verify
   its signature, package ID and Android version, then create `SHA256SUMS`.
6. Create a draft GitHub Release and publish it with both assets.

A missing secret or failed build/test/signature/version check stops publication.

## Publishing

Commit the workflow/scripts/docs using your normal Git procedure, then create
and push an annotated tag. Example **after** committing and verifying the
physical ANC behavior:

```bash
git tag -a v0.1.0 -m 'qcy-srv v0.1.0'
git push --atomic origin HEAD v0.1.0
```

The repository needs GitHub Actions enabled and Actions allowed to create
Releases with `contents: write` (the workflow requests that permission).
Do not push a release tag before all four signing secrets are configured.

The project remains independent of GitHub during local builds: no signing
passwords or release keys are embedded into the Gradle project sources.
