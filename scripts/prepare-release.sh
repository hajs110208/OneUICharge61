#!/usr/bin/env bash
# semantic-release(prepare 단계)에서 호출: 버전 반영 + 릴리스 APK 빌드
# 사용법: scripts/prepare-release.sh <version>
set -euo pipefail

VERSION="${1:?version required}"
cd "$(dirname "$0")/.."

# 1) gradle.properties 의 VERSION_NAME 갱신 (이후 git 플러그인이 커밋)
sed -i "s/^VERSION_NAME=.*/VERSION_NAME=${VERSION}/" gradle.properties

# 2) 릴리스 APK 빌드
gradle :app:assembleRelease --no-daemon --stacktrace -PversionName="${VERSION}"

# 3) 산출물 복사 (GitHub Release 에 첨부)
mkdir -p release
cp app/build/outputs/apk/release/*.apk "release/OneUICharge61-${VERSION}.apk"
ls -la release
