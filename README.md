# Step Delta Helper

Minimal, offline-only Android companion app for `health-connect-view`.

## Overview

Samsung Health (`com.sec.android.app.shealth`) writes a single whole-day `StepsRecord` (`00:00:00.000`–`23:59:59.999`) to Health Connect whose count grows in place throughout the day. Because it is a single whole-day record rather than discrete intervals, `aggregate()` queries and intraday chart loaders cannot derive fine-grained movement curves from it.

**Step Delta Helper** bridges this gap without any network access:

1. **Periodic Background Sync:** A `WorkManager` job (`StepDeltaWorker`) runs every 15 minutes (`StepSyncScheduler`).
2. **Direct Record Reading:** Reads Samsung Health's cumulative daily step total via `HealthConnectClient.readRecords()` (never `aggregate(StepsRecord.COUNT_TOTAL)`).
3. **Delta & Gap Calculation (`StepDeltaCalculator`):**
   - **Day Rollover:** On date change, flushes any remaining delta for the previous day up to midnight before resetting today's baseline to `0`.
   - **Monotonic High-Water Mark:** Within the same day, the tracked baseline never decreases even if Samsung Health transiently reports a lower count.
   - **Smart Interval Chunking:**
     - `gap <= 60m`: Splits into `ceil(gap / 15m)` equal-duration intervals (each `<= 15m`) so `health-connect-view`'s `ActiveMinutes` (`LONGEST_MOVEMENT = 15m`) detects movement despite WorkManager scheduling jitter.
     - `60m < gap < 22h`: Writes a single catch-up interval to preserve the daily total without fabricating `<= 15m` movement records.
     - `gap >= 22h`: Splits into `ceil(gap / 22h)` (`>= 2`) equal intervals so every record stays below `TileChartLoader`'s 95%-of-day (`22h48m`) whole-day summary filter.
4. **Local State Persistence:** Tracks the current date, baseline step count, last sync timestamp, and worker status locally using Jetpack DataStore Preferences (`StepSyncStateStore`).
5. **Strict Offline Privacy:** `android.permission.INTERNET` is explicitly stripped from `AndroidManifest.xml` (`tools:node="remove"`), `android:allowBackup="false"` is set, and the Gradle `verifyNoInternetPermission` task (wired into `check`) fails the build if `INTERNET` ever leaks into the merged manifest.

## Project Setup

### Prerequisites

- **Android SDK:** `compileSdk` / `targetSdk` 37 (minor API level 1), `minSdk` 26 (Android 8.0+)
- **JDK:** Java 17 compatibility (Gradle daemon configured for JVM toolchain 25 in `gradle/gradle-daemon-jvm.properties`)
- **Gradle:** Wrapper included (`./gradlew`, Gradle 9.9.3, AGP 9.5.3, Kotlin 2.5.0)
- **ADB:** Android Platform Tools (`adb`) on your `PATH` for device installation

### Configure Local Environment

1. Clone the repository:

   ```bash
   git clone <repository-url>
   cd step-delta-helper
   ```

2. Ensure Android Studio or `local.properties` points to your Android SDK (this file is gitignored):

   ```properties
   sdk.dir=/path/to/Android/Sdk
   ```

3. Run unit tests, Android Lint, and the offline-manifest privacy check:

   ```bash
   ./gradlew check
   ```

## Building & Installing with ADB

1. Enable **Developer options** and **USB debugging** (or **Wireless debugging**) on your Android phone.
2. Connect your phone and verify ADB sees it:

   ```bash
   adb devices
   ```

   *(If using Wireless debugging, pair and connect first:)*

   ```bash
   adb pair <device-ip>:<pairing-port>
   adb connect <device-ip>:<port>
   ```

3. **Build the debug APK and install it with `adb`:**

   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

   Or build and install in one step via Gradle:

   ```bash
   ./gradlew installDebug
   ```

   *(Optional) Launch the app from the terminal:*

   ```bash
   adb shell am start -n de.steppicrew.stepdeltahelper/.MainActivity
   ```

   To build a release APK (currently configured with debug signing in `app/build.gradle.kts`):

   ```bash
   ./gradlew assembleRelease
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

## Required Phone Setup (OneUI & Health Connect)

1. **Health Connect Permissions:**
   Open **Step Delta Helper**, tap **Grant permissions**, and allow:
   - **Read steps**
   - **Write steps**
   - **Access data in the background**

2. **OneUI Battery Setting (Unrestricted):**
   Tap **Battery settings** -> **Battery** -> choose **Unrestricted** so OneUI does not defer 15-minute WorkManager ticks.

3. **Health Connect App Priority (*Steps*):**
   Tap **Open Health Connect** -> **App priority** -> **Steps**, and keep **Samsung Health** above **Step Delta Helper**.
   - Health Connect's daily `aggregate()` keeps Samsung Health's authoritative daily total.
   - `health-connect-view` uses **Step Delta Helper**'s `<= 15m` intervals for the intraday step curve shape and `ActiveMinutes` movement detection.
