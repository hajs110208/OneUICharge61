# One UI 6.1 status bar (LSPosed 모듈)


# !!! One UI 9 / One UI 8.0 / One UI 7.0 ONLY !!!
## Other versions are untested. Battery icon breaks in One UI 8.5 (according to user's report)

SystemUI(`com.android.systemui`)와 설정(`com.android.settings`)에 아래 기능을 적용합니다. 각 기능은 서로 독립적으로 동작합니다.

## 1. 이전 충전 애니메이션
새 방식(NowBar/Indicator) 대신 `ChargingViStyle.Old` → `ChargerAnimationView`(Lottie `charging_l*.json`)을 표시합니다.
- 후킹: `ChargingAnimationController$BatteryInputs.<init>`, `AnimationSnapshot.<init>` 의 `ChargingViStyle` 인자를 `Old`로 교체
- One UI 8.0: 위 클래스가 없으므로 `PowerUiRune.CHARGING_VI_NOW_BAR` 를 `false` 로 변경

## 2. 상태표시줄 배터리 아이콘 (One UI 6.1 스타일)
가로형 아이콘 + 아이콘 안 퍼센트(8.5) → 세로형 아이콘(8x14dp) + 왼쪽 퍼센트 텍스트(6.1)
- `SamsungBatteryMeterDrawable.draw()` 를 6.1 `LegacySamsungBatteryMeterDrawable.draw()` 방식으로 대체
  (위 캡 + 아래 바닥 + 레벨 막대, 충전 번개 그라데이션, 4% 이하 경고 기호, 배터리 정보 없음 "X")
- `getIntrinsicWidth/Height`, `BatteryMeterView.scaleBatteryMeterViewsLegacy()` 로 6.1 크기 적용
- `BatteryMeterView.updateShowPercent/updatePercentText/onDarkChangedLegacy` 후킹으로 퍼센트 TextView 추가
- 그리기에서 예외가 나면 원래 `draw()` 로 폴백
- One UI 8.0 은 상태표시줄, 잠금화면, 알림창 배터리가 모두 이 `BatteryMeterView` 이므로 전부 바뀝니다.

적용 범위: **상단 상태표시줄**(`system_icons.xml`의 `BatteryMeterView`). 잠금화면 상태표시줄(Compose)과 AOD는 바꾸지 않습니다.
6.1의 블링크(배터리 과열 시 깜빡임)와 Defender 방패 아이콘 변형은 구현하지 않았습니다.

## 3. 상태 아이콘 (절전 모드 / VoLTE / 블루투스 / 알람)
- 절전 모드를 켜면 6.1처럼 별도의 절전 아이콘(`stat_sys_power_saver`)을 상태표시줄에 표시합니다.
- 알림창을 내리지 않은 상태와 잠금화면에서도 VoLTE 아이콘(`ims_volte`, `ims_volte2`)을 표시합니다.
  듀얼심 신호 아이콘이 하나로 합쳐진 경우에는 원래 동작대로 기본 통화 SIM의 VoLTE 아이콘만 표시됩니다.
- 블루투스 기기가 연결되면 알림창을 내리지 않은 상태와 잠금화면에서도 연결됨 아이콘을 표시합니다.
- 알람이 설정되어 있으면 알림창을 내리지 않은 상태와 잠금화면에서도 알람 아이콘을 표시합니다.
- 후킹: `StatusBarIconControllerImpl` 생성자, `hideBySimplification()`, `PhoneStatusBarPolicy` 생성자

## 4. 설정의 배터리 잔량 표시 스위치
- One UI 8.0 이후 숨겨진 **배터리 잔량 표시** 스위치를 상태표시줄 설정 화면에 다시 표시합니다.
- 후킹: 설정 앱의 `StatusBarBatteryPercentageController.getAvailabilityStatus()` (LSPosed 범위에 **설정** 필요)
- One UI 8.0 에는 이 스위치가 원래 있으므로 후킹하지 않아도 보이며, 6.1 배터리 아이콘도 이 스위치를 따릅니다.

## 5. One UI 6.1 시스템 사운드 (기본 꺼짐)
- 충전, 고속 충전, 배터리 부족, 잠금, 잠금 해제, 음량 조절, 화면 캡처, 무음 해제, 카메라 소리를 6.1 파일(`assets/sounds`)로 바꿉니다.
- 후킹: `SoundPool.load(String, int)`, `SoundPool.play()`, `MediaPlayer.setDataSource()`, `MediaPlayer.setVolume()` — LSPosed 범위에 있는 앱에서만 동작
- 6.1 소리는 원래 소리와 같은 크기로 재생합니다. 기기의 원래 파일과 6.1 파일의 크기를 재서 6.1 소리가 더 크면 그만큼 줄이고,
  재지 못하면 작게(25%) 재생합니다. 시스템 음량을 바꾸면 원래 소리처럼 함께 바뀝니다.
- One UI 8.0 은 화면 캡처에 다른 파일(`Shutter.ogg`)을 쓰므로 화면 캡처 소리는 바뀌지 않습니다.
- 무음 해제와 카메라 소리는 시스템 UI가 재생하지 않으므로 범위에 **시스템 프레임워크**, **카메라**가 필요합니다.
  카메라 앱이 네이티브 코드로 재생하는 소리는 바꿀 수 없습니다.

## 모듈 설정 화면
앱 서랍의 **One UI 6.1 status bar**(또는 LSPosed → 모듈 설정)에서 켜고 끌 수 있습니다. 한국어와 영어를 지원합니다.

| 항목 | 기본값 | 적용 시점 |
| --- | --- | --- |
| One UI 6.1 배터리 아이콘 | 켜짐 | 시스템 UI 재시작 |
| 절전 모드 / VoLTE / 블루투스 연결됨 / 알람 아이콘 | 켜짐 | 바로 |
| One UI 6.1 시스템 사운드 | 꺼짐 | 바로 |

## 사용
1. [Releases](https://github.com/hajs110208/OneUICharge61/releases)에서 최신 APK 설치
2. LSPosed → 모듈 활성화 → 범위: **시스템 UI**, **설정** (시스템 사운드를 모두 바꾸려면 **시스템 프레임워크**, **카메라**, **Samsung capture**도 추가)
3. 시스템 UI 재시작(또는 재부팅)

## 동작 확인
`logcat`에서 `[OldChargeAnim]` 검색:
- `hooked, charging style forced to Old` — 충전 애니메이션 후킹 성공
- `charging style forced to Old (One UI 8.0), now bar=false` — One UI 8.0 충전 애니메이션 변경 성공
- `battery icon hooked (6.1 style)` — 배터리 아이콘 후킹 성공 (One UI 8.0 에서는 `6.1 style, One UI 8.0`)
- `sounds hooked in <패키지>` — 시스템 사운드 후킹 성공
- `options saved: ...` — 설정 화면에서 바꾼 값이 SystemUI에 저장됨
- `legacy battery=..., legacy sounds=...` — SystemUI가 시작할 때 읽은 설정
- `sound <경로>: loaded 6.1 sound` / `played 6.1 sound` / `replaced` — 6.1 소리를 불러옴 / 재생함 (`option is off`는 설정 꺼짐, `failed`는 오류)
- `sound <경로>: loudness original ... dB, 6.1 ... dB, volume x...` — 원래 소리와 6.1 소리의 크기, 6.1 소리에 곱한 배율
- `settings hooked (battery percentage switch)` — 설정 앱 후킹 성공
- `status icons hooked (power save, VoLTE)` — 상태 아이콘 후킹 성공
- `bluetooth connected slot: ...` — 블루투스 연결됨 아이콘 슬롯 확인
- `alarm slot: ...` — 알람 아이콘 슬롯 확인
- 충전기를 꽂을 때 `PowerUI.ChargingAnimationUI` 로그의 `OverlayType`이 `Old`이면 이전 애니메이션 재생

## 빌드 / 릴리스 (CI)
- `main`에 푸시하면 `Release` 워크플로우가 [semantic-release](https://semantic-release.gitbook.io)로 커밋 메시지를 분석해
  버전을 계산하고, APK를 빌드한 뒤 `CHANGELOG.md`, 태그, GitHub Release(APK 첨부)를 만듭니다.
- PR / 다른 브랜치 푸시는 `Build` 워크플로우가 빌드만 검증하고 APK를 아티팩트로 올립니다.

### 커밋 메시지 규칙 (Conventional Commits)
| 접두어 | 버전 |
| --- | --- |
| `fix: ...` | patch (1.0.0 → 1.0.1) |
| `feat: ...` | minor (1.0.0 → 1.1.0) |
| `feat!: ...` 또는 본문에 `BREAKING CHANGE:` | major (1.0.0 → 2.0.0) |
| `docs:`, `chore:`, `ci:`, `refactor:` 등 | 릴리스 없음 |

### 서명 키 (선택)
시크릿이 없으면 매 빌드가 서로 다른 디버그 키로 서명되어, 이전 버전 위에 덮어쓰기 설치가 안 될 수 있습니다.
고정 키를 쓰려면 저장소 Settings → Secrets and variables → Actions 에 아래를 등록하세요.
`KEYSTORE_BASE64`(키스토어 파일을 base64로 인코딩), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`

## 상태표시줄 배터리 (6.1 스타일)

8.5 의 상태표시줄 배터리는 Compose(`SamsungBatteryKt.SamsungBattery`)로 그려지므로, 이 컴포저블을
건너뛰고 같은 자리에 `AndroidView` 로 6.1 스타일 뷰(왼쪽 퍼센트 + 세로형 아이콘)를 넣습니다.

- 퍼센트 표시는 6.1과 같은 `display_battery_percentage`(System) 설정을 따릅니다 (설정값이 없으면 표시).
- 설정에서 배터리 아이콘을 끄면(`show_battery_background` ≠ 1) 아이콘 없이 퍼센트만 표시합니다.
- Good Lock 등에서 배터리를 숨기면(`icon_blacklist`에 `battery_icon` 포함) 배터리 전체를 숨깁니다.
- 후킹이 3회 이상 실패하면 스스로 꺼져 원래 배터리가 표시됩니다.
- SystemUI 가 반복 종료되면 LSPosed 에서 모듈을 끄고 재부팅하세요.

배터리 아이콘의 반투명 프레임과 몸통이 겹치는 부분의 검은 줄은 겹침 영역을 제외하고 그려서 없앴습니다.
