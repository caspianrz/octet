# Octet development conventions

- Keep Octet Android-only. Use Kotlin, Jetpack Compose, Material 3, StateFlow, Room, and DataStore for Android behavior.
- Keep the data flow from Compose through the ViewModel and repository. Use plain application-owned dependency construction.
- Preserve the typography-driven, monochromatic UI. Respect font scaling, safe drawing and IME insets, and 48dp touch targets. Clearly label simulated transfer behavior.
- Keep C++20 code in the `octet` namespace. Use RAII and target-based CMake. Keep JNI in the shared `octet` target and third-party types private to native implementations. Keep blocking native calls off the UI thread.
- Maintain arm64-v8a, armeabi-v7a, and x86_64 support and verify 16 KB alignment when changing native dependencies or packaging.
- Export Room schemas, keep them under version control, and provide migrations for schema changes. Use DataStore for preferences.
- Keep machine-specific paths, signing material, and build outputs out of Git. Preserve the existing license and document new dependency licenses.
- Run `./gradlew assembleDebug`, `./gradlew testDebugUnitTest`, and `./gradlew lintDebug` before reporting build status. Run connected instrumentation tests when an Android device is available.
