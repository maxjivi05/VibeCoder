---
name: Android and Kotlin
description: Build or change Android apps with Kotlin and Jetpack Compose.
---
# Android and Kotlin
1. Look at build.gradle(.kts), the version catalog, the manifest and one existing screen first. Keep the versions and libraries the project already uses.
2. Structure: screen composable, ViewModel with a StateFlow of one state class, repository for data. State goes down, events go up.
3. Compose: read state with collectAsStateWithLifecycle, keep remember for UI-only state and rememberSaveable for what must survive rotation. Give LazyColumn items a key. Put side effects in LaunchedEffect, not in the body.
4. Never block the main thread: withContext(Dispatchers.IO) for files, network and database, in viewModelScope.
5. Text goes in strings.xml, colours and shapes come from MaterialTheme, tap targets are 48dp, icons have a contentDescription.
6. New permissions, activities, services and receivers go in the manifest. Ask for dangerous permissions at the moment they are needed and handle "no".
7. Kotlin: val over var, data and sealed classes, when with every case, no !!, ?.let or ?: instead.
Check: every import resolves, every string and icon exists, the back button and rotation work, and the project builds if a build is possible here.
