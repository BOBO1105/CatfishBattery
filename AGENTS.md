# Catfish Battery contributor & AI agent instructions

This document defines the non-negotiable engineering rules for both human contributors and AI coding agents working on `suyunkai/CatfishBattery`.

---

## 1. Non-negotiable product & safety invariants

- **Standalone pure-Java app**: This is the standalone `com.catfish.battery` Android application (Java 17, `minSdk 28`, `compileSdk 33`, no Kotlin dependency). Keep Android 9 compatibility, including the P145 UI. Do not import the rest of Custom Profiles (CF).
- **Preserve the original 3D pack UI & navigation**:
  - Keep the original `1180x470` 3D Schematic (`PackSchematicView` / `SchematicGeometry`), sensor anchors, energy-flow paths (`FlowOverlayView`) and **Schematic / Cells** navigation. These are separate top-level tabs after the shared layout update. The user explicitly rejected replacing it with a SOC-ring or heatmap dashboard.
  - Keep navigation at the top. Fit between the car's system status bar and climate dock; never hide or overlap vehicle controls.
- **Strictly read-only vehicle access**:
  - Keep VHAL, APVP, CarPropertyManager, CAN (`canspi`), and EVCC Open API **100% read-only**. Never send vehicle-property writes, actions, variable writes, or shell commands.
  - Allowed diagnostic requests are strictly read-only 3-byte UDS `0x22` (`ReadDataByIdentifier`) entries whitelisted in `UdsPolicy.java` and executed solely inside `BecmSoh.java`, guarded by an active Park (`GEAR == 4`) check and `releaseDiagWay()` in `finally`.
  - `ReadOnlyPolicyTest` statically scans production Java files and rejects forbidden write/action/UDS calls; never weaken or bypass it.
- **Honest telemetry only**:
  - Preserve real vs unavailable telemetry (`--` / `NaN`). Never put fabricated vehicle readings in production, never substitute `0` for missing data, and never present fixtures or emulator captures as live car evidence.
- **Preserve user history & vehicle state**:
  - Preserve existing app history, charge entries, settings, and EVCC authorization during updates (`adb install -r` for the active Android user).
  - **No uninstall, clear-data, or vehicle reboot without explicit user approval.**
- **Preserve attribution, source provenance & donation QR codes**:
  - Keep `LICENSE`, `NOTICE`, `NOTICE.md`, upstream attribution (`Antony-12s/CatfishBattery`), fork maintainer attribution (`@四十六` / `suyunkai/CatfishBattery`), and existing donation QR codes (`KOFI_URL` and `FORK_ALIPAY_URL` in `SettingsPage.java`). Never delete, blank out, or replace existing authors or donation codes in derivative work.
- **Zero secrets, signing keys, or private device data in git**:
  - Keep credentials, signing private keys (`*.keystore`, `*.jks`, `*.p12`, `*.key`), captured private vehicle data (`out/`, VINs, raw logs, private car screenshots), and APK binaries (`*.apk`) out of git.
  - Official APKs are published exclusively as GitHub Release assets via CI Secrets (`.github/workflows/release.yml`), never committed binaries.

---

## 2. Architecture boundaries (keep vehicle code isolated!)

Catfish Battery is split into four strict layers. **Never bypass these boundaries**:

1. **Identity & Capabilities** (`VehiclePlatform.java`, `VehicleProfile.java`):
   - Platform detection uses `Build.PRODUCT` (`VehiclePlatform`). Model detection uses `Build.MODEL`, `Build.PRODUCT`, and VHAL `INFO_MODEL` (`VehicleProfile.detectModel`).
   - Pack dimensions (cell count, Ah capacity, sensor count, usable Wh window, SOC window, rated range) are **observed live from the car**, never looked up from hardcoded model-to-kWh tables.
   - Express model differences only as **semantic capability methods** on `VehicleProfile` (e.g. `becmSohReadable()`), never as raw `if (model == XXX)` checks in UI pages.
2. **Read-Only Data Channels & Protocol Adapters** (`EvccApiProtocol.java`, `EvccApiChannel.java`, `ApvpSignalConfig.java`, `ApvpBatteryStream.java`, `VhalStream.java`, `CanSpiDecoder.java`, `CarProps.java`, `BecmSoh.java`):
   - Default channel mode is **EVCC Open API (`Mode.EVCC`)** with automatic **per-property fallback** to built-in channels; users may switch to **Built-in channels (`Mode.NATIVE`)** at any time in **Settings › Data connection**.
   - Prefer extending `EvccApiChannel.BINDINGS` (with source-scoped or active-source-gated selectors) for new models before adding custom native transports.
   - Never overwrite existing E245/EX5 CAN DBC signal definitions or APVP/VHAL IDs globally when adding another model — isolate protocol differences per platform/source.
3. **Canonical Signal Resolution** (`CarSignals.java`, `VehicleBatteryReader.java`, `PackEnergy.java`):
   - Convert all raw inputs into app units (`%`, `Wh`, `km`, `km/h`, `V`, `A`, `°C`, `mV`) with explicit range/validity guards (e.g. rejecting E245 APVP dead-zero `HvBattEgyAvlDcha1 = 0`).
   - Avoid Java ternary auto-unboxing pitfalls (`cond ? primitiveDouble : boxedDouble` throws `NullPointerException` when `boxedDouble` is `null`).
4. **Pure Models, Persistence & Native UI Pages** (`*Model.java`, `*Ledger.java`, `DataSheet.java`, `*Page.java`, `PackSchematicView.java`, `CellsView.java`):
   - Keep pure models runnable on plain JVM without Android Context and covered by unit tests.
   - UI pages must remain **model-agnostic**: consume `BatteryDataHub.dataJson()`, `CarSignals`, and `VehicleProfile` capability methods only.
   - Every user-visible English string must have a Chinese entry in `I18nStrings.java` (`I18nStringsTest` enforces this).

For adding a new car model, **always read and follow [docs/ADDING_A_VEHICLE.md](docs/ADDING_A_VEHICLE.md)** before writing code.

---

## 3. Required verification & communication discipline

- Before claiming changes work, run:
  ```sh
  ./gradlew :battery:testDebugUnitTest :battery:assembleRelease :battery:lintRelease
  ```
  and the relevant UI checks in [battery/tools/README.md](battery/tools/README.md) when UI or layout changes.
- **Keep verification claims strictly separated**:
  - **Build / unit tests / lint passed** ≠ **Emulator / VM QA passed** ≠ **Real-car verified**. State explicitly which level was actually run and what was not tested.
- **Run local firmware VM UI checks one device at a time**:
  - Start only the current test VM with its GUI visible. Finish its checks, restore its temporary settings, and close it before opening the next VM. Do not start multiple test VMs together. Do not stop unrelated VMs owned by another task.
- **Ask before external / high-impact actions**:
  - Always ask before `git push`, publishing releases, modifying repository secrets, or installing onto a real car.
- Keep commits focused, preserve Apache-2.0 attribution (`LICENSE`, `NOTICE`, `NOTICE.md`), and update `DECISIONS.md` / `README.md` when behavior or supported vehicle status changes.
