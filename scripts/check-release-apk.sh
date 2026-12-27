#!/usr/bin/env bash
# Checks that a release APK installs as an update over the ERV on a phone, so nobody ever has to
# uninstall it (INVARIANTS O10): same package, same signing certificate, and not an older version.
# usage: scripts/check-release-apk.sh <apk> [<version code of the last release>]
set -euo pipefail

apk="$1"
last="${2:-2026122400}"
package="com.erv.app"
# The SHA-256 of the public certificate every ERV release is signed with.
certificate="ff47083d623f951d7bdcbf267e2c36a25dbe07585781557713670e3bbe6c3e96"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
tools="$(ls -d "$sdk"/build-tools/* 2>/dev/null | sort -V | tail -1)"
[[ -x "$tools/apksigner" && -x "$tools/aapt2" ]] || { echo "Android build-tools not found under $sdk" >&2; exit 2; }

problems=0
fail() { echo "NOT AN UPDATE: $1" >&2; problems=1; }

badging="$("$tools/aapt2" dump badging "$apk")"
found_package="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")"
found_code="$(sed -n "s/^package:.* versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")"
found_certificate="$("$tools/apksigner" verify --print-certs "$apk" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')"

[[ "$found_package" == "$package" ]] || fail "the package is '$found_package', not '$package'"
[[ "$found_certificate" == "$certificate" ]] || fail "it is signed with another key"
[[ "$found_code" -ge "$last" ]] || fail "version $found_code is older than $last"
[[ "$problems" -eq 0 ]] || exit 1
echo "Installs as an update: $package, version code $found_code, the same signing key."
