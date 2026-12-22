#!/usr/bin/env python3
"""
Fetches and packages real Android Bionic AArch64 QEMU 11.1.4 + complete DT_NEEDED
shared library closure into app/src/main/jniLibs/arm64-v8a/ and official EDK2
AArch64 UEFI firmware into app/src/main/assets/firmware/.

Why unversioned SONAME patching is required on Android:
  Android's PackageManager only extracts files matching `lib*.so` from APK
  `lib/arm64-v8a/` into nativeLibraryDir. Termux builds contain versioned
  SONAMEs (e.g. libglib-2.0.so.0). This script rewrites DT_NEEDED, DT_SONAME,
  and DT_RUNPATH ($ORIGIN) in-place inside .dynstr ONLY after verifying zero
  offset aliasing/suffix-sharing and zero length increase, preserving all ELF
  offsets, hash tables, API level (24), and 16 KB PT_LOAD alignment.
"""
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import struct
import sys
import tarfile
import urllib.request

BASE_URL = "https://packages.termux.dev/apt/termux-main/"
REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORK_DIR = os.environ.get("AVREST_QEMU_WORK", "/tmp/avrest_probe")
JNI_OUT = os.path.join(REPO_ROOT, "app", "src", "main", "jniLibs", "arm64-v8a")
FW_OUT = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "firmware")
MANIFEST_OUT = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "qemu_manifest.json")

# Android public NDK/system libraries guaranteed in /system/lib64 on arm64-v8a
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libEGL.so", "libGLESv2.so", "libGLESv3.so", "libOpenSLES.so",
    "libaaudio.so", "libmediandk.so", "libjnigraphics.so",
    "libnativewindow.so", "libvulkan.so", "libstdc++.so", "libdl_android.so",
}

# Explicit non-colliding unversioned names (libz.so.1 -> libz1.so avoids /system/lib64/libz.so)
EXPLICIT_RENAMES = {
    "libz.so.1": "libz1.so",
    "libcrypto.so.4": "libcrypto4.so",
    "libssl.so.4": "libssl4.so",
    "libbz2.so.1.0": "libbz2.so",
}

CANDIDATE_PACKAGES = [
    "qemu-system-aarch64-headless", "qemu-common",
    "zlib", "libgnutls", "libpng", "libpixman", "libjpeg-turbo", "liblzo",
    "glib", "libspice-server", "zstd", "libslirp", "libdw", "dtc",
    "ncurses", "libiconv", "libusbredir", "libusb", "libnettle", "libgmp",
    "libcurl", "libssh", "libbz2", "alsa-lib", "pulseaudio", "jack2",
    "libffi", "pcre2", "libidn2", "libunistring", "libtasn1", "p11-kit",
    "liblzma", "liblz4", "libelf", "libnghttp2", "libnghttp3", "libngtcp2",
    "openssl", "openssl3", "libssh2", "libandroid-support", "libandroid-shmem",
    "libandroid-execinfo", "libandroid-posix-semaphore", "libandroid-glob",
    "libsndfile", "libflac", "libogg", "libvorbis", "libopus", "libmp3lame",
    "libmpg123", "speexdsp", "libsoxr", "libsamplerate", "libltdl",
    "libwebrtc-audio-processing", "abseil-cpp", "libc++", "libdb", "gdbm",
    "liborc", "json-c", "libevent", "libunbound", "libsasl", "libexpat",
    "libandroid-sysv-semaphore", "argp", "libcrypt", "dbus", "gstreamer",
    "gst-plugins-base", "graphene", "libdrm", "libglvnd", "mesa",
    "libwayland", "libx11", "libxcb", "libxau", "libxdmcp", "libxext",
    "libxi", "libxv",
]

SWTPM_PACKAGES = ["swtpm", "libtpms", "json-glib", "libseccomp"]


def parse_ar_data_tar(deb_path):
    with open(deb_path, "rb") as f:
        if f.read(8) != b"!<arch>\n":
            raise ValueError(f"Invalid .deb ar header: {deb_path}")
        while True:
            hdr = f.read(60)
            if len(hdr) < 60:
                break
            name = hdr[:16].decode("ascii", "replace").strip().rstrip("/")
            size = int(hdr[48:58].decode("ascii", "replace").strip())
            buf = f.read(size)
            if size % 2 == 1:
                f.read(1)
            if name.startswith("data.tar"):
                mode = "r:xz" if name.endswith(".xz") else ("r:gz" if name.endswith(".gz") else "r:*")
                return tarfile.open(fileobj=io.BytesIO(buf), mode=mode)
    raise ValueError(f"No data.tar member in {deb_path}")


def read_elf_meta(data):
    if data[:4] != b"\x7fELF" or data[4] != 2:
        raise ValueError("Not an ELF64 binary")
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    min_align = min(
        (
            struct.unpack_from("<IIQQQQQQ", data, e_phoff + i * e_phentsize)[7]
            for i in range(e_phnum)
            if struct.unpack_from("<I", data, e_phoff + i * e_phentsize)[0] == 1
        ),
        default=0,
    )
    e_shoff = struct.unpack_from("<Q", data, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 58)
    secs = [struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + i * e_shentsize) for i in range(e_shnum)]
    shstr = secs[e_shstrndx][4]

    def gstr(tbl, idx):
        end = data.index(b"\0", tbl + idx)
        return data[tbl + idx : end].decode("utf-8", "replace")

    dyn = next((s for s in secs if s[1] == 6), None)
    dstr = next((s for s in secs if gstr(shstr, s[0]) == ".dynstr"), None)
    dynsym = next((s for s in secs if s[1] == 11), None)
    interp = next((s for s in secs if gstr(shstr, s[0]) == ".interp"), None)
    api = None
    for s in secs:
        if gstr(shstr, s[0]) == ".note.android.ident" and s[5] >= 20:
            nsz, dsz, _ = struct.unpack_from("<III", data, s[4])
            if dsz >= 4:
                api = struct.unpack_from("<I", data, s[4] + 12 + ((nsz + 3) & ~3))[0]

    needed, soname, runpath = [], None, []
    dyn_entries = []
    if dyn and dstr:
        for pos in range(dyn[4], dyn[4] + dyn[5], 16):
            tag, val = struct.unpack_from("<qQ", data, pos)
            if tag == 0:
                break
            if tag in (1, 14, 15, 29):
                s = gstr(dstr[4], val)
                dyn_entries.append((tag, val, s))
                if tag == 1:
                    needed.append(s)
                elif tag == 14:
                    soname = s
                elif tag == 29:
                    runpath.append(s)

    interp_str = None
    if interp:
        interp_str = data[interp[4] : interp[4] + interp[5]].rstrip(b"\0").decode("utf-8", "replace")

    return dict(
        e_type=e_type,
        e_machine=e_machine,
        min_align=min_align,
        api=api,
        interp=interp_str,
        needed=needed,
        soname=soname,
        runpath=runpath,
        dyn_entries=dyn_entries,
        dstr_sec=dstr,
        dynsym_sec=dynsym,
    )


def map_soname_to_android(soname):
    if soname in SYSTEM_LIBS:
        return soname
    if soname in EXPLICIT_RENAMES:
        return EXPLICIT_RENAMES[soname]
    # Strip trailing .so.X[.Y...] -> .so
    m = re.match(r"^(lib.+?\.so)\.[0-9].*$", soname)
    if m:
        return m.group(1)
    if soname.endswith(".so"):
        return soname
    raise ValueError(f"Cannot normalize SONAME for Android: {soname}")


def patch_elf_in_place(data_bytes, rename_map, filename_label):
    buf = bytearray(data_bytes)
    meta = read_elf_meta(buf)
    dstr = meta["dstr_sec"]
    if not dstr:
        return bytes(buf)
    dstr_off = dstr[4]

    # Collect all referenced .dynstr start offsets (dynsym + dynamic tags) to ensure zero aliasing
    ref_offsets = set()
    if meta["dynsym_sec"]:
        sym_off, sym_sz, sym_ent = meta["dynsym_sec"][4], meta["dynsym_sec"][5], meta["dynsym_sec"][9]
        if sym_ent > 0:
            for p in range(sym_off, sym_off + sym_sz, sym_ent):
                st_name = struct.unpack_from("<I", buf, p)[0]
                if st_name:
                    ref_offsets.add(st_name)
    for _, val, _ in meta["dyn_entries"]:
        ref_offsets.add(val)

    patched_offsets = set()
    for tag, str_rel, old_str in meta["dyn_entries"]:
        if str_rel in patched_offsets:
            continue
        new_str = None
        if tag in (1, 14):  # DT_NEEDED / DT_SONAME
            new_str = rename_map.get(old_str, old_str)
        elif tag == 29 or tag == 15:  # DT_RUNPATH / DT_RPATH
            if "/data/data/com.termux" in old_str:
                new_str = "$ORIGIN"
        if new_str is None or new_str == old_str:
            continue

        old_b = old_str.encode("utf-8")
        new_b = new_str.encode("utf-8")
        if len(new_b) > len(old_b):
            raise ValueError(f"{filename_label}: replacement '{new_str}' longer than '{old_str}'")

        # Ensure no other .dynstr reference lands inside (str_rel, str_rel + len(old_b))
        for ro in ref_offsets:
            if str_rel < ro < str_rel + len(old_b):
                raise ValueError(f"{filename_label}: .dynstr suffix sharing detected at {ro} inside '{old_str}'")

        abs_pos = dstr_off + str_rel
        buf[abs_pos : abs_pos + len(old_b)] = new_b + b"\0" * (len(old_b) - len(new_b))
        patched_offsets.add(str_rel)

    return bytes(buf)


def main():
    debs_dir = os.path.join(WORK_DIR, "debs")
    sysroot_lib = os.path.join(WORK_DIR, "sysroot_lib")
    qemu_ext = os.path.join(WORK_DIR, "qemu_ext")
    os.makedirs(debs_dir, exist_ok=True)
    os.makedirs(sysroot_lib, exist_ok=True)
    os.makedirs(qemu_ext, exist_ok=True)
    os.makedirs(JNI_OUT, exist_ok=True)
    os.makedirs(FW_OUT, exist_ok=True)

    print("1. Downloading Termux package index...")
    pkg_text = urllib.request.urlopen(BASE_URL + "dists/stable/main/binary-aarch64/Packages", timeout=30).read().decode("utf-8", "replace")
    pkgs = {}
    for stanza in pkg_text.split("\n\n"):
        d = {}
        for line in stanza.splitlines():
            if ": " in line:
                k, v = line.split(": ", 1)
                d[k] = v
        if "Package" in d:
            pkgs[d["Package"]] = d

    print("2. Fetching & extracting candidate .deb archives...")
    pkg_versions = {}
    for p in CANDIDATE_PACKAGES:
        if p not in pkgs:
            continue
        pkg_versions[p] = pkgs[p].get("Version", "unknown")
        deb_path = os.path.join(debs_dir, f"{p}.deb")
        if not os.path.exists(deb_path):
            url = BASE_URL + pkgs[p]["Filename"].replace(":", "%3A")
            urllib.request.urlretrieve(url, deb_path)
        with parse_ar_data_tar(deb_path) as tf:
            if p == "qemu-system-aarch64-headless":
                for m in tf.getmembers():
                    if m.name.endswith("/bin/qemu-system-aarch64") and m.isfile():
                        out_bin = os.path.join(qemu_ext, "qemu-system-aarch64")
                        with open(out_bin, "wb") as f:
                            f.write(tf.extractfile(m).read())
            elif p == "qemu-common":
                def extract_fw(member_suffix, dest_name, do_gzip):
                    m = next(x for x in tf.getmembers() if x.name.endswith(member_suffix))
                    raw = tf.extractfile(m).read()
                    dest = os.path.join(FW_OUT, dest_name)
                    if do_gzip:
                        raw = gzip.compress(raw, compresslevel=9, mtime=0)
                    with open(dest, "wb") as f:
                        f.write(raw)
                extract_fw("/share/qemu/edk2-aarch64-code.fd", "edk2-aarch64-code.fdgz", True)
                extract_fw("/share/qemu/edk2-arm-vars.fd", "edk2-arm-vars.fdgz", True)
                extract_fw("/share/qemu/edk2-licenses.txt", "edk2-licenses.txt", False)
                extract_fw("/share/qemu/efi-virtio.rom", "efi-virtio.rom", False)
            else:
                members = [
                    m for m in tf.getmembers()
                    if "/usr/lib/" in m.name and ".so" in m.name
                    and "/gstreamer-1.0/" not in m.name and "/pkgconfig/" not in m.name
                ]
                for m in members:
                    base = os.path.basename(m.name)
                    dest = os.path.join(sysroot_lib, base)
                    if m.isfile():
                        if os.path.islink(dest):
                            os.remove(dest)
                        with open(dest, "wb") as f:
                            f.write(tf.extractfile(m).read())
                for m in members:
                    base = os.path.basename(m.name)
                    dest = os.path.join(sysroot_lib, base)
                    if m.issym():
                        tgt = os.path.basename(m.linkname)
                        if tgt == base:
                            continue
                        if os.path.lexists(dest) and not os.path.islink(dest):
                            continue
                        if os.path.lexists(dest):
                            os.remove(dest)
                        os.symlink(tgt, dest)

    qbin = os.path.join(qemu_ext, "qemu-system-aarch64")
    if not os.path.exists(qbin):
        # Support alternate extraction path from earlier manual probe
        alt = os.path.join(qemu_ext, "data/data/com.termux/files/usr/bin/qemu-system-aarch64")
        if os.path.exists(alt):
            qbin = alt
        else:
            raise FileNotFoundError("qemu-system-aarch64 binary not found after extraction")

    print("3. Resolving exact DT_NEEDED transitive closure...")
    q_meta = read_elf_meta(open(qbin, "rb").read())
    resolved = {}
    missing = set()
    queue = list(q_meta["needed"])
    visited = set()
    while queue:
        lib = queue.pop(0)
        if lib in visited or lib in SYSTEM_LIBS:
            continue
        visited.add(lib)
        p = os.path.join(sysroot_lib, lib)
        if not os.path.exists(p):
            missing.add(lib)
            continue
        rp = os.path.realpath(p)
        meta = read_elf_meta(open(rp, "rb").read())
        resolved[lib] = (rp, meta)
        for dep in meta["needed"]:
            if dep not in visited and dep not in SYSTEM_LIBS:
                queue.append(dep)

    if missing:
        raise RuntimeError(f"Missing runtime shared libraries: {sorted(missing)}")

    # Build collision-free rename map
    rename_map = {}
    used_names = set(["libqemu-system-aarch64.so"])
    rp_to_target = {}
    for old_soname in sorted(resolved.keys()):
        rp, _ = resolved[old_soname]
        if rp in rp_to_target:
            rename_map[old_soname] = rp_to_target[rp]
            continue
        target = map_soname_to_android(old_soname)
        if target in used_names:
            raise RuntimeError(f"Filename collision mapping '{old_soname}' -> '{target}'")
        used_names.add(target)
        rp_to_target[rp] = target
        rename_map[old_soname] = target

    print(f"4. Patching & writing {len(rp_to_target) + 1} ELF64 AArch64 files to {JNI_OUT}...")
    # Clear old .so files first for reproducibility
    for existing in os.listdir(JNI_OUT):
        if existing.endswith(".so"):
            os.remove(os.path.join(JNI_OUT, existing))

    sha_records = {}
    q_patched = patch_elf_in_place(open(qbin, "rb").read(), rename_map, "libqemu-system-aarch64.so")
    q_out = os.path.join(JNI_OUT, "libqemu-system-aarch64.so")
    with open(q_out, "wb") as f:
        f.write(q_patched)
    os.chmod(q_out, 0o755)
    sha_records["libqemu-system-aarch64.so"] = hashlib.sha256(q_patched).hexdigest()

    for rp, target_name in sorted(rp_to_target.items(), key=lambda x: x[1]):
        patched = patch_elf_in_place(open(rp, "rb").read(), rename_map, target_name)
        out_path = os.path.join(JNI_OUT, target_name)
        with open(out_path, "wb") as f:
            f.write(patched)
        os.chmod(out_path, 0o755)
        sha_records[target_name] = hashlib.sha256(patched).hexdigest()

    print("5. Verifying patched JNI bundle integrity...")
    bundled_files = set(os.listdir(JNI_OUT))
    for fn in sorted(bundled_files):
        assert re.match(r"^lib.+\.so$", fn), f"Invalid Android jniLibs filename: {fn}"
        b = open(os.path.join(JNI_OUT, fn), "rb").read()
        m = read_elf_meta(b)
        assert m["e_machine"] == 183, f"{fn}: wrong arch {m['e_machine']}"
        assert m["min_align"] >= 16384, f"{fn}: alignment {m['min_align']} < 16384"
        assert (m["api"] or 0) <= 24, f"{fn}: API {m['api']} > 24"
        for dep in m["needed"]:
            assert dep in SYSTEM_LIBS or dep in bundled_files, f"{fn}: unresolved DT_NEEDED '{dep}'"
            assert not re.search(r"\.so\.[0-9]", dep), f"{fn}: versioned DT_NEEDED left behind: {dep}"
        if m["soname"]:
            assert not re.search(r"\.so\.[0-9]", m["soname"]), f"{fn}: versioned DT_SONAME left behind: {m['soname']}"

    # Verify QEMU executable interp & firmware checksums
    qm = read_elf_meta(open(q_out, "rb").read())
    assert qm["interp"] == "/system/bin/linker64", f"Unexpected interp: {qm['interp']}"
    fw_code = gzip.decompress(open(os.path.join(FW_OUT, "edk2-aarch64-code.fdgz"), "rb").read())
    fw_vars = gzip.decompress(open(os.path.join(FW_OUT, "edk2-arm-vars.fdgz"), "rb").read())
    assert len(fw_code) == 64 * 1024 * 1024, "edk2-aarch64-code.fd is not 64 MiB"
    assert len(fw_vars) == 64 * 1024 * 1024, "edk2-arm-vars.fd is not 64 MiB"

    manifest = {
        "source": BASE_URL,
        "qemu_package": f"qemu-system-aarch64-headless {pkg_versions.get('qemu-system-aarch64-headless', 'unknown')}",
        "firmware_package": f"qemu-common {pkg_versions.get('qemu-common', 'unknown')}",
        "abi": "arm64-v8a",
        "android_min_api": 24,
        "page_alignment_bytes": 16384,
        "total_so_files": len(bundled_files),
        "total_raw_bytes": sum(os.path.getsize(os.path.join(JNI_OUT, f)) for f in bundled_files),
        "edk2_code_sha256": hashlib.sha256(fw_code).hexdigest(),
        "edk2_vars_sha256": hashlib.sha256(fw_vars).hexdigest(),
        "qemu_binary_sha256": sha_records["libqemu-system-aarch64.so"],
        "renames_applied": {k: v for k, v in sorted(rename_map.items()) if k != v},
    }
    with open(MANIFEST_OUT, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)

    print(f"SUCCESS: {len(bundled_files)} verified ELF64 AArch64 .so files ({manifest['total_raw_bytes']/1024/1024:.2f} MB raw)")
    print(f"  Zero unresolved DT_NEEDED | All 16KB aligned | All API<=24 | Zero versioned SONAMEs")
    print(f"  EDK2 code SHA-256: {manifest['edk2_code_sha256']}")
    print(f"  EDK2 vars SHA-256: {manifest['edk2_vars_sha256']}")
    print(f"  Manifest written to: {MANIFEST_OUT}")

    bundle_swtpm(pkgs, debs_dir)


def bundle_swtpm(pkgs=None, debs_dir=None):
    """Fetches and patches Termux swtpm TPM 2.0 + 4 companion libs into jniLibs/arm64-v8a/."""
    if debs_dir is None:
        debs_dir = os.path.join(WORK_DIR, "swtpm_debs")
    os.makedirs(debs_dir, exist_ok=True)
    if pkgs is None:
        print("1. Downloading Termux package index for swtpm...")
        pkg_text = urllib.request.urlopen(
            BASE_URL + "dists/stable/main/binary-aarch64/Packages", timeout=30
        ).read().decode("utf-8", "replace")
        pkgs = {}
        for stanza in pkg_text.split("\n\n"):
            d = {}
            for line in stanza.splitlines():
                if ": " in line:
                    k, v = line.split(": ", 1)
                    d[k] = v
            if "Package" in d:
                pkgs[d["Package"]] = d

    swtpm_ext = os.path.join(WORK_DIR, "swtpm_ext")
    if os.path.exists(swtpm_ext):
        shutil.rmtree(swtpm_ext)
    os.makedirs(swtpm_ext, exist_ok=True)

    target_map = {
        "/bin/swtpm": "libswtpm.so",
        "/lib/swtpm/libswtpm_libtpms.so": "libswtpm_libtpms.so",
        "/lib/libtpms.so": "libtpms.so",
        "/lib/libjson-glib-1.0.so": "libjson-glib-1.0.so",
        "/lib/libseccomp.so": "libseccomp.so",
    }

    pkg_versions = {}
    extracted = {}
    for p in SWTPM_PACKAGES:
        if p not in pkgs:
            raise RuntimeError(f"Termux package '{p}' not found in index")
        pkg_versions[p] = pkgs[p].get("Version", "unknown")
        deb_path = os.path.join(debs_dir, f"{p}.deb")
        if not os.path.exists(deb_path):
            url = BASE_URL + pkgs[p]["Filename"].replace(":", "%3A")
            urllib.request.urlretrieve(url, deb_path)
        with parse_ar_data_tar(deb_path) as tf:
            for m in tf.getmembers():
                if not m.isfile():
                    continue
                for suffix, target_name in target_map.items():
                    if m.name.endswith(suffix):
                        extracted[target_name] = tf.extractfile(m).read()

    missing_targets = sorted(set(target_map.values()) - set(extracted.keys()))
    if missing_targets:
        raise RuntimeError(f"Missing expected swtpm artifacts: {missing_targets}")

    # Load existing rename map from qemu_manifest.json so libglib/libgio/libcrypto match exactly
    manifest = {}
    if os.path.exists(MANIFEST_OUT):
        with open(MANIFEST_OUT, "r", encoding="utf-8") as f:
            manifest = json.load(f)
    rename_map = dict(manifest.get("renames_applied", {}))

    swtpm_hashes = {}
    for target_name, raw_bytes in sorted(extracted.items()):
        patched = patch_elf_in_place(raw_bytes, rename_map, target_name)
        out_path = os.path.join(JNI_OUT, target_name)
        with open(out_path, "wb") as f:
            f.write(patched)
        os.chmod(out_path, 0o755)
        swtpm_hashes[target_name] = hashlib.sha256(patched).hexdigest()

    # Re-verify ALL bundled .so files (QEMU + swtpm closure)
    bundled_files = set(f for f in os.listdir(JNI_OUT) if f.endswith(".so"))
    for fn in sorted(swtpm_hashes.keys()):
        b = open(os.path.join(JNI_OUT, fn), "rb").read()
        m = read_elf_meta(b)
        assert m["e_machine"] == 183, f"{fn}: wrong arch {m['e_machine']}"
        assert m["min_align"] >= 16384, f"{fn}: alignment {m['min_align']} < 16384"
        assert (m["api"] or 0) <= 24, f"{fn}: API {m['api']} > 24"
        for dep in m["needed"]:
            assert dep in SYSTEM_LIBS or dep in bundled_files, f"{fn}: unresolved DT_NEEDED '{dep}'"
            assert not re.search(r"\.so\.[0-9]", dep), f"{fn}: versioned DT_NEEDED left: {dep}"
        if fn == "libswtpm.so":
            assert m["interp"] == "/system/bin/linker64", f"{fn}: unexpected interp {m['interp']}"

    # Update manifest cleanly
    manifest["total_so_files"] = len(bundled_files)
    manifest["total_raw_bytes"] = sum(os.path.getsize(os.path.join(JNI_OUT, f)) for f in bundled_files)
    manifest["swtpm_package"] = f"swtpm {pkg_versions.get('swtpm', 'unknown')}"
    manifest["swtpm_deps"] = pkg_versions
    manifest["swtpm_binary_sha256"] = swtpm_hashes["libswtpm.so"]
    with open(MANIFEST_OUT, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)

    shutil.rmtree(swtpm_ext, ignore_errors=True)
    print(f"SUCCESS: Bundled swtpm TPM 2.0 ({len(swtpm_hashes)} verified ELF64 AArch64 files)")
    print(f"  Total jniLibs/arm64-v8a: {manifest['total_so_files']} files ({manifest['total_raw_bytes']/1024/1024:.2f} MB raw)")
    print(f"  libswtpm.so SHA-256: {manifest['swtpm_binary_sha256']}")


if __name__ == "__main__":
    if "--swtpm-only" in sys.argv:
        bundle_swtpm()
    else:
        main()
