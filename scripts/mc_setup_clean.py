#!/usr/bin/env python3
"""Build an isolated, minimal Minecraft 1.21.1 + NeoForge 21.1.222 benchmark dir.

Reads (read-only) from a PrismLauncher installation and writes to
bench/mc-run (or --out). It never writes inside the PrismLauncher directory.

What it creates in the output dir:
  mods/                 sodium 0.6.13 (+ iris 1.8.12 unless --no-iris)
  shaderpacks/          the 4 baseline shaderpack zips + bloodshaders symlink
  bloodshaders/         empty working dir for in-development shaderpacks
  config/iris.properties
  options.txt           deterministic benchmark video/input options
  natives/              LWJGL 3.3.3 macOS arm64 .dylib files
"""

from __future__ import annotations

import argparse
import json
import shutil
import sys
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_PRISM_ROOT = Path("/Users/hona/Library/Application Support/PrismLauncher")
PRISM_INSTANCE_NAME = "All the Mons - ATMons"
LWJGL_VERSION = "3.3.3"
DEFAULT_OUT = REPO_ROOT / "bench" / "mc-run"

MOD_JARS = {
    "sodium": "sodium-neoforge-0.6.13+mc1.21.1.jar",
    "iris": "iris-neoforge-1.8.12+mc1.21.1.jar",
}

BASELINE_SHADERPACKS = (
    "BSL_v10.1.1.zip",
    "ComplementaryReimagined_r5.7.1.zip",
    "ComplementaryUnbound_r5.7.1.zip",
    "MakeUp-UltraFast-9.4c.zip",
)

OPTIONS_LINES = (
    "version:3955",
    "lang:en_us",
    "enableVsync:false",
    "fullscreen:false",
    "maxFps:260",
    "renderDistance:10",
    "simulationDistance:6",
    "graphicsMode:1",
    "overrideWidth:1280",
    "overrideHeight:832",
    "pauseOnLostFocus:false",
    "tutorialStep:none",
    "onboardAccessibility:false",
    "soundCategory_master:0.0",
    "guiScale:2",
    "bobView:false",
)

IRIS_PROPERTIES = """# Iris configuration for the isolated Blood benchmark run dir.
allowUnknownShaders=true
colorSpace=SRGB
disableUpdateMessage=true
enableDebugOptions=false
enableShaders=true
maxShadowRenderDistance=32
shaderPack=
"""


def fail(msg: str) -> "None":
    print(f"mc_setup_clean: error: {msg}", file=sys.stderr)
    raise SystemExit(1)


def ensure_outside_prism(path: Path, prism_root: Path) -> None:
    target = path.resolve()
    prism = prism_root.resolve()
    if target == prism or prism in target.parents:
        fail(f"refusing to write inside PrismLauncher ({target}); choose --out elsewhere")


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


def copy_if_needed(src: Path, dst: Path) -> bool:
    if not src.is_file():
        fail(f"required source file is missing: {src}")
    if dst.is_file():
        ss, ds = src.stat(), dst.stat()
        if ss.st_size == ds.st_size and int(ss.st_mtime) == int(ds.st_mtime):
            return False
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)
    return True


def extract_lwjgl_natives(prism_root: Path, natives_dir: Path) -> int:
    meta_path = prism_root / "meta" / "org.lwjgl3" / f"{LWJGL_VERSION}.json"
    if not meta_path.is_file():
        fail(f"LWJGL meta JSON not found: {meta_path}")
    meta = json.loads(meta_path.read_text(encoding="utf-8"))
    libraries_dir = prism_root / "libraries"
    natives_dir.mkdir(parents=True, exist_ok=True)
    extracted = 0
    seen_jars = 0
    for lib in meta.get("libraries", []):
        name = lib.get("name", "")
        if "-natives-macos-arm64:" not in name:
            continue
        if not rules_allow(lib.get("rules")):
            continue
        art = (lib.get("downloads") or {}).get("artifact") or {}
        rel = art.get("path")
        jar_path = libraries_dir / (Path(rel) if rel else maven_path(name))
        if not jar_path.is_file():
            fail(f"LWJGL natives jar missing from Prism libraries: {jar_path}")
        seen_jars += 1
        with zipfile.ZipFile(jar_path) as zf:
            for info in zf.infolist():
                if info.is_dir():
                    continue
                entry = info.filename
                if entry.startswith("META-INF/"):
                    continue
                if not entry.endswith((".dylib", ".jnilib")):
                    continue
                data = zf.read(info)
                target = natives_dir / Path(entry).name
                if target.is_file() and target.read_bytes() == data:
                    continue
                target.write_bytes(data)
                target.chmod(0o755)
                extracted += 1
    if seen_jars == 0:
        fail("no LWJGL macOS arm64 natives jars found in meta/org.lwjgl3")
    return extracted


def write_text(path: Path, content: str) -> bool:
    if path.is_file() and path.read_text(encoding="utf-8") == content:
        return False
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    return True


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Create isolated MC 1.21.1 NeoForge 21.1.222 bench dir")
    ap.add_argument("--out", default=str(DEFAULT_OUT), help=f"output game dir (default: {DEFAULT_OUT})")
    ap.add_argument("--prism-root", default=str(DEFAULT_PRISM_ROOT), help="PrismLauncher data dir (read-only)")
    ap.add_argument("--no-iris", action="store_true", help="do not install iris (and remove a previously copied iris jar)")
    args = ap.parse_args(argv)

    prism_root = Path(args.prism_root).expanduser().resolve()
    out_dir = Path(args.out).expanduser()
    ensure_outside_prism(out_dir, prism_root)
    out_dir = out_dir.resolve()

    instance_mc = prism_root / "instances" / PRISM_INSTANCE_NAME / "minecraft"
    src_mods = instance_mc / "mods"
    src_shaderpacks = instance_mc / "shaderpacks"
    if not instance_mc.is_dir():
        fail(f"Prism instance dir not found: {instance_mc}")

    for sub in ("mods", "shaderpacks", "bloodshaders", "config", "natives", "logs", "saves"):
        (out_dir / sub).mkdir(parents=True, exist_ok=True)

    # --- mods -------------------------------------------------------------
    copied_mods = []
    sodium_src = src_mods / MOD_JARS["sodium"]
    if copy_if_needed(sodium_src, out_dir / "mods" / MOD_JARS["sodium"]):
        copied_mods.append(MOD_JARS["sodium"])

    iris_dst = out_dir / "mods" / MOD_JARS["iris"]
    if args.no_iris:
        if iris_dst.exists():
            iris_dst.unlink()
    else:
        if copy_if_needed(src_mods / MOD_JARS["iris"], iris_dst):
            copied_mods.append(MOD_JARS["iris"])

    # --- shaderpacks ------------------------------------------------------
    copied_packs = []
    for pack in BASELINE_SHADERPACKS:
        if copy_if_needed(src_shaderpacks / pack, out_dir / "shaderpacks" / pack):
            copied_packs.append(pack)

    # Expose the in-development bloodshaders/ dir to Iris as shaderpacks/bloodshaders.
    link = out_dir / "shaderpacks" / "bloodshaders"
    if link.is_symlink():
        if link.resolve() != (out_dir / "bloodshaders").resolve():
            link.unlink()
            link.symlink_to(Path("..") / "bloodshaders", target_is_directory=True)
    elif not link.exists():
        link.symlink_to(Path("..") / "bloodshaders", target_is_directory=True)

    # --- config + options ------------------------------------------------
    write_text(out_dir / "config" / "iris.properties", IRIS_PROPERTIES)
    write_text(out_dir / "options.txt", "\n".join(OPTIONS_LINES) + "\n")

    # --- natives ----------------------------------------------------------
    natives_extracted = extract_lwjgl_natives(prism_root, out_dir / "natives")
    natives_count = len(list((out_dir / "natives").glob("*.dylib")))

    print(f"mc_setup_clean: output dir: {out_dir}")
    print(f"mc_setup_clean: mods: sodium=yes iris={'no' if args.no_iris else 'yes'} (updated: {copied_mods or 'none'})")
    print(f"mc_setup_clean: shaderpacks: {len(BASELINE_SHADERPACKS)} baseline zips (updated: {copied_packs or 'none'})")
    print(f"mc_setup_clean: bloodshaders/: ready (shaderpacks/bloodshaders -> ../bloodshaders)")
    print(f"mc_setup_clean: config/iris.properties + options.txt written")
    print(f"mc_setup_clean: natives/: {natives_count} dylibs ({natives_extracted} extracted/updated)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
