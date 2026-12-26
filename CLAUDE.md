# Versioning

With every update to the app:

1. Raise `versionName` in `version.properties` (features: middle number, fixes: last number).
2. Add a matching `## X.Y.Z - YYYY-MM-DD` entry at the top of `CHANGELOG.md`. CI fails without it.

# Checks

    ./gradlew testDebugUnitTest assembleDebug lintDebug :server:test
