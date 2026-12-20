#!/usr/bin/env python3
"""Launch MC 1.21.1 + NeoForge 21.1.222 from an isolated game dir.

Reuses (read-only) PrismLauncher's libraries/, assets/, and Microsoft OpenJDK 21
runtime. Never writes inside the PrismLauncher directory.

Verified ForgeWrapper-prism-2025-12-07 system properties (from javap):
  -Dforgewrapper.librariesDir=<libs>      libs root; auto-detected from classpath if omitted
  -Dforgewrapper.installer=<installer.jar> NeoForge installer jar
  -Dforgewrapper.minecraft=<minecraft.jar> vanilla 1.21.1 client jar
  -Dforgewrapper.skipHashCheck=false      keep FALSE: true clears processor output
                                          caches and forces installer processors to
                                          re-run (writing into librariesDir!)
"""

from __future__ import annotations

import argparse
import contextlib
import datetime
import hashlib
import json
import os
import shlex
import shutil
import signal
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_PRISM_ROOT = Path("/Users/hona/Library/Application Support/PrismLauncher")
PRISM_INSTANCE_NAME = "All the Mons - ATMons"
DEFAULT_GAME_DIR = REPO_ROOT / "bench" / "mc-run"

MC_VERSION = "1.21.1"
NEOFORGE_VERSION = "21.1.222"
FML_VERSION = "4.0.42"
NEOFORM_VERSION = "20240808.144430"
ASSET_INDEX = "17"
LWJGL_VERSION = "3.3.3"

SODIUM_JAR = "sodium-neoforge-0.6.13+mc1.21.1.jar"
IRIS_JAR = "iris-neoforge-1.8.12+mc1.21.1.jar"
FORGEWRAPPER_JAR_REL = Path("io/github/zekerzhayard/ForgeWrapper/prism-2025-12-07/ForgeWrapper-prism-2025-12-07.jar")
INSTALLER_JAR_REL = Path(f"net/neoforged/neoforge/{NEOFORGE_VERSION}/neoforge-{NEOFORGE_VERSION}-installer.jar")
MINECRAFT_JAR_REL = Path(f"com/mojang/minecraft/{MC_VERSION}/minecraft-{MC_VERSION}-client.jar")
MAIN_CLASS = "io.github.zekerzhayard.forgewrapper.installer.Main"
EXTRA_MODS_MANIFEST = ".mc-launch-extra-mods.json"

DEFAULT_WIDTH = 1280
DEFAULT_HEIGHT = 832


def fail(msg: str) -> "None":
    print(f"mc_launch: error: {msg}", file=sys.stderr)
    raise SystemExit(1)


def maven_path(coord: str) -> Path:
    parts = coord.split(":")
    group, artifact, version = parts[0], parts[1], parts[2]
    classifier = parts[3] if len(parts) > 3 else None
    filename = f"{artifact}-{version}" + (f"-{classifier}" if classifier else "") + ".jar"
    return Path(*group.split(".")) / artifact / version / filename


def rules_allow(rules) -> bool:
    """Evaluate Mojang/Prism library rules for macOS arm64."""
    if not rules:
        return True
    allowed = False
    for rule in rules:
        os_rule = rule.get("os")
        match = os_rule is None or os_rule.get("name") == "osx-arm64"
        if match:
            allowed = rule.get("action") == "allow"
    return allowed


def library_jar(libraries_dir: Path, lib: dict) -> Path:
    art = (lib.get("downloads") or {}).get("artifact") or {}
    rel = art.get("path")
    return libraries_dir / (Path(rel) if rel else maven_path(lib["name"]))


def build_classpath(prism_root: Path):
    """Return [(name, jar_path), ...] matching PrismLauncher's deduplicated order."""
    meta_dir = prism_root / "meta"
    libraries_dir = prism_root / "libraries"
    sources = [
        ("lwjgl", meta_dir / "org.lwjgl3" / f"{LWJGL_VERSION}.json"),
        ("minecraft", meta_dir / "net.minecraft" / f"{MC_VERSION}.json"),
        ("neoforge", meta_dir / "net.neoforged" / f"{NEOFORGE_VERSION}.json"),
    ]
    entries = []
    seen_ga = set()
    mc_meta = None
    for label, path in sources:
        if not path.is_file():
            fail(f"missing Prism meta JSON ({label}): {path}")
        data = json.loads(path.read_text(encoding="utf-8"))
        if label == "minecraft":
            mc_meta = data
        for lib in data.get("libraries", []):
            if not rules_allow(lib.get("rules")):
                continue
            ga = ":".join(lib["name"].split(":")[:2])
            if ga in seen_ga:
                continue
            seen_ga.add(ga)
            entries.append((lib["name"], library_jar(libraries_dir, lib)))
    if mc_meta is None:
        fail("could not read Minecraft meta")
    main_jar = mc_meta.get("mainJar") or {}
    art = (main_jar.get("downloads") or {}).get("artifact") or {}
    rel = art.get("path")
    client_jar = libraries_dir / (Path(rel) if rel else maven_path(main_jar["name"]))
    entries.append((main_jar.get("name", "minecraft-client"), client_jar))
    return entries


def ensure_bloodshaders_link(game_dir: Path, dry_run: bool):
    blood = game_dir / "bloodshaders"
    if not blood.is_dir():
        return False
    link = game_dir / "shaderpacks" / "bloodshaders"
    if link.is_symlink():
        try:
            if link.resolve() == blood.resolve():
                return True
        except OSError:
            pass
    if not link.exists():
        if not dry_run:
            link.symlink_to(Path("..") / "bloodshaders", target_is_directory=True)
        return True
    return link.is_dir()


def apply_shader_config(game_dir: Path, shader: str | None, dry_run: bool):
    """Update config/iris.properties for --shader. Returns a human status line."""
    if shader is None:
        return None
    raw = shader.strip()
    shaderpacks_dir = game_dir / "shaderpacks"
    if raw.lower() in ("", "none", "off", "vanilla"):
        pack_value = ""
        enable = "false"
        desc = "disabled (no shaderpack)"
    else:
        candidate = Path(raw).expanduser()
        if not candidate.exists():
            for alt in (game_dir / raw, shaderpacks_dir / raw):
                if alt.exists():
                    candidate = alt
                    break
        if candidate.exists():
            candidate = candidate.resolve()
            if candidate.is_dir():
                name = candidate.name
                if candidate == (game_dir / "bloodshaders").resolve():
                    if not ensure_bloodshaders_link(game_dir, dry_run):
                        fail(f"bloodshaders dir missing: {game_dir / 'bloodshaders'}")
                else:
                    dest = shaderpacks_dir / name
                    if not dest.exists() and not dest.is_symlink():
                        if not dry_run:
                            shaderpacks_dir.mkdir(parents=True, exist_ok=True)
                            dest.symlink_to(candidate, target_is_directory=True)
                pack_value, enable = name, "true"
                desc = f"shaderpacks/{name} (dir {candidate})"
            elif candidate.is_file() and candidate.suffix.lower() == ".zip":
                name = candidate.name
                dest = shaderpacks_dir / name
                if not dest.exists() or dest.resolve() != candidate:
                    if not dry_run:
                        shaderpacks_dir.mkdir(parents=True, exist_ok=True)
                        if not dest.exists():
                            shutil.copy2(candidate, dest)
                pack_value, enable = name, "true"
                desc = f"shaderpacks/{name} (zip {candidate})"
            else:
                fail(f"--shader: unsupported path (need .zip or directory): {candidate}")
        else:
            name = raw
            if name == "bloodshaders":
                if not ensure_bloodshaders_link(game_dir, dry_run):
                    fail(f"--shader: bloodshaders dir missing: {game_dir / 'bloodshaders'}")
            elif (shaderpacks_dir / name).exists() or (shaderpacks_dir / name).is_symlink():
                pass
            elif (shaderpacks_dir / (name + ".zip")).exists():
                name = name + ".zip"
            elif (game_dir / name).is_dir():
                if not ensure_bloodshaders_link(game_dir, dry_run):
                    fail(f"--shader: could not expose {name} to shaderpacks/")
            else:
                fail(f"--shader: shaderpack not found: {name} (looked in {shaderpacks_dir})")
            pack_value, enable = name, "true"
            desc = f"shaderpacks/{name}"

    cfg_path = game_dir / "config" / "iris.properties"
    lines = []
    if cfg_path.is_file():
        lines = cfg_path.read_text(encoding="utf-8").splitlines()
    updates = {"shaderPack": pack_value, "enableShaders": enable}
    out_lines = []
    seen = set()
    for line in lines:
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in line:
            out_lines.append(line)
            continue
        key = line.split("=", 1)[0].strip()
        if key in updates:
            out_lines.append(f"{key}={updates[key]}")
            seen.add(key)
        else:
            out_lines.append(line)
    for key, value in updates.items():
        if key not in seen:
            out_lines.append(f"{key}={value}")
    if not dry_run:
        cfg_path.parent.mkdir(parents=True, exist_ok=True)
        cfg_path.write_text("\n".join(out_lines) + "\n", encoding="utf-8")
    return f"shaderPack={pack_value} enableShaders={enable} ({desc})"


def stage_extra_mods(game_dir: Path, extra_mods, dry_run: bool):
    """Copy --extra-mod jars into mods/ and remove stale previously-staged ones."""
    mods_dir = game_dir / "mods"
    manifest_path = game_dir / EXTRA_MODS_MANIFEST
    previous = []
    if manifest_path.is_file():
        try:
            previous = list(json.loads(manifest_path.read_text(encoding="utf-8")).get("files", []))
        except Exception:
            previous = []

    desired = {}
    for spec in extra_mods or []:
        p = Path(spec).expanduser()
        if not p.is_absolute():
            p = (Path.cwd() / p)
        p = p.resolve()
        if not p.exists():
            fail(f"--extra-mod path does not exist: {p}")
        files = sorted(f for f in p.glob("*.jar") if f.is_file()) if p.is_dir() else [p]
        if not files:
            fail(f"--extra-mod: no .jar files found in {p}")
        for f in files:
            if not f.is_file():
                fail(f"--extra-mod is not a file: {f}")
            desired[f.name] = f

    notes = []
    for stale in previous:
        if stale not in desired:
            target = mods_dir / stale
            if target.exists():
                if not dry_run:
                    target.unlink()
                notes.append(f"remove stale {stale}")
    for name, src in desired.items():
        dest = mods_dir / name
        need = True
        if dest.is_file():
            ss, ds = src.stat(), dest.stat()
            need = not (ss.st_size == ds.st_size and int(ss.st_mtime) == int(ds.st_mtime))
        if need:
            if not dry_run:
                mods_dir.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src, dest)
            notes.append(f"stage {name}")
        else:
            notes.append(f"keep {name}")
    if not dry_run:
        mods_dir.mkdir(parents=True, exist_ok=True)
        manifest_path.write_text(json.dumps({"files": sorted(desired)}, indent=2) + "\n", encoding="utf-8")
    return sorted(desired), notes


def resolve_world(game_dir: Path, world: str | None, dry_run: bool):
    if not world:
        return None
    saves_dir = game_dir / "saves"
    p = Path(world).expanduser()
    if p.is_dir():
        p = p.resolve()
        try:
            rel = p.relative_to(saves_dir.resolve())
            return rel.parts[0]
        except ValueError:
            name = p.name
            dest = saves_dir / name
            if dest.is_symlink() or dest.exists():
                if not dest.exists() or dest.resolve() != p:
                    fail(f"--world: {dest} already exists and points elsewhere")
            else:
                if not dry_run:
                    saves_dir.mkdir(parents=True, exist_ok=True)
                    dest.symlink_to(p, target_is_directory=True)
            return name
    # Treat as a world folder name inside saves/
    name = p.name
    dest = saves_dir / name
    if not dest.exists() and not dest.is_symlink():
        fail(f"--world: world '{world}' not found (no dir at {p} and no saves/{name})")
    return name


@contextlib.contextmanager
def iris_bypassed(game_dir: Path, enabled: bool):
    """Temporarily move iris jars out of mods/ so NeoForge starts without Iris."""
    if not enabled:
        yield []
        return
    mods_dir = game_dir / "mods"
    disabled_dir = game_dir / "mods-disabled"
    moved = []
    if mods_dir.is_dir():
        for jar in sorted(mods_dir.glob("iris-*.jar")):
            disabled_dir.mkdir(parents=True, exist_ok=True)
            dest = disabled_dir / jar.name
            if dest.exists():
                dest.unlink()
            jar.rename(dest)
            moved.append((jar, dest))
    try:
        yield [str(orig) for orig, _ in moved]
    finally:
        for orig, dest in moved:
            if dest.exists():
                if orig.exists():
                    orig.unlink()
                dest.rename(orig)
        if disabled_dir.is_dir():
            try:
                disabled_dir.rmdir()
            except OSError:
                pass


def credentials(offline: bool):
    username = os.environ.get("MC_USERNAME") or "BloodBench"
    token = os.environ.get("MC_ACCESS_TOKEN")
    uuid_env = os.environ.get("MC_UUID")
    if offline or not token:
        h = bytearray(hashlib.md5(("OfflinePlayer:" + username).encode("utf-8")).digest())
        h[6] = (h[6] & 0x0F) | 0x30
        h[8] = (h[8] & 0x3F) | 0x80
        player_uuid = uuid_env or str(uuid.UUID(bytes=bytes(h)))
        return username, player_uuid, "0" if offline else (token or "0"), "legacy"
    player_uuid = uuid_env or str(uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + username).encode()).digest()))
    return username, player_uuid, token, os.environ.get("MC_USER_TYPE") or "msa"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Launch MC 1.21.1 NeoForge 21.1.222 (isolated Blood bench dir)")
    ap.add_argument("--game-dir", default=str(DEFAULT_GAME_DIR), help=f"isolated game dir (default: {DEFAULT_GAME_DIR})")
    ap.add_argument("--prism-root", default=str(DEFAULT_PRISM_ROOT), help="PrismLauncher data dir (read-only)")
    ap.add_argument("--shader", default=None, help="shaderpack name in shaderpacks/, a .zip/dir path, or 'none'")
    ap.add_argument("--no-iris", action="store_true", help="launch without the Iris mod (bypass iris jar in mods/)")
    ap.add_argument("--extra-mod", action="append", default=[], help="extra mod .jar or directory of jars (repeatable)")
    ap.add_argument("--width", type=int, default=DEFAULT_WIDTH, help=f"window width (default {DEFAULT_WIDTH})")
    ap.add_argument("--height", type=int, default=DEFAULT_HEIGHT, help=f"window height (default {DEFAULT_HEIGHT})")
    ap.add_argument("--jvm-arg", action="append", default=[], help="extra JVM argument (repeatable, appended last)")
    ap.add_argument("--world", default=None, help="singleplayer world folder name or path (quick play)")
    ap.add_argument("--offline", action="store_true", help="force offline dev credentials (token 0, userType legacy)")
    ap.add_argument("--timeout", type=float, default=0.0, help="kill MC after N seconds (0 = no timeout)")
    ap.add_argument("--log", default=None, help="log file path (default <game-dir>/logs/mc-launch.log; '-' = stdout only)")
    ap.add_argument("--dry-run", action="store_true", help="validate everything and print the command without launching")
    args = ap.parse_args(argv)

    prism_root = Path(args.prism_root).expanduser().resolve()
    game_dir = Path(args.game_dir).expanduser()
    if not game_dir.is_dir():
        fail(f"game dir does not exist: {game_dir} (run scripts/mc_setup_clean.py first)")
    game_dir = game_dir.resolve()

    libraries_dir = prism_root / "libraries"
    assets_dir = prism_root / "assets"
    java_exe = prism_root / "java" / "java-runtime-delta" / "jre.bundle" / "Contents" / "Home" / "bin" / "java"
    installer_jar = libraries_dir / INSTALLER_JAR_REL
    minecraft_jar = libraries_dir / MINECRAFT_JAR_REL
    forgewrapper_jar = libraries_dir / FORGEWRAPPER_JAR_REL
    natives_dir = game_dir / "natives"

    errors = []

    # --- validate runtime / prism inputs --------------------------------
    if not java_exe.is_file():
        errors.append(f"Java executable missing: {java_exe}")
    if not libraries_dir.is_dir():
        errors.append(f"Prism libraries dir missing: {libraries_dir}")
    if not (assets_dir / "indexes" / f"{ASSET_INDEX}.json").is_file():
        errors.append(f"asset index {ASSET_INDEX}.json missing under {assets_dir / 'indexes'}")
    for label, path in (("ForgeWrapper jar", forgewrapper_jar), ("NeoForge installer jar", installer_jar), ("Minecraft client jar", minecraft_jar)):
        if not path.is_file():
            errors.append(f"{label} missing: {path}")
    if not natives_dir.is_dir():
        errors.append(f"natives dir missing: {natives_dir} (run scripts/mc_setup_clean.py first)")
    elif not list(natives_dir.glob("*.dylib")):
        errors.append(f"natives dir has no .dylib files: {natives_dir}")
    if not (game_dir / "options.txt").is_file():
        errors.append(f"game dir not initialized (missing options.txt): {game_dir} (run scripts/mc_setup_clean.py first)")

    # --- classpath --------------------------------------------------------
    entries = build_classpath(prism_root)
    missing_cp = [(n, p) for n, p in entries if not p.is_file()]
    if missing_cp:
        errors.append(f"{len(missing_cp)}/{len(entries)} classpath jars missing: " + ", ".join(str(p) for _, p in missing_cp[:8]))

    # --- mods -------------------------------------------------------------
    mods_dir = game_dir / "mods"
    sodium_present = (mods_dir / SODIUM_JAR).is_file() or any(mods_dir.glob("sodium-*.jar"))
    irises_present = sorted(p.name for p in mods_dir.glob("iris-*.jar")) if mods_dir.is_dir() else []
    if not sodium_present:
        errors.append(f"Sodium jar missing from {mods_dir} (run scripts/mc_setup_clean.py first)")
    if not args.no_iris and not irises_present:
        errors.append(f"Iris jar missing from {mods_dir} (run mc_setup_clean.py without --no-iris, or pass --no-iris)")

    # --- validate launch state mutations (no writes in dry-run) ----------
    stage_errors_before = len(errors)
    try:
        shader_desc = apply_shader_config(game_dir, args.shader, dry_run=True)
    except SystemExit:
        raise
    except Exception as exc:
        errors.append(f"shader config: {exc}")
        shader_desc = None
    try:
        extra_names, extra_notes = stage_extra_mods(game_dir, args.extra_mod, dry_run=True)
    except SystemExit:
        raise
    except Exception as exc:
        errors.append(f"extra mods: {exc}")
        extra_names, extra_notes = [], []
    try:
        world_name = resolve_world(game_dir, args.world, dry_run=True)
    except SystemExit:
        raise
    except Exception as exc:
        errors.append(f"world: {exc}")
        world_name = None

    if errors:
        for err in errors:
            print(f"mc_launch: error: {err}", file=sys.stderr)
        return 1

    # --- build command ----------------------------------------------------
    classpath_str = os.pathsep.join(str(p) for _, p in entries)
    username, player_uuid, access_token, user_type = credentials(args.offline)

    cmd = [str(java_exe)]
    cmd += ["-XstartOnFirstThread", "-Xms512m", "-Xmx4G"]
    cmd += [f"-Djava.library.path={natives_dir}"]
    cmd += [
        f"-Dforgewrapper.librariesDir={libraries_dir}",
        f"-Dforgewrapper.installer={installer_jar}",
        f"-Dforgewrapper.minecraft={minecraft_jar}",
        "-Dforgewrapper.skipHashCheck=false",
    ]
    cmd += ["-Duser.language=en"]
    cmd += list(args.jvm_arg)
    cmd += ["-cp", classpath_str, MAIN_CLASS]
    cmd += [
        "--username", username,
        "--version", MC_VERSION,
        "--gameDir", str(game_dir),
        "--assetsDir", str(assets_dir),
        "--assetIndex", ASSET_INDEX,
        "--uuid", player_uuid,
        "--accessToken", access_token,
        "--userType", user_type,
        "--versionType", "release",
        "--fml.neoForgeVersion", NEOFORGE_VERSION,
        "--fml.fmlVersion", FML_VERSION,
        "--fml.mcVersion", MC_VERSION,
        "--fml.neoFormVersion", NEOFORM_VERSION,
        "--launchTarget", "forgeclient",
        "--width", str(args.width),
        "--height", str(args.height),
    ]
    if world_name:
        cmd += ["--quickPlaySingleplayer", world_name]

    if args.log == "-":
        log_path = None
    elif args.log:
        log_path = Path(args.log).expanduser().resolve()
    else:
        log_path = game_dir / "logs" / "mc-launch.log"

    # --- dry-run output ---------------------------------------------------
    total_cp = len(entries)
    present_cp = total_cp - len(missing_cp)
    pct = 100.0 if total_cp == 0 else (100.0 * present_cp / total_cp)
    iris_note = (
        (f"bypassed (would hide {', '.join(irises_present)})" if irises_present else "bypassed (no iris jar installed)")
        if args.no_iris
        else f"active ({', '.join(irises_present)})"
    )
    mods_summary = f"sodium=yes, iris={iris_note}"
    if extra_names:
        mods_summary += f", extra={', '.join(extra_names)}"
    print(f"mc_launch: game_dir: {game_dir}")
    print(f"mc_launch: classpath: {present_cp}/{total_cp} jars exist on disk ({pct:.0f}%)")
    print(f"mc_launch: prism: libraries={libraries_dir} assets={assets_dir} java={java_exe}")
    print(f"mc_launch: forgewrapper: librariesDir, installer, minecraft, skipHashCheck=false")
    print(f"mc_launch: mods: {mods_summary}")
    if extra_notes:
        print(f"mc_launch: extra-mod plan: {', '.join(extra_notes)}")
    if shader_desc:
        print(f"mc_launch: shader: {shader_desc}")
    if world_name:
        print(f"mc_launch: world: {world_name}")
    print(f"mc_launch: window: {args.width}x{args.height} timeout={args.timeout or 'none'} log={log_path or 'stdout'}")
    if args.dry_run:
        print("DRY-RUN OK")
        print(f"# cwd: {game_dir}")
        print(shlex.join(cmd))
        return 0

    # --- real launch: apply state ----------------------------------------
    if args.shader is not None:
        apply_shader_config(game_dir, args.shader, dry_run=False)
    stage_extra_mods(game_dir, args.extra_mod, dry_run=False)
    resolve_world(game_dir, args.world, dry_run=False)

    if log_path is not None:
        log_path.parent.mkdir(parents=True, exist_ok=True)
        log_f = open(log_path, "w", encoding="utf-8", errors="replace")
    else:
        log_f = None

    def log_line(text: str):
        if log_f is not None:
            log_f.write(text + "\n")
            log_f.flush()

    log_line(f"# mc_launch.py {datetime.datetime.now().isoformat(timespec='seconds')}")
    log_line(f"# cwd: {game_dir}")
    log_line(f"# command: {shlex.join(cmd)}")
    print(f"mc_launch: launching (log: {log_path or 'stdout'})", flush=True)

    proc = None
    timed_out = False
    got_signal = None
    timer = None
    try:
        with iris_bypassed(game_dir, args.no_iris):
            proc = subprocess.Popen(
                cmd,
                cwd=str(game_dir),
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
                errors="replace",
            )

            def on_timeout():
                nonlocal timed_out
                timed_out = True
                msg = f"mc_launch: timeout after {args.timeout}s; terminating pid {proc.pid}"
                print(msg, file=sys.stderr, flush=True)
                log_line(f"# {msg}")
                try:
                    proc.terminate()
                except ProcessLookupError:
                    pass
                t2 = threading.Timer(5.0, lambda: proc.kill() if proc.poll() is None else None)
                t2.daemon = True
                t2.start()

            def on_signal(signum, _frame):
                nonlocal got_signal
                got_signal = signum
                if proc is not None and proc.poll() is None:
                    try:
                        proc.terminate()
                    except ProcessLookupError:
                        pass

            if args.timeout and args.timeout > 0:
                timer = threading.Timer(args.timeout, on_timeout)
                timer.daemon = True
                timer.start()
            old_sigterm = signal.signal(signal.SIGTERM, on_signal)
            try:
                assert proc.stdout is not None
                for line in proc.stdout:
                    sys.stdout.write(line)
                    sys.stdout.flush()
                    if log_f is not None:
                        log_f.write(line)
                        log_f.flush()
                proc.wait()
            finally:
                signal.signal(signal.SIGTERM, old_sigterm)
    except FileNotFoundError as exc:
        print(f"mc_launch: error: failed to start java: {exc}", file=sys.stderr)
        return 127
    except KeyboardInterrupt:
        if proc is not None and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
        return 130
    finally:
        if timer is not None:
            timer.cancel()
        if log_f is not None:
            log_line(f"# exit code: {proc.returncode if proc is not None else 'n/a'}")
            log_f.close()

    if timed_out:
        print(f"mc_launch: timed out after {args.timeout}s (exit {proc.returncode})", file=sys.stderr)
        return 124
    if got_signal:
        return 128 + got_signal
    print(f"mc_launch: exited with code {proc.returncode}")
    return proc.returncode if proc.returncode is not None else 1


if __name__ == "__main__":
    raise SystemExit(main())
