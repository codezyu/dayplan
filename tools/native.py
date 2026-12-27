"""Compile the same scheduling library for the phone and the emulator."""
from pathlib import Path
import os
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
host = {"Windows": "windows", "Darwin": "darwin", "Linux": "linux"}[platform.system()]
bin_dir = Path(os.environ["ANDROID_NDK_HOME"]) / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin"
output = Path(sys.argv[1]).resolve()
targets = Path(os.environ.get("CARGO_TARGET_DIR", ROOT / "core/target")).resolve()
for abi, triple in (("arm64-v8a", "aarch64-linux-android"), ("x86_64", "x86_64-linux-android")):
    linker = bin_dir / (triple + "26-clang" + (".cmd" if host == "windows" else ""))
    env = os.environ.copy()
    prefix = "CARGO_TARGET_" + triple.upper().replace("-", "_")
    env[prefix + "_LINKER"] = str(linker)
    env[prefix + "_RUSTFLAGS"] = "-C link-arg=-Wl,-z,max-page-size=16384"
    subprocess.run(["cargo", "build", "--locked", "--package", "dayplan", "--target", triple, "--release"],
                   cwd=ROOT / "core", env=env, check=True)
    (output / abi).mkdir(parents=True, exist_ok=True)
    shutil.copyfile(targets / triple / "release/libdayplan.so", output / abi / "libdayplan.so")
