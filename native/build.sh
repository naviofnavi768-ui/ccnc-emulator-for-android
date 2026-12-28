#!/usr/bin/env bash
# Cross-compile the app's native parts with the NDK: QEMU and the launcher.
#
#   ANDROID_NDK_HOME=/path/to/ndk native/build.sh [ABI...]
#
# ABI is arm64-v8a (phones and tablets, the default) or x86_64 (the Android
# emulator and Chromebooks, useful for testing). Results are placed where Gradle picks
# them up:
#
#   app/src/main/jniLibs/ABI/libqemu-system-aarch64.so
#   app/src/main/jniLibs/ABI/libqemu-img.so
#   app/src/main/jniLibs/ABI/libccnc-launcher.so
#   app/src/main/assets/qemu/keymaps/...
#
# The first two are executables. The lib*.so names make the package installer unpack them
# into the only directory from which Android allows an app to run its own programs.
#
#   native/build.sh host
#
# builds the same QEMU for this computer instead, to run the integration tests of core/:
#   .work/native/host/qemu/qemu-system-aarch64
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
export CCNC_WORK_DIR=${CCNC_WORK_DIR:-$root/.work}
work=$CCNC_WORK_DIR/native
# Android 11. Older releases lack statx() and memfd_create() in bionic, and their
# seccomp filter may kill an app process that makes those system calls directly.
api=30
jobs=${JOBS:-$(nproc)}

die() { echo "native/build.sh: $*" >&2; exit 1; }
step() { echo; echo "=== [$abi] $*"; }

[ "$(uname -s)" = Linux ] || die "run this on a Linux host"
for tool in python3 pkg-config make cc flex bison; do
    command -v "$tool" >/dev/null || die "missing host tool: $tool"
done

# meson and ninja at known versions, independent of the distribution.
venv=$CCNC_WORK_DIR/venv
if [ ! -x "$venv/bin/meson" ]; then
    python3 -m venv "$venv"
    "$venv/bin/pip" install -q meson==1.8.5 ninja==1.13.0 tomli==2.2.1
fi
export PATH=$venv/bin:$PATH

prepare_sources() {
    abi=all
    step "sources"
    python3 "$root/tools/fetch.py" --extract "$work/src" libffi pcre2 glib pixman proxy-libintl qemu
    # glib looks for gettext's libintl; bionic has none, so use the tiny proxy.
    rm -rf "$work/src/glib/subprojects/proxy-libintl"
    cp -a "$work/src/proxy-libintl" "$work/src/glib/subprojects/proxy-libintl"

    local qemu=$work/src/qemu fingerprint
    fingerprint=$(cat "$here"/patches/*.patch "$here/ccnc-devices.mak" | sha256sum | cut -d' ' -f1)
    if [ "$(cat "$qemu/.ccnc-patched" 2>/dev/null)" != "$fingerprint" ]; then
        git -C "$qemu" checkout -q -f HEAD
        git -C "$qemu" clean -q -fd
        for patch in "$here"/patches/*.patch; do
            echo "applying ${patch##*/}"
            git -C "$qemu" apply "$patch"
        done
        cp "$here/ccnc-devices.mak" "$qemu/configs/devices/aarch64-softmmu/ccnc.mak"
        echo "$fingerprint" >"$qemu/.ccnc-patched"
    fi
}

setup_abi() {
    abi=$1
    case $abi in
        arm64-v8a) triple=aarch64-linux-android cpu=aarch64 ;;
        x86_64) triple=x86_64-linux-android cpu=x86_64 ;;
        *) die "unsupported ABI: $abi" ;;
    esac
    local ndk=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}} toolchain
    [ -n "$ndk" ] || die "set ANDROID_NDK_HOME"
    toolchain=$ndk/toolchains/llvm/prebuilt/linux-x86_64
    [ -x "$toolchain/bin/clang" ] || die "no NDK toolchain in $ndk"
    out=$work/$abi
    prefix=$out/prefix
    local built_for
    built_for="api=$api ndk=$(sed -n 's/^Pkg.Revision *= *//p' "$ndk/source.properties")"
    if [ "$(cat "$out/.built-for" 2>/dev/null)" != "$built_for" ]; then
        rm -rf "$out"
        mkdir -p "$out"
        echo "$built_for" >"$out/.built-for"
    fi
    mkdir -p "$prefix/lib/pkgconfig"
    export CC=$toolchain/bin/$triple$api-clang CXX=$toolchain/bin/$triple$api-clang++
    export AR=$toolchain/bin/llvm-ar RANLIB=$toolchain/bin/llvm-ranlib NM=$toolchain/bin/llvm-nm
    export STRIP=$toolchain/bin/llvm-strip OBJCOPY=$toolchain/bin/llvm-objcopy LD=$toolchain/bin/ld.lld
    export PKG_CONFIG_LIBDIR=$prefix/lib/pkgconfig PKG_CONFIG_PATH=
    # Devices with 16 KiB pages refuse to load segments aligned to 4 KiB.
    page_flags="-Wl,-z,max-page-size=16384"
    cat >"$out/cross.ini" <<INI
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
nm = '$NM'
pkg-config = 'pkg-config'

[built-in options]
c_args = ['-fPIC']
c_link_args = ['-Wl,-z,max-page-size=16384']

[properties]
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = '$cpu'
cpu = '$cpu'
endian = 'little'
INI
    # The NDK provides zlib without a pkg-config file.
    cat >"$prefix/lib/pkgconfig/zlib.pc" <<PC
Name: zlib
Description: zlib from the Android NDK
Version: 1.2.13
Libs: -lz
Cflags:
PC
}

build_autotools() { # name configure-args...
    local name=$1; shift
    [ -e "$out/$name.done" ] && return
    step "$name"
    rm -rf "${out:?}/$name" && mkdir -p "$out/$name"
    (cd "$out/$name" &&
        CFLAGS="-O2 -fPIC" LDFLAGS="$page_flags" "$work/src/$name/configure" --host="$triple" \
            --prefix="$prefix" --enable-static --disable-shared "$@" >configure.log 2>&1 &&
        make -j"$jobs" >make.log 2>&1 && make install >install.log 2>&1) ||
        { tail -40 "$out/$name"/*.log; die "$name failed"; }
    touch "$out/$name.done"
}

build_meson() { # name meson-args...
    local name=$1; shift
    [ -e "$out/$name.done" ] && return
    step "$name"
    rm -rf "${out:?}/$name"
    # Compiler variables would be taken for the build machine; use the cross file.
    (unset CC CXX AR RANLIB NM STRIP OBJCOPY LD
        meson setup "$out/$name" "$work/src/$name" --cross-file "$out/cross.ini" --prefix "$prefix" \
            --libdir lib --buildtype release --default-library static --wrap-mode nodownload "$@" &&
        ninja -C "$out/$name" -j"$jobs" install) >"$out/$name.log" 2>&1 ||
        { tail -40 "$out/$name.log"; die "$name failed"; }
    touch "$out/$name.done"
}

build_qemu() { # configure-args...
    step "qemu"
    mkdir -p "$out/qemu"
    (
        cd "$out/qemu"
        if [ ! -e build.ninja ]; then
            "$work/src/qemu/configure" "$@" \
                --with-pkgversion=ccnc-android --target-list=aarch64-softmmu \
                --without-default-features --without-default-devices --with-devices-aarch64=ccnc \
                --enable-tcg --enable-pixman --enable-vnc --enable-fdt=internal \
                --enable-tools --disable-guest-agent --disable-docs --disable-rust --disable-debug-info \
                --audio-drv-list= --disable-werror
        fi
        ninja -j"$jobs" qemu-system-aarch64 qemu-img
    ) >"$out/qemu.log" 2>&1 || { grep -n -E 'error:|ERROR|FAILED' "$out/qemu.log" | head -30; tail -15 "$out/qemu.log"; die "qemu failed"; }
}

install_abi() {
    step "install"
    local jni=$root/app/src/main/jniLibs/$abi
    mkdir -p "$jni"
    "$CC" -shared -fPIC -O2 -s -std=c11 -Wall -Wextra -Werror $page_flags -Wl,--no-undefined \
        -o "$jni/libccnc-launcher.so" "$here/launcher/launcher.c"
    "$STRIP" -o "$jni/libqemu-system-aarch64.so" "$out/qemu/qemu-system-aarch64"
    "$STRIP" -o "$jni/libqemu-img.so" "$out/qemu/qemu-img"
    ls -l "$jni"
}

build_target() { # ABI or "host"
    if [ "$1" = host ]; then
        # Uses the distribution's glib and pixman (libglib2.0-dev, libpixman-1-dev).
        abi=host out=$work/host
        build_qemu
        ls -l "$out/qemu/qemu-system-aarch64" "$out/qemu/qemu-img"
        return
    fi
    setup_abi "$1"
    build_autotools libffi --disable-docs --disable-multi-os-directory
    build_autotools pcre2 --disable-pcre2grep-libz --disable-pcre2grep-libbz2 --disable-jit
    build_meson glib -Dtests=false -Dselinux=disabled -Dxattr=false -Dlibmount=disabled \
        -Dman-pages=disabled -Ddocumentation=false -Dintrospection=disabled -Dnls=disabled \
        -Dsysprof=disabled -Dglib_debug=disabled
    build_meson pixman -Dtests=disabled -Ddemos=disabled -Dgtk=disabled -Dlibpng=disabled -Dopenmp=disabled
    accel=--disable-kvm
    [ "$cpu" = aarch64 ] && accel=--enable-kvm
    build_qemu --cross-prefix= --cc="$CC" --cxx="$CXX" --host-cc=cc \
        --extra-cflags="-O2" --extra-ldflags="$page_flags" $accel
    install_abi
}

prepare_sources
[ $# -gt 0 ] || set -- arm64-v8a
for requested in "$@"; do
    # In a subshell, because the compiler variables of one target must not reach the next.
    (build_target "$requested")
done

# QEMU's VNC server resolves key symbols through this file at start-up.
assets=$root/app/src/main/assets
mkdir -p "$assets/qemu/keymaps" "$assets/licences"
cp "$work/src/qemu/pc-bios/keymaps/en-us" "$assets/qemu/keymaps/"

# The app shows these texts in its help.
licence() { # NAME FILE...
    local name=$1; shift
    (cd "$work/src" && cat "$@") >"$assets/licences/$name.txt"
}
licence QEMU qemu/LICENSE qemu/COPYING qemu/COPYING.LIB
licence GLib glib/LICENSES/LGPL-2.1-or-later.txt
licence proxy-libintl proxy-libintl/COPYING
licence libffi libffi/LICENSE
licence PCRE2 pcre2/LICENCE.md
licence Pixman pixman/COPYING
