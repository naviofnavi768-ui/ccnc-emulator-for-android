#!/usr/bin/env python3
"""Build a stand-in for the vehicle firmware, so the boot path can be tested without it.

    tests/mock-firmware/build.py OUTPUT.img

The image has the directory layout, programs and D-Bus names that the reference
project's guest scripts expect. Its contents are unmodified Ubuntu 20.04 packages
(which have the same generation of glibc, Weston, D-Bus, ALSA and Python as the real
system) plus the small stand-ins in this directory. It contains no vehicle software and
says nothing about whether the real programs work; it shows that kernel, disks, display,
OpenGL, input, sound and the start-up sequence do.

Needs: aarch64-linux-gnu-gcc, dpkg-deb, mke2fs.
"""
import argparse
import concurrent.futures
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import tarfile
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
WORK = Path(os.environ.get("CCNC_WORK_DIR", ROOT / ".work")).resolve() / "mock-firmware"
MIRROR = "http://ports.ubuntu.com/ubuntu-ports/"
SUITES = ["focal", "focal-updates"]
COMPONENTS = ["main", "universe"]
# Source of two plug-in headers that the binary packages leave out.
WESTON_SOURCE = ("http://archive.ubuntu.com/ubuntu/pool/universe/w/weston/weston_8.0.0.orig.tar.gz",
                 "7253cd2ad88769a8b8074b6a702e5ea5a9b6ca29bbebc0381f9e12c5f6ff44f3")
PACKAGES = """
base-files base-passwd bash coreutils dash grep sed gawk findutils util-linux procps
udev dbus python3 python3-gi gir1.2-glib-2.0 weston alsa-utils
python3-pyqt5 python3-pyqt5.qtquick qtwayland5 qml-module-qtquick2 qml-module-qtquick-window2
fonts-nanum libgles2 libegl1 libgl1-mesa-dri
""".split()
# Pulled in by dependencies but of no use here.
SKIP = {"systemd", "systemd-sysv", "libpam-systemd", "perl", "perl-base", "debconf", "ucf", "adduser", "sudo",
        "dconf-gsettings-backend", "libgtk-3-0", "libgtk2.0-0", "adwaita-icon-theme", "xdg-utils", "sensible-utils",
        "install-info", "dpkg", "tar", "init-system-helpers", "lsb-base", "passwd", "login", "libpam-modules"}

SERVICES = """shareddataservice memoryservice persistenceservice iacservice appservice userservice
variantservice clockservice systemservice audioservice mediaservice updateservice""".split()
MANAGERS = "appeventmanager mediagatemanager setupmanager popupmanager".split()
HMIS = """homehmi systempopuphmi splitscreenhmi statusbarhmi rfconnsetuphmi phonehmi audiohmi mediahomehmi
vehicleupdatehmi updatehmi setuphmi""".split()


def fetch(url):
    with urllib.request.urlopen(url, timeout=120) as response:
        return response.read()


def package_index():
    """Newest version of every package, by name; also virtual package providers."""
    index, providers = {}, {}
    for suite in SUITES:
        for component in COMPONENTS:
            cached = WORK / "lists" / f"{suite}-{component}.gz"
            if not cached.exists():
                cached.parent.mkdir(parents=True, exist_ok=True)
                cached.write_bytes(fetch(f"{MIRROR}dists/{suite}/{component}/binary-arm64/Packages.gz"))
            for stanza in gzip.decompress(cached.read_bytes()).decode().split("\n\n"):
                fields = dict(re.findall(r"^([A-Za-z0-9-]+): (.*)$", stanza, re.M))
                if "Package" in fields:
                    index[fields["Package"]] = fields  # updates are read last
    for name, fields in index.items():
        for provided in re.split(r",\s*", fields.get("Provides", "")):
            providers.setdefault(provided.split(" ")[0], name)
    return index, providers


def resolve(names, index, providers, skip=frozenset()):
    """Dependency closure, taking the first alternative of each dependency."""
    chosen, queue = {}, list(names)
    while queue:
        name = queue.pop()
        name = name if name in index else providers.get(name, name)
        if name in chosen or name in skip:
            continue
        if name not in index:
            raise SystemExit(f"no such package: {name}")
        chosen[name] = index[name]
        for field in ("Pre-Depends", "Depends"):
            for dependency in filter(None, re.split(r",\s*", index[name].get(field, ""))):
                queue.append(re.split(r"[ :(|]", dependency.strip())[0])
    return chosen


def download(fields):
    target = WORK / "packages" / fields["Filename"].rsplit("/", 1)[1]
    if not target.exists() or hashlib.sha256(target.read_bytes()).hexdigest() != fields["SHA256"]:
        data = fetch(MIRROR + fields["Filename"])
        if hashlib.sha256(data).hexdigest() != fields["SHA256"]:
            raise SystemExit(f"SHA-256 mismatch: {target.name}")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    return target


def unpack(names, root, skip=frozenset()):
    index, providers = package_index()
    chosen = resolve(names, index, providers, skip)
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        archives = list(pool.map(download, chosen.values()))
    for archive in archives:
        subprocess.run(["dpkg-deb", "-x", str(archive), str(root)], check=True)
    return chosen


def write(path, text, mode=0o644):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(mode)


def add_stand_ins(root):
    cc = os.environ.get("CROSS_COMPILE", "aarch64-linux-gnu-") + "gcc"
    shutil.copytree(HERE / "root", root, dirs_exist_ok=True)

    # One native starter under many names, because the lab scripts identify a
    # program by the name in /proc/PID/cmdline.
    starter = WORK / "starter"
    subprocess.run([cc, "-static", "-Os", "-Wall", "-Wextra", "-Werror", "-s", "-o", str(starter),
                    str(HERE / "starter.c")], check=True)
    programs = [f"ccos/services/{name}/{name}" for name in SERVICES]
    programs += [f"ccos/apps/manager/{name}/{name}" for name in MANAGERS]
    programs += [f"ccos/apps/hmi/{name}/{name}" for name in HMIS]
    programs += ["ccos/daemons/routingmanagerd/routingmanagerd", "ccos/services/windowservice/window-input-router",
                 "usr/bin/NodeStateManager", "usr/bin/dlt-daemon"]
    for name in programs:
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(starter, target)
        target.chmod(0o755)
    for name in MANAGERS + HMIS:
        kind = "manager" if name in MANAGERS else "hmi"
        write(root / f"ccos/apps/{kind}/{name}/appinfo.json",
              json.dumps({"common": {"appId": name, "loadingType": "preloaded"}, "appServices": {}}))

    library = root / "ccos/lib"
    library.mkdir(parents=True, exist_ok=True)
    empty = WORK / "empty.c"
    empty.write_text("int ccnc_mock_library;\n")
    for name in ("libtrace.so", "window-manager-policy.so"):
        subprocess.run([cc, "-shared", "-nostdlib", "-fPIC", "-o", str(library / name), str(empty)], check=True)
    # The compositor module needs Weston's own headers.
    headers = WORK / "headers"
    if not (headers / "usr/include/libweston-8").exists():
        index, _ = package_index()
        for name in ("libweston-8-dev", "libwayland-dev", "libpixman-1-dev", "libxkbcommon-dev"):
            subprocess.run(["dpkg-deb", "-x", str(download(index[name])), str(headers)], check=True)
        url, digest = WESTON_SOURCE
        data = fetch(url)
        if hashlib.sha256(data).hexdigest() != digest:
            raise SystemExit("SHA-256 mismatch: weston source")
        (headers / "usr/include/weston").mkdir()
        with tarfile.open(fileobj=io.BytesIO(data)) as archive:
            for member in archive:
                name = member.name.rsplit("/", 1)[-1]
                if name in ("ivi-layout-export.h", "weston.h") and member.isfile():
                    (headers / "usr/include/weston" / name).write_bytes(archive.extractfile(member).read())
    include = headers / "usr/include"
    subprocess.run([cc, "-shared", "-fPIC", "-O2", "-Wall", "-Werror", "-nostdlib",
                    "-I", str(include), "-I", str(include / "libweston-8"), "-I", str(include / "pixman-1"),
                    "-o", str(library / "window-manager-service.so"), str(HERE / "window-manager.c")], check=True)

    write(root / "etc/passwd", "root:x:0:0:root:/home/root:/bin/sh\nmessagebus:x:100:100::/:/bin/false\n")
    write(root / "etc/group", "root:x:0:\ntty:x:5:\ndisk:x:6:\ninput:x:101:\nvideo:x:44:\naudio:x:29:\nkvm:x:102:\n"
          "render:x:103:\ndialout:x:20:\nkmem:x:15:\nlp:x:7:\ncdrom:x:24:\ntape:x:26:\nmessagebus:x:100:\n")
    write(root / "etc/os-release", 'PRETTY_NAME="Mock ccNC (Ubuntu 20.04 packages, no vehicle software)"\nID=mock\n')
    write(root / "etc/dlt.conf", "# stand-in\n")
    write(root / "etc/ld.so.conf", "/usr/lib/aarch64-linux-gnu\n/lib/aarch64-linux-gnu\n")
    write(root / "etc/sw_feature/sw_feature.json", json.dumps({"SW.CAR_BRAND": {"elected": "HYUNDAI"}}))
    write(root / "ccos/services/audioservice/audio_config.json", json.dumps({"modules": []}))
    write(root / "ccos/daemons/routingmanagerd/vsomeip.json",
          json.dumps({"unicast": "192.0.2.1", "service-discovery": {"enable": "true"}}))
    for directory in ("esp", "home/root", "var/volatile/log", "ccos/data", "ccos/apps/share", "usr/lib/gstreamer-1.0",
                      "proc", "sys", "dev", "run", "tmp"):
        (root / directory).mkdir(parents=True, exist_ok=True)
    for link, target in (("var/run", "/run"), ("var/lock", "/run/lock")):
        if not (root / link).is_symlink():
            shutil.rmtree(root / link, ignore_errors=True)
            (root / link).symlink_to(target)
    systemd_udevd = root / "lib/systemd/systemd-udevd"
    if not systemd_udevd.exists():
        raise SystemExit("udev package did not provide systemd-udevd")


def make_image(root, output, size_mib):
    output.unlink(missing_ok=True)
    subprocess.run(["mke2fs", "-q", "-t", "ext4", "-L", "mock-ccnc", "-d", str(root), "-E", "root_owner=0:0",
                    str(output), f"{size_mib}M"], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("output", type=Path)
    parser.add_argument("--size", type=int, default=1536, help="image size in MiB")
    args = parser.parse_args()
    root = WORK / "root"
    shutil.rmtree(root, ignore_errors=True)
    root.mkdir(parents=True)
    chosen = unpack(PACKAGES, root, SKIP)
    for useless in ("usr/share/doc", "usr/share/man", "usr/share/locale", "usr/share/icons", "var/cache"):
        shutil.rmtree(root / useless, ignore_errors=True)
    # Links to files that only a package's installation scripts would create.
    for dangling in ("usr/lib/python3.8/sitecustomize.py", "etc/fonts/conf.d/90-fonts-nanum.conf"):
        (root / dangling).unlink(missing_ok=True)
    add_stand_ins(root)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    make_image(root, args.output, args.size)
    print(f"{args.output}: {len(chosen)} packages")


if __name__ == "__main__":
    main()
