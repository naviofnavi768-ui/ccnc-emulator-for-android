# ccNC 에뮬레이터 for Android

현대·기아 ccNC 인포테인먼트의 **순정 펌웨어 프로그램을 Android 기기 안의 가상 머신에서 실행**하는 앱입니다.
macOS용 [Hyundai_Kia_ccNC_Emulator](https://github.com/kjwamlex/Hyundai_Kia_ccNC_Emulator)를 Android로 옮긴 것으로,
QEMU와 전용 커널을 앱에 넣고 화면·터치·소리·콘솔을 Android 방식으로 다시 만들었습니다.

*An Android app that runs the original ARM64 programs of your own Hyundai/Kia ccNC firmware in a bundled QEMU.
Firmware is not included. The app itself is available in Korean and English.*

> [!IMPORTANT]
> **펌웨어는 들어 있지 않습니다.** 이 저장소와 앱은 펌웨어를 배포하거나 내려받거나 복호화하지 않습니다.
> 직접 준비한 펌웨어가 없으면 자가 진단만 실행할 수 있습니다.

| 설정 | 실행 (모의 펌웨어) |
| --- | --- |
| <img src="docs/images/setup.png" width="260" alt="펌웨어와 브랜드를 고르는 설정 화면"> | <img src="docs/images/machine.png" width="620" alt="모의 펌웨어를 실행 중인 화면"> |

오른쪽 그림의 화면은 시험용으로 만든 **모의 펌웨어**이며 실제 ccNC 화면이 아닙니다.

## 지금 확인된 것과 확인되지 않은 것

개발 환경에 실제 펌웨어와 실제 휴대전화가 없었습니다. 그래서 다음처럼 나누어 확인했습니다.

| 항목 | 상태 |
| --- | --- |
| 참고 프로젝트의 시작 스크립트 전체(서비스, 홈 화면, 앱 11개, F1·F2 전환, 상태 저장) | ✅ 모의 펌웨어로 PC에서 확인 |
| 앱에서 자가 진단(화면, 터치, 키, 소리, 전원 끄기) | ✅ Android 11과 16 에뮬레이터(x86_64)에서 확인 |
| 앱에서 모의 펌웨어 점검과 대시보드(홈 화면, 터치, 미디어 전환, 일시 정지와 재개) | ✅ Android 11과 16 에뮬레이터(x86_64)에서 확인 |
| Android 파일 선택기로 고른 이미지 | ✅ Android 11과 16 에뮬레이터(x86_64)에서 확인 |
| ARM64용 실행 파일로 자가 진단과 펌웨어 점검 | ✅ PC에서 Android 16의 시스템 라이브러리로 확인(실제 기기 아님) |
| USB 메모리 이미지(FAT32, exFAT, ext4) | ✅ PC에서 확인 |
| **실제 ccNC 펌웨어로 대시보드 표시** | ❌ 확인하지 못함 |
| **실제 ARM64 휴대전화에서 실행, 부팅 시간과 화면 속도** | ❌ 확인하지 못함 |
| KVM 가속 | ❌ 확인하지 못함 |

모의 펌웨어는 폴더 구조, D-Bus 이름, 시작 순서만 실제와 같게 만든 Ubuntu 패키지 묶음입니다([tests/mock-firmware](tests/mock-firmware)).
순정 프로그램이 실제로 동작한다는 증거는 아닙니다.

## 필요한 것

- Android 11 이상, 64비트 ARM 기기
- 메모리 8 GB 이상을 권합니다(추정: 참고 프로젝트의 가상 머신이 4 GB를 쓰므로 그 두 배).
- 암호화되지 않은 ext4 루트 파일 시스템 이미지. 참고 프로젝트에서는 `1_gos1-fs_7_ext4.img`이고 약 11.5 GiB입니다.
  참고 프로젝트가 시험한 버전은 `001.002.260813`(국내용)이며, 다른 버전은 동작하지 않을 수 있습니다.

참고 프로젝트가 함께 요구하는 커널·디바이스 트리·램디스크 파일은 필요하지 않습니다. 앱에 든 커널로 부팅합니다.

펌웨어 이미지는 직접 준비해야 합니다. 이 저장소와 참고 프로젝트는 구하는 방법이나 복호화 방법을 제공하지 않습니다.
암호화된 이미지, 압축 파일, 부트 이미지처럼 쓸 수 없는 파일을 고르면 앱이 이유를 알려 줍니다.

## 사용 방법

1. 펌웨어 이미지를 기기 저장 공간, SD 카드 또는 USB 저장 장치에 복사합니다.
   SD 카드와 USB는 exFAT로 포맷해야 합니다. FAT32에는 4 GB가 넘는 파일을 넣을 수 없습니다.
2. 처음이라면 **진단 → 자가 진단**으로 화면, 터치, 소리가 되는지 봅니다.
3. **이미지 선택**으로 펌웨어를 고르고 **점검**을 누릅니다. 선택 화면은 다운로드 폴더에서 열립니다.
   이미지는 읽기 전용으로 열며 복사하지 않습니다.
4. 브랜드를 고르고 **대시보드 시작**을 누릅니다. 홈 화면이 먼저 나오고, 나머지 앱을 모두 불러오면 아래 버튼이 켜집니다.
   그때까지는 가상 머신의 시계가 느리게 가므로 홈 화면도 느립니다.

| 버튼 | 키 | 동작 |
| --- | --- | --- |
| 홈 | F1 | 홈 화면으로 돌아가기 |
| 미디어 | F2 | 미디어 |
| 전화 | F3 | 전화 |
| 오디오 | F4 | 오디오(자연의 소리) |
| 설정 | F5 | 설정 |
| 웰컴 | F6 | 웰컴 애니메이션(소리 없음), 끝나면 홈으로 |
| 굿바이 | F7 | 굿바이 애니메이션(소리 없음), 끝나면 홈으로. 전원은 꺼지지 않습니다. |
| 시험음 | F8 | 1초 동안 440 Hz 시험음 |
| 엔지니어링 | F9 | 엔지니어링 모드의 비밀번호 화면. 올바른 비밀번호가 있어야 들어갑니다. |

버튼은 터치로, 키는 연결한 키보드로 누릅니다.

화면을 벗어나면 가상 머신이 멈추고(부팅 중에는 계속됩니다), 알림에서 다시 시작하거나 끌 수 있습니다.
콘솔에서 `ccnc`를 입력하면 펌웨어 안의 셸이 열립니다.

### 잘 안 될 때

| 증상 | 해 볼 것 |
| --- | --- |
| `… did not become ready` 오류 | **부팅 중 시계 속도**를 1/16 또는 1/32로 낮춥니다. |
| 가상 머신이 갑자기 끝남 | 메모리를 줄이고 다른 앱을 닫습니다. |
| 화면이 계속 검음 | **진단 → 화면 합성기만**을 실행해 그래픽만 따로 확인합니다. |
| 상태가 꼬였음 | **저장된 변경 사항 → 초기화**. 펌웨어 이미지는 바뀌지 않습니다. |

콘솔의 **기록 복사** 버튼으로 전체 출력을 복사할 수 있습니다.

### 속도

일반 휴대전화에서는 앱이 KVM을 쓸 수 없어 모든 명령을 소프트웨어로 번역합니다(QEMU TCG).
Apple Silicon Mac에서 가속으로 25~40초 걸리는 부팅이 **몇 분 이상** 걸리고 애니메이션도 느릴 것으로 **추정**합니다.
실제 기기에서 잰 값은 아직 없습니다.

참고 프로젝트의 시작 스크립트에는 고정된 제한 시간이 있어, 느린 기기에서는 정상 동작 중에도 시간 초과가 납니다.
그래서 QEMU를 고쳐 **부팅하는 동안만 가상 머신의 시계를 느리게**(기본 1/8) 돌리고, 부팅이 끝나면 원래 속도로 되돌립니다.

루팅 등으로 앱이 `/dev/kvm`에 접근할 수 있는 ARM64 기기에서는 자동으로 KVM을 씁니다.

### 할 수 없는 것

참고 프로젝트와 마찬가지로 순정 헤드유닛 하드웨어를 재현하지 않습니다. 차량 통신(CAN), 라디오, 블루투스 전화,
내비게이션 지도와 위치, 카메라, 음성 인식, 영상 재생은 동작하지 않습니다. 차량에 설치하거나 차량을 조작하는 도구가 아닙니다.

## 빌드

Linux(x86_64)가 필요합니다. 아래는 Ubuntu 24.04 기준이고, 처음에는 QEMU와 커널을 빌드하느라 30분 이상 걸릴 수 있습니다.

```sh
git clone --recurse-submodules https://github.com/naviofnavi768-ui/ccnc-emulator-for-android.git
cd ccnc-emulator-for-android

sudo apt-get install gcc-aarch64-linux-gnu libc6-dev-arm64-cross flex bison bc libssl-dev libelf-dev clang lld \
    erofs-utils pkg-config python3-venv openjdk-21-jdk-headless
export ANDROID_HOME=~/Android/Sdk            # 플랫폼 36, NDK 28.2.13676358
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358

native/build.sh arm64-v8a                    # QEMU와 실행기
guest/build-guest.sh                         # 커널, initramfs, 호환 계층
./gradlew -Pccnc.abis=arm64-v8a :app:assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

모든 외부 소스는 [sources.lock.json](sources.lock.json)에 버전과 해시로 고정되어 있습니다.
서명 키를 정하지 않으면 디버그 키로 서명합니다. 직접 만든 키를 쓰려면 `CCNC_KEYSTORE`, `CCNC_KEYSTORE_PASSWORD`,
`CCNC_KEY_ALIAS`, `CCNC_KEY_PASSWORD` 환경 변수를 지정하세요.

GitHub Actions로도 빌드할 수 있습니다(Actions → Build → Run workflow). **공개 저장소**에서는 아래 라이선스 문제 때문에
호환 계층을 뺀 APK(자가 진단만 가능)를 올리고, **비공개 저장소**에서는 전체 APK를 올립니다.

## 구조

```text
┌─ Android 앱 (app/, core/) ───────────────────────────────────────────┐
│  SurfaceView ◄── RFB(화면·터치·키·소리) ──┐                             │
│  콘솔 화면  ◄── 시리얼 콘솔(stdio) ───────┤  libqemu-system-aarch64.so │
│  VmService  ◄── QMP, 제어 채널 ──────────┘  (별도 프로세스)             │
└──────────────────────────────────────────────┬──────────────────────┘
        ccnc-firmware  사용자의 이미지, 읽기 전용 │
        ccnc-state     변경 사항(qcow2)          │ virtio-blk
        ccnc-payload   호환 계층(EROFS, APK 안)  │
┌─ 게스트 (guest/) ─────────────────────────────▼──────────────────────┐
│  Linux 6.12 → /init → 참고 프로젝트의 graphics-init.sh, start-gui.sh   │
│  → 순정 서비스 → Weston(1920×720) → 순정 HMI 앱                         │
└─────────────────────────────────────────────────────────────────────┘
```

| 경로 | 내용 |
| --- | --- |
| [app/](app) | Android 앱(Kotlin, Compose): 설정, 가상 머신 화면, 콘솔, 포그라운드 서비스 |
| [core/](core) | Android에 의존하지 않는 부분: 이미지 검사, QEMU 명령줄, RFB·QMP 클라이언트, 세션 |
| [native/](native) | QEMU의 Android용 빌드와 패치, 문서 디스크립터를 넘겨 주는 실행기 |
| [guest/](guest) | 커널 설정, `/init`, 자가 진단, 호환 계층 패키징 |
| [tests/](tests) | 모의 펌웨어, 기기 시험 |
| third_party/ccnc-emulator | 참고 프로젝트(서브모듈, 수정하지 않음) |

앱에는 인터넷 권한이 없습니다.

## 시험

```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug     # 단위 시험과 화면 시험

# 실제 게스트를 이 컴퓨터에서 부팅
native/build.sh host                         # libglib2.0-dev libpixman-1-dev 필요
tests/mock-firmware/build.py .work/mock.img
CCNC_TEST_QEMU=$PWD/.work/native/host/qemu/qemu-system-aarch64 \
CCNC_TEST_FIRMWARE=$PWD/.work/mock.img ./gradlew :core:test --tests '*GuestIntegrationTest'

# 연결된 기기나 에뮬레이터에서 앱을 직접 조작
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
tests/device/run.sh .work/mock.img
```

## 라이선스와 상표

- 포함된 오픈 소스의 목록과 소스 위치는 [NOTICE.md](NOTICE.md)에 있습니다. QEMU, Linux, BusyBox는 GPL-2.0입니다.
- **참고 프로젝트에는 라이선스가 없습니다.** 그래서 코드를 복사하지 않고 서브모듈로만 가리키며, 빌드할 때 `payload.img`에 들어갑니다.
  이 파일이 든 APK를 다른 사람에게 배포하려면 먼저 원작자의 허락을 받으세요.
- 현대, 기아, ccNC는 각 권리자의 상표입니다. 이 프로젝트는 현대자동차그룹과 관련이 없습니다.
