# Bucket

A native Android (Kotlin + Jetpack Compose) chat client for LLM roleplay and chat, built around single characters, group chats, and quick characters. All chat content, character data, and backups use local AES-256-GCM encryption with keys held in the Android Keystore.

Discord: https://discord.gg/z6UnsTFHZ7

## Stack

- **UI:** Jetpack Compose + Material 3, Coil 3
- **Database:** Room + SQLite (`user_version 19`, AES-256-GCM field encryption)
- **Networking:** OkHttp 5 SSE streaming, OpenAI-compatible chat completions & embeddings
- **On-device embeddings:** JNI bridge to `llama.cpp` (CPU runtime downloaded on demand)
- **Migration:** In-place import from Bucket 1.x (`files/bucket` + Android Keystore keys)

## Prerequisites

- JDK 21
- Android SDK (`compileSdk` 37, `build-tools` 36.0.0)
- Android NDK `27.0.12077973` + CMake `3.22.1`

## Build & Test

```sh
# Run unit tests and assemble debug APKs
./gradlew :app:testDebugUnitTest :app:assembleDebug

# Install side-by-side debug build (com.bucket.next)
./gradlew :app:installDebug

# Build minified release APKs (arm64-v8a and armeabi-v7a)
./gradlew :app:assembleRelease
```
