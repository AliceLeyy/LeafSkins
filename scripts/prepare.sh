#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .deps
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [[ -n "${LEAF_JAR:-}" ]]; then
    cp "$LEAF_JAR" "$tmp/leaf.jar"
else
    curl -fLsS --proto '=https' https://github.com/Winds-Studio/Leaf/releases/download/ver-26.3/leaf-26.3-39.jar -o "$tmp/leaf.jar"
fi
echo "97e9325e3e0ce0c81d476db4020d52ce7490a4bb1a8280940fa0ac0c1ce0bbe2  $tmp/leaf.jar" | sha256sum -c -
unzip -p "$tmp/leaf.jar" '*leaf-api*.jar' > "$tmp/leaf-api.jar"
curl -fsSL --proto '=https' https://libraries.minecraft.net/com/mojang/brigadier/1.3.11/brigadier-1.3.11.jar -o "$tmp/brigadier.jar"
echo "2e08479f36653615fc900c6a3eca54128ef548c9d4a3a098b3d6d7bfacb459fc  $tmp/leaf-api.jar" | sha256sum -c -
echo "9d09cf4819de83dfcd38bcb212d5f2227131791cef3abbfca3321d6fb2b9a64d  $tmp/brigadier.jar" | sha256sum -c -
mv "$tmp/leaf-api.jar" "$tmp/brigadier.jar" .deps/
./gradlew prepareOffline
