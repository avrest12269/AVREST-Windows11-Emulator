# Third-Party Open-Source Notices

AVREST Windows 11 Emulator bundles the following legally distributable, unmodified upstream open-source runtime components (packaged via `scripts/fetch_qemu_arm64.py` from official Termux `aarch64` Bionic builds at `https://packages.termux.dev/apt/termux-main/`).

## 1. QEMU ARM64 (`libqemu-system-aarch64.so`)
- **Package**: `qemu-system-aarch64-headless` `1:11.1.4` (`arm64-v8a`, Android API 24, 16 KB page-aligned)
- **Upstream Source**: https://www.qemu.org/ / https://github.com/qemu/qemu
- **Packaging Source**: https://github.com/termux/termux-packages (`packages/qemu-system-x86-64-headless` / `qemu-system-aarch64-headless`)
- **License**: GNU General Public License v2.0 (GPL-2.0-or-later) for QEMU; accompanying runtime libraries under their respective open-source licenses (LGPL-2.1, MIT, BSD-2/3-Clause, zlib, Apache-2.0, OpenSSL).
- **Android Packaging Adjustment**: Versioned SONAMEs (`lib*.so.X`) and `DT_RUNPATH` were normalized in-place to unversioned `lib*.so` + `$ORIGIN` so Android's `PackageManager` extracts all 75 ELF64 AArch64 binaries into `nativeLibraryDir` and `/system/bin/linker64` resolves every `DT_NEEDED` dependency cleanly. See `app/src/main/assets/qemu_manifest.json` for exact SHA-256 checksums and rename mappings.

## 2. Tianocore EDK2 / AAVMF ARM64 UEFI Firmware
- **Package**: `qemu-common` `1:11.1.4`
- **Files**:
  - `app/src/main/assets/firmware/edk2-aarch64-code.fdgz` → extracts to 64 MiB `QEMU_EFI.fd` (SHA-256: `47765fe344818cbc464b1c14ae658fb4b854f5c2ceffa982411731eb4865594d`)
  - `app/src/main/assets/firmware/edk2-arm-vars.fdgz` → extracts to 64 MiB `edk2-arm-vars.fd` template (SHA-256: `b3b855c5a80310168051164986855692d1bdb06e67619856177965cd87c6774f`)
  - `app/src/main/assets/firmware/efi-virtio.rom` (VirtIO UEFI option ROM)
- **Upstream Source**: https://github.com/tianocore/edk2
- **License**: BSD-2-Clause-Patent (full license text included in `app/src/main/assets/firmware/edk2-licenses.txt`).
- **Note**: ARM64 `qemu-system-aarch64 -machine virt` uses AAVMF / `edk2-aarch64-code.fd` (not x86 `OVMF.fd`).

## 3. Shared Runtime Libraries (69 QEMU deps + 4 swtpm deps in `app/src/main/jniLibs/arm64-v8a/`)
All sibling `.so` files represent the exact transitive `DT_NEEDED` closure of `libqemu-system-aarch64.so` and `libswtpm.so` (excluding Android public system libraries `libc.so`, `libm.so`, `libdl.so`, `liblog.so`, `libandroid.so`, etc.). Major components include GLib/GObject/GIO (LGPL-2.1), Pixman (MIT), zlib (zlib license), zstd (BSD-3), libslirp (BSD-3), GnuTLS/Nettle/Hogweed/GMP (LGPL-2.1/GPL-3), OpenSSL (Apache-2.0), libpng (libpng), libjpeg-turbo (IJG/BSD-3), libcurl (curl/MIT), libssh (LGPL-2.1), libusb (LGPL-2.1), libfdt/dtc (BSD-2/GPL-2), ncurses (MIT-like), libiconv (LGPL-2.1), ALSA/PulseAudio/JACK/GStreamer/SPICE client libs (LGPL-2.1), and LLVM/libc++ runtime (Apache-2.0 with LLVM Exception).

## 4. Software TPM 2.0 Emulator (`libswtpm.so`)
- **Packages**: `swtpm` `0.10.2-1`, `libtpms` `0.10.3-1`, `json-glib` `1.10.8`, `libseccomp` `2.6.2` (`arm64-v8a`, Android API 24, 16 KB page-aligned)
- **Files**: `libswtpm.so`, `libswtpm_libtpms.so`, `libtpms.so`, `libjson-glib-1.0.so`, `libseccomp.so`
- **Upstream Sources**: https://github.com/stefanberger/swtpm and https://github.com/stefanberger/libtpms
- **Licenses**: BSD-3-Clause (`swtpm`, `libtpms`), LGPL-2.1 (`json-glib`, `libseccomp`).
- **SHA-256 (`libswtpm.so`)**: `c5a1bdcf7bb9df1dc47b4d47c943973b4a442d39ab7ede2f27476ebf766378b7`
- **Android Note**: Invoked with `--seccomp action=none --flags not-need-init,startup-clear` to stay compatible with Android's process sandbox and self-initialize without external Termux helper scripts.
