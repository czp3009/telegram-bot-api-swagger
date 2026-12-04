# Telegram Bot API Swagger

Kotlin/JVM generator for the official Telegram Bot API HTML. The pipeline uses jsoup to read the document, a typed
Kotlin representation for documented methods and objects, and Swagger Core to write OpenAPI 3.0.

- Keep the production input at the official online documentation. Use local HTML snapshots for verification.
- Derive member types from documented type lists and other explicit statements. Preserve literals and optionality.
  Represent overlapping branches with `anyOf` and use a discriminator only when its values unambiguously identify every
  object branch.
- Treat the HTTP method and request encoding as generator choices among the transports documented by Telegram. Resolve
  nested upload capabilities through the schema references.
- Keep test fixtures offline and return `runTest` from unit tests.
- Write only validated output to `generator/build/swagger/telegram-bot-api.json`. Releases publish one artifact per API
  version.
