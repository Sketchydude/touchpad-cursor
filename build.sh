#!/usr/bin/env bash
set -euo pipefail

# Reproducible build script for Touchpad Cursor (no Gradle, zero third-party deps)
# Single source of truth for version: version.properties (MAJOR.MINOR.PATCH + VERSION_CODE).
# AndroidManifest.xml intentionally omits android:versionCode / android:versionName so
# aapt2 link injects them via --version-code / --version-name without mutating tracked files.
# Usage:
#   ./build.sh                 # Build current version from version.properties
#   ./build.sh --bump-patch    # Increment PATCH and VERSION_CODE, then build
#   ./build.sh --bump-minor    # Increment MINOR, reset PATCH, increment VERSION_CODE, then build
#   ./build.sh --bump-major    # Increment MAJOR, reset MINOR/PATCH, increment VERSION_CODE, then build
#
# Pipeline: aapt2 compile -> aapt2 link -> javac --release 11 -Xlint:all -Werror ->
#           d8 --min-api 26 -> inject classes.dex -> zipalign -f 4 -> apksigner sign

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERSION_FILE="${ROOT_DIR}/version.properties"
MANIFEST_FILE="${ROOT_DIR}/AndroidManifest.xml"

if [[ ! -f "${VERSION_FILE}" ]]; then
    echo "ERRO: version.properties não encontrado em ${VERSION_FILE}" >&2
    exit 1
fi

# Load version properties
# shellcheck disable=SC1090
source "${VERSION_FILE}"

BUMP_MODE="${1:-none}"
case "${BUMP_MODE}" in
    none)
        ;;
    --bump-patch)
        VERSION_PATCH=$((VERSION_PATCH + 1))
        VERSION_CODE=$((VERSION_CODE + 1))
        ;;
    --bump-minor)
        VERSION_MINOR=$((VERSION_MINOR + 1))
        VERSION_PATCH=0
        VERSION_CODE=$((VERSION_CODE + 1))
        ;;
    --bump-major)
        VERSION_MAJOR=$((VERSION_MAJOR + 1))
        VERSION_MINOR=0
        VERSION_PATCH=0
        VERSION_CODE=$((VERSION_CODE + 1))
        ;;
    *)
        echo "Uso: $0 [--bump-patch|--bump-minor|--bump-major]" >&2
        exit 1
        ;;
esac

VERSION_NAME="${VERSION_MAJOR}.${VERSION_MINOR}.${VERSION_PATCH}"

# Persist updated version.properties if bumped
if [[ "${BUMP_MODE}" != "none" ]]; then
    cat > "${VERSION_FILE}" <<EOF
APP_ID=${APP_ID}
APP_SLUG=${APP_SLUG}
VERSION_MAJOR=${VERSION_MAJOR}
VERSION_MINOR=${VERSION_MINOR}
VERSION_PATCH=${VERSION_PATCH}
VERSION_CODE=${VERSION_CODE}
EOF
fi

# Version code & name are injected at link time by `aapt2 link --version-code/--version-name`
# from version.properties (single source of truth; tracked AndroidManifest.xml is never rewritten).

if [[ -n "${ANDROID_HOME:-}" ]]; then
    ANDROID_SDK="${ANDROID_HOME}"
elif [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then
    ANDROID_SDK="${ANDROID_SDK_ROOT}"
elif [[ -d "${HOME}/Android/Sdk" ]]; then
    ANDROID_SDK="${HOME}/Android/Sdk"
elif [[ -d "${HOME}/Library/Android/sdk" ]]; then
    ANDROID_SDK="${HOME}/Library/Android/sdk"
else
    ANDROID_SDK="/opt/android-sdk"
fi
if [[ -z "${BUILD_TOOLS_DIR:-}" ]]; then
    BUILD_TOOLS="$(ls -d "${ANDROID_SDK}/build-tools/"* 2>/dev/null | sort -V | tail -n 1)"
else
    BUILD_TOOLS="${BUILD_TOOLS_DIR}"
fi
ANDROID_JAR="${ANDROID_JAR:-${ANDROID_SDK}/platforms/android-34/android.jar}"

AAPT2="${BUILD_TOOLS}/aapt2"
if [[ -x "${ANDROID_SDK}/cmdline-tools/latest/bin/d8" ]]; then
    D8="${ANDROID_SDK}/cmdline-tools/latest/bin/d8"
else
    D8="${BUILD_TOOLS}/d8"
fi
ZIPALIGN="${BUILD_TOOLS}/zipalign"
APKSIGNER="${BUILD_TOOLS}/apksigner"

BUILD_DIR="${ROOT_DIR}/build"
DIST_DIR="${ROOT_DIR}/dist"
KEYSTORE_DIR="${ROOT_DIR}/keystore"
KEYSTORE_FILE="${KEYSTORE_FILE:-${KEYSTORE_DIR}/touchpad-cursor.jks}"
KEY_ALIAS="${KEY_ALIAS:-touchpadcursor}"
DEFAULT_DEV_PASS="touchpadcursor123"
KEY_PASS="${KEY_PASS:-${DEFAULT_DEV_PASS}}"

if [[ "${KEY_PASS}" == "${DEFAULT_DEV_PASS}" ]]; then
    echo "AVISO: usando senha padrão de desenvolvimento para o keystore." >&2
    echo "       Para publicar uma release no GitHub, defina KEYSTORE_FILE, KEY_ALIAS e KEY_PASS." >&2
fi

# Sanity checks
for tool in "${AAPT2}" "${D8}" "${ZIPALIGN}" "${APKSIGNER}" javac keytool zip; do
    if ! command -v "${tool}" >/dev/null 2>&1 && [[ ! -x "${tool}" ]]; then
        echo "ERRO: ferramenta não encontrada: ${tool}" >&2
        exit 1
    fi
done

if [[ ! -f "${ANDROID_JAR}" ]]; then
    echo "ERRO: android.jar não encontrado em ${ANDROID_JAR}" >&2
    exit 1
fi

# Generate persistent signing keystore once (keep this keystore for future updates)
mkdir -p "$(dirname "${KEYSTORE_FILE}")"
if [[ ! -f "${KEYSTORE_FILE}" ]]; then
    echo "[0/7] Gerando keystore persistente em ${KEYSTORE_FILE}..."
    keytool -genkeypair \
        -keystore "${KEYSTORE_FILE}" \
        -storetype JKS \
        -storepass "${KEY_PASS}" \
        -keypass "${KEY_PASS}" \
        -alias "${KEY_ALIAS}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=Touchpad Cursor Dev, OU=OpenSource, O=TouchpadCursor, C=US"
fi

echo "==> Compilando ${APP_SLUG} v${VERSION_NAME} (build ${VERSION_CODE})..."

rm -rf "${BUILD_DIR}"
mkdir -p "${BUILD_DIR}/compiled_res" "${BUILD_DIR}/gen" "${BUILD_DIR}/obj" "${BUILD_DIR}/dex" "${DIST_DIR}"

echo "[1/7] Compilando recursos (aapt2 compile)..."
"${AAPT2}" compile \
    --dir "${ROOT_DIR}/res" \
    -o "${BUILD_DIR}/compiled_res/resources.zip"

echo "[2/7] Linkando manifesto e recursos (aapt2 link)..."
"${AAPT2}" link \
    -I "${ANDROID_JAR}" \
    --manifest "${MANIFEST_FILE}" \
    --java "${BUILD_DIR}/gen" \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    --version-code "${VERSION_CODE}" \
    --version-name "${VERSION_NAME}" \
    -o "${BUILD_DIR}/unsigned.apk" \
    "${BUILD_DIR}/compiled_res/resources.zip"

echo "[3/7] Compilando Java 11 (javac --release 11)..."
JAVA_SOURCES=()
while IFS= read -r -d '' f; do
    JAVA_SOURCES+=("$f")
done < <(find "${ROOT_DIR}/src" "${BUILD_DIR}/gen" -name "*.java" -print0)

javac \
    --release 11 \
    -Xlint:all \
    -Werror \
    -encoding UTF-8 \
    -classpath "${ANDROID_JAR}" \
    -d "${BUILD_DIR}/obj" \
    "${JAVA_SOURCES[@]}"

echo "[4/7] Convertendo bytecode para DEX (d8 --min-api 26)..."
CLASS_FILES=()
while IFS= read -r -d '' f; do
    CLASS_FILES+=("$f")
done < <(find "${BUILD_DIR}/obj" -name "*.class" -print0)

"${D8}" \
    --min-api 26 \
    --lib "${ANDROID_JAR}" \
    --output "${BUILD_DIR}/dex" \
    "${CLASS_FILES[@]}"

echo "[5/7] Inserindo classes.dex no APK não assinado..."
(
    cd "${BUILD_DIR}/dex"
    zip -q -u "${BUILD_DIR}/unsigned.apk" classes.dex
)

echo "[6/7] Alinhando APK (zipalign -f 4)..."
"${ZIPALIGN}" -f 4 \
    "${BUILD_DIR}/unsigned.apk" \
    "${BUILD_DIR}/aligned.apk"

APK_FILENAME="${APP_SLUG}-v${VERSION_NAME}-b${VERSION_CODE}.apk"
SIGNED_APK="${DIST_DIR}/${APK_FILENAME}"
LATEST_LINK="${DIST_DIR}/${APP_SLUG}-latest.apk"

echo "[7/7] Assinando APK (apksigner sign)..."
"${APKSIGNER}" sign \
    --ks "${KEYSTORE_FILE}" \
    --ks-key-alias "${KEY_ALIAS}" \
    --ks-pass "pass:${KEY_PASS}" \
    --key-pass "pass:${KEY_PASS}" \
    --out "${SIGNED_APK}" \
    "${BUILD_DIR}/aligned.apk"

"${APKSIGNER}" verify --verbose "${SIGNED_APK}" >/dev/null
ln -sfn "${APK_FILENAME}" "${LATEST_LINK}"

echo "OK! APK assinado gerado em: ${SIGNED_APK}"
echo "    Atalho mais recente:    ${LATEST_LINK} -> ${APK_FILENAME}"
