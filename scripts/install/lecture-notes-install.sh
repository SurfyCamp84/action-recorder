#!/usr/bin/env bash
# Lecture Notes — portable Debian/Ubuntu installer (LXC, VM or bare metal).
# Installs the app under /opt/lecture-notes with venv + systemd, initializes SQLite,
# seeds 2026 subjects, and creates admin + initial device credentials.
set -euo pipefail

APP_NAME="lecture-notes"
APP_DIR="${APP_DIR:-/opt/lecture-notes}"
DATA_DIR="${DATA_DIR:-}"
ENV_DIR="${ENV_DIR:-/etc/lecture-notes}"
ENV_FILE="${ENV_FILE:-/etc/lecture-notes.env}"
SERVICE_USER="${SERVICE_USER:-lecture}"
APP_PORT="${APP_PORT:-}"
INSTALL_PDF="${INSTALL_PDF:-1}"
SKIP_APT="${SKIP_APT:-0}"
SKIP_SYSTEMD="${SKIP_SYSTEMD:-0}"
INSTALL_DRY_RUN="${INSTALL_DRY_RUN:-0}"
NONINTERACTIVE="${NONINTERACTIVE:-0}"
SOURCE_DIR="${SOURCE_DIR:-}"
REPO_URL="${REPO_URL:-https://github.com/SurfyCamp84/action-recorder}"
BRANCH="${BRANCH:-main}"
ADMIN_USER="${LECTURE_NOTES_ADMIN_USER:-}"
ADMIN_PASSWORD="${LECTURE_NOTES_ADMIN_PASSWORD:-}"
GROQ_API_KEY="${GROQ_API_KEY:-}"
OPENCODE_API_KEY="${OPENCODE_API_KEY:-}"
OPENCODE_MODEL="${OPENCODE_MODEL:-}"
OPENCODE_BASE_URL="${OPENCODE_BASE_URL:-}"
OPENCODE_REASONING_EFFORT="${OPENCODE_REASONING_EFFORT:-}"
AUDIO_TARGET_LUFS="${AUDIO_TARGET_LUFS:-}"
PUBLIC_URL="${LECTURE_NOTES_PUBLIC_URL:-}"
DEVICE_NAME="${DEVICE_NAME:-initial-device}"
SKIP_PIP="${SKIP_PIP:-0}"

usage() {
  cat <<'EOF'
Lecture Notes portable installer

Usage: lecture-notes-install.sh [--help] [--dry-run]

Environment variables (all optional):
  APP_DIR=/opt/lecture-notes          install directory
  DATA_DIR=/var/lib/lecture-notes     persistent data (documents, lectures, SQLite)
  ENV_FILE=/etc/lecture-notes.env     env file (0600)
  APP_PORT=8000                       HTTP port
  INSTALL_PDF=1                       install LibreOffice + Comfortaa for PDF (0 to skip)
  GROQ_API_KEY=...                    Groq Whisper key (or prompt if interactive)
  OPENCODE_API_KEY=...                OpenCode Go key (or prompt if interactive)
  LECTURE_NOTES_ADMIN_PASSWORD=...    admin password (generated if empty)
  NONINTERACTIVE=1                    never prompt
  INSTALL_DRY_RUN=1                   print actions without changing the system
  SKIP_APT=1 / SKIP_SYSTEMD=1 / SKIP_PIP=1   for testing
  SOURCE_DIR=/path/to/repo            use local repo instead of downloading from GitHub

Run as root on Debian/Ubuntu (inside LXC/VM/bare metal). For Proxmox host wrapper use
scripts/ct/lecture-notes.sh.
EOF
}

for arg in "$@"; do
  case "$arg" in
    --help|-h) usage; exit 0 ;;
    --dry-run) INSTALL_DRY_RUN=1 ;;
    *) echo "Unknown argument: $arg" >&2; usage >&2; exit 2 ;;
  esac
done

log()  { printf '\033[1;32m[lecture-notes]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[lecture-notes]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[lecture-notes]\033[0m %s\n' "$*" >&2; exit 1; }

run() {
  if [ "$INSTALL_DRY_RUN" = "1" ]; then
    printf '[dry-run] %s\n' "$*"
  else
    "$@"
  fi
}

prompt_secret() {
  local var="$1" label="$2"
  local current="${!var:-}"
  if [ -n "$current" ] || [ "$NONINTERACTIVE" = "1" ] || [ ! -t 0 ]; then
    return 0
  fi
  local value=""
  read -r -s -p "$label (leave empty to set later in $ENV_FILE): " value || true
  echo
  if [ -n "$value" ]; then
    printf -v "$var" '%s' "$value"
  fi
}

env_file_value() {
  local key="$1"
  if [ -f "$ENV_FILE" ]; then
    grep -E "^${key}=" "$ENV_FILE" | head -1 | cut -d= -f2- || true
  fi
}

# On rerun, preserve values from an existing env file unless explicitly overridden.
if [ -f "$ENV_FILE" ]; then
  [ -z "$DATA_DIR" ] && DATA_DIR="$(env_file_value LECTURE_NOTES_DATA_DIR)"
  [ -z "$APP_PORT" ] && APP_PORT="$(env_file_value LECTURE_NOTES_PORT)"
  [ -z "$ADMIN_USER" ] && ADMIN_USER="$(env_file_value LECTURE_NOTES_ADMIN_USER)"
  [ -z "$OPENCODE_MODEL" ] && OPENCODE_MODEL="$(env_file_value OPENCODE_MODEL)"
  [ -z "$OPENCODE_BASE_URL" ] && OPENCODE_BASE_URL="$(env_file_value OPENCODE_BASE_URL)"
  [ -z "$OPENCODE_REASONING_EFFORT" ] && OPENCODE_REASONING_EFFORT="$(env_file_value OPENCODE_REASONING_EFFORT)"
  [ -z "$AUDIO_TARGET_LUFS" ] && AUDIO_TARGET_LUFS="$(env_file_value AUDIO_TARGET_LUFS)"
  [ -z "$GROQ_API_KEY" ] && GROQ_API_KEY="$(env_file_value GROQ_API_KEY)"
  [ -z "$OPENCODE_API_KEY" ] && OPENCODE_API_KEY="$(env_file_value OPENCODE_API_KEY)"
  [ -z "$PUBLIC_URL" ] && PUBLIC_URL="$(env_file_value LECTURE_NOTES_PUBLIC_URL)"
fi
DATA_DIR="${DATA_DIR:-/var/lib/lecture-notes}"
APP_PORT="${APP_PORT:-8000}"
ADMIN_USER="${ADMIN_USER:-admin}"
OPENCODE_MODEL="${OPENCODE_MODEL:-deepseek-v4.1-flash}"
OPENCODE_BASE_URL="${OPENCODE_BASE_URL:-https://opencode.ai/inference/go/openai/v1}"
OPENCODE_REASONING_EFFORT="${OPENCODE_REASONING_EFFORT:-high}"
AUDIO_TARGET_LUFS="${AUDIO_TARGET_LUFS:--14}"

if ! [[ "$APP_PORT" =~ ^[0-9]+$ ]] || [ "$APP_PORT" -lt 1 ] || [ "$APP_PORT" -gt 65535 ]; then
  die "APP_PORT must be an integer between 1 and 65535"
fi
if [ "$INSTALL_DRY_RUN" != "1" ] && [ "$(id -u)" -ne 0 ]; then
  die "must run as root"
fi
if [ "$SKIP_APT" != "1" ] && ! command -v apt-get >/dev/null 2>&1; then
  die "apt-get not found (this installer targets Debian/Ubuntu)"
fi

if [ "$INSTALL_DRY_RUN" != "1" ]; then
  prompt_secret GROQ_API_KEY "Groq API key"
  prompt_secret OPENCODE_API_KEY "OpenCode Go API key"
fi

log "Installing $APP_NAME into $APP_DIR (data: $DATA_DIR, port: $APP_PORT)"

if [ "$SKIP_APT" != "1" ]; then
  log "Installing system packages"
  run env DEBIAN_FRONTEND=noninteractive apt-get update -qq
  pkgs=(python3 python3-venv python3-pip ffmpeg sqlite3 git curl ca-certificates poppler-utils pandoc)
  if [ "$INSTALL_PDF" = "1" ]; then
    pkgs+=(libreoffice-writer fonts-comfortaa)
  fi
  run env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "${pkgs[@]}"
fi

if ! id "$SERVICE_USER" >/dev/null 2>&1; then
  log "Creating service user $SERVICE_USER"
  run useradd --system --home-dir "$APP_DIR" --shell /usr/sbin/nologin "$SERVICE_USER" || true
fi

run mkdir -p "$APP_DIR" "$DATA_DIR" "$ENV_DIR"
run chmod 0750 "$DATA_DIR"

TMP_SRC=""
cleanup() { if [ -n "${TMP_SRC:-}" ]; then rm -rf "$TMP_SRC"; fi; return 0; }
trap cleanup EXIT

SRC=""
if [ -n "$SOURCE_DIR" ]; then
  [ -d "$SOURCE_DIR/server" ] || die "SOURCE_DIR=$SOURCE_DIR does not contain server/"
  SRC="$SOURCE_DIR"
elif [ "$INSTALL_DRY_RUN" = "1" ]; then
  printf '[dry-run] download %s/archive/refs/heads/%s.tar.gz\n' "$REPO_URL" "$BRANCH"
else
  TMP_SRC="$(mktemp -d)"
  log "Downloading $REPO_URL ($BRANCH)"
  run curl -fsSL "$REPO_URL/archive/refs/heads/$BRANCH.tar.gz" -o "$TMP_SRC/repo.tar.gz"
  run tar -xzf "$TMP_SRC/repo.tar.gz" -C "$TMP_SRC"
  SRC="$(find "$TMP_SRC" -maxdepth 1 -type d -name 'action-recorder-*' | head -1)"
  if [ -z "$SRC" ] || [ ! -d "$SRC/server" ]; then die "downloaded archive does not contain server/"; fi
fi

log "Copying application files"
run mkdir -p "$APP_DIR/server" "$APP_DIR/phase0"
if [ "$INSTALL_DRY_RUN" = "1" ]; then
  printf '[dry-run] copy server/ and phase0/ -> %s\n' "$APP_DIR"
else
  rm -rf "$APP_DIR/server.new" "$APP_DIR/phase0.new"
  cp -a "$SRC/server" "$APP_DIR/server.new"
  cp -a "$SRC/phase0" "$APP_DIR/phase0.new"
  rm -rf "$APP_DIR/server" "$APP_DIR/phase0"
  mv "$APP_DIR/server.new" "$APP_DIR/server"
  mv "$APP_DIR/phase0.new" "$APP_DIR/phase0"
fi

if [ "$SKIP_PIP" != "1" ]; then
  log "Creating virtualenv and installing Python dependencies"
  if [ ! -x "$APP_DIR/venv/bin/python" ]; then
    run python3 -m venv "$APP_DIR/venv"
  fi
  run "$APP_DIR/venv/bin/pip" install --quiet --upgrade pip
  run "$APP_DIR/venv/bin/pip" install --quiet -r "$APP_DIR/server/requirements.txt"
fi

# Generate secret key if missing
SECRET_KEY=""
if [ -f "$ENV_FILE" ]; then
  SECRET_KEY="$(grep -E '^LECTURE_NOTES_SECRET_KEY=' "$ENV_FILE" | head -1 | cut -d= -f2- || true)"
fi
if [ -z "$SECRET_KEY" ]; then
  SECRET_KEY="$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')"
fi

log "Writing $ENV_FILE"
if [ "$INSTALL_DRY_RUN" = "1" ]; then
  printf '[dry-run] write %s (0600, preserving unmanaged keys)\n' "$ENV_FILE"
else
  umask 077
  ENV_TMP="$(mktemp "${ENV_FILE}.XXXXXX")"
  chmod 0600 "$ENV_TMP"
  # Keep user-added/unmanaged settings (factcheck flags, upload limits, etc.) on rerun.
  if [ -f "$ENV_FILE" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        LECTURE_NOTES_DATA_DIR=*|LECTURE_NOTES_DB_URL=*|LECTURE_NOTES_SECRET_KEY=*|LECTURE_NOTES_ADMIN_USER=*|LECTURE_NOTES_PORT=*|LECTURE_NOTES_PHASE0_DIR=*|LECTURE_NOTES_STYLE_PATH=*|LECTURE_NOTES_SEED_YEAR=*|LECTURE_NOTES_PUBLIC_URL=*|GROQ_API_KEY=*|OPENCODE_API_KEY=*|OPENCODE_BASE_URL=*|OPENCODE_MODEL=*|OPENCODE_REASONING_EFFORT=*|AUDIO_TARGET_LUFS=*) continue ;;
      esac
      printf '%s\n' "$line" >> "$ENV_TMP"
    done < "$ENV_FILE"
  fi
  cat >> "$ENV_TMP" <<EOF
# Lecture Notes managed settings — keep this file private (0600)
LECTURE_NOTES_DATA_DIR=$DATA_DIR
LECTURE_NOTES_DB_URL=sqlite:///$DATA_DIR/lecture-notes.db
LECTURE_NOTES_SECRET_KEY=$SECRET_KEY
LECTURE_NOTES_ADMIN_USER=$ADMIN_USER
LECTURE_NOTES_PORT=$APP_PORT
LECTURE_NOTES_PHASE0_DIR=$APP_DIR/phase0
LECTURE_NOTES_STYLE_PATH=$APP_DIR/phase0/style_guide.md
LECTURE_NOTES_SEED_YEAR=2026
LECTURE_NOTES_PUBLIC_URL=$PUBLIC_URL
GROQ_API_KEY=$GROQ_API_KEY
OPENCODE_API_KEY=$OPENCODE_API_KEY
OPENCODE_BASE_URL=$OPENCODE_BASE_URL
OPENCODE_MODEL=$OPENCODE_MODEL
OPENCODE_REASONING_EFFORT=$OPENCODE_REASONING_EFFORT
AUDIO_TARGET_LUFS=$AUDIO_TARGET_LUFS
EOF
  mv "$ENV_TMP" "$ENV_FILE"
  chmod 0600 "$ENV_FILE"
  chown root:root "$ENV_FILE" || true
  umask 022
fi

# Choose admin password: provided or generated; bootstrap creates user only once.
ADMIN_PASSWORD_OUT=""
if [ -z "$ADMIN_PASSWORD" ]; then
  ADMIN_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(14))')"
fi

log "Initializing database and seeding 2026 subjects"
if [ "$INSTALL_DRY_RUN" = "1" ]; then
  printf '[dry-run] cd %s/server && PYTHONPATH=. LECTURE_NOTES_DATA_DIR=%s ... venv/bin/python -m app.cli bootstrap --admin-password *** --device-name %s\n' "$APP_DIR" "$DATA_DIR" "$DEVICE_NAME"
  DEVICE_TOKEN="<dry-run-token>"
  ADMIN_PASSWORD_OUT="<dry-run-password>"
else
  BOOT_OUT="$(
    cd "$APP_DIR/server"
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE"
    set +a
    PYTHONPATH="$APP_DIR/server:$APP_DIR/phase0" \
    LECTURE_NOTES_PHASE0_DIR="$APP_DIR/phase0" \
    LECTURE_NOTES_STYLE_PATH="$APP_DIR/phase0/style_guide.md" \
    "$APP_DIR/venv/bin/python" -m app.cli bootstrap \
      --year 2026 --admin-username "$ADMIN_USER" \
      --admin-password "$ADMIN_PASSWORD" --device-name "$DEVICE_NAME"
  )"
  DEVICE_TOKEN="$(printf '%s\n' "$BOOT_OUT" | grep '^DEVICE_TOKEN=' | head -1 | cut -d= -f2- || true)"
  if printf '%s\n' "$BOOT_OUT" | grep -q '^ADMIN_CREATED=1'; then
    if printf '%s\n' "$BOOT_OUT" | grep -q '^ADMIN_PASSWORD='; then
      ADMIN_PASSWORD_OUT="$(printf '%s\n' "$BOOT_OUT" | grep '^ADMIN_PASSWORD=' | head -1 | cut -d= -f2- || true)"
    else
      ADMIN_PASSWORD_OUT="$ADMIN_PASSWORD"
    fi
  fi
fi

# Fix ownership/permissions before systemd starts the services as the unprivileged user.
if [ "$INSTALL_DRY_RUN" != "1" ]; then
  chown -R "$SERVICE_USER:$SERVICE_USER" "$APP_DIR" 2>/dev/null || true
  chown -R "$SERVICE_USER:$SERVICE_USER" "$DATA_DIR" 2>/dev/null || true
  chmod 0750 "$DATA_DIR" 2>/dev/null || true
fi

if [ "$SKIP_SYSTEMD" != "1" ]; then
  log "Installing systemd services"
  if [ "$INSTALL_DRY_RUN" = "1" ]; then
    printf '[dry-run] write /etc/systemd/system/lecture-notes-web.service and lecture-notes-worker.service, enable + restart\n'
  else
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
    systemctl enable lecture-notes-web.service lecture-notes-worker.service
    # restart also applies updated code/env/port when the installer is rerun
    systemctl restart lecture-notes-web.service lecture-notes-worker.service
  fi
else
  warn "SKIP_SYSTEMD=1: systemd units not installed"
fi

if [ "$SKIP_SYSTEMD" != "1" ] && [ "$INSTALL_DRY_RUN" != "1" ]; then
  log "Waiting for web service health..."
  health_ok=0
  for _ in $(seq 1 30); do
    if command -v curl >/dev/null 2>&1 && curl -fsS "http://127.0.0.1:${APP_PORT}/api/health" >/dev/null 2>&1; then
      health_ok=1
      break
    fi
    sleep 1
  done
  if [ "$health_ok" = "1" ]; then
    log "Health check OK: $(curl -fsS "http://127.0.0.1:${APP_PORT}/api/health")"
  else
    warn "Web health check did not respond yet on port ${APP_PORT}; check: systemctl status lecture-notes-web"
  fi
  if systemctl is-active --quiet lecture-notes-worker.service; then
    log "Worker service is active"
  else
    warn "Worker service is not active; check: systemctl status lecture-notes-worker"
  fi
fi

HOST_IP="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"
EFFECTIVE_URL="${PUBLIC_URL:-http://${HOST_IP:-<lxc-ip>}:$APP_PORT}"

cat <<EOF

============================================================
 Lecture Notes installed
============================================================
 App directory : $APP_DIR
 Data directory: $DATA_DIR
 Environment   : $ENV_FILE (0600)
 Port          : $APP_PORT
 URL           : $EFFECTIVE_URL
 Admin user    : $ADMIN_USER
 Admin password: ${ADMIN_PASSWORD_OUT:-(existing admin password unchanged)}
 Device token  : ${DEVICE_TOKEN:-(no new device token created)}
============================================================
Save the password and device token now — they are shown once.
If GROQ_API_KEY / OPENCODE_API_KEY are empty, edit $ENV_FILE and restart:
  systemctl restart lecture-notes-web lecture-notes-worker
EOF
