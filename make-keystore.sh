#!/usr/bin/env bash
# Creates cryptokb-release.jks + keystore.properties next to this script. Needs a JDK (keytool).
set -e
cd "$(dirname "$0")"
read -r -s -p "Choose a keystore password (6+ chars): " PW; echo
keytool -genkeypair -v -keystore cryptokb-release.jks -alias cryptokb \
  -keyalg RSA -keysize 4096 -validity 36500 \
  -storepass "$PW" -keypass "$PW" -dname "CN=CryptoKB"
cat > keystore.properties <<PROPS
storeFile=cryptokb-release.jks
storePassword=$PW
keyAlias=cryptokb
keyPassword=$PW
PROPS
echo "Done. Back up cryptokb-release.jks and keystore.properties somewhere safe - losing them means you can't update the app in place."
