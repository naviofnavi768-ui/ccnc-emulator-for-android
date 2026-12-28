#!/usr/bin/env python3
"""Download the Debian packages that the reference project's compatibility build uses.

    guest/seed-debian-packages.py QEMU_DIRECTORY LICENCE_DIRECTORY

QEMU_DIRECTORY is a copy of the reference project's qemu/ directory. Its lists pin every
package by SHA-256, but name only the live mirror, from which Debian removes old releases.
This looks in Debian's archives as well and puts the verified files where the reference
scripts expect them, so that those need not download anything themselves. The copyright
files of the packages that end up in the app are stored in LICENCE_DIRECTORY.
"""
import io
import json
import os
import shutil
import sys
import tarfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))
import fetch  # noqa: E402

LIVE = "https://deb.debian.org/debian/"
FALLBACKS = (
    "https://archive.debian.org/debian/",
    # After the last update of Debian 11's main archive, long before the release was retired.
    "https://snapshot.debian.org/archive/debian/20250101T000000Z/",
)
LISTS = {"mesa-sources.json": "mesa", "sysroot-sources.json": "toolchain"}


def candidates(package):
    url = package["url"]
    mirrors = FALLBACKS if url.startswith(LIVE) else ()
    urls = [url, *(mirror + url.removeprefix(LIVE) for mirror in mirrors)]
    return [{"url": candidate, "sha256": package["sha256"]} for candidate in urls]


def copyright_text(package):
    """The copyright file inside a .deb, which is an ar archive holding tar archives."""
    data = package.read_bytes()
    position = 8
    while position < len(data):
        header = data[position:position + 60]
        size = int(header[48:58])
        content = data[position + 60:position + 60 + size]
        if header.startswith(b"data.tar"):
            with tarfile.open(fileobj=io.BytesIO(content)) as archive:
                for member in archive:
                    if member.isfile() and member.name.startswith("./usr/share/doc/") and member.name.endswith("/copyright"):
                        return archive.extractfile(member).read()
        position += 60 + size + size % 2
    return None  # shares the file of another package, through a link


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    qemu, licences = map(Path, sys.argv[1:])
    jobs = []
    for listing, cache in LISTS.items():
        for package in json.loads((qemu / "compat" / listing).read_text()):
            jobs.append((package, qemu / "artifacts" / cache / package["url"].rsplit("/", 1)[1]))

    def seed(job):
        package, target = job
        source = fetch.fetch_archive(package["package"], candidates(package))
        target.parent.mkdir(parents=True, exist_ok=True)
        if target.exists():
            target.unlink()
        try:
            os.link(source, target)
        except OSError:
            shutil.copyfile(source, target)

    with ThreadPoolExecutor(8) as pool:
        list(pool.map(seed, jobs))

    # Packages made from the same source share a text; keep it under the shortest name.
    # Those in the other list have only headers for the compiler.
    names = {package["package"]: target for package, target in jobs if target.parent.name == "mesa"}
    texts = {}
    for name in sorted(names, key=lambda name: (len(name), name)):
        texts.setdefault(copyright_text(names[name]), name)
    for text, name in texts.items():
        if text:
            (licences / f"Debian-{name}.txt").write_bytes(text)
    print(f"{len(jobs)} Debian packages verified")


if __name__ == "__main__":
    main()
