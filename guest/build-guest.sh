#!/usr/bin/env bash
# Build everything that runs inside the virtual machine.
#
#   guest/build-guest.sh [kernel] [initramfs] [payload]      (default: all three)
#
# Results, as assets of the Android app:
#
#   kernel.img      Linux for QEMU's "virt" machine, all drivers built in
#   initramfs.img   busybox, guest/rootfs and the self-test
#   payload.img     EROFS with the reference project's compatibility layer and a
#                   software OpenGL stack; attached to the machine as a disk
#
# Host packages (Debian/Ubuntu): gcc-aarch64-linux-gnu make flex bison bc libssl-dev
# libelf-dev python3 clang lld erofs-utils
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
export CCNC_WORK_DIR=${CCNC_WORK_DIR:-$root/.work}
work=$CCNC_WORK_DIR/guest
assets=$root/app/src/main/assets/guest
licences=$root/app/src/main/assets/licences      # shown in the app's help
reference=${CCNC_REFERENCE_DIR:-$root/third_party/ccnc-emulator}
cross=${CROSS_COMPILE:-aarch64-linux-gnu-}
jobs=${JOBS:-$(nproc)}
mkdir -p "$work" "$assets" "$licences"

die() { echo "build-guest: $*" >&2; exit 1; }
step() { echo; echo "=== $*"; }
need() { for tool in "$@"; do command -v "$tool" >/dev/null || die "missing host tool: $tool"; done; }
quietly() { # LOG COMMAND...
    local log=$1; shift
    "$@" >"$log" 2>&1 || { tail -40 "$log"; die "failed: $1 (see $log)"; }
}

build_kernel() {
    step "kernel"
    need "${cross}gcc" make flex bison bc
    python3 "$root/tools/fetch.py" --extract "$work/src" linux
    local out=$work/kernel
    mkdir -p "$out"
    local make=(make -C "$work/src/linux" O="$out" ARCH=arm64 CROSS_COMPILE="$cross" -j"$jobs"
        KBUILD_BUILD_USER=ccnc KBUILD_BUILD_HOST=ccnc KBUILD_BUILD_TIMESTAMP=@0)
    cp "$here/kernel/ccnc_defconfig" "$work/src/linux/arch/arm64/configs/"
    quietly "$out/config.log" "${make[@]}" ccnc_defconfig
    quietly "$out/build.log" "${make[@]}" Image.gz
    cp "$out/arch/arm64/boot/Image.gz" "$assets/kernel.img"
    cat "$work/src/linux/COPYING" "$work/src/linux/LICENSES/preferred/GPL-2.0" \
        "$work/src/linux/LICENSES/exceptions/Linux-syscall-note" >"$licences/Linux.txt"
    ls -l "$assets/kernel.img"
}

build_busybox() {
    python3 "$root/tools/fetch.py" --extract "$work/src" busybox
    local out=$work/busybox
    [ "$out/busybox" -nt "$here/build-guest.sh" ] && return
    rm -rf "$out" && mkdir -p "$out"
    local make=(make -C "$work/src/busybox" O="$out" ARCH=arm64 CROSS_COMPILE="$cross" -j"$jobs")
    quietly "$out/config.log" "${make[@]}" defconfig
    local config=$out/.config
    set_option() { sed -i -e "/^CONFIG_$1=/d" -e "/^# CONFIG_$1 is not set/d" "$config"; echo "$2" >>"$config"; }
    enable() { for option in "$@"; do set_option "$option" "CONFIG_$option=y"; done; }
    disable() { for option in "$@"; do set_option "$option" "# CONFIG_$option is not set"; done; }
    # Most commands of the boot scripts then run without starting a new program,
    # which is the expensive part under software emulation.
    enable STATIC FEATURE_PREFER_APPLETS FEATURE_SH_STANDALONE
    # rootfs/bin/modprobe takes this place.
    disable MODPROBE INSMOD RMMOD LSMOD DEPMOD MODINFO MODPROBE_SMALL
    # These do not build for ARM64 or with current kernel headers.
    disable SHA1_HWACCEL SHA256_HWACCEL TC
    yes '' 2>/dev/null | "${make[@]}" oldconfig >>"$out/config.log" 2>&1 || true
    quietly "$out/build.log" "${make[@]}" busybox
}

build_initramfs() {
    step "initramfs"
    need "${cross}gcc" make
    build_busybox
    local tree=$work/initramfs
    rm -rf "$tree" && mkdir -p "$tree/bin"
    cp -a "$here/rootfs/." "$tree/"
    "${cross}strip" -o "$tree/bin/busybox" "$work/busybox/busybox"
    "${cross}gcc" -static -O2 -Wall -Wextra -Werror -s -o "$tree/bin/selftest" "$here/selftest/selftest.c" -lm
    python3 "$here/make-initramfs.py" "$tree" "$assets/initramfs.img"
    cp "$work/src/busybox/LICENSE" "$licences/BusyBox.txt"
    ls -l "$assets/initramfs.img"
}

build_payload() {
    step "payload"
    need clang ld.lld mkfs.erofs
    [ -e "$reference/qemu/compat/build.py" ] ||
        die "no reference project in $reference; run: git submodule update --init"
    # The reference tools write next to themselves. Keep the submodule clean by
    # working on a copy, and hand them verified downloads.
    local tree=$work/reference
    rm -rf "$tree" && mkdir -p "$tree"
    cp -a "$reference/qemu" "$tree/"
    rm -f "$licences"/Debian-*.txt
    python3 "$here/seed-debian-packages.py" "$tree/qemu" "$licences"
    quietly "$work/mesa.log" python3 "$tree/qemu/compat/prepare-mesa.py"
    quietly "$work/compat.log" python3 "$tree/qemu/compat/build.py"

    local payload=$work/payload
    rm -rf "$payload" && mkdir -p "$payload"
    cp -a "$tree/qemu/overrides/." "$payload/"
    cp "$tree/qemu/graphics-init.sh" "$payload/graphics-init.sh"
    git -C "$reference" rev-parse HEAD >"$payload/reference-commit" 2>/dev/null || true
    rm -f "$assets/payload.img"
    # The app attaches this file straight from its package, so it has to be small as it is.
    quietly "$work/erofs.log" mkfs.erofs -zlz4hc,12 -C65536 -T0 -U 63634e43-0000-4000-8000-000000000001 --all-root \
        "$assets/payload.img" "$payload"
    ls -l "$assets/payload.img"
}

[ $# -gt 0 ] || set -- kernel initramfs payload
for part in "$@"; do
    case $part in
        kernel|initramfs|payload) "build_$part" ;;
        *) die "unknown part: $part" ;;
    esac
done
