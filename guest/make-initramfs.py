#!/usr/bin/env python3
"""Pack a directory as a gzip-compressed initramfs, reproducibly and without root.

    make-initramfs.py DIRECTORY OUTPUT
"""
import gzip
import os
import stat
import sys
from pathlib import Path


def entry(name, mode, data=b"", device=(0, 0), inode=0):
    """One record of the "newc" cpio format, owned by root and dated 1970."""
    path = name.encode() + b"\0"
    fields = [inode, mode, 0, 0, 1, 0, len(data), 0, 0, *device, len(path), 0]
    record = b"070701" + b"".join(b"%08x" % field for field in fields) + path
    record += b"\0" * (-len(record) % 4)
    return record + data + b"\0" * (-len(data) % 4)


def main():
    source, output = Path(sys.argv[1]), Path(sys.argv[2])
    # The kernel opens /dev/console for the first process before devtmpfs exists.
    records = [entry("dev", stat.S_IFDIR | 0o755),
               entry("dev/console", stat.S_IFCHR | 0o600, device=(5, 1))]
    for number, path in enumerate(sorted(source.rglob("*")), start=1):
        mode = path.lstat().st_mode
        name = path.relative_to(source).as_posix()
        if stat.S_ISLNK(mode):
            records.append(entry(name, stat.S_IFLNK | 0o777, os.readlink(path).encode(), inode=number))
        elif stat.S_ISDIR(mode):
            records.append(entry(name, stat.S_IFDIR | 0o755, inode=number))
        else:
            permissions = 0o755 if mode & 0o100 else 0o644
            records.append(entry(name, stat.S_IFREG | permissions, path.read_bytes(), inode=number))
    records.append(entry("TRAILER!!!", 0))
    output.write_bytes(gzip.compress(b"".join(records), mtime=0))


if __name__ == "__main__":
    main()
