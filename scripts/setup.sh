#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# One-shot setup for the Society of Computer Science website.
#   ./scripts/setup.sh
# Creates the virtualenv, installs dependencies, migrates the SQLite
# database, seeds demo content and creates the admin superuser.
# ---------------------------------------------------------------------------
set -euo pipefail
cd "$(dirname "$0")/.."

VENV=".venv"

echo "==> [1/5] Creating virtual environment ($VENV)"
if [ ! -d "$VENV" ]; then
  python3 -m venv "$VENV"
fi
# shellcheck disable=SC1091
source "$VENV/bin/activate"
pip install --quiet --upgrade pip
pip install --quiet -r requirements.txt
echo "    Django: $(python -m django --version)"

echo "==> [2/5] Applying migrations"
python manage.py migrate

echo "==> [3/5] Collecting static files"
python manage.py collectstatic --noinput

echo "==> [4/5] Seeding demo content"
python manage.py seed_demo

echo "==> [5/5] Creating admin superuser (if needed)"
# Override with env vars if you want different credentials:
#   DJANGO_SUPERUSER_USERNAME / DJANGO_SUPERUSER_PASSWORD / DJANGO_SUPERUSER_EMAIL
export DJANGO_SUPERUSER_USERNAME="${DJANGO_SUPERUSER_USERNAME:-admin}"
export DJANGO_SUPERUSER_PASSWORD="${DJANGO_SUPERUSER_PASSWORD:-society123}"
export DJANGO_SUPERUSER_EMAIL="${DJANGO_SUPERUSER_EMAIL:-admin@example.edu}"
python manage.py createsuperuser --noinput || true

echo ""
echo "✅ Setup complete."
echo "   Run:  source $VENV/bin/activate && python manage.py runserver"
echo "   Site:   http://127.0.0.1:8000/"
echo "   Admin:  http://127.0.0.1:8000/admin/  ($DJANGO_SUPERUSER_USERNAME / $DJANGO_SUPERUSER_PASSWORD)"
