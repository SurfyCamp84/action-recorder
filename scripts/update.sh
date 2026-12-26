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
  # Migrations run as root; make sure SQLite/WAL files stay writable by the service user.
  chown -R "$SERVICE_USER:$SERVICE_USER" "$DATA_DIR" 2>/dev/null || true
  chmod 0750 "$DATA_DIR" 2>/dev/null || true
fi

log "Restarting services"
if [ "$DRY_RUN" = "1" ]; then
  printf '[dry-run] rewrite systemd units, systemctl daemon-reload && systemctl restart lecture-notes-web lecture-notes-worker\n'
elif command -v systemctl >/dev/null 2>&1; then
  APP_PORT="$(grep -E '^LECTURE_NOTES_PORT=' "$ENV_FILE" | head -1 | cut -d= -f2- || true)"
  APP_PORT="${APP_PORT:-8000}"
  # Refresh systemd units so unit/env/port changes from a release are applied on update.
  cat > /etc/systemd/system/lecture-notes-web.service <<EOF
[Unit]
Description=Lecture Notes web UI + API
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$SERVICE_USER
Group=$SERVICE_USER
WorkingDirectory=$APP_DIR/server
EnvironmentFile=$ENV_FILE
Environment=PYTHONPATH=$APP_DIR/server:$APP_DIR/phase0
Environment=LECTURE_NOTES_PHASE0_DIR=$APP_DIR/phase0
Environment=LECTURE_NOTES_STYLE_PATH=$APP_DIR/phase0/style_guide.md
ExecStart=$APP_DIR/venv/bin/uvicorn app.main:app --host 0.0.0.0 --port $APP_PORT --workers 1 --proxy-headers --forwarded-allow-ips=*
Restart=always
RestartSec=3
MemoryMax=900M

[Install]
WantedBy=multi-user.target
EOF
  cat > /etc/systemd/system/lecture-notes-worker.service <<EOF
[Unit]
Description=Lecture Notes DB-backed worker
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$SERVICE_USER
Group=$SERVICE_USER
WorkingDirectory=$APP_DIR/server
EnvironmentFile=$ENV_FILE
Environment=PYTHONPATH=$APP_DIR/server:$APP_DIR/phase0
Environment=LECTURE_NOTES_PHASE0_DIR=$APP_DIR/phase0
Environment=LECTURE_NOTES_STYLE_PATH=$APP_DIR/phase0/style_guide.md
ExecStart=$APP_DIR/venv/bin/python -m app.worker --poll 2
Restart=always
RestartSec=3
MemoryMax=1300M

[Install]
WantedBy=multi-user.target
EOF
  systemctl daemon-reload
  systemctl enable lecture-notes-web.service lecture-notes-worker.service >/dev/null 2>&1 || true
  systemctl restart lecture-notes-web.service lecture-notes-worker.service
  systemctl --no-pager --lines=0 status lecture-notes-web.service lecture-notes-worker.service || true
  health_ok=0
  for _ in $(seq 1 20); do
    if command -v curl >/dev/null 2>&1 && curl -fsS "http://127.0.0.1:${APP_PORT}/api/health" >/dev/null 2>&1; then
      health_ok=1
      break
    fi
    sleep 1
  done
  if [ "$health_ok" = "1" ]; then
    log "Health check OK: $(curl -fsS "http://127.0.0.1:${APP_PORT}/api/health")"
  else
    die "health check did not respond on port ${APP_PORT}; check: systemctl status lecture-notes-web lecture-notes-worker"
  fi
  if systemctl is-active --quiet lecture-notes-worker.service; then
    log "Worker service is active"
  else
    die "worker service is not active; check: systemctl status lecture-notes-worker"
  fi
else
  echo "systemctl not found; restart the web/worker processes manually"
fi
log "Update complete. Data directory $DATA_DIR and $ENV_FILE untouched."
