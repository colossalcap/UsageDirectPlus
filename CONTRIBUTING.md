# Contributing

- **Tests:** cover each new feature, and reproduce each bug in a test before fixing it. Unit tests are in `Application/src/test`, and tests that need a phone or emulator are in `Application/src/androidTest`.
- **History is permanent:** do not add code that deletes or expires recorded usage. When the database schema changes, add a migration and a test for it.
- **Commit messages:** use `type(scope): description`, where the type is `feat`, `fix`, `perf`, `refactor`, `test`, `docs` or `chore`.
- **Releases:** update `version.properties` and `CHANGELOG.md`, then push a tag such as `v0.10.0`. The release workflow needs the signing secrets listed in `.github/workflows/ci-release.yml`.
