# Agent Guide

This repository is part of the Tether WDK (Wallet Development Kit) ecosystem. It is a sample Android wallet app demonstrating how to integrate `wdk-core-kotlin` into a Jetpack Compose application through its Gradle plugin, supporting Ethereum (Sepolia testnet) and Bitcoin (testnet4).

## Project Overview
- **Architecture:** MVVM with Jetpack Compose. A single `WalletViewModel` owns all wallet state and WDK API calls; composable screens observe it via `StateFlow`.
- **Runtime:** Android (minSdk 29, targetSdk 35, compileSdk 36). The WDK core runs a JavaScript worklet that the `to.tether.wdk.core` Gradle plugin generates into the app at build time.

## Tech Stack & Tooling
- **Language:** Kotlin 2.4 (JVM target 17), through the Kotlin support built into the Android Gradle Plugin; the Compose compiler is a Gradle plugin (`org.jetbrains.kotlin.plugin.compose`).
- **UI:** Jetpack Compose with Material 3 (Compose BOM 2024.02.00), dark theme only.
- **Build System:** Gradle 9.8.1 (Groovy DSL), Android Gradle Plugin 9.3.0.
  - Build: `./gradlew assembleDebug`
  - Install on device/emulator: `./gradlew installDebug`
- **Wallet SDK:** `wdk-core-kotlin`, taken by version from JitPack through the plugin `to.tether.wdk.core` (root `build.gradle`); `settings.gradle` holds the JitPack repositories and the mapping of the plugin id. The plugin adds the core and the Bare libraries itself, so `app/build.gradle` has no dependency line for them. `wdk.config.js` at the root lists the wallet packages of the worklet.
- **Node.js:** 22.21+ or 24.9+, used by the plugin to generate the worklet into `.wdk/` (ignored by git).
- **QR Codes:** `com.google.zxing:core`.
- **JDK:** 17 or newer.

## Coding Conventions
- **File Naming:** PascalCase for Kotlin files (e.g., `WalletViewModel.kt`, `Screens.kt`).
- **Class Naming:** PascalCase (e.g., `WalletViewModel`, `PendingTx`).
- **Package:** All code lives under `to.tether.wdk.starter`.
- **State:** UI state is modeled as immutable data classes (`WalletUiState`) exposed through `StateFlow`; mutations go through `MutableStateFlow.update`-style copy helpers in the ViewModel.
- **Composables:** Screen-level composables live in `Screens.kt`; reusable UI pieces live in `Components.kt`. Follow this split when adding UI.
- **Async:** Use `viewModelScope` coroutines for WDK calls; never block the main thread.
- **License:** The project is licensed under Apache 2.0 (see `LICENSE`).

## Development Workflow
1.  **Sync:** Open in an Android Studio that supports Android Gradle Plugin 9.3.
2.  **Build once:** `./gradlew assembleDebug`. The plugin runs `npm install` and the bundler itself; there is nothing to clone or to run by hand.
3.  **Run:** `./gradlew installDebug` on a device/emulator running API 29+ (arm64-v8a or x86_64).
4.  **Against a local core:** to build with an unpublished `wdk-core-kotlin` checkout, pass a Gradle init script that includes it as a composite build (`pluginManagement.includeBuild` and `includeBuild`); do not edit `settings.gradle` for it.

## Key Files
- `app/src/main/java/to/tether/wdk/starter/MainActivity.kt`: Entry point; sets up the dark theme and hosts the app.
- `app/src/main/java/to/tether/wdk/starter/WalletViewModel.kt`: All wallet state, WDK initialization, balances, transactions, signing.
- `app/src/main/java/to/tether/wdk/starter/Screens.kt`: Screen composables (Welcome, Create, Import, Home, Send, Receive, Sign).
- `app/src/main/java/to/tether/wdk/starter/Components.kt`: Shared UI components (buttons, cards, QR code, seed cells).
- `app/src/debug/java/to/tether/wdk/starter/WorkletDebug.kt`: Debug builds only — a core whose worklet can be killed, and launch options for deadlines; `app/src/release/` holds the empty counterpart.
- `wdk.config.js`: The wallet packages of the worklet, by network name.
- `settings.gradle`: The JitPack repositories and the mapping of the plugin id.

## Repository Specifics
- **Domain:** Multi-chain wallet demo app (Ethereum + Bitcoin).
- **Networks:** Testnet only — Sepolia (`ethereum-sepolia.publicnode.com`) and Bitcoin testnet4 (`blockbook.tbtc-1.zelcore.io`). Network identifiers passed to WDK are `"sepolia"` and `"bitcoin"`.
- **Key Library:** `WdkCore` from `wdk-core-kotlin` (`import to.tether.wdk.worklet.WdkCore` for the type and the factory, `to.tether.wdk.core.WdkError` for the errors) — wallet creation/import (12-word mnemonic), address derivation, balance queries, fee estimation, sending transactions, message signing/verification.
- **Calls on the core:** go through `withWallet` in `WalletViewModel`, which opens the saved wallet again when the worklet stopped; pass a deadline to every call that takes one; never repeat a send; decide on `WdkError` types and codes, never on message text; rethrow `CancellationException`.
- **Persistence:** The encryption key and encrypted seed are stored in `SharedPreferences` (`wdk_wallet`). This is sample-app simplicity, not a production pattern — do not extend it with additional secrets without flagging the security implications.
- **Explorers:** Confirmed transactions link to `sepolia.etherscan.io` (ETH) and `blockbook.tbtc-1.zelcore.io` (BTC).
- **Testing:** JUnit 4 unit tests live in `app/src/test/java/to/tether/wdk/starter/` (`WalletViewModelTest.kt`: typed `verify` results, classification of restore, worklet and send errors, the text shown for an error, and the balance check before sending). Run them with `./gradlew :app:testDebugUnitTest`. There are no instrumented or UI tests; verify UI changes by building (`./gradlew assembleDebug`) and running the app on an API 29+ emulator or device.
