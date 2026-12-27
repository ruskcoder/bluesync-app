#!/usr/bin/env python3
"""Writes app/src/main/assets/licenses/rust.json: every crate the Rust core ships in the app.

The app's "Open source licenses" screen reads it together with the Gradle libraries that the
AboutLibraries plugin collects. Run it again after changing a Rust dependency:

    python scripts/gen-rust-licenses.py

Only crates the core links on Android count: build scripts, proc macros and dev dependencies run on
the build machine and never reach the APK. Each entry carries the license files the crate
publishes, because MIT, BSD, ISC and Apache all ask for their text, not just their name, to travel
with the binary. Identical texts are stored once.
"""
import hashlib
import json
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "rust", "imessage-core")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "licenses", "rust.json")
TARGET = "aarch64-linux-android"

LICENSE_PREFIXES = ("license", "licence", "copying", "notice", "copyright", "unlicense")

# Code the app ships that cargo metadata cannot see: C libraries built by CMake, and the prebuilt
# that only the validation backend's builds link.
EXTRA = [
    {
        "name": "whisper.cpp",
        "version": "",
        "license": "MIT",
        "repository": "https://github.com/ggml-org/whisper.cpp",
        "files": [os.path.join(ROOT, "app", "src", "main", "cpp", "whisper.cpp", "LICENSE")],
    },
    {
        "name": "OpenSSL",
        "version": "3",
        "license": "Apache-2.0",
        "repository": "https://github.com/openssl/openssl",
        "files": [],  # Filled in from openssl-src, which builds it: see main().
    },
    {
        "name": "Unicorn Engine",
        "version": "2.1.5",
        "license": "GPL-2.0",
        "repository": "https://github.com/unicorn-engine/unicorn",
        "files": [os.path.join(ROOT, "rust", "vendor", "unicorn-engine-sys", "COPYING")],
    },
]

# Crates whose Cargo.toml names no license. The in-tree ones take their repository's.
LICENSE_OVERRIDE = {
    "rustpush": "SSPL-1.0",
    "keystore": "SSPL-1.0",
    "cloudkit-proto": "SSPL-1.0",
    "open-absinthe": "SSPL-1.0",
    "icloud_auth": "MPL-2.0",
    "omnisette": "MPL-2.0",
}

# Where the in-tree crates came from, which their Cargo.toml does not say.
REPOSITORY_OVERRIDE = {
    "rustpush": "https://github.com/OpenBubbles/rustpush",
    "keystore": "https://github.com/OpenBubbles/rustpush",
    "cloudkit-proto": "https://github.com/OpenBubbles/rustpush",
    "open-absinthe": "https://github.com/OpenBubbles/rustpush",
    "icloud_auth": "https://github.com/OpenBubbles/apple-private-apis",
    "omnisette": "https://github.com/OpenBubbles/apple-private-apis",
}


def license_files(directory):
    try:
        names = sorted(os.listdir(directory))
    except OSError:
        return []
    found = []
    for n in names:
        path = os.path.join(directory, n)
        if not n.lower().startswith(LICENSE_PREFIXES):
            continue
        if os.path.isfile(path):
            found.append(path)
        elif os.path.isdir(path):  # A LICENSES/ directory, one file per license.
            found.extend(os.path.join(path, f) for f in sorted(os.listdir(path))
                         if os.path.isfile(os.path.join(path, f)))
    return found


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read().replace("\r\n", "\n").strip()


def main():
    meta = json.loads(
        subprocess.run(
            ["cargo", "metadata", "--format-version", "1", "--filter-platform", TARGET],
            cwd=CORE, check=True, capture_output=True, text=True, encoding="utf-8",
        ).stdout
    )
    packages = {p["id"]: p for p in meta["packages"]}
    nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
    root = meta["resolve"]["root"]

    # Walk normal dependencies only. A proc-macro crate is a normal dependency too, but it runs
    # inside the compiler, so it stops the walk.
    shipped, stack = set(), [root]
    while stack:
        pid = stack.pop()
        if pid in shipped:
            continue
        pkg = packages[pid]
        if any("proc-macro" in t["kind"] for t in pkg["targets"]):
            continue
        shipped.add(pid)
        for dep in nodes[pid]["deps"]:
            if any(k["kind"] is None for k in dep["dep_kinds"]):
                stack.append(dep["pkg"])
    shipped.discard(root)

    texts, entries = {}, []

    def add(name, version, license_id, repository, files):
        keys = []
        for path in files:
            text = read(path)
            key = hashlib.sha1(text.encode()).hexdigest()[:12]
            texts[key] = text
            keys.append(key)
        entries.append({
            "name": name,
            "version": version,
            "license": license_id or "See license text",
            "repository": repository or "",
            "texts": keys,
        })

    for pid in shipped:
        pkg = packages[pid]
        directory = os.path.dirname(pkg["manifest_path"])
        files = license_files(directory)
        if pkg.get("license_file"):
            files.append(os.path.join(directory, pkg["license_file"]))
        # A crate inside a workspace often keeps its license files at the workspace root.
        parent = os.path.dirname(directory)
        if not files:
            files = license_files(parent)
        license_id = pkg.get("license") or LICENSE_OVERRIDE.get(pkg["name"])
        add(pkg["name"], pkg["version"], license_id,
            pkg.get("repository") or REPOSITORY_OVERRIDE.get(pkg["name"]),
            sorted(set(files)))

    openssl_src = next((p for p in packages.values() if p["name"] == "openssl-src"), None)
    for extra in EXTRA:
        if extra["name"] == "OpenSSL" and openssl_src:
            extra["files"] = [os.path.join(os.path.dirname(openssl_src["manifest_path"]),
                                           "openssl", "LICENSE.txt")]
        add(extra["name"], extra["version"], extra["license"], extra["repository"],
            [f for f in extra["files"] if os.path.isfile(f)])

    entries.sort(key=lambda e: (e["name"].lower(), e["version"]))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        json.dump({"libraries": entries, "texts": texts}, f, ensure_ascii=False, separators=(",", ":"))

    missing = [e["name"] for e in entries if not e["texts"]]
    print(f"{len(entries)} libraries, {len(texts)} distinct license texts -> {os.path.relpath(OUT, ROOT)}")
    if missing:
        print("no license file found for: " + ", ".join(missing), file=sys.stderr)


if __name__ == "__main__":
    main()
