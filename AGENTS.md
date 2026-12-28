# Agent Guidelines

## Testing Requirements

Every time a new functionality is added or a bug is fixed, a corresponding test must be created to cover the change. This applies to:

- New features: add unit tests (and instrumented tests if Android-specific) covering the new behavior
- Bug fixes: add a test that reproduces the bug scenario and verifies the fix
- Refactors: ensure existing tests still pass; add tests if coverage gaps are identified

### Pre-Commit

All tests must pass before committing. Run `./gradlew :Application:testDebugUnitTest` and verify a clean result before creating any commit.

### Test Structure

- **JVM unit tests** (`Application/src/test/`): Use JUnit 5, MockK, Truth, Robolectric, Room testing, and WorkManager testing
- **Instrumented tests** (`Application/src/androidTest/`): Use JUnit 4 with AndroidX Test, Room testing, and Truth

## Build Verification

After tests pass for a new feature or bug fix, build both debug and release APKs to verify compilation, KSP schema generation, and R8 minification:

```bash
./gradlew :Application:assembleDebug :Application:assembleRelease
```

APK output paths:
- `Application/build/outputs/apk/debug/`
- `Application/build/outputs/apk/release/`

## Data Retention

The SQLite history data represented by the exported production database is intended to be stored forever.

- Optimize schema and storage efficiency without introducing retention-based deletion by default
- Do not add pruning or expiration logic for raw `usageIntervals`, `screenEvents`, `usageStats`, `lastUsed`, or `colors` unless explicitly requested

## Commit Convention

This project uses **conventional commits** for automated version bumping and changelog generation. All commit messages must follow this format:

```
<type>(<optional scope>): <description>
```

| Type | Bump | Description |
|---|---|---|
| `feat` | minor | A new feature |
| `fix` | patch | A bug fix |
| `perf` | patch | A performance improvement |
| `refactor` | — | Code refactoring (no bump) |
| `test` | — | Adding or updating tests (no bump) |
| `docs` | — | Documentation changes (no bump) |
| `chore` | — | Build, CI, tooling changes (no bump) |

Breaking changes: add `!` after the type (e.g., `feat!: remove old API`) to trigger a major bump.
