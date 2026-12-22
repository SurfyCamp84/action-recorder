#!/usr/bin/env bash
# Lecture Notes — Proxmox VE one-line installer (community-scripts style TUI wrapper).
# Creates a Debian LXC with user-chosen settings, runs the portable installer inside it,
# and optionally configures host-side Tailscale Serve (Tailscale runs on the Proxmox host).
set -euo pipefail

SCRIPT_SOURCE="${BASH_SOURCE[0]:-}"
if [ -n "$SCRIPT_SOURCE" ]; then
  SCRIPT_DIR="$(cd "$(dirname "$SCRIPT_SOURCE")" && pwd)"
else
  SCRIPT_DIR=""
fi
REPO_URL="${REPO_URL:-https://github.com/SurfyCamp84/action-recorder}"
BRANCH="${BRANCH:-main}"
RAW_BASE="${RAW_BASE:-https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main}"

CTID="${CTID:-}"
CT_HOSTNAME="${CT_HOSTNAME:-lecture-notes}"
CPU="${CPU:-2}"
RAM="${RAM:-2048}"
SWAP="${SWAP:-2048}"
DISK="${DISK:-32}"
STORAGE="${STORAGE:-}"
TEMPLATE_STORAGE="${TEMPLATE_STORAGE:-}"
BRIDGE="${BRIDGE:-}"
IP="${IP:-dhcp}"
GATEWAY="${GATEWAY:-}"
DNS="${DNS:-}"
ROOT_PASSWORD="${ROOT_PASSWORD:-}"
SSH_KEY="${SSH_KEY:-}"
UNPRIVILEGED="${UNPRIVILEGED:-1}"
APP_PORT="${APP_PORT:-8000}"
TAILSCALE_SERVE="${TAILSCALE_SERVE:-}"
GROQ_API_KEY="${GROQ_API_KEY:-}"
OPENCODE_API_KEY="${OPENCODE_API_KEY:-}"
NONINTERACTIVE="${NONINTERACTIVE:-0}"
DRY_RUN="${DRY_RUN:-0}"
FORCE="${FORCE:-0}"
TEMPLATE="${TEMPLATE:-}"

# Temporary files are removed on any exit (including errors).
SSH_KEY_TMP=""
INSTALL_SCRIPT_TMP=""
HOST_INSTALL_ENV=""
cleanup_temps() { rm -f "${HOST_INSTALL_ENV:-}" "${SSH_KEY_TMP:-}" "${INSTALL_SCRIPT_TMP:-}"; }
trap cleanup_temps EXIT

log()  { printf '\033[1;32m[lecture-notes]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[lecture-notes]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[lecture-notes]\033[0m %s\n' "$*" >&2; exit 1; }

root_auth_mode() {
  if [ -n "$SSH_KEY" ]; then printf 'key\n'
  elif [ -n "$ROOT_PASSWORD" ]; then printf 'password\n'
  else printf 'generate\n'
  fi
}

root_auth_label() {
  if [ -n "$SSH_KEY" ]; then printf 'SSH key\n'
  elif [ -n "$ROOT_PASSWORD" ]; then printf 'password\n'
  else printf 'generated password\n'
  fi
}

usage() {
  cat <<'EOF'
Lecture Notes — Proxmox VE LXC installer

Run on the Proxmox host as root:
  bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"

Opens a custom whiptail settings screen where you set all homelab values yourself:
CT ID, hostname, CPU, RAM, swap, disk, storage, bridge, network, root auth, app port,
host-side Tailscale Serve, and optional API keys.

Non-interactive overrides (env vars):
  CTID=106 CT_HOSTNAME=lecture-notes CPU=2 RAM=2048 SWAP=2048 DISK=32
  STORAGE=local-lvm TEMPLATE_STORAGE=local BRIDGE=vmbr0
  IP=dhcp  (or IP=10.0.0.50/24 GATEWAY=10.0.0.1 DNS=1.1.1.1)
  ROOT_PASSWORD=...  or  SSH_KEY="ssh-ed25519 ..."
  APP_PORT=8000 TAILSCALE_SERVE=1|0
  GROQ_API_KEY=... OPENCODE_API_KEY=...
  NONINTERACTIVE=1 FORCE=1 DRY_RUN=1

Notes:
- Tailscale is assumed to run on the Proxmox host; the wrapper can configure
  `tailscale serve --bg http://<lxc-ip>:8000` on the host (no Tailscale inside LXC).
- All values are editable; defaults are suggestions only.
EOF
}

for arg in "$@"; do
  case "$arg" in
    --help|-h) usage; exit 0 ;;
    --dry-run) DRY_RUN=1 ;;
    *) echo "Unknown argument: $arg" >&2; usage >&2; exit 2 ;;
  esac
done

if [ "$DRY_RUN" != "1" ] && [ "$(id -u)" -ne 0 ]; then die "must run as root on the Proxmox host"; fi

# ---------------------------------------------------------------- detection
detect_next_ctid() {
  local max=100
  if command -v pct >/dev/null 2>&1; then
    while read -r id _; do
      [[ "$id" =~ ^[0-9]+$ ]] || continue
      [ "$id" -gt "$max" ] && max="$id"
    done < <(pct list 2>/dev/null | tail -n +2)
  fi
  echo $((max + 1))
}

detect_bridge() {
  if command -v ip >/dev/null 2>&1; then
    local b
    b="$(ip -o link show 2>/dev/null | awk -F': ' '{print $2}' | grep -E '^vmbr[0-9]+$' | head -1 || true)"
    [ -n "$b" ] && { echo "$b"; return; }
  fi
  echo "vmbr0"
}

detect_storage() {
  if command -v pvesm >/dev/null 2>&1; then
    local s
    s="$(pvesm status -content rootdir 2>/dev/null | awk 'NR>1 && $1!="" {print $1; exit}' || true)"
    [ -n "$s" ] && { echo "$s"; return; }
  fi
  echo "local-lvm"
}

detect_template_storage() {
  if command -v pvesm >/dev/null 2>&1; then
    local s
    s="$(pvesm status -content vztmpl 2>/dev/null | awk 'NR>1 && $1!="" {print $1; exit}' || true)"
    [ -n "$s" ] && { echo "$s"; return; }
  fi
  echo "local"
}

find_template() {
  local tstore="$1"
  local list tmpl
  if command -v pveam >/dev/null 2>&1; then
    list="$(pveam list "$tstore" 2>/dev/null | awk '{print $1}' || true)"
    tmpl="$(printf '%s\n' "$list" | grep -E 'debian-13-standard_.*_amd64\.tar\.(zst|gz)$' | head -1 || true)"
    if [ -z "$tmpl" ]; then
      tmpl="$(printf '%s\n' "$list" | grep -E 'debian-12-standard_.*_amd64\.tar\.(zst|gz)$' | head -1 || true)"
    fi
    printf '%s\n' "$tmpl"
  fi
}

ensure_template() {
  local tstore="$1"
  local tmpl
  tmpl="$(find_template "$tstore")"
  if [ -z "$tmpl" ] && command -v pveam >/dev/null 2>&1; then
    log "No Debian 12/13 template found in $tstore; refreshing template list..." >&2
    pveam update >/dev/null 2>&1 || true
    local avail all_avail
    all_avail="$(pveam available --section system 2>/dev/null | awk '{print $2}' || true)"
    avail="$(printf '%s\n' "$all_avail" | grep -E '^debian-13-standard_.*_amd64\.tar\.(zst|gz)$' | head -1 || true)"
    if [ -z "$avail" ]; then
      avail="$(printf '%s\n' "$all_avail" | grep -E '^debian-12-standard_.*_amd64\.tar\.(zst|gz)$' | head -1 || true)"
    fi
    if [ -n "$avail" ]; then
      log "Downloading template $avail to $tstore..." >&2
      pveam download "$tstore" "$avail" >/dev/null 2>&1 || true
      tmpl="$(find_template "$tstore")"
    fi
  fi
  echo "$tmpl"
}

if [ "$DRY_RUN" != "1" ]; then
  command -v pveversion >/dev/null 2>&1 || die "pveversion not found — run this on a Proxmox VE host"
  command -v pct >/dev/null 2>&1 || die "pct not found — run this on a Proxmox VE host"
fi

[ -z "$CTID" ] && CTID="$(detect_next_ctid)"
[ -z "$BRIDGE" ] && BRIDGE="$(detect_bridge)"
[ -z "$STORAGE" ] && STORAGE="$(detect_storage)"
[ -z "$TEMPLATE_STORAGE" ] && TEMPLATE_STORAGE="$(detect_template_storage)"
if [ -z "$TAILSCALE_SERVE" ]; then
  if command -v tailscale >/dev/null 2>&1; then TAILSCALE_SERVE=1; else TAILSCALE_SERVE=0; fi
fi

# ---------------------------------------------------------------- TUI helpers
have_whiptail=0
command -v whiptail >/dev/null 2>&1 && have_whiptail=1

wt_input() { # title prompt default -> value (Cancel keeps the default)
  local title="$1" prompt="$2" default="${3:-}" v
  if [ "$have_whiptail" = "1" ]; then
    if ! v="$(whiptail --title "$title" --inputbox "$prompt" 12 68 "$default" 3>&1 1>&2 2>&3)"; then
      v="$default"
    fi
    printf '%s\n' "$v"
  else
    read -r -p "$prompt [$default]: " v || true
    printf '%s\n' "${v:-$default}"
  fi
}

wt_password() { # title prompt default -> value (Cancel keeps the default)
  local title="$1" prompt="$2" default="${3:-}" v
  if [ "$have_whiptail" = "1" ]; then
    if ! v="$(whiptail --title "$title" --passwordbox "$prompt" 12 68 "$default" 3>&1 1>&2 2>&3)"; then
      v="$default"
    fi
    printf '%s\n' "$v"
  else
    read -r -s -p "$prompt [leave empty to keep]: " v || true
    echo >&2
    printf '%s\n' "${v:-$default}"
  fi
}

wt_yesno() { # title prompt -> 0 yes / 1 no
  if [ "$have_whiptail" = "1" ]; then
    whiptail --title "$1" --yesno "$2" 12 68
  else
    local ans
    read -r -p "$2 [Y/n]: " ans || true
    [[ -z "$ans" || "$ans" =~ ^[Yy] ]]
  fi
}

edit_settings() {
  while true; do
    local choice
    local tail_label="Host Tailscale Serve"
    [ "$TAILSCALE_SERVE" = "1" ] && tail_label="Host Tailscale Serve: ON" || tail_label="Host Tailscale Serve: OFF"
    local priv_label="Unprivileged LXC"
    [ "$UNPRIVILEGED" = "1" ] && priv_label="Unprivileged LXC: YES" || priv_label="Unprivileged LXC: NO"
    local net_label="Network"
    if [ "$IP" = "dhcp" ]; then net_label="Network: DHCP"; else net_label="Network: $IP gw $GATEWAY"; fi
    local auth_label="Root auth"
    if [ -n "$SSH_KEY" ]; then auth_label="Root auth: SSH key"; elif [ -n "$ROOT_PASSWORD" ]; then auth_label="Root auth: password"; else auth_label="Root auth: generate password"; fi
    local groq_label="Groq API key"
    [ -n "$GROQ_API_KEY" ] && groq_label="Groq API key: set" || groq_label="Groq API key: empty"
    local oc_label="OpenCode Go API key"
    [ -n "$OPENCODE_API_KEY" ] && oc_label="OpenCode Go API key: set" || oc_label="OpenCode Go API key: empty"

    if [ "$have_whiptail" = "1" ]; then
      choice="$(whiptail --title "Lecture Notes — install settings" --menu "Choose a value to edit (all values are yours):" 24 78 14 \
        "1" "CT ID: $CTID" \
        "2" "Hostname: $CT_HOSTNAME" \
        "3" "CPU cores: $CPU" \
        "4" "RAM MB: $RAM" \
        "5" "Swap MB: $SWAP" \
        "6" "Disk GB: $DISK" \
        "7" "Storage: $STORAGE (templates: $TEMPLATE_STORAGE)" \
        "8" "Bridge: $BRIDGE" \
        "9" "$net_label" \
        "10" "$auth_label" \
        "11" "$priv_label" \
        "12" "App port: $APP_PORT" \
        "13" "$tail_label" \
        "14" "$groq_label" \
        "15" "$oc_label" \
        "16" "Confirm and install" \
        "0" "Cancel" \
        3>&1 1>&2 2>&3)" || exit 0
    else
      cat <<EOF
--- Lecture Notes settings ---
 1) CT ID: $CTID
 2) Hostname: $CT_HOSTNAME
 3) CPU: $CPU   4) RAM: $RAM   5) Swap: $SWAP   6) Disk: $DISK
 7) Storage: $STORAGE (templates: $TEMPLATE_STORAGE)   8) Bridge: $BRIDGE
 9) Network: $net_label
10) Root auth: $auth_label
11) $priv_label
12) App port: $APP_PORT
13) $tail_label
14) $groq_label
15) $oc_label
16) Confirm and install
 0) Cancel
EOF
      read -r -p "Choice: " choice || exit 0
    fi
    case "$choice" in
      1) CTID="$(wt_input "CT ID" "Container ID (next free suggestion: $(detect_next_ctid))" "$CTID")" ;;
      2) CT_HOSTNAME="$(wt_input "Hostname" "LXC hostname" "$CT_HOSTNAME")" ;;
      3) CPU="$(wt_input "CPU cores" "CPU cores (1-8)" "$CPU")" ;;
      4) RAM="$(wt_input "RAM MB" "RAM in MB (1024-16384)" "$RAM")" ;;
      5) SWAP="$(wt_input "Swap MB" "Swap in MB (0-8192)" "$SWAP")" ;;
      6) DISK="$(wt_input "Disk GB" "Disk in GB (8-256)" "$DISK")" ;;
      7)
        STORAGE="$(wt_input "Storage" "Rootfs storage (e.g. local-lvm, local-zfs)" "$STORAGE")"
        TEMPLATE_STORAGE="$(wt_input "Template storage" "Storage for LXC templates (vztmpl)" "$TEMPLATE_STORAGE")"
        ;;
      8) BRIDGE="$(wt_input "Bridge" "Network bridge (e.g. vmbr0)" "$BRIDGE")" ;;
      9)
        local mode
        mode="$(wt_input "Network mode" "dhcp or static" "$( [ "$IP" = "dhcp" ] && echo dhcp || echo static )")"
        if [ "$mode" = "dhcp" ]; then
          IP="dhcp"; GATEWAY=""
        else
          IP="$(wt_input "Static IP" "CIDR, e.g. 10.0.0.50/24" "$( [ "$IP" = "dhcp" ] && echo "10.0.0.50/24" || echo "$IP" )")"
          GATEWAY="$(wt_input "Gateway" "Gateway IP, e.g. 10.0.0.1" "$GATEWAY")"
          DNS="$(wt_input "DNS" "DNS server" "${DNS:-1.1.1.1}")"
        fi
        ;;
      10)
        local amode
        amode="$(wt_input "Root auth" "password, key or generate" "$(root_auth_mode)")"
        case "$amode" in
          password) ROOT_PASSWORD="$(wt_password "Root password" "Root password for the LXC" "")"; SSH_KEY="" ;;
          key) SSH_KEY="$(wt_input "SSH public key" "Paste an ssh-ed25519/ssh-rsa public key" "$SSH_KEY")"; ROOT_PASSWORD="" ;;
          *) ROOT_PASSWORD=""; SSH_KEY="" ;;
        esac
        ;;
      11) if wt_yesno "Unprivileged LXC" "Run the container unprivileged? (recommended: Yes)"; then UNPRIVILEGED=1; else UNPRIVILEGED=0; fi ;;
      12) APP_PORT="$(wt_input "App port" "HTTP port inside LXC (default 8000)" "$APP_PORT")" ;;
      13) if wt_yesno "Host Tailscale Serve" "Configure host-side 'tailscale serve' to proxy to this LXC? (Tailscale runs on the Proxmox host)"; then TAILSCALE_SERVE=1; else TAILSCALE_SERVE=0; fi ;;
      14) GROQ_API_KEY="$(wt_password "Groq API key" "Groq Whisper API key (leave empty to set later in /etc/lecture-notes.env)" "$GROQ_API_KEY")" ;;
      15) OPENCODE_API_KEY="$(wt_password "OpenCode Go API key" "OpenCode Go API key (leave empty to set later)" "$OPENCODE_API_KEY")" ;;
      16) return 0 ;;
      0) exit 0 ;;
    esac
  done
}

if [ "$NONINTERACTIVE" != "1" ]; then
  # welcome / detection screen
  if [ "$have_whiptail" = "1" ]; then
    whiptail --title "Lecture Notes — installer" --msgbox "Proxmox $(pveversion 2>/dev/null || echo 'not detected')\nNext free CT ID: $(detect_next_ctid)\nBridge: $BRIDGE\nStorage: $STORAGE\n\nYou will set all values yourself on the next screen." 16 72 || true
  fi
  edit_settings
fi

# ---------------------------------------------------------------- validate / summary
if ! [[ "$CTID" =~ ^[0-9]+$ ]] || [ "$CTID" -lt 100 ] || [ "$CTID" -gt 999999999 ]; then die "CT ID must be an integer >= 100"; fi
[[ "$CT_HOSTNAME" =~ ^[A-Za-z0-9][A-Za-z0-9-]{0,62}$ ]] || die "hostname must be 1-63 letters, digits or hyphens"
if ! [[ "$CPU" =~ ^[0-9]+$ ]] || [ "$CPU" -lt 1 ] || [ "$CPU" -gt 64 ]; then die "CPU must be an integer between 1 and 64"; fi
if ! [[ "$RAM" =~ ^[0-9]+$ ]] || [ "$RAM" -lt 512 ] || [ "$RAM" -gt 131072 ]; then die "RAM must be between 512 and 131072 MB"; fi
if ! [[ "$SWAP" =~ ^[0-9]+$ ]] || [ "$SWAP" -gt 65536 ]; then die "SWAP must be between 0 and 65536 MB"; fi
if ! [[ "$DISK" =~ ^[0-9]+$ ]] || [ "$DISK" -lt 4 ] || [ "$DISK" -gt 4096 ]; then die "DISK must be between 4 and 4096 GB"; fi
if ! [[ "$APP_PORT" =~ ^[0-9]+$ ]] || [ "$APP_PORT" -lt 1 ] || [ "$APP_PORT" -gt 65535 ]; then die "APP_PORT must be an integer between 1 and 65535"; fi
[ -n "$STORAGE" ] || die "STORAGE is empty"
[ -n "$TEMPLATE_STORAGE" ] || die "TEMPLATE_STORAGE is empty"
[ -n "$BRIDGE" ] || die "BRIDGE is empty"
if [ "$IP" != "dhcp" ]; then
  [[ "$IP" =~ ^[0-9A-Fa-f:.]+/[0-9]{1,3}$ ]] || die "static IP must be CIDR, e.g. 10.0.0.50/24"
  [ -n "$GATEWAY" ] || die "GATEWAY is required for a static IP"
  [[ "$GATEWAY" =~ ^[0-9A-Fa-f:.]+$ ]] || die "GATEWAY must be an IP address"
  [ -n "$DNS" ] || DNS="1.1.1.1"
fi

if [ "$DRY_RUN" != "1" ]; then
  if pct status "$CTID" >/dev/null 2>&1; then
    die "CT $CTID already exists — choose another ID (the installer never overwrites containers)"
  fi
fi

# resource guard
if [ "$DRY_RUN" != "1" ] && [ "$FORCE" != "1" ]; then
  avail_kb="$(awk '/MemAvailable:/ {print $2}' /proc/meminfo 2>/dev/null || echo 0)"
  avail_mb=$((avail_kb / 1024))
  host_cpu="$(nproc 2>/dev/null || echo 1)"
  if [ "$RAM" -gt "$avail_mb" ] || [ "$CPU" -gt "$host_cpu" ]; then
    warn "Requested ${CPU} vCPU / ${RAM} MB RAM, host has ${host_cpu} CPU / ${avail_mb} MB available."
    if [ "$NONINTERACTIVE" = "1" ]; then
      die "resource guard failed (set FORCE=1 to override)"
    fi
    wt_yesno "Resource guard" "Requested ${CPU} vCPU / ${RAM} MB RAM exceeds available (${host_cpu} vCPU / ${avail_mb} MB free). Continue anyway?" || exit 1
  fi
fi

net_config="ip=$IP"
if [ "$IP" != "dhcp" ]; then
  [ -n "$GATEWAY" ] && net_config="$net_config,gw=$GATEWAY"
fi

TEMPLATE_REF=""
if [ "$DRY_RUN" != "1" ]; then
  TEMPLATE_REF="$(ensure_template "$TEMPLATE_STORAGE")"
  if [ -z "$TEMPLATE_REF" ]; then
    if [ -n "$TEMPLATE" ]; then
      TEMPLATE_REF="$TEMPLATE"
    else
      die "No Debian 12/13 template available in $TEMPLATE_STORAGE and auto-download failed. Download one with 'pveam update && pveam available --section system | grep debian-1' then pveam download $TEMPLATE_STORAGE <template>."
    fi
  fi
  if [[ "$TEMPLATE_REF" != */* ]]; then TEMPLATE_REF="${TEMPLATE_STORAGE}:vztmpl/${TEMPLATE_REF}"; fi
fi

summary="CT ID: $CTID
Hostname: $CT_HOSTNAME
CPU / RAM / Swap: $CPU vCPU / $RAM MB / $SWAP MB
Disk / Storage: $DISK GB on $STORAGE (templates: $TEMPLATE_STORAGE)
Bridge / Network: $BRIDGE / $net_config
Root auth: $(root_auth_label)
Unprivileged: $UNPRIVILEGED
App port: $APP_PORT
Host Tailscale Serve: $TAILSCALE_SERVE
Groq key: $( [ -n "$GROQ_API_KEY" ] && echo set || echo empty )
OpenCode Go key: $( [ -n "$OPENCODE_API_KEY" ] && echo set || echo empty )"

if [ "$DRY_RUN" = "1" ]; then
  printf 'DRY RUN — no changes made\n%s\nTemplate: %s\n' "$summary" "${TEMPLATE_REF:-<auto>}"
  exit 0
fi

if [ "$NONINTERACTIVE" != "1" ] && [ "$have_whiptail" = "1" ]; then
  whiptail --title "Confirm install" --yesno "$summary\n\nCreate this container and install Lecture Notes?" 24 78 || exit 0
fi

log "Creating LXC $CTID ($CT_HOSTNAME)"
pct_args=(
  "$CTID" "$TEMPLATE_REF"
  --hostname "$CT_HOSTNAME"
  --cores "$CPU"
  --memory "$RAM"
  --swap "$SWAP"
  --rootfs "${STORAGE}:${DISK}"
  --unprivileged "$UNPRIVILEGED"
  --features "nesting=1,keyctl=1"
  --net0 "name=eth0,bridge=${BRIDGE},${net_config}"
  --ostype debian
  --onboot 1
)
[ -n "$DNS" ] && pct_args+=(--nameserver "$DNS")
if [ -n "$SSH_KEY" ]; then
  SSH_KEY_TMP="$(mktemp)"
  chmod 0600 "$SSH_KEY_TMP"
  printf '%s\n' "$SSH_KEY" > "$SSH_KEY_TMP"
  pct_args+=(--ssh-public-keys "$SSH_KEY_TMP")
elif [ -n "$ROOT_PASSWORD" ]; then
  pct_args+=(--password "$ROOT_PASSWORD")
else
  ROOT_PASSWORD_GENERATED="$(python3 -c 'import secrets; print(secrets.token_urlsafe(16))' 2>/dev/null || openssl rand -base64 16)"
  pct_args+=(--password "$ROOT_PASSWORD_GENERATED")
fi

pct create "${pct_args[@]}"
if [ -n "$SSH_KEY_TMP" ]; then rm -f "$SSH_KEY_TMP"; SSH_KEY_TMP=""; fi

log "Starting CT $CTID"
pct start "$CTID"

log "Waiting for container to come online..."
for _ in $(seq 1 60); do
  if pct exec "$CTID" -- true >/dev/null 2>&1; then break; fi
  sleep 2
done
pct exec "$CTID" -- true >/dev/null 2>&1 || die "container $CTID did not start"
# wait for network / apt
for _ in $(seq 1 30); do
  if pct exec "$CTID" -- bash -c 'getent hosts deb.debian.org >/dev/null 2>&1 || getent hosts archive.ubuntu.com >/dev/null 2>&1'; then break; fi
  sleep 2
done

# get install script (prefer local repo if present)
install_script=""
if [ -n "$SCRIPT_DIR" ] && [ -f "$SCRIPT_DIR/../install/lecture-notes-install.sh" ]; then
  install_script="$SCRIPT_DIR/../install/lecture-notes-install.sh"
else
  INSTALL_SCRIPT_TMP="$(mktemp)"
  install_script="$INSTALL_SCRIPT_TMP"
  curl -fsSL "$RAW_BASE/scripts/install/lecture-notes-install.sh" -o "$install_script"
fi
log "Copying installer into CT"
pct push "$CTID" "$install_script" /root/lecture-notes-install.sh
pct exec "$CTID" -- chmod 0755 /root/lecture-notes-install.sh

# Write installer env inside CT (keys passed via a private temp file, not argv)
log "Writing installer configuration inside CT"
HOST_INSTALL_ENV="$(mktemp /tmp/lecture-notes-install.XXXXXX.env)"
chmod 0600 "$HOST_INSTALL_ENV"
{
  echo "REPO_URL=$REPO_URL"
  echo "BRANCH=$BRANCH"
  echo "APP_PORT=$APP_PORT"
  echo "GROQ_API_KEY=$GROQ_API_KEY"
  echo "OPENCODE_API_KEY=$OPENCODE_API_KEY"
  echo "NONINTERACTIVE=1"
  echo "INSTALL_PDF=1"
} > "$HOST_INSTALL_ENV"
pct push "$CTID" "$HOST_INSTALL_ENV" /root/lecture-notes-install.env
pct exec "$CTID" -- chmod 0600 /root/lecture-notes-install.env
rm -f "$HOST_INSTALL_ENV"
HOST_INSTALL_ENV=""

log "Installing Lecture Notes inside CT $CTID (this takes a few minutes)..."
if ! install_out="$(pct exec "$CTID" -- bash -c 'set -a; . /root/lecture-notes-install.env; set +a; bash /root/lecture-notes-install.sh' 2>&1)"; then
  printf '%s\n' "$install_out"
  # Never leave the temporary key file behind, even on failure.
  pct exec "$CTID" -- rm -f /root/lecture-notes-install.env /root/lecture-notes-install.sh 2>/dev/null || true
  die "installation inside CT failed"
fi
printf '%s\n' "$install_out"
# Remove temporary install config/script (contains keys) from the container
pct exec "$CTID" -- rm -f /root/lecture-notes-install.env /root/lecture-notes-install.sh 2>/dev/null || true

# get LXC IP
lxc_ip=""
if [ "$IP" != "dhcp" ]; then
  lxc_ip="${IP%%/*}"
else
  lxc_ip="$(pct exec "$CTID" -- bash -c "ip -4 -o addr show dev eth0 2>/dev/null | awk '{print \$4}' | cut -d/ -f1 | head -1" 2>/dev/null || true)"
fi
[ -n "$lxc_ip" ] || warn "could not determine LXC IP automatically"

url=""
if [ -n "$lxc_ip" ]; then
  url="http://${lxc_ip}:${APP_PORT}"
  if [ "$TAILSCALE_SERVE" = "1" ] && command -v tailscale >/dev/null 2>&1; then
    log "Configuring host Tailscale Serve → $url"
    if tailscale serve --bg "http://${lxc_ip}:${APP_PORT}"; then
      ts_url="$(tailscale serve status 2>/dev/null | grep -Eo 'https://[^ ]+' | head -1 || true)"
      [ -n "$ts_url" ] && url="$ts_url"
    else
      warn "tailscale serve failed; run manually: tailscale serve --bg http://${lxc_ip}:${APP_PORT}"
    fi
  elif [ "$TAILSCALE_SERVE" = "1" ]; then
    warn "Tailscale not found on host; run manually after install: tailscale serve --bg http://${lxc_ip}:${APP_PORT}"
  fi
elif [ "$TAILSCALE_SERVE" = "1" ]; then
  warn "Could not determine LXC IP; skipping host Tailscale Serve. Run manually once known: tailscale serve --bg http://<lxc-ip>:${APP_PORT}"
fi

# Store the effective public URL in the container env (shown in Settings/health)
if [ -n "$url" ]; then
  pct exec "$CTID" -- bash -c "sed -i 's|^LECTURE_NOTES_PUBLIC_URL=.*|LECTURE_NOTES_PUBLIC_URL=${url}|' /etc/lecture-notes.env && systemctl restart lecture-notes-web" 2>/dev/null || warn "could not update LECTURE_NOTES_PUBLIC_URL inside CT"
fi
if [ "$IP" = "dhcp" ] && [ "$TAILSCALE_SERVE" = "1" ] && [ -n "$url" ]; then
  warn "LXC uses DHCP: set a static IP or DHCP reservation so the host Tailscale Serve target ($url) stays valid after reboot."
fi

cat <<EOF

============================================================
 Lecture Notes LXC installed
============================================================
 Container : CT $CTID ($CT_HOSTNAME)
 URL       : ${url:-<could not determine — set LECTURE_NOTES_PUBLIC_URL in /etc/lecture-notes.env>}
${ROOT_PASSWORD_GENERATED:+ LXC root password: $ROOT_PASSWORD_GENERATED}
============================================================
Save the admin password and device token printed above — they are shown once.
Open $url in the browser, sign in, and paste the device token into the Android app.
============================================================
EOF
