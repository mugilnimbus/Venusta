# Releasing

| Step | Passes when |
|---|---|
| 1. [Dev app](DEVELOPMENT.md#dev-app) | Every changed function works on a phone |
| 2. Beta | The signed beta works as an update over the last release |
| 3. Release | The same code, with the final version |

For a beta, set `versionName` to a beta version, such as `1.4.2-beta.1`, and describe the changes under `Unreleased` in `CHANGELOG.md`. Its tag, such as `v1.4.2-beta.1`, publishes a pre-release that GitHub does not offer as the latest version.

Pushing a version tag runs the [release workflow](../.github/workflows/release.yml). It runs the Android tests, builds the APK signed with the release key, and creates the GitHub Release with the APK, its checksum, and that version's section of `CHANGELOG.md`.

1. Set `versionName` and a higher `versionCode` in `android/app/build.gradle.kts`, set the same `version` in `server/server/build.gradle.kts`, and name the version's section in `CHANGELOG.md`. Commit and push.
2. Tag the commit and push the tag:

   ```bash
   git tag -a v1.5.0 -m "Venusta 1.5.0"
   ```

   ```bash
   git push origin v1.5.0
   ```

The workflow needs four repository secrets, set once: `VENUSTA_KEYSTORE_BASE64`, `VENUSTA_KEYSTORE_PASSWORD`, `VENUSTA_KEY_ALIAS` and `VENUSTA_KEY_PASSWORD`. Keep the keystore and its passwords in a password manager: an app signed with a lost key can never be updated.
