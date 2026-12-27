# sound-alive 작업 지침

다른 앱(게임)의 소리를 받아 안드로이드 진동으로 바꾸는 앱이다. 설명과 배경은 `README.md`, 변환 방식은 `docs/변환.md`, 빌드·설치·실기기 확인 목록은 `docs/기기_확인.md`에 있다. 여기에는 그 문서에 없는 작업 규칙만 적는다.

## 구조

- Kotlin, Jetpack Compose, 모듈 하나(`:app`). minSdk 29(재생 캡처), compileSdk·targetSdk 36, JDK 17, Gradle 래퍼.
- `app/src/main/kotlin/app/soundalive/`
  - `core/`: 안드로이드에 기대지 않는 변환 로직(특징 추출 → 플래너 → 진동 명령). 단위 테스트 대상은 여기다.
  - `haptics/`: 실제 진동 출력, 시험 진동, 기기 보고.
  - `capture/`: MediaProjection 재생 캡처 서비스.
  - `ui/`, `control/`, `playback/`: 화면, 떠 있는 버튼·빠른 설정 타일, 시험 소리 재생.
- 테스트: `app/src/test/kotlin/app/soundalive/core/`(JVM 단위 테스트, 기기 불필요).

## 명령

`JAVA_HOME`이 JDK 17을 가리키고 Android SDK(platform 36)가 `local.properties`의 `sdk.dir` 또는 `ANDROID_HOME`에 있어야 한다.

```
./gradlew :app:testDebugUnitTest   # 단위 테스트
./gradlew :app:lintDebug           # 린트(기존 경고 수와 비교해 늘었는지만 본다)
./gradlew :app:assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

CI(`.github/workflows/android.yml`)가 PR마다 같은 세 단계를 돌리고 APK를 `sound-alive-debug-apk` 아티팩트로 올린다. 완료 기준은 로컬 세 명령과 PR의 CI가 모두 통과하는 것이다.

APK를 넘길 때는 build-tools의 `aapt2 dump badging`으로 versionCode·versionName을, `apksigner verify --print-certs`로 인증서 SHA-256을 확인해 적는다. 디버그 서명 키는 CI 실행마다 새로 만들어지므로 빌드가 다르면 서명이 다르다. 이전 판과 인증서가 다르면 "이전 판을 지우고 설치(설정 초기화)"라고 안내한다.

## 변환 코드를 바꿀 때

- 진동 세기는 모터의 정상 최대(255)에 사용자 상한을 곱한 값을 넘지 않는다. 무음에서는 바로 멈춘다. 새 방식도 이 둘을 테스트로 확인한다.
- 변환 로직을 바꾸면 `core/` 단위 테스트를 더하거나 고친다. 수치로 비교할 수 있게(같은 크기·다른 음높이, 같은 음높이·다른 크기처럼) 쓴다.
- 기기 모델 이름으로 분기하지 않는다. 기기가 알려 주는 기능(세기 제어 지원 여부 등)으로 나눈다. 세기 제어가 없는 기기의 분기도 같이 다룬다.
- 시험 소리는 앱 안에서 합성한다. 저작권이 있는 게임 소리 파일을 넣지 않는다.
- 캡처한 오디오는 메모리에서 분석만 하고 저장·전송하지 않는다. 진단 기록에도 원본 오디오를 넣지 않는다.
- 동작이나 수치가 바뀌면 `docs/`의 해당 문서와 `app/build.gradle.kts`의 versionCode·versionName을 함께 올린다.
- 실기기에서 확인하지 않은 것은 보고·문서에 "실기기 미검증"이라고 적는다. 에뮬레이터와 단위 테스트 결과를 실기기 결과처럼 쓰지 않는다.

## 공개 저장소 규칙

- 공개 저장소다. 코드·문서·커밋 메시지에 실명, 회사 이름·메일, 비밀값, 개인 기기 경로를 쓰지 않는다.
- 커밋 작성자는 저장소 주인의 GitHub noreply 주소로 한다: `git -c user.name=tristan-kkim -c user.email=70683071+tristan-kkim@users.noreply.github.com commit ...`
- 라이선스는 아직 정하지 않았다. LICENSE 파일을 만들지 않는다.
- 참고한 os6/nospeaker(MIT)의 코드·문서를 옮겨 오지 않는다. 방법만 참고한다.

## 승인이 필요한 일

- PR 병합, GitHub 릴리스·태그, 공개 배포는 저장소 주인이 그 건에 대해 승인했을 때만 한다. "PR 올려" 같은 지시는 병합 승인이 아니다.
- 고정 서명 키 도입처럼 저장소 비밀값(secret)이 필요한 일은 제안만 하고 직접 만들지 않는다.

## 서브에이전트

`.claude/agents/`에 두 개가 있다. 모델은 고정하지 않는다(부른 세션의 모델을 따른다).

- `android-verifier`: 테스트·린트·빌드와 APK 버전·서명 확인을 돌려 결과만 요약한다. 긴 Gradle 출력을 본 세션에 들이지 않으려 할 때 쓴다. 파일을 고치지 않는다.
- `haptics-reviewer`: 변환·진동 출력 변경을 위 규칙(상한, 무음 정지, 세기 제어 없는 분기, 테스트, 오디오 비저장)에 비춰 읽기만으로 검토한다. 구현한 세션의 판단에 기대지 않은 검토가 필요할 때 쓴다.

명령 몇 개로 끝나는 확인은 위임하지 않고 직접 한다. 구현, 커밋, push, PR 작성은 본 세션이 한다.
