#!/usr/bin/env bash
# Lecture Notes — update app code (preserves data, env, database, documents).
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/lecture-notes}"
DATA_DIR="${DATA_DIR:-/var/lib/lecture-notes}"
ENV_FILE="${ENV_FILE:-/etc/lecture-notes.env}"
SERVICE_USER="${SERVICE_USER:-lecture}"
REPO_URL="${REPO_URL:-https://github.com/SurfyCamp84/action-recorder}"
BRANCH="${BRANCH:-main}"
DRY_RUN="${DRY_RUN:-0}"
SKIP_PIP="${SKIP_PIP:-0}"
SOURCE_DIR="${SOURCE_DIR:-}"

usage() {
  cat <<'EOF'
Lecture Notes updater — pulls latest app code, installs deps, migrates DB, restarts services.
Preserves /var/lib/lecture-notes, /etc/lecture-notes.env and the database.

Env: APP_DIR, DATA_DIR, ENV_FILE, REPO_URL, BRANCH, SOURCE_DIR, DRY_RUN=1, SKIP_PIP=1
EOF
}
for arg in "$@"; do
  case "$arg" in
    --help|-h) usage; exit 0 ;;
    --dry-run) DRY_RUN=1 ;;
    *) echo "Unknown argument: $arg" >&2; exit 2 ;;
  esac
done

log()  { printf '\033[1;32m[lecture-notes]\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m[lecture-notes]\033[0m %s\n' "$*" >&2; exit 1; }
run()  { if [ "$DRY_RUN" = "1" ]; then printf '[dry-run] %s\n' "$*"; else "$@"; fi; }

if [ "$DRY_RUN" != "1" ] && [ "$(id -u)" -ne 0 ]; then die "must run as root"; fi
[ -d "$APP_DIR/server" ] || die "app not installed at $APP_DIR (run lecture-notes-install.sh first)"
[ -f "$ENV_FILE" ] || [ "$DRY_RUN" = "1" ] || die "env file $ENV_FILE not found"

TMP="$(mktemp -d)"
cleanup() { rm -rf "$TMP"; }
trap cleanup EXIT

SRC=""
if [ -n "$SOURCE_DIR" ]; then
  SRC="$SOURCE_DIR"
  [ -d "$SRC/server" ] || die "SOURCE_DIR does not contain server/"
elif [ "$DRY_RUN" = "1" ]; then
  printf '[dry-run] download %s/archive/refs/heads/%s.tar.gz\n' "$REPO_URL" "$BRANCH"
else
  log "Downloading $REPO_URL ($BRANCH)"
  run curl -fsSL "$REPO_URL/archive/refs/heads/$BRANCH.tar.gz" -o "$TMP/repo.tar.gz"
  run tar -xzf "$TMP/repo.tar.gz" -C "$TMP"
  SRC="$(find "$TMP" -maxdepth 1 -type d -name 'action-recorder-*' | head -1)"
  if [ -z "$SRC" ] || [ ! -d "$SRC/server" ]; then die "archive does not contain server/"; fi
fi

log "Updating application files in $APP_DIR"
if [ "$DRY_RUN" = "1" ]; then
  printf '[dry-run] copy server/ and phase0/ -> %s\n' "$APP_DIR"
else
  rm -rf "$APP_DIR/server.new" "$APP_DIR/phase0.new"
  cp -a "$SRC/server" "$APP_DIR/server.new"
  cp -a "$SRC/phase0" "$APP_DIR/phase0.new"
  rm -rf "$APP_DIR/server" "$APP_DIR/phase0"
  mv "$APP_DIR/server.new" "$APP_DIR/server"
  mv "$APP_DIR/phase0.new" "$APP_DIR/phase0"
  chown -R "$SERVICE_USER:$SERVICE_USER" "$APP_DIR" 2>/dev/null || true
fi

if [ "$SKIP_PIP" != "1" ]; then
  log "Updating Python dependencies"
  run "$APP_DIR/venv/bin/pip" install --quiet -r "$APP_DIR/server/requirements.txt"
fi

log "Applying database schema + seed (data preserved)"
if [ "$DRY_RUN" = "1" ]; then
  printf '[dry-run] run app.cli init-db and seed in %s/server\n' "$APP_DIR"
else
  (
    cd "$APP_DIR/server"
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE"
    set +a
    PYTHONPATH="$APP_DIR/server:$APP_DIR/phase0" \
    LECTURE_NOTES_PHASE0_DIR="$APP_DIR/phase0" \
    LECTURE_NOTES_STYLE_PATH="$APP_DIR/phase0/style_guide.md" \
    "$APP_DIR/venv/bin/python" -m app.cli init-db
    PYTHONPATH="$APP_DIR/server:$APP_DIR/phase0" \
    LECTURE_NOTES_PHASE0_DIR="$APP_DIR/phase0" \
    LECTURE_NOTES_STYLE_PATH="$APP_DIR/phase0/style_guide.md" \
    "$APP_DIR/venv/bin/python" -m app.cli seed --year 2026
  )
fi

log "Restarting services"
if [ "$DRY_RUN" = "1" ]; then
  printf '[dry-run] systemctl daemon-reload && systemctl restart lecture-notes-web lecture-notes-worker\n'
elif command -v systemctl >/dev/null 2>&1; then
  systemctl daemon-reload
  systemctl restart lecture-notes-web.service lecture-notes-worker.service
  systemctl --no-pager --lines=0 status lecture-notes-web.service lecture-notes-worker.service || true
else
  echo "systemctl not found; restart the web/worker processes manually"
fi
log "Update complete. Data directory $DATA_DIR and $ENV_FILE untouched."
