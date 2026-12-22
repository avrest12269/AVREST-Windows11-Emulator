# AVREST Windows 11 Emulator (Android ARM64)

Native Kotlin & Jetpack Compose virtual machine manager built around a real **QEMU ARM64** engine (`qemu-system-aarch64`), **QMP** lifecycle control, **RFB/VNC** framebuffer display, sparse **QCOW2 v3** virtual disk creation, zero-permission **SAF ISO-9660/UDF** validation, **Room** persistence, real device ABI compatibility diagnostics, and a **Firebase AI Logic** troubleshooting assistant.

## Bundled Native & Firmware Assets

All ARM64 native binaries and EDK2 UEFI firmware images are already verified and packaged inside the repository:

- **QEMU ARM64 Native Closure (`app/src/main/jniLibs/arm64-v8a/`)**: 75 `ARM aarch64` ELF `.so` libraries (~70.6 MB total), including:
  - `libqemu-system-aarch64.so` (QEMU 11.1.4 headless system emulator, ~30 MB)
  - `libswtpm.so` (swtpm 0.10.2-1 TPM 2.0 emulator) and `libtpms.so` / dependencies
  - Manifest & SHA-256 checksums: `app/src/main/assets/qemu_manifest.json`
- **EDK2 / AAVMF ARM64 UEFI Firmware (`app/src/main/assets/firmware/`)**:
  - `edk2-aarch64-code.fdgz` (decompresses to 64 MiB UEFI code image `QEMU_EFI.fd` / `edk2-aarch64-code.fd`)
  - `edk2-arm-vars.fdgz` (decompresses to 64 MiB EFI variable store template `edk2-arm-vars.fd`)
  - `efi-virtio.rom` (VirtIO EFI option ROM)
  - `edk2-licenses.txt`
- `app/build.gradle.kts` enables `packaging.jniLibs.useLegacyPackaging = true` so Android extracts `.so` binaries to `nativeLibraryDir` with executable permissions.

## Real Device ABI & Diagnostic Separation

- The **Diagnostics** screen reads the live Android host ABI list via `Build.SUPPORTED_ABIS`, verifies `arm64-v8a` support, inspects Android version and available RAM (safe default VM RAM: **1024 MB**), and validates the QEMU binary ELF `e_machine` header.
- Simulated / development tests (e.g., Robolectric on an x86_64 host or Android Emulator) are explicitly labeled and separated from **physical Android device** verification. Never treat dev-host test output as a physical-device test result.

## Build Automatically with GitHub Actions

1. Sync this repository to GitHub (using Google AI Studio's **Sync to GitHub** button or `git push`).
2. Push to `main` / `master`, or open **Actions → Build AVREST Windows 11 Emulator APK → Run workflow** manually.
3. The workflow (`.github/workflows/android.yml`) uses **Temurin JDK 17** for the Android SDK and APK build (with JDK 21 only for Robolectric API 36 tests), uses the runner's preinstalled Android SDK without downgrading `sdkmanager`, verifies all QEMU ARM64 & UEFI assets, restores `debug.keystore` from `debug.keystore.base64`, runs `assembleDebug`, and runs `:app:testDebugUnitTest`.
4. Download the compiled APK artifact named **`AVREST-Windows11-Emulator-APK`**.

## Install the APK on Your Android Phone

1. On your Android phone, open the completed GitHub Actions run and download **`AVREST-Windows11-Emulator-APK`** (it downloads as a `.zip` file).
2. Extract the `.zip` archive using your Files app to get the `.apk` file.
3. Tap the `.apk` file. If prompted, enable **Install unknown apps** for your Files app or browser.
4. Confirm installation and open **AVREST Windows 11 Emulator**.
5. Open the **Diagnostics** screen and tap **Test Environment** to run real hardware, ABI (`arm64-v8a`), RAM, storage, UEFI, TPM 2.0, and QEMU execution checks directly on your physical phone.

## Local Build Instructions (Optional)

Requirements: **JDK 21**, Android SDK (with licenses accepted), and Gradle Wrapper (`./gradlew`).

```bash
chmod +x gradlew
base64 -d debug.keystore.base64 > debug.keystore
./gradlew :app:testDebugUnitTest
./gradlew assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Honest Hardware & Android Limitations

- The Fluent desktop shell inside the app is the **Host VM Manager UI**, never a fake Windows 11 desktop.
- Standard unrooted Android phones restrict `/dev/kvm`; QEMU uses multi-threaded TCG software emulation.
- Windows 11 ARM64 installation requires importing your own genuine Windows 11 ARM64 ISO via SAF and having sufficient free device storage (12 GB minimum / 24 GB recommended alongside a sparse 64 GB QCOW2 disk).
- To stay compliant with Google Play security policy, this app never downloads executable binaries at runtime.
