#!/usr/bin/env python3
"""Fetch the pinned third-party sources listed in sources.lock.json.

    tools/fetch.py NAME [NAME...]          download and verify, print the cached path
    tools/fetch.py --extract DIR NAME...   also unpack into DIR/NAME (or check out git)

Archives are accepted only when their SHA-256 matches the lock file; git sources
are accepted only at the locked commit id. Nothing that is downloaded is executed.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOCK = ROOT / "sources.lock.json"


def work_dir():
    return Path(os.environ.get("CCNC_WORK_DIR", ROOT / ".work")).resolve()


def log(message):
    print(message, file=sys.stderr, flush=True)


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def download(url, target, expected):
    """Download to a temporary name and publish only a verified file."""
    target.parent.mkdir(parents=True, exist_ok=True)
    handle, temporary = tempfile.mkstemp(prefix=target.name + ".", dir=target.parent)
    try:
        request = urllib.request.Request(url, headers={"User-Agent": "source-fetch"})
        with os.fdopen(handle, "wb") as out, urllib.request.urlopen(request, timeout=120) as response:
            shutil.copyfileobj(response, out, 1 << 20)
        actual = sha256(temporary)
        if actual != expected:
            raise ValueError(f"SHA-256 mismatch: expected {expected}, got {actual}")
        os.chmod(temporary, 0o644)
        os.replace(temporary, target)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def fetch_archive(name, candidates):
    cache = work_dir() / "downloads"
    errors = []
    for candidate in candidates:
        path = cache / candidate["sha256"][:16] / candidate["url"].rsplit("/", 1)[1]
        if path.exists() and sha256(path) == candidate["sha256"]:
            return path
        try:
            log(f"[fetch] {name}: {candidate['url']}")
            download(candidate["url"], path, candidate["sha256"])
            return path
        except (OSError, ValueError) as error:
            errors.append(f"{candidate['url']}: {error}")
    raise SystemExit(f"Could not fetch {name}:\n  " + "\n  ".join(errors))


def fetch_git(name, spec, target):
    """Shallow checkout of exactly the locked commit."""
    if (target / ".git").exists():
        head = subprocess.run(["git", "-C", str(target), "rev-parse", "HEAD"],
                              capture_output=True, text=True).stdout.strip()
        if head == spec["commit"]:
            return target
        shutil.rmtree(target)
    errors = []
    for remote in spec["remotes"]:
        shutil.rmtree(target, ignore_errors=True)
        target.mkdir(parents=True)
        git = ["git", "-C", str(target), "-c", "advice.detachedHead=false"]
        try:
            log(f"[fetch] {name}: {remote} {spec['commit'][:12]}")
            subprocess.run(git + ["init", "-q"], check=True)
            subprocess.run(git + ["fetch", "-q", "--depth", "1", remote,
                                  "refs/tags/" + spec["tag"]], check=True)
            head = subprocess.run(git + ["rev-parse", "FETCH_HEAD^{commit}"], check=True,
                                  capture_output=True, text=True).stdout.strip()
            if head != spec["commit"]:
                raise ValueError(f"tag {spec['tag']} is {head}, expected {spec['commit']}")
            subprocess.run(git + ["checkout", "-q", head], check=True)
            return target
        except (subprocess.CalledProcessError, ValueError) as error:
            errors.append(f"{remote}: {error}")
    raise SystemExit(f"Could not fetch {name}:\n  " + "\n  ".join(errors))


def extract(archive, target):
    """Unpack an archive, dropping its single top-level directory."""
    stamp = target / ".extracted"
    if stamp.exists() and stamp.read_text() == archive.parent.name:
        return target
    shutil.rmtree(target, ignore_errors=True)
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as staging:
        with tarfile.open(archive) as stream:
            stream.extractall(staging, filter="tar")
        entries = list(Path(staging).iterdir())
        source = entries[0] if len(entries) == 1 and entries[0].is_dir() else Path(staging)
        if source == Path(staging):
            shutil.copytree(source, target, symlinks=True)
        else:
            os.replace(source, target)
    stamp.write_text(archive.parent.name)
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("names", nargs="+")
    parser.add_argument("--extract", type=Path, metavar="DIR")
    args = parser.parse_args()
    lock = json.loads(LOCK.read_text())
    for name in args.names:
        if name not in lock or name.startswith("_"):
            parser.error(f"{name} is not listed in {LOCK.name}")
        entry = lock[name]
        if "git" in entry:
            base = args.extract or work_dir() / "git"
            print(fetch_git(name, entry["git"], base.resolve() / name))
            continue
        archive = fetch_archive(name, entry["archive"])
        print(extract(archive, args.extract.resolve() / name) if args.extract else archive)


if __name__ == "__main__":
    main()
