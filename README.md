# Telegram Bot API Swagger

A Kotlin/JVM tool that turns the [official Telegram Bot API HTML](https://core.telegram.org/bots/api) into OpenAPI 3.0
JSON.

Run with JDK 21 or later.

```bash
./gradlew :generator:check :generator:run
```

Use `.\gradlew.bat` on Windows. The generator fetches Telegram's documentation over HTTPS. To reproduce a comparison
against a downloaded snapshot, pass its path to `:generator:run --args`.

The output is `generator/build/swagger/telegram-bot-api.json`. The generator validates the document before writing it.
The release workflow publishes new API versions and exposes the generated file as a workflow artifact for manual
validation runs.

## License

[MIT License](https://opensource.org/license/mit)
