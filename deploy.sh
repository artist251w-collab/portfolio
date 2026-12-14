#!/usr/bin/env bash
# One-command Firebase deploy for Family Guard.
#
# Run this AFTER you have created the Firebase project and downloaded the two
# google-services.json files. It checks everything first, then deploys.
#
#   ./deploy.sh
#
# It never asks for or stores a password. `firebase login` opens your browser.

set -euo pipefail
cd "$(dirname "$0")"

BOLD=$'\033[1m'; RED=$'\033[31m'; GREEN=$'\033[32m'; YELLOW=$'\033[33m'; DIM=$'\033[2m'; OFF=$'\033[0m'
ok()   { printf '%s  ✓ %s%s\n' "$GREEN" "$1" "$OFF"; }
bad()  { printf '%s  ✗ %s%s\n' "$RED"   "$1" "$OFF"; }
warn() { printf '%s  ! %s%s\n' "$YELLOW" "$1" "$OFF"; }
step() { printf '\n%s%s%s\n' "$BOLD" "$1" "$OFF"; }

FAILED=0
need() { if eval "$2" >/dev/null 2>&1; then ok "$1"; else bad "$1"; FAILED=1; fi; }

printf '%s\n' "=============================================="
printf '%s\n' " Family Guard — Firebase preflight & deploy"
printf '%s\n' "=============================================="

step "1. Tools"
need "Node.js 20 or newer" 'node -e "process.exit(process.versions.node.split(\".\")[0] >= 20 ? 0 : 1)"'
need "npm"                'command -v npm'
if ! command -v firebase >/dev/null 2>&1; then
  warn "Firebase CLI not found. Installing it now (npm global)..."
  npm install -g firebase-tools >/dev/null 2>&1 || { bad "Could not install firebase-tools. Run: npm install -g firebase-tools"; exit 1; }
fi
ok "Firebase CLI $(firebase --version 2>/dev/null | head -1)"

step "2. Firebase app configuration files"
MISSING=0
for pair in "android/lock/google-services.json:com.familyhelper.lock" "android/owner/google-services.json:com.familyhelper.owner"; do
  path="${pair%%:*}"; pkg="${pair##*:}"
  if [ ! -f "$path" ]; then
    bad "Missing $path  (download it from Firebase and save it under exactly this name)"
    MISSING=1
  elif ! grep -q "\"$pkg\"" "$path"; then
    bad "$path does not contain the package $pkg"
    MISSING=1
  else
    ok "$path  ($pkg)"
  fi
done
if [ "$MISSING" = 1 ]; then
  warn "Copy them in, then run this script again:"
  printf '%s\n' "      cp ~/Downloads/lock-google-services.json  android/lock/google-services.json"
  printf '%s\n' "      cp ~/Downloads/owner-google-services.json android/owner/google-services.json"
fi

step "3. Backend build"
if [ ! -d backend/functions/node_modules ]; then
  printf '%s  … installing backend dependencies%s\n' "$DIM" "$OFF"
  (cd backend/functions && npm ci --no-audit --no-fund >/dev/null 2>&1) || { bad "npm ci failed"; FAILED=1; }
fi
(cd backend/functions && npm run build >/dev/null 2>&1) && ok "TypeScript builds" || { bad "Backend build failed — run: cd backend/functions && npm run build"; FAILED=1; }
(cd backend/functions && npm test >/dev/null 2>&1) && ok "Backend tests pass" || { bad "Backend tests failed — run: cd backend/functions && npm test"; FAILED=1; }
if [ -f tests/assist-boundaries.test.mjs ]; then
  node --test tests/*.test.mjs >/dev/null 2>&1 && ok "Security boundary tests pass" || { bad "Root tests failed — run: node --test tests/*.test.mjs"; FAILED=1; }
fi

step "4. Firebase project link"
if [ ! -f .firebaserc ] || ! grep -q '"projects"' .firebaserc 2>/dev/null; then
  warn "No Firebase project is linked yet. Opening the login/link flow…"
  firebase login || { bad "firebase login failed"; exit 1; }
  firebase use --add || { bad "firebase use --add failed"; exit 1; }
fi
PROJECT=$(node -e "try{const c=require('./.firebaserc');const k=c.projects?.default||Object.keys(c.projects||{})[0];process.stdout.write(k||'')}catch(e){}" 2>/dev/null || true)
if [ -n "$PROJECT" ]; then ok "Linked to project: $PROJECT"; else bad "Could not read .firebaserc"; FAILED=1; fi

step "5. Blaze plan check"
warn "Cloud Functions need the Blaze (pay-as-you-go) plan."
printf '%s\n' "      If the deploy below fails with a billing error, enable Blaze:"
printf '%s\n' "      https://console.firebase.google.com/project/$PROJECT/usage-and-billing"

if [ "$FAILED" = 1 ]; then
  step "Stopped"
  bad "Fix the items above first. Nothing was deployed."
  exit 1
fi

step "6. Deploying rules, indexes and functions"
printf '%s\n' "      This can take 3-8 minutes on the first run."
echo
firebase deploy --only firestore:rules,firestore:indexes,storage,functions
echo
ok "Deployed."

step "Done — next steps"
printf '%s\n' "  1. Add the two google-services.json files as GitHub Actions secrets so the APK is built with real config:"
printf '%s\n' "     https://github.com/artist251w-collab/portfolio/settings/secrets/actions"
printf '%s\n' "       FIREBASE_LOCK_GOOGLE_SERVICES_JSON   = contents of android/lock/google-services.json"
printf '%s\n' "       FIREBASE_OWNER_GOOGLE_SERVICES_JSON  = contents of android/owner/google-services.json"
printf '%s\n' "  2. In Firebase Console → Authentication, confirm Email/Password AND Anonymous are both enabled."
printf '%s\n' "  3. Re-run the APK build: https://github.com/artist251w-collab/portfolio/actions/workflows/android-apks.yml"
