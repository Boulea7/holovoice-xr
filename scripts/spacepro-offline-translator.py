#!/usr/bin/env python3
"""Install and operate the optional headset-local HoloVoice translation service."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request

BUILD = "b12939"
MODEL = "HY-MT1.5-1.8B"
WEIGHTS = MODEL + "-Q4_K_M.gguf"
ARCHIVE = f"llama-{BUILD}-bin-android-arm64.tar.gz"
MODEL_SHA = "4383ac0c3c8e476de98ff979c2a3f069f8c4fb385e7860cf2d28da896cc477c7"
RUNTIME_SHA = "d184c4340da71794fa2a0b3e0dd979ca67816fc1866172a5e5392ad286eaf19d"
MANIFEST_SHA = "7514ed0b3ddb50a3d4275e764e8789678f9bcc1285a99b8ce17332700cafd642"
ROOT = f"/data/local/tmp/holovoice-offline-mt-{BUILD}"
SERVER = ROOT + "/llama-server"
MODEL_REPO = f"https://huggingface.co/tencent/{MODEL}-GGUF/resolve/265b2e615a7dc9b06c435dc878829ad99a512ba2"
MODEL_URL = f"{MODEL_REPO}/{WEIGHTS}"
MODEL_LICENSE_URL = f"{MODEL_REPO}/License.txt"
RUNTIME_URL = f"https://github.com/ggml-org/llama.cpp/releases/download/{BUILD}/{ARCHIVE}"
LIBRARIES = {"llama-server", "libllama-common.so", "libllama-server-impl.so",
             "libllama.so", "libmtmd.so", "libggml.so", "libggml-base.so"}


def digest(path):
    with path.open("rb") as stream:
        hasher = hashlib.sha256()
        for data in iter(lambda: stream.read(4 << 20), b""):
            hasher.update(data)
        return hasher.hexdigest()


def fetch(path, url, checksum):
    if path.is_file() and digest(path) == checksum:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        partial = Path(tmp.name)
    try:
        print(f"Downloading {path.name}", flush=True)
        with urllib.request.urlopen(url, timeout=90) as response, partial.open("wb") as dest:
            shutil.copyfileobj(response, dest, 4 << 20)
        if digest(partial) != checksum:
            raise ValueError(f"SHA-256 mismatch for {path.name}")
        os.replace(partial, path)
    finally:
        partial.unlink(missing_ok=True)


class Headset:
    def __init__(self, serial):
        if not serial:
            listing = subprocess.check_output(["adb", "devices"], text=True)
            devices = [line.split()[0] for line in listing.splitlines() if line.split()[1:] == ["device"]]
            if len(devices) != 1:
                raise ValueError("Connect one authorized headset or pass --serial.")
            serial = devices[0]
        self.adb = ["adb", "-s", serial]

    def shell(self, command, *, check=True, timeout=15):
        return subprocess.run(self.adb + ["shell", command], check=check, capture_output=True,
                              text=True, timeout=timeout)

    def get(self, path):
        request = f"GET {path} HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
        # All HTTP requests originate on the headset, including after its Mac disconnects.
        reply = self.shell(f"printf %s {shlex.quote(request)} | toybox nc -w 2 127.0.0.1 8080",
                           check=False, timeout=5).stdout
        headers, _, body = reply.replace("\r\n", "\n").partition("\n\n")
        if not re.match(r"HTTP/1\.[01] 200\b", headers):
            return {}
        try:
            return json.loads(body)
        except ValueError:
            return {}

    def pid(self):
        raw = self.shell(f"cat {ROOT}/pid", check=False).stdout.strip()
        if not raw.isascii() or not raw.isdigit():
            return None
        executable = self.shell(f"readlink /proc/{raw}/exe", check=False).stdout.strip()
        return raw if executable == SERVER else None

    def ready(self):
        response = self.get("/v1/models")
        models = response.get("data", []) if isinstance(response, dict) else []
        return isinstance(models, list) and any(isinstance(item, dict) and item.get("id") == MODEL for item in models)


def install_licenses(headset, cache):
    notices = {
        "LICENSE.model.txt": (MODEL_LICENSE_URL,
                              "d7d9db858500ac9073f4b5decef8e208454357226f535f65079ce4376047569f"),
        "LICENSE.runtime.txt": (f"https://raw.githubusercontent.com/ggml-org/llama.cpp/{BUILD}/LICENSE",
                                "94f29bbed6a22c35b992c5c6ebf0e7c92f13b836b90f36f461c9cf2f0f1d010d"),
    }
    for name, (url, checksum) in notices.items():
        remote = f"{ROOT}/{name}"
        verify = f"echo '{checksum}  {remote}' | sha256sum -c - >/dev/null"
        if headset.shell(verify, check=False).returncode:
            fetch(cache / name, url, checksum)
            subprocess.run(headset.adb + ["push", str(cache / name), remote], check=True, timeout=30)
            headset.shell(verify)


def confirm_model_license(accepted):
    notice = ("Tencent's HY Community License excludes the European Union, the United Kingdom, "
              f"and South Korea. Review the terms at {MODEL_LICENSE_URL}")
    print(notice, file=sys.stderr, flush=True)
    if accepted:
        return
    if not sys.stdin.isatty():
        raise ValueError("For an eligible installation, review the license and pass --accept-model-license.")
    try:
        answer = input("Do you accept the terms and confirm your use is within the licensed territory? [y/N] ")
    except EOFError:
        answer = ""
    if answer.strip().lower() not in {"y", "yes"}:
        raise ValueError("Installation cancelled before the download.")


def setup(headset, cache, *, accept_license=False):
    if headset.shell(f"test -e {ROOT}", check=False).returncode == 0:
        result = headset.shell(f"cd {ROOT} && echo '{MANIFEST_SHA}  SHA256SUMS' | sha256sum -c - >/dev/null"
                               " && sha256sum -c SHA256SUMS >/dev/null",
                               check=False, timeout=160)
        if result.returncode:
            raise ValueError("Existing install differs from its manifest. No files overwritten.")
        print("Existing translation files verified.")
        return
    confirm_model_license(accept_license)
    if "arm64-v8a" not in headset.shell("getprop ro.product.cpu.abilist").stdout.strip().split(","):
        raise ValueError("This build requires an ARM64 Android headset.")
    available_kib = int(headset.shell("df -Pk /data").stdout.splitlines()[-1].split()[3])
    if available_kib < 3 * 1024 * 1024:
        raise ValueError("The translation pack needs 3 GiB free including a storage reserve.")
    archive, weights = cache / ARCHIVE, cache / WEIGHTS
    fetch(archive, RUNTIME_URL, RUNTIME_SHA)
    fetch(weights, MODEL_URL, MODEL_SHA)
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        local = Path(tmp)
        files = {}
        with tarfile.open(archive) as bundle:
            for entry in bundle:
                name = Path(entry.name).name
                if entry.isfile() and (name in LIBRARIES or re.fullmatch(r"libggml-cpu-android_[\w.]+\.so", name)):
                    with (local / name).open("wb") as dest:
                        shutil.copyfileobj(bundle.extractfile(entry), dest)
                    files[name] = local / name
        if not LIBRARIES.issubset(files) or not any(n.startswith("libggml-cpu-") for n in files):
            raise ValueError("The runtime archive is incomplete.")
        files[WEIGHTS] = weights
        manifest = local / "SHA256SUMS"
        manifest.write_text("".join(f"{digest(p)}  {name}\n" for name, p in sorted(files.items())))
        if digest(manifest) != MANIFEST_SHA:
            raise ValueError("Pack file list differs from the pinned build.")
        files[manifest.name] = manifest
        # A concurrent setup can publish only a fully verified installation.
        stage = headset.shell("mktemp -d /data/local/tmp/holovoice-mt-stage.XXXXXXXX").stdout.strip()
        if not re.fullmatch(r"/data/local/tmp/holovoice-mt-stage\.[a-zA-Z0-9]+", stage):
            raise ValueError("Unexpected temporary path from the headset.")
        try:
            subprocess.run(headset.adb + ["push", *map(str, files.values()), stage + "/"],
                           check=True, timeout=900)
            headset.shell(f"cd {stage} && chmod 700 llama-server && sha256sum -c SHA256SUMS >/dev/null",
                          timeout=180)
            headset.shell(f"toybox mv -Tn {stage} {ROOT} && cd {ROOT} && echo '{MANIFEST_SHA}  SHA256SUMS' | sha256sum -c - >/dev/null")
        finally:
            # Clean only fixed files that this invocation put in its private staging directory.
            names = " ".join(files)
            headset.shell(f"if [ -d {stage} ]; then cd {stage} && rm -f {names} && rmdir {stage}; fi",
                          check=False)
    print("Headset files verified. Run start to translate.")


def start(headset):
    if headset.pid():
        if headset.ready():
            print("Translation is already available.")
            return
        raise ValueError("The managed translator is starting or unresponsive. Use status first.")
    headset.shell(f"test -x {SERVER} && test -f {ROOT}/{WEIGHTS}")
    avail_kib = int(headset.shell("awk '/^MemAvailable:/ { print $2 }' /proc/meminfo").stdout.strip())
    if avail_kib < 2300 * 1024:
        raise ValueError("Free at least 2.3 GiB of memory before starting translation.")
    # Android mksh marks extra descriptors close-on-exec. Keep the file open as the
    # subshell's stdin so flock and the launcher share it until the PID is published.
    command = (f"umask 077; cd {ROOT} || exit 1; touch launch.lock || exit 1; "
               "( toybox flock -n 0 || exit 21; "
               f'old=$(cat pid 2>/dev/null); if [ -n "$old" ] && '
               f'[ "$(readlink /proc/$old/exe)" = {SERVER} ]; then echo "$old"; exit 0; fi; '
               "if toybox nc -z -w 1 127.0.0.1 8080 </dev/null >/dev/null 2>&1; then exit 22; fi; "
               f"export LD_LIBRARY_PATH={ROOT}; nohup {SERVER} -m {ROOT}/{WEIGHTS} -a {MODEL} "
               "--offline --host 127.0.0.1 --port 8080 -c 2048 -np 1 -t 3 -ngl 0 --no-warmup "
               "--no-webui --log-disable </dev/null >/dev/null 2>&1 & echo $! > pid; cat pid ) <launch.lock")
    launch = headset.shell(command, check=False)
    if launch.returncode == 21:
        raise ValueError("Another launch is in progress or this headset lacks flock.")
    if launch.returncode == 22:
        raise ValueError("Another service is using port 8080. It was left running.")
    launch.check_returncode()
    own_pid = launch.stdout.strip()
    if not own_pid.isascii() or not own_pid.isdigit():
        raise ValueError("No process ID was reported by the headset.")
    for _ in range(45):
        current = headset.pid()
        if current is not None and current != own_pid:
            break
        # nohup can publish its PID before it execs the managed server binary.
        if current == own_pid and headset.ready() and headset.pid() == own_pid:
            print("Ready on the headset at 127.0.0.1:8080.")
            return
        time.sleep(1)
    if headset.pid() == own_pid:
        stop(headset)
    raise ValueError("Startup failed. Check available memory, port 8080 and the verified install.")


def stop(headset):
    pid = headset.pid()
    if not pid:
        print("The managed translator is stopped.")
        return
    headset.shell(f'if [ "$(readlink /proc/{pid}/exe)" = {SERVER} ]; then kill -TERM {pid}; fi')
    for _ in range(30):
        if not headset.pid():
            print("Translation stopped. The offline files are available for the next start.")
            return
        time.sleep(0.2)
    raise ValueError("The managed process has not finished stopping.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["setup", "start", "status", "stop"])
    parser.add_argument("--accept-model-license", action="store_true",
                        help="For new setup only: confirm Tencent's terms and that your location/use is eligible.")
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL") or os.environ.get("ADB_SERIAL"))
    parser.add_argument("--cache-dir", type=Path, default=Path.home() / ".cache/holovoice-models/translator")
    options = parser.parse_args()
    headset = Headset(options.serial)
    if options.action == "setup":
        cache = options.cache_dir.expanduser()
        setup(headset, cache, accept_license=options.accept_model_license)
        install_licenses(headset, cache)
    elif options.action == "start":
        start(headset)
    elif options.action == "stop":
        stop(headset)
    elif headset.pid() and headset.ready():
        print("Ready on the headset at 127.0.0.1:8080.")
    else:
        print("The managed translator is stopped or not ready.")
        return 1
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"Translation setup: {error}", file=sys.stderr)
        sys.exit(1)
