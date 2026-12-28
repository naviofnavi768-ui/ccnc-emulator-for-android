# 포함된 소프트웨어 / Third-party software

APK에는 아래 프로그램이 컴파일된 형태로 들어 있습니다. 라이선스 전문은 앱의 **도움말 → 오픈 소스**와
APK의 `assets/licences/`에 있습니다. 정확한 버전, 내려받는 곳, 해시는 [sources.lock.json](sources.lock.json)에 있고,
수정한 내용과 빌드 방법은 모두 이 저장소에 있습니다.

*The APK contains the following in compiled form. The licence texts are in the app's help and in `assets/licences/` of the
package. `sources.lock.json` pins the exact sources; all modifications and build scripts are in this repository.*

## 앱의 네이티브 부분 (`native/build.sh`)

| 이름 | 버전 | 라이선스 | 수정 |
| --- | --- | --- | --- |
| [QEMU](https://www.qemu.org/) | 11.1.4 | GPL-2.0-only(전체), 파일별로 다름 | [native/patches](native/patches), [native/ccnc-devices.mak](native/ccnc-devices.mak) |
| [GLib](https://gitlab.gnome.org/GNOME/glib) | 2.86.0 | LGPL-2.1-or-later | 없음 |
| [proxy-libintl](https://github.com/frida/proxy-libintl) | 0.5 | LGPL-2.0-or-later | 없음 |
| [libffi](https://github.com/libffi/libffi) | 3.4.7 | MIT | 없음 |
| [PCRE2](https://github.com/PCRE2Project/pcre2) | 10.45 | BSD-3-Clause | 없음 |
| [Pixman](https://www.pixman.org/) | 0.44.0 | MIT | 없음 |

QEMU 패치는 QEMU와 같은 조건(GPL-2.0-or-later)으로 제공합니다.

## 게스트 (`guest/build-guest.sh`)

| 이름 | 버전 | 라이선스 | 수정 |
| --- | --- | --- | --- |
| [Linux](https://www.kernel.org/) | 6.12.123 | GPL-2.0-only WITH Linux-syscall-note | 없음. 설정: [guest/kernel/ccnc_defconfig](guest/kernel/ccnc_defconfig) |
| [BusyBox](https://busybox.net/) | 1.37.0 | GPL-2.0-only | 없음. 설정: [guest/build-guest.sh](guest/build-guest.sh) |
| [glibc](https://www.gnu.org/software/libc/) | 빌드한 배포판의 버전 | LGPL-2.1-or-later | 없음. BusyBox와 자가 진단에 정적으로 연결 |

## 호환 계층 (`payload.img`)

- [Hyundai_Kia_ccNC_Emulator](https://github.com/kjwamlex/Hyundai_Kia_ccNC_Emulator)의 스크립트와 호환 라이브러리.
  커밋은 서브모듈 `third_party/ccnc-emulator`가 가리키는 것입니다. **이 프로젝트에는 라이선스가 없습니다.**
  허락 없이 이 부분이 든 APK를 배포하지 마세요.
- 화면을 그리는 소프트웨어 OpenGL. Debian 11(arm64)의 패키지를 수정 없이 사용합니다: Mesa, LLVM, libglvnd, libdrm, libX11,
  libxcb, Wayland, Vulkan 로더와 그 의존 라이브러리. 정확한 목록과 해시는 서브모듈의 `qemu/compat/mesa-sources.json`에,
  각 패키지의 저작권 파일은 `assets/licences/Debian-*.txt`에 있습니다. 소스 코드는
  [snapshot.debian.org](https://snapshot.debian.org/)에서 같은 버전으로 받을 수 있습니다.

## 앱의 Kotlin 부분

Kotlin 표준 라이브러리, kotlinx.coroutines, AndroidX, Jetpack Compose — Apache-2.0.

## 시험에만 쓰이는 것

[tests/mock-firmware](tests/mock-firmware)는 Ubuntu 20.04 패키지를 내려받아 시험용 이미지를 만듭니다. 결과물은 배포하지 않습니다.
