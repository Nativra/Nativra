#!/usr/bin/env python3
"""Provision ios-linux/darwinkit v1.1.10 (7aeb3aec0) environments on ubuntu-24.04 runners.

Fail-closed Private GHCR Apple SDK provisioning (zero external URL secrets,
zero graceful skips):
  - pull-sdk:        Pull & SHA-verify ghcr.io/nativra/darwinkit-apple-sdk:xcode-26
  - prepare-ios-kmp: Stage Private GHCR Xcode SDK + Kotlin 2.4.20 Linux-Apple overlay
  - prepare-x86sim:  Stage Private GHCR XcodeSystemResources.pkg + Vulkan Lavapipe + x86sim
  - sign-ipa:        Linux IPA signing via rcodesign + embedded.mobileprovision
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import sys
import tempfile
import zipfile

PINNED_DARWINKIT_VERSION = "v1.1.10"
PINNED_DARWINKIT_SHA = "7aeb3aec0f2c71bc880bfdb3f8019395b745ce2b"
PINNED_APPIMAGE_NAME = "darwinkit-1.1.10-x86_64.AppImage"
PINNED_APPIMAGE_URL = (
    f"https://github.com/ios-linux/darwinkit/releases/download/"
    f"{PINNED_DARWINKIT_VERSION}/{PINNED_APPIMAGE_NAME}"
)
PINNED_APPIMAGE_SHA256 = "411d1b8a500c3e179f664b33de621e8acda998af7677a7888522d98b2bdaadd9"
PINNED_IOS_BUILD = "24B8117"
PINNED_KOTLIN_VERSION = "2.4.20"
DEFAULT_GHCR_SDK_REF = "ghcr.io/nativra/darwinkit-apple-sdk:xcode-26"
DEFAULT_DEST_ROOT = Path("/mnt/darwinkit")

REPO_ROOT = Path(__file__).resolve().parents[2]
PULL_SCRIPT = Path(__file__).resolve().parent / "darwinkit-pull-private-sdk.sh"


def _run(cmd: list[str], *, env: dict[str, str] | None = None, cwd: Path | None = None) -> None:
    subprocess.run(cmd, env=env, cwd=str(cwd) if cwd else None, check=True)


def _append_github_file(env_var: str, lines: list[str]) -> None:
    target = os.environ.get(env_var)
    if not target:
        return
    with Path(target).open("a", encoding="utf-8") as fh:
        for line in lines:
            fh.write(f"{line}\n")


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def check_required_secrets(names: list[str], mode: str) -> None:
    missing = [name for name in names if not os.environ.get(name, "").strip()]
    if missing:
        msg = (
            f"Missing required credentials for darwinkit Linux {mode}: "
            f"{', '.join(missing)}. Fail-closed: cannot proceed."
        )
        print(f"::error::{msg}", file=sys.stderr)
        raise SystemExit(1)


def require_ghcr_token(mode: str) -> str:
    token = os.environ.get("GHCR_TOKEN", "").strip() or os.environ.get("GITHUB_TOKEN", "").strip()
    if not token:
        msg = (
            f"Missing GITHUB_TOKEN or GHCR_TOKEN for private GHCR Apple SDK pull in {mode}. "
            "Ensure workflow has permissions: packages: read."
        )
        print(f"::error::{msg}", file=sys.stderr)
        raise SystemExit(1)
    return token


def pull_private_sdk(
    image_ref: str = DEFAULT_GHCR_SDK_REF,
    dest_root: Path = DEFAULT_DEST_ROOT,
    *,
    keep_system_resources: bool = True,
) -> tuple[Path, Path]:
    require_ghcr_token("pull-sdk")
    xcode_app = dest_root / "Xcode.app"
    inputs_dir = dest_root / "inputs"
    sysres_pkg = inputs_dir / "XcodeSystemResources.pkg"
    already_staged = (xcode_app / "Contents" / "Developer").is_dir() and (
        not keep_system_resources or sysres_pkg.is_file()
    )
    if not already_staged:
        env = os.environ.copy()
        env["KEEP_SYSTEM_RESOURCES"] = "true" if keep_system_resources else "false"
        _run(["bash", str(PULL_SCRIPT), image_ref, str(dest_root)], env=env)
    if not (xcode_app / "Contents" / "Developer").is_dir():
        raise FileNotFoundError(f"Expected unpacked Xcode.app under {xcode_app}")
    if keep_system_resources and not sysres_pkg.is_file():
        raise FileNotFoundError(f"Expected XcodeSystemResources.pkg at {sysres_pkg}")
    return xcode_app, inputs_dir


def extract_appimage(dest_dir: Path) -> Path:
    bin_dir = dest_dir / "bin"
    bin_dir.mkdir(parents=True, exist_ok=True)
    appimage = dest_dir / PINNED_APPIMAGE_NAME
    if not appimage.is_file():
        _run(["curl", "-fsSL", "--retry", "3", PINNED_APPIMAGE_URL, "-o", str(appimage)])
    actual = _sha256_file(appimage)
    if actual != PINNED_APPIMAGE_SHA256:
        raise RuntimeError(
            f"AppImage SHA-256 mismatch: expected {PINNED_APPIMAGE_SHA256}, got {actual}"
        )
    appimage.chmod(0o755)
    squash = dest_dir / "squashfs-root"
    if not squash.is_dir():
        _run([str(appimage), "--appimage-extract"], cwd=dest_dir)
    for tool in ("x86sim", "xtool", "actool"):
        src = squash / "usr" / "bin" / tool
        dst = bin_dir / tool
        if src.exists():
            if dst.exists() or dst.is_symlink():
                dst.unlink()
            dst.symlink_to(src)
    _append_github_file("GITHUB_PATH", [str(bin_dir)])
    return bin_dir


def extract_mobileprovision_plist(profile_bytes: bytes) -> dict:
    """Extract the embedded XML plist from a DER-encoded CMS .mobileprovision."""
    start = profile_bytes.find(b"<?xml")
    end = profile_bytes.find(b"</plist>")
    if start == -1 or end == -1 or end <= start:
        raise ValueError("Invalid .mobileprovision: embedded XML plist not found")
    return plistlib.loads(profile_bytes[start : end + len(b"</plist>")])


def extract_macho_embedded_entitlements(executable_bytes: bytes) -> dict:
    """Parse CSMAGIC_EMBEDDED_ENTITLEMENTS (0xfade7171) XML plist from a signed Mach-O binary."""
    magic = b"\xfa\xde\x71\x71"
    offset = 0
    while True:
        idx = executable_bytes.find(magic, offset)
        if idx < 0 or idx + 8 > len(executable_bytes):
            break
        blob_len = int.from_bytes(executable_bytes[idx + 4 : idx + 8], "big")
        if 16 <= blob_len <= 1024 * 1024 and idx + blob_len <= len(executable_bytes):
            payload = executable_bytes[idx + 8 : idx + blob_len]
            if b"<plist" in payload:
                return plistlib.loads(payload)
        offset = idx + 4
    raise ValueError("Signed Mach-O binary does not contain an embedded XML entitlements blob (0xfade7171)")


def _find_sdk(xcode_app: Path, target: str) -> tuple[Path, str]:
    if target == "ios_arm64":
        platform_name = "iPhoneOS"
        swift_plat = "iphoneos"
    else:
        platform_name = "iPhoneSimulator"
        swift_plat = "iphonesimulator"
    sdks_dir = xcode_app / "Contents" / "Developer" / "Platforms" / f"{platform_name}.platform" / "Developer" / "SDKs"
    candidates = sorted(
        p for p in sdks_dir.glob(f"{platform_name}[0-9]*.sdk") if p.is_dir()
    )
    if not candidates:
        fallback = sdks_dir / f"{platform_name}.sdk"
        if fallback.is_dir():
            candidates = [fallback]
    if not candidates:
        raise FileNotFoundError(f"Could not locate {platform_name} SDK under {sdks_dir}")
    return candidates[-1].resolve(), swift_plat


def _ensure_llvm_and_zstd() -> Path:
    _run(["sudo", "apt-get", "-o", "Acquire::Retries=3", "update", "-qq"])
    _run([
        "sudo", "apt-get", "-o", "DPkg::Lock::Timeout=60",
        "install", "-y", "-qq", "--no-install-recommends",
        "clang-20", "llvm-20", "lld-20", "libclang-20-dev",
        "zstd", "unzip", "zip", "mesa-vulkan-drivers",
    ])
    llvm_home = Path("/usr/lib/llvm-20")
    libclang = llvm_home / "lib" / "libclang.so"
    if not libclang.exists():
        for search_dir in (llvm_home / "lib", Path("/usr/lib/x86_64-linux-gnu")):
            found = sorted(search_dir.glob("libclang-20.so*")) or sorted(search_dir.glob("libclang.so*"))
            if found:
                _run(["sudo", "ln", "-sf", str(found[0]), str(libclang)])
                break
    return llvm_home


def _ensure_swap_for_ios_arm64() -> None:
    try:
        out = subprocess.check_output(["free", "-m"], text=True)
        swap_mb = 0
        for line in out.splitlines():
            if line.startswith("Swap:"):
                swap_mb = int(line.split()[1])
                break
        if swap_mb >= 10240:
            return
        swap_file = Path("/mnt/nck-ios-swap")
        if not swap_file.exists():
            _run(["sudo", "fallocate", "-l", "12G", str(swap_file)])
            _run(["sudo", "chmod", "600", str(swap_file)])
            _run(["sudo", "mkswap", str(swap_file)])
            _run(["sudo", "swapon", str(swap_file)])
            _append_github_file("GITHUB_ENV", [f"NCK_LINUX_SWAPFILE={swap_file}"])
    except Exception as exc:  # noqa: BLE001
        print(f"Note: optional swap setup skipped ({exc})", file=sys.stderr)


def cmd_pull_sdk(args: argparse.Namespace) -> int:
    _run(["sudo", "apt-get", "-o", "Acquire::Retries=3", "update", "-qq"])
    _run(["sudo", "apt-get", "-o", "DPkg::Lock::Timeout=60", "install", "-y", "-qq", "--no-install-recommends", "zstd"])
    xcode_app, inputs_dir = pull_private_sdk(
        args.image_ref,
        args.dest_root,
        keep_system_resources=args.keep_system_resources,
    )
    _append_github_file("GITHUB_ENV", [f"XCODE_APP={xcode_app}", f"DARWINKIT_INPUTS_DIR={inputs_dir}"])
    print(f"Staged private GHCR Apple SDK at {xcode_app}")
    return 0


def _parse_targets(raw: str) -> list[str]:
    supported = ("ios_arm64", "ios_simulator_arm64", "ios_x64")
    if raw.strip() == "all_ios":
        return list(supported)
    targets: list[str] = []
    for tok in raw.split(","):
        name = tok.strip()
        if not name:
            continue
        if name not in supported:
            raise ValueError(f"Unsupported Apple KMP target {name!r}; expected one of {supported} or 'all_ios'")
        if name not in targets:
            targets.append(name)
    if not targets:
        raise ValueError("At least one Apple KMP target is required")
    return targets


def cmd_prepare_ios_kmp(args: argparse.Namespace) -> int:
    targets = _parse_targets(args.target)
    multi_target = len(targets) > 1
    require_ghcr_token(f"ios-kmp ({args.target})")
    darwinkit_root = args.darwinkit_root.resolve()
    kmp_dir = darwinkit_root / "integrations" / "kotlin-linux-apple"
    if not (kmp_dir / f"kotlin-{PINNED_KOTLIN_VERSION}.patch").is_file():
        raise FileNotFoundError(f"Missing Kotlin {PINNED_KOTLIN_VERSION} patch in {kmp_dir}")

    llvm_home = _ensure_llvm_and_zstd()
    xcode_app, inputs_dir = pull_private_sdk(
        args.image_ref,
        args.dest_root,
        keep_system_resources=args.keep_system_resources,
    )
    iphoneos_sdkroot: Path | None = None
    iphonesim_sdkroot: Path | None = None
    if "ios_arm64" in targets:
        iphoneos_sdkroot, _ = _find_sdk(xcode_app, "ios_arm64")
    if any(t in targets for t in ("ios_simulator_arm64", "ios_x64")):
        iphonesim_sdkroot, _ = _find_sdk(xcode_app, "ios_simulator_arm64")
    primary_sdkroot, primary_swift_plat = _find_sdk(xcode_app, targets[0])

    runner_temp = Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir()))
    if (
        not shutil.which("xtool")
        and not os.environ.get("XTOOL_BIN")
        and not (runner_temp / "darwinkit-tools" / "bin" / "xtool").is_file()
    ):
        extract_appimage(runner_temp / "darwinkit")

    if "ios_arm64" in targets:
        _ensure_swap_for_ios_arm64()

    work_suffix = "-".join(targets)
    work_dir = (runner_temp / f"xtool-kmp-{work_suffix}").resolve()
    if work_dir.exists():
        shutil.rmtree(work_dir)
    work_dir.mkdir(parents=True, exist_ok=True)
    tc_root = work_dir / "tc"
    konan_data = work_dir / "konan-data"
    tc_root.mkdir(parents=True, exist_ok=True)
    konan_data.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    env.update({
        "KOTLIN_VERSION": PINNED_KOTLIN_VERSION,
        "XTOOL_WORK": str(work_dir),
        "LLVM_HOME": str(llvm_home),
        "KONAN_DATA_DIR": str(konan_data),
        "IOS_MIN": args.ios_min,
        "XCODE_APP": str(xcode_app),
    })
    if multi_target:
        targets_csv = ",".join(targets)
        env["XTOOL_KONAN_TARGETS"] = targets_csv
        env.pop("XTOOL_KONAN_TARGET", None)
        env.pop("SDKROOT", None)
        env.pop("XTOOL_APPLE_SDKROOT", None)
        if iphoneos_sdkroot:
            env["IPHONEOS_SDKROOT"] = str(iphoneos_sdkroot)
        if iphonesim_sdkroot:
            env["IPHONESIMULATOR_SDKROOT"] = str(iphonesim_sdkroot)
    else:
        env["XTOOL_KONAN_TARGET"] = targets[0]
        env["SDKROOT"] = str(primary_sdkroot)
        env["XTOOL_APPLE_SDKROOT"] = str(primary_sdkroot)

    _run(["bash", str(kmp_dir / "scripts" / "build-fast.sh")], env=env, cwd=kmp_dir)
    _run(["bash", str(darwinkit_root / "qualification" / "scripts" / "setup" / "xtool-linker.sh"), str(tc_root / "darwin-toolset")], env=env)
    apple_usr = xcode_app / "Contents" / "Developer" / "Toolchains" / "XcodeDefault.xctoolchain" / "usr"
    ld64_lld = tc_root / "darwin-toolset" / "bin" / "ld64.lld"
    env["LD64_LLD"] = str(ld64_lld)
    apple_tc = tc_root / "apple"
    _run(["bash", str(kmp_dir / "scripts" / "toolchain.sh"), str(apple_tc), str(llvm_home), str(apple_usr)], env=env)

    # Rewrite hardcoded /Applications/Xcode.app paths emitted by Swift-interop klibs
    # and add staged Swift runtime library directories (proven P2pkit pattern).
    ld_wrapper = apple_tc / "bin" / "ld"
    if multi_target:
        ios_sdk_str = str(iphoneos_sdkroot or primary_sdkroot)
        sim_sdk_str = str(iphonesim_sdkroot or primary_sdkroot)
        ld_wrapper.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            "args=()\n"
            'swift_plat="iphoneos"\n'
            f'sdk="{ios_sdk_str}"\n'
            'for a in "$@"; do\n'
            f'  a="${{a//\\/Applications\\/Xcode.app/{xcode_app}}}"\n'
            '  if [[ "$a" == *"iPhoneSimulator"* || "$a" == "ios-simulator" ]]; then\n'
            '    swift_plat="iphonesimulator"\n'
            f'    sdk="{sim_sdk_str}"\n'
            '  fi\n'
            '  args+=("$a")\n'
            "done\n"
            f'exec "{ld64_lld}" "${{args[@]}}" -L"$sdk/usr/lib/swift" -L"{apple_tc}/lib/swift/$swift_plat"\n',
            encoding="utf-8",
        )
    else:
        ld_wrapper.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            "args=()\n"
            'for a in "$@"; do\n'
            f'  a="${{a//\\/Applications\\/Xcode.app/{xcode_app}}}"\n'
            '  args+=("$a")\n'
            "done\n"
            f'exec "{ld64_lld}" "${{args[@]}}" -L"{primary_sdkroot}/usr/lib/swift" -L"{apple_tc}/lib/swift/{primary_swift_plat}"\n',
            encoding="utf-8",
        )
    ld_wrapper.chmod(0o755)

    env["APPLE_TOOLCHAIN"] = str(apple_tc)
    _run(["bash", str(kmp_dir / "scripts" / "prepare.sh")], env=env, cwd=kmp_dir)

    native_tool = (kmp_dir / "scripts" / "native-tool").resolve()
    init_script = (kmp_dir / "scripts" / "repos.init.gradle").resolve()
    env_lines = [
        f"KOTLIN_VERSION={PINNED_KOTLIN_VERSION}",
        f"XTOOL_WORK={work_dir}",
        f"APPLE_TOOLCHAIN={apple_tc}",
        f"LD64_LLD={ld64_lld}",
        f"LLVM_HOME={llvm_home}",
        f"KONAN_DATA_DIR={konan_data}",
        f"IOS_MIN={args.ios_min}",
        f"XTOOL_NATIVE_TOOL={native_tool}",
        f"DARWINKIT_KMP_INIT_SCRIPT={init_script}",
        f"XCODE_APP={xcode_app}",
        f"DARWINKIT_INPUTS_DIR={inputs_dir}",
    ]
    if multi_target:
        env_lines.append(f"XTOOL_KONAN_TARGETS={','.join(targets)}")
        if iphoneos_sdkroot:
            env_lines.append(f"IPHONEOS_SDKROOT={iphoneos_sdkroot}")
        if iphonesim_sdkroot:
            env_lines.append(f"IPHONESIMULATOR_SDKROOT={iphonesim_sdkroot}")
    else:
        env_lines.extend([
            f"XTOOL_KONAN_TARGET={targets[0]}",
            f"SDKROOT={primary_sdkroot}",
            f"XTOOL_APPLE_SDKROOT={primary_sdkroot}",
        ])
    _append_github_file("GITHUB_ENV", env_lines)
    _append_github_file("GITHUB_PATH", [str(apple_tc / "bin"), str(llvm_home / "bin")])
    print(f"Prepared darwinkit Kotlin {PINNED_KOTLIN_VERSION} Linux-Apple KMP for {','.join(targets)}")
    return 0


def cmd_prepare_x86sim(args: argparse.Namespace) -> int:
    require_ghcr_token("x86sim")
    runner_temp = Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir()))
    staged_x86sim = runner_temp / "darwinkit-tools" / "bin" / "x86sim"
    x86sim = (
        os.environ.get("X86SIM_BIN")
        or shutil.which("x86sim")
        or (str(staged_x86sim) if staged_x86sim.is_file() else None)
    )
    if not x86sim or not Path(x86sim).exists():
        bin_dir = extract_appimage(runner_temp / "darwinkit")
        x86sim = str(bin_dir / "x86sim")

    _run(["sudo", "install", "-d", "-m", "700", "-o", str(os.getuid()), "-g", str(os.getgid()), "/mnt/x86sim", "/mnt/x86sim/data", "/mnt/x86sim/cache", "/mnt/x86sim/data/applesim"])
    _run(["sudo", "sysctl", "-w", "vm.max_map_count=1048576"])
    ubuntu_apt = [
        "-o", "Dir::Etc::sourcelist=/etc/apt/sources.list.d/ubuntu.sources",
        "-o", "Dir::Etc::sourceparts=-",
    ]
    _run(["sudo", "apt-get", *ubuntu_apt, "update", "-qq"])
    _run(["sudo", "apt-get", *ubuntu_apt, "install", "-y", "-qq", "--no-install-recommends", "mesa-vulkan-drivers", "zstd"])
    userns = Path("/proc/sys/kernel/apparmor_restrict_unprivileged_userns")
    if userns.is_file() and userns.read_text(encoding="utf-8").strip() == "1":
        _run(["sudo", "sysctl", "-w", "kernel.apparmor_restrict_unprivileged_userns=0"])
        _append_github_file("GITHUB_ENV", ["X86SIM_RESTORE_USERNS=1"])

    xcode_app, inputs_dir = pull_private_sdk(
        args.image_ref,
        args.dest_root,
        keep_system_resources=True,
    )
    sys_pkg = inputs_dir / "XcodeSystemResources.pkg"

    env = os.environ.copy()
    env.setdefault("X86SIM_DATA", "/mnt/x86sim/data")
    env.setdefault("X86SIM_CACHE", "/mnt/x86sim/cache")
    env.setdefault("X86SIM_APPLESIM", "/mnt/x86sim/data/applesim")
    _run([x86sim, "ctl", "xip", "applesim", str(sys_pkg), "--out", env["X86SIM_APPLESIM"]], env=env)
    sys_pkg.unlink(missing_ok=True)
    _run([x86sim, "runtime", "fetch", PINNED_IOS_BUILD], env=env)

    _append_github_file(
        "GITHUB_ENV",
        [
            f"X86SIM_DATA={env['X86SIM_DATA']}",
            f"X86SIM_CACHE={env['X86SIM_CACHE']}",
            f"X86SIM_APPLESIM={env['X86SIM_APPLESIM']}",
            "X86SIM_NO_AUTO_AOT=1",
            "X86SIM_AOT_AUTOUPDATE=0",
            "X86SIM_APP_AOT=0",
            "X86SIM_OCR=0",
            "A64_BOOTWATCH=0",
            "A64_DROP=com.apple.PosterBoard",
            f"XCODE_APP={xcode_app}",
            f"DARWINKIT_INPUTS_DIR={inputs_dir}",
        ],
    )
    print(f"Prepared darwinkit x86sim runtime {PINNED_IOS_BUILD} from private GHCR SDK {args.image_ref}")
    return 0


def cmd_sign_ipa(args: argparse.Namespace) -> int:
    app_dir = args.app.resolve()
    if not app_dir.is_dir() or app_dir.suffix != ".app":
        raise ValueError(f"Expected .app bundle directory, got {app_dir}")
    check_required_secrets(
        ["IOS_SIGNING_CERT_P12_BASE64", "IOS_SIGNING_CERT_PASSWORD", "IOS_PROVISIONING_PROFILE_BASE64"],
        "sign-ipa",
    )
    rcodesign = shutil.which("rcodesign")
    if not rcodesign:
        raise FileNotFoundError("rcodesign binary not found on PATH; run darwinkit setup-toolchain first")

    profile_bytes = base64.b64decode("".join(os.environ["IOS_PROVISIONING_PROFILE_BASE64"].split()), validate=True)
    p12_bytes = base64.b64decode("".join(os.environ["IOS_SIGNING_CERT_P12_BASE64"].split()), validate=True)
    pl = extract_mobileprovision_plist(profile_bytes)
    team = pl["TeamIdentifier"][0]
    bundle_id = args.bundle_id.strip()
    expected_app_id = f"{team}.{bundle_id}"
    ent = dict(pl["Entitlements"])
    if ent.get("application-identifier") != expected_app_id:
        raise ValueError(f"AppID mismatch: {ent.get('application-identifier')} != {expected_app_id}")
    if ent.get("get-task-allow") is not True:
        raise ValueError("Provisioning profile must grant get-task-allow=true")

    info_plist = app_dir / "Info.plist"
    info = plistlib.loads(info_plist.read_bytes())
    executable_name = info.get("CFBundleExecutable", app_dir.stem)

    dev_ent = {
        "application-identifier": expected_app_id,
        "com.apple.developer.team-identifier": team,
        "get-task-allow": True,
        "keychain-access-groups": [expected_app_id],
    }
    aps_env = ent.get("aps-environment")
    if isinstance(aps_env, str) and aps_env.strip():
        dev_ent["aps-environment"] = aps_env.strip()
        apns_variant = f"Entitled Build (aps-environment={aps_env.strip()})"
    else:
        apns_variant = "Unentitled Control Build"
    info["NCKPhysicalApnsVariant"] = apns_variant
    info_plist.write_bytes(plistlib.dumps(info, fmt=plistlib.FMT_XML, sort_keys=True))
    print(f"Signed IPA APNs variant: {apns_variant}", flush=True)

    with tempfile.TemporaryDirectory(prefix="nck-rcodesign-") as tmp:
        work = Path(tmp)
        p12_path = work / "dev.p12"
        pw_path = work / "dev.pass"
        ent_path = work / "entitlements.plist"
        p12_path.write_bytes(p12_bytes)
        p12_path.chmod(0o600)
        pw_path.write_text(os.environ["IOS_SIGNING_CERT_PASSWORD"], encoding="utf-8")
        pw_path.chmod(0o600)
        ent_path.write_bytes(plistlib.dumps(dev_ent, fmt=plistlib.FMT_XML, sort_keys=True))
        (app_dir / "embedded.mobileprovision").write_bytes(profile_bytes)

        _run([
            rcodesign, "sign",
            "--p12-file", str(p12_path),
            "--p12-password-file", str(pw_path),
            "--timestamp-url", "none",
            "--team-name", team,
            "--entitlements-xml-file", f"{executable_name}:{ent_path}",
            str(app_dir),
        ])
        _run([rcodesign, "verify", str(app_dir / executable_name)])
        embedded_ent = extract_macho_embedded_entitlements((app_dir / executable_name).read_bytes())
        print(f"Verified signed Mach-O embedded entitlements: {json.dumps(embedded_ent, sort_keys=True)}", flush=True)
        for key, expected_val in dev_ent.items():
            if embedded_ent.get(key) != expected_val:
                raise ValueError(
                    f"Signed Mach-O embedded entitlement mismatch for {key!r}: "
                    f"{embedded_ent.get(key)!r} != {expected_val!r}"
                )

    out_ipa = args.output.resolve()
    out_ipa.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_ipa, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for file_path in sorted(app_dir.rglob("*")):
            arcname = Path("Payload") / app_dir.name / file_path.relative_to(app_dir)
            if file_path.is_file():
                zf.write(file_path, arcname.as_posix())
    print(f"Signed and exported Linux-built IPA via rcodesign: {out_ipa} ({expected_app_id})")
    return 0


def cmd_patch_xtool_yml(args: argparse.Namespace) -> int:
    import yaml  # pyyaml from /usr/bin/python3 (apt python3-yaml)

    xtool_path = args.xtool_yml.resolve()
    data = yaml.safe_load(xtool_path.read_text(encoding="utf-8"))
    if args.bundle_id:
        bundle_id = args.bundle_id.strip()
        data["bundleID"] = bundle_id
        overrides = data["host"].setdefault("infoOverrides", {})
        overrides["CFBundleIdentifier"] = bundle_id
        if args.display_name:
            overrides["CFBundleDisplayName"] = args.display_name
        for fw in data.get("frameworks", []):
            fw["bundleID"] = f"{bundle_id}.framework"

    # Note: darwinkit v1.1.7+ (074decc24, #55/#56) natively passes -F System/Library/SubFrameworks
    # and skips unresolvable autolink frameworks such as UIUtilities, so no local UIUtilities.tbd shim is needed.
    xtool_path.write_text(yaml.safe_dump(data, sort_keys=False), encoding="utf-8")
    print(f"Patched {xtool_path} (bundleID={data.get('bundleID')})")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p_pull = sub.add_parser("pull-sdk")
    p_pull.add_argument("--image-ref", default=DEFAULT_GHCR_SDK_REF)
    p_pull.add_argument("--dest-root", type=Path, default=DEFAULT_DEST_ROOT)
    p_pull.add_argument("--keep-system-resources", action="store_true")
    p_pull.set_defaults(func=cmd_pull_sdk)

    p_kmp = sub.add_parser("prepare-ios-kmp")
    p_kmp.add_argument("--darwinkit-root", type=Path, required=True)
    p_kmp.add_argument(
        "--target",
        required=True,
        help="Single target (ios_arm64, ios_simulator_arm64, ios_x64), comma-separated list, or all_ios",
    )
    p_kmp.add_argument("--ios-min", default="18.5")
    p_kmp.add_argument("--image-ref", default=DEFAULT_GHCR_SDK_REF)
    p_kmp.add_argument("--dest-root", type=Path, default=DEFAULT_DEST_ROOT)
    p_kmp.add_argument("--keep-system-resources", action="store_true")
    p_kmp.set_defaults(func=cmd_prepare_ios_kmp)

    p_sim = sub.add_parser("prepare-x86sim")
    p_sim.add_argument("--darwinkit-root", type=Path, required=True)
    p_sim.add_argument("--image-ref", default=DEFAULT_GHCR_SDK_REF)
    p_sim.add_argument("--dest-root", type=Path, default=DEFAULT_DEST_ROOT)
    p_sim.set_defaults(func=cmd_prepare_x86sim)

    p_ipa = sub.add_parser("sign-ipa")
    p_ipa.add_argument("--app", type=Path, required=True)
    p_ipa.add_argument("--bundle-id", required=True)
    p_ipa.add_argument("--output", type=Path, required=True)
    p_ipa.set_defaults(func=cmd_sign_ipa)

    p_xtool = sub.add_parser("patch-xtool-yml")
    p_xtool.add_argument("--xtool-yml", type=Path, default=Path("xtool.yml"))
    p_xtool.add_argument("--sdk-root", default="")
    p_xtool.add_argument("--bundle-id", default="")
    p_xtool.add_argument("--display-name", default="")
    p_xtool.set_defaults(func=cmd_patch_xtool_yml)

    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
