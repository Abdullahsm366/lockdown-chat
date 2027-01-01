#!/bin/sh
# Fails if the tree holds signing keys, passwords, builds or Arabic text outside the files of that language.
set -u
cd "${1:-.}" || exit 2
bad=0
# Built from parts so that this script does not match itself.
NAMES="cla""ude|anthr""opic|c2""pa"
report() { [ -z "$2" ] || { echo "== $1"; echo "$2" | cut -c1-200 | head -20; bad=1; }; }
report "key, build or database files" "$(find . -path ./.git -prune -o -type f \( -name '*.keystore' -o -name '*.jks' -o -name '*.p12' -o -name '*.pem' -o -name '*.key' -o -name '*.apk' -o -name '*.aab' -o -name '*.exe' -o -name '*.whl' -o -name '*.zip' -o -name '*.tar.gz' -o -name '*.db' -o -name 'keystore.properties' -o -name 'signing.properties' -o -name '.env*' \) -print)"
# Words of a language belong in the files of that language, so that code and documents stay readable for everyone.
report "Arabic text outside its language files" "$(grep -rnIP '\p{Arabic}' . --exclude-dir=.git --exclude-dir=node_modules | grep -vE '^\./(server/web/(lang/ar\.json|legal/ar/)|android/app/src/main/(res/values-ar/|assets/legal-ar\.json)|ios/App/Resources/ar\.lproj/|docs/[A-Z-]+\.ar\.md)')"
report "literal signing passwords" "$(grep -rnIE '(storePassword|keyPassword) *[=(] *"' . --exclude-dir=.git --exclude-dir=scripts)"
report "private keys or tokens" "$(grep -rnIE 'BEGIN [A-Z ]*PRIVATE KEY|gh[pousr]_[A-Za-z0-9]{30}|AKIA[0-9A-Z]{16}' . --exclude-dir=.git --exclude-dir=node_modules --exclude-dir=scripts)"
report "local paths" "$(grep -rnIE '/mnt/project-files|/home/[a-z]+/|/Users/[A-Za-z]+/' . --exclude-dir=.git --exclude-dir=node_modules --exclude-dir=scripts)"
report "names that must not appear" "$(grep -rliaE "$NAMES" . --exclude-dir=.git --exclude-dir=node_modules)"
[ $bad = 0 ] && echo "tree is clean"
exit $bad
