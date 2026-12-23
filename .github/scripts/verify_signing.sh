#!/usr/bin/env bash
# Verify actual APK signer and replace an unexpected Gradle signature (Relay procedure).
set -euo pipefail
export LC_ALL=C
: "${REPLAY_SIGNING_PATH:?Missing signing keystore}"
: "${REPLAY_KEYSTORE_PASSWORD:?Missing store password}"
: "${REPLAY_KEY_ALIAS:?Missing key alias}"
: "${REPLAY_KEY_PASSWORD:?Missing key password}"
apksigner="${ANDROID_HOME:?Missing Android SDK}/build-tools/35.0.0/apksigner"
expected=$(keytool -exportcert -keystore "$REPLAY_SIGNING_PATH" -storepass:env REPLAY_KEYSTORE_PASSWORD -alias "$REPLAY_KEY_ALIAS" | sha256sum | cut -d ' ' -f1)
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || exit 1
if [[ -n "${EXPECTED_CERT:-}" ]]; then
    pin=$(printf '%s' "$EXPECTED_CERT" | tr -d ':[:space:]' | tr '[:upper:]' '[:lower:]')
    [[ "$pin" == "$expected" ]] || { echo '::error::Configured certificate does not match keystore'; echo "Keystore SHA-256: $expected"; exit 1; }
fi
fingerprint() {
    local report
    report=$("$apksigner" verify --print-certs "$1") || return 1
    printf '%s\n' "$report" | awk '/^Signer #[0-9]+ certificate SHA-256 digest: / { print tolower($NF); n++ } END { if (n != 1) exit 1 }'
}
echo "### APK signing verification ($expected)" >> "$GITHUB_STEP_SUMMARY"
for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
    apk="$1/app-$abi-debug.apk"
    [[ -f "$apk" ]] || { echo "::error::Missing $apk"; exit 1; }
    actual=$(fingerprint "$apk") || actual=unverified
    if [[ "$actual" != "$expected" ]]; then
        echo "::warning::Replacing unexpected APK signature for $abi"
        "$apksigner" sign --ks "$REPLAY_SIGNING_PATH" --ks-key-alias "$REPLAY_KEY_ALIAS" --ks-pass env:REPLAY_KEYSTORE_PASSWORD --key-pass env:REPLAY_KEY_PASSWORD --v4-signing-enabled false --out "$apk.resigned" "$apk"
        actual=$(fingerprint "$apk.resigned") || exit 1
        [[ "$actual" == "$expected" ]] || exit 1
        mv "$apk.resigned" "$apk"
        rm -f "$apk.idsig"
    fi
    [[ "$actual" == "$expected" ]] || exit 1
    echo "- $abi: $actual" >> "$GITHUB_STEP_SUMMARY"
done
if [[ -n "${2:-}" ]]; then
    apk="$2"
    [[ -f "$apk" ]] || { echo "::error::Missing watch APK"; exit 1; }
    actual=$(fingerprint "$apk") || actual=unverified
    if [[ "$actual" != "$expected" ]]; then
        "$apksigner" sign --ks "$REPLAY_SIGNING_PATH" --ks-key-alias "$REPLAY_KEY_ALIAS" --ks-pass env:REPLAY_KEYSTORE_PASSWORD --key-pass env:REPLAY_KEY_PASSWORD --v4-signing-enabled false --out "$apk.resigned" "$apk"
        [[ "$(fingerprint "$apk.resigned")" == "$expected" ]]
        mv "$apk.resigned" "$apk"
        rm -f "$apk.idsig"
    fi
    echo "- Wear OS: $(fingerprint "$apk")" >> "$GITHUB_STEP_SUMMARY"
fi
echo "REPLAY_VERIFIED_CERT_SHA256=$expected" >> "$GITHUB_ENV"
