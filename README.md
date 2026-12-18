# WDK Starter Kotlin

A sample Android wallet app built with [Tether WDK](https://github.com/tetherto/wdk-core-kotlin) (Wallet Development Kit). It shows how to add `wdk-core-kotlin` to a Jetpack Compose app through its Gradle plugin, with wallets for **Ethereum (Sepolia testnet)** and **Bitcoin (testnet4)**.

For the broader WDK ecosystem, see the [WDK documentation](https://docs.wdk.tether.io/).

## Features

- Create a new wallet with a 12-word seed phrase
- Import an existing wallet from a mnemonic
- View balances for ETH (Sepolia) and BTC (testnet4)
- Send transactions on both networks with fee estimation
- Receive funds via QR code and address display
- Sign and verify messages with your private key
- A deadline on every call, Cancel on the loading overlay, and the wallet opened again by itself when the worklet stops
- Dark theme UI built with Jetpack Compose and Material 3

## Prerequisites

- **Android Studio** with support for Android Gradle Plugin 9.3
- **JDK 17 or newer** (the build here ran on JDK 21)
- **Android SDK 36** (compileSdk)
- **An emulator or device with Android 10 (API 29) or newer**, arm64-v8a or x86_64. 32-bit devices are not supported in the beta.
- **Node.js 22.21+ or 24.9+** with npm, to generate the worklet at build time (the WDK bundler declares `^22.21.0 || >=24.9.0`)
- **macOS or Linux.** On Windows, build inside WSL.

## Project Setup

Clone this repository and build it. Nothing else is cloned and nothing is run by hand.

```bash
git clone https://github.com/tetherto/wdk-starter-kotlin.git
cd wdk-starter-kotlin
./gradlew assembleDebug
```

To install on a connected device or emulator:

```bash
./gradlew installDebug
```

The first build takes about a minute, the next ones seconds: the plugin installs the WDK toolchain and the wallet packages with npm into `.wdk/` and generates the worklet (Kotlin code, a JavaScript bundle and native addons) into the app. Later builds skip this until `wdk.config.js`, the engine or the plugin version changes.

### How the app gets the core

Three pieces, all in this repository:

1. **`settings.gradle`** names JitPack twice, because both the plugin and the libraries are published there. JitPack serves the plugin under the group of its repository, so one mapping tells Gradle where the plugin id lives:

   ```groovy
   pluginManagement {
       repositories {
           google()
           mavenCentral()
           gradlePluginPortal()
           maven { url = 'https://jitpack.io' }
       }
       resolutionStrategy {
           eachPlugin {
               if (requested.id.id == 'to.tether.wdk.core') {
                   useModule("com.github.tetherto.wdk-core-kotlin:plugin:${requested.version}")
               }
           }
       }
   }
   dependencyResolutionManagement {
       repositories {
           google()
           mavenCentral()
           maven { url = 'https://jitpack.io' }
       }
   }
   ```

2. **The plugin** is applied in the app module. Its version is the version of the core; the plugin adds `wdk-core-kotlin` and the Bare libraries it was tested with, so the app has no dependency line for them.

   ```groovy
   // build.gradle
   plugins {
       id 'to.tether.wdk.core' version 'v1.0.0-beta.1' apply false
   }

   // app/build.gradle
   plugins {
       id 'com.android.application'
       id 'to.tether.wdk.core'
   }
   ```

3. **`wdk.config.js`** at the root lists the wallets of the worklet. Its keys are the network names the app passes to `WdkCore`:

   ```javascript
   module.exports = {
     networks: {
       sepolia: { package: '@tetherto/wdk-wallet-evm' },
       bitcoin: { package: '@tetherto/wdk-wallet-btc' }
     }
   }
   ```

In code, one import brings the type and the factory that starts this app's worklet; the errors come from the core's package:

```kotlin
import to.tether.wdk.core.WdkError
import to.tether.wdk.worklet.WdkCore

val wdk = WdkCore(context)
```

> **Wallet package versions.** The wallet packages named in `wdk.config.js` are installed at their newest version when the worklet is first generated, and `.wdk/` is not committed. This starter is also how we check that new wallet releases work on Android, so it follows them on purpose. Everything else in the worklet (the runtime and its native addons) is held by the lockfile of the core version. The versions a build used are in `.wdk/package-lock.json`; an app that ships to users should keep a copy of that file with every release. See "Options" and "Known limitations" in the README of `wdk-core-kotlin`.

### Node.js

The plugin looks for `node` and `npm` in `wdk.nodeDir`, then on the `PATH` of the build, then on the `PATH` of your login shell, so a build started from Android Studio finds a Node.js installed with nvm. If it finds none, the build fails with a message that names the option:

```bash
./gradlew assembleDebug -Pwdk.nodeDir=/path/to/node/bin
```

### Build Options

| Option | Meaning |
|--------|---------|
| `-Pwdk.engine=quickjs` | Builds the worklet for QuickJS in place of V8, the default. Both are supported; see below for what differs. Switching needs no clean build. |
| `-Pwdk.nodeDir=<path>` | The folder that holds `node` and `npm`. |
| `wdk { bareKitVersion = '…' }` in `app/build.gradle` | Another version of `bare-kit-kotlin` than the one the core was tested with. The same exists for `bareStowHostVersion` and `bareRpcVersion`. This starter sets none of them: it takes the tested versions through the core version it pins. |

The APK holds the worklet for `arm64-v8a` and `x86_64`.

**QuickJS.** Every flow of this app gives the same results on QuickJS as on V8 (run on 2026-12-02 on an Android 16 emulator). Two differences were measured: creating or importing a wallet takes about 1.3 s longer, and each time the worklet is started again in the same process about 47 MB of memory stay in use, against about 1 MB on V8. An app normally runs one worklet per process, so this shows only after repeated restarts; it is listed under [Known Limitations](#known-limitations).

### Starting the Emulator

Make sure the Android SDK tools are on your `PATH` (add this to your `~/.zshrc` or shell profile):

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
```

List your available virtual devices and start one in the background:

```bash
emulator -list-avds
emulator -avd Pixel_9 &
```

Wait for the emulator to finish booting, then install and launch the app:

```bash
adb wait-for-device
./gradlew installDebug
adb shell monkey -p to.tether.wdk.starter -c android.intent.category.LAUNCHER 1
```

## Architecture

The app follows MVVM with Jetpack Compose:

- **WalletViewModel** manages all wallet state and WDK API calls
- **Screens.kt** contains all screen composables (Welcome, Create, Import, Home, Send, Receive, Sign)
- **Components.kt** contains shared UI components (buttons, cards, QR code, seed cells)
- **MainActivity.kt** sets up the dark theme and hosts the app
- **`app/src/debug/`** holds what only debug builds have (see [Debug tools](#debug-tools))

## How the app uses the core

These are the parts worth copying into your own app. All of them are in `WalletViewModel.kt`.

- **Deadlines.** Reads (`getAddress`, `getBalance`, fee quotes, sign, verify) take the core's 30 s deadline. The core gives no deadline to calls that change the wallet, so the app puts its own 30 s around opening the wallet (`openWallet`) and passes 60 s to a send. A passed deadline is shown as "timed out".
- **Cancel.** The loading overlay has a Cancel that cancels the coroutine of the operation. What the operation had not saved yet is dropped.
- **A worklet that stopped.** When a call fails because the worklet stopped (`WdkError.WorkletStopped`) or because a new worklet has no wallet yet (`WdkError.Worklet` with code `WDK_MANAGER_INIT`), the app opens the saved wallet again and repeats the call once (`withWallet`). A send is the exception: it is not repeated.
- **A send with no answer.** When a send times out or the worklet stops under it, the transaction may still have gone out. The app shows it as "Not confirmed" and does not send it again; check the explorer first.
- **Opening the wallet.** `dispose()` is called before every `initializeWDK`: the worklet keeps what an `initializeWDK` that failed, timed out or was cancelled left on it.
- **A saved wallet that cannot be opened.** A key that does not decrypt the seed (`DECRYPTION_FAILED`) proves the saved wallet is unusable, and the app deletes it. Any other failure stays on screen with Retry and Delete, and Create and Import are hidden until the user chose, because they would replace the saved wallet.
- **Errors.** The app shows the name of a worklet error and, when the wallet gives one, its reason: `TransactionError (INSUFFICIENT_BALANCE): No unspent outputs available.` It never reads the message text to decide what to do.
- **Stopping.** Kotlin has no moment when an object is released, so the app calls `shutdown()` itself: when the wallet is deleted and when the view model is cleared.

### Debug tools

Debug builds only; none of this is in a release build.

- **Long press on the "Testnet" badge** of the Home screen kills the worklet without telling the core, as a crash would. The next call opens the wallet again.
- **`--ei wdkReadTimeoutMs <ms>`** on the launch intent sets the deadline of every call that takes one. Zero makes each of them time out at once, with nothing sent to the worklet:

  ```bash
  adb shell am start -n to.tether.wdk.starter/.MainActivity --ei wdkReadTimeoutMs 0
  ```

- **`--ei wdkStartDelayMs <ms>`** makes the next worklet start wait first, so that the overlay stays long enough to try Cancel or the deadline of opening the wallet.

Add `--activity-single-top` to change an option of the running app.

## Networks

The app is configured for testnet use:

| Network | Blockchain | Provider |
|---------|-----------|----------|
| Sepolia | Ethereum (testnet) | ethereum-sepolia.publicnode.com |
| Bitcoin | Bitcoin (testnet4) | blockbook.tbtc-1.zelcore.io |

## Getting Testnet Funds

New wallets start with a zero balance. Fund them using these faucets:

- **Sepolia ETH:** [Sepolia PoW Faucet](https://sepolia-faucet.pk910.de/) (no mainnet balance or social account required — mines in-browser)
- **Bitcoin testnet4:** [coinfaucet.eu (testnet4)](https://coinfaucet.eu/en/btc-testnet4/) or [Crypto Chief Testnet4 Faucet](https://crypto-chief.com/faucet/bitcoin-testnet4/)

> **Important**: this app's Bitcoin config points at **testnet4** (`blockbook.tbtc-1.zelcore.io` — confirmed via its `/api/status` endpoint, which reports `chain: testnet4`), not testnet3. The two networks are separate chains that share the same `tb1...` address format, so funding the wrong one will silently leave your balance at zero with no error. Common faucets like `coinfaucet.eu/en/btc-testnet/` and `bitcoinfaucet.uo1.net` serve **testnet3** — use a testnet4-specific faucet instead, such as the ones linked above.

Verify funds landed using a block explorer before trusting the in-app balance, since ETH confirms in seconds but BTC testnet blocks can take much longer and are inconsistent:

- ETH: [sepolia.etherscan.io](https://sepolia.etherscan.io)
- BTC: [blockbook.tbtc-1.zelcore.io](https://blockbook.tbtc-1.zelcore.io) (the same testnet4 indexer the app itself queries)

## Security Notes

This starter app is a **reference implementation for integrating `wdk-core-kotlin`**, not a production-hardened wallet. The following simplifications are intentional design choices for sample-app clarity, not oversights, and are documented here so they are not mistaken for undisclosed vulnerabilities:

- **Key storage**: the encryption key and the encrypted seed are both stored together in Android `SharedPreferences` (`wdk_wallet`). This is not equivalent to hardware-backed key storage.
- **Backups**: `android:allowBackup="true"` is set in the manifest. Combined with the storage choice above, both the encryption key and the encrypted seed could be included in the same Android backup (e.g. via Auto Backup or `adb backup`).
- **Wallet packages**: the wallet packages, which hold the seed while they sign, are installed from npm at their newest version at build time, with no lockfile of this repository to pin them. See the note on wallet package versions above.

Production integrations should use `EncryptedSharedPreferences` backed by the Android Keystore, should independently review their backup policy (e.g. `android:allowBackup="false"` or explicit backup-rule exclusions) rather than relying on this starter's configuration, and should keep `.wdk/package-lock.json` of every release they ship, so that they know which wallet code it holds.

## Known Limitations

- **Transaction status**: the app shows "Transaction broadcast!" once `sendTransaction` returns a hash. This confirms the transaction was successfully submitted to the network — it does **not** mean the transaction has been mined or confirmed on-chain. Always verify actual confirmation via a block explorer for anything beyond casual testing.
- **Fee quotes on an empty wallet**: neither network can quote a fee for a wallet with no funds, so the Send screen shows "Unavailable" with the wallet's error. On Ethereum the text is the raw message of the RPC provider and changes with the provider.
- **No network**: with no connection a balance read on Ethereum fails with the message `no address`, which is the wallet's wording for a host it could not resolve.
- **Memory when the worklet is started again**: each new worklet in the same process leaves about 1 MB in use on V8 (about 47 MB on QuickJS). One worklet per process, the normal case, is not affected.
- **Tested on**: Android 16 and 17 emulators (arm64, 4 KB and 16 KB pages). Android 10 to 15 and x86_64 build but were not run by us.

## License

See the LICENSE file for details.
