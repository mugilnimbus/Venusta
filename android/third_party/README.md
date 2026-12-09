# Third-party packages

| Folder | Holds | Source |
|---|---|---|
| `maven/com/nimbus/mobile/nimbus-ai-contract/1.0.0/` | The Nimbus AI contract library (`.aar`), its sources, POM, Gradle module file and checksums | Published by the [Nimbus Mobile AI Runtime](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime) with `./gradlew :ai-contract:publishReleasePublicationToNimbusContractRepository` |

The copy lets this repository build on its own, in CI and from a fresh clone. Gradle checks each file against `android/gradle/verification-metadata.xml`, so a changed file stops the build.

## Update the contract

1. In the Runtime repository, publish the new version into a folder.
2. Copy that folder's `com/` here, replacing the old version.
3. Change the version in `android/app/build.gradle.kts`.
4. Update the checksums: `./gradlew --write-verification-metadata sha256 help`, then read the diff of `verification-metadata.xml`.

To build against a local Runtime build without copying, pass `-PnimbusContractRepository=<folder>`.
