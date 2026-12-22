# Installers

## One-line Proxmox LXC installer (recommended)

On the **Proxmox host** as root:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

It opens a **custom whiptail settings screen** where you set everything yourself:

- CT ID (next free suggested), hostname
- CPU cores, RAM MB, swap MB, disk GB
- rootfs storage + template storage (auto-detected, editable)
- bridge, network (DHCP or static CIDR/gateway/DNS)
- root auth (password / SSH key / generate)
- app port (default 8000)
- host-side Tailscale Serve (`tailscale serve --bg http://<lxc-ip>:8000`) — Tailscale is expected on the Proxmox host, not in the LXC
- optional Groq API key and OpenCode Go API key (can also be added later to `/etc/lecture-notes.env`)

It creates an unprivileged Debian LXC (`nesting=1,keyctl=1`, no `/dev/net/tun` needed), pushes the portable installer inside, seeds the 14 subjects for 2026 with their main teachers, creates the admin user + first device token, installs systemd services (`lecture-notes-web`, `lecture-notes-worker`), and prints the URL, admin password and device token once.

### Non-interactive overrides

```bash
CTID=107 CT_HOSTNAME=lecture-notes CPU=2 RAM=2048 SWAP=2048 DISK=32 \
STORAGE=local-lvm TEMPLATE_STORAGE=local BRIDGE=vmbr0 IP=dhcp \
APP_PORT=8000 TAILSCALE_SERVE=1 NONINTERACTIVE=1 \
GROQ_API_KEY=... OPENCODE_API_KEY=... \
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

Dry-run without changing anything:

```bash
DRY_RUN=1 NONINTERACTIVE=1 CTID=107 bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

The installer validates CT ID / CPU / RAM / swap / disk / port / hostname / static CIDR+gateway, supports Debian 12 or 13 templates (prefers 13), cleans up temporary key files on exit (including failures), and stores the effective public URL in `/etc/lecture-notes.env` (shown in Settings/health). If the LXC uses DHCP with host Tailscale Serve, set a static IP or DHCP reservation so the proxy target stays valid after reboot.

Useful env vars: `CTID`, `CT_HOSTNAME`, `CPU`, `RAM`, `SWAP`, `DISK`, `STORAGE`, `TEMPLATE_STORAGE`, `BRIDGE`, `IP` (`dhcp` or CIDR), `GATEWAY`, `DNS`, `ROOT_PASSWORD`, `SSH_KEY`, `UNPRIVILEGED`, `APP_PORT`, `TAILSCALE_SERVE=1|0`, `GROQ_API_KEY`, `OPENCODE_API_KEY`, `NONINTERACTIVE=1`, `FORCE=1`, `DRY_RUN=1`, `TEMPLATE`, `REPO_URL`, `BRANCH`.

## Portable install (existing LXC, VM, bare metal)

On any Debian/Ubuntu host with systemd (no Proxmox dependency):

```bash
curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/install/lecture-notes-install.sh -o /tmp/lecture-notes-install.sh
sudo GROQ_API_KEY=... OPENCODE_API_KEY=... bash /tmp/lecture-notes-install.sh
```

- App: `/opt/lecture-notes` (server + phase0 + venv)
- Data: `/var/lib/lecture-notes` (documents, lectures, SQLite)
- Env: `/etc/lecture-notes.env` (mode 0600, root:root; systemd injects it, the app tolerates being unable to open it). On rerun, managed keys are updated and unmanaged/user-added settings (e.g. `LECTURE_NOTES_FACTCHECK`, upload limits, custom base URL) are preserved.
- Services: `lecture-notes-web.service`, `lecture-notes-worker.service`
- Port: 8000 (configurable via `APP_PORT`)
- Optional PDF: `INSTALL_PDF=1` installs LibreOffice Writer + Comfortaa; `INSTALL_PDF=0` skips (DOCX/HTML still work)

After install, open the printed URL, log in with the admin password, create/copy a device token in **Settings**, and paste the server URL + token into the Android app (or into the Android onboarding step). The installer waits for `/api/health` (HTTP 503 when the DB is down) and checks that both systemd units are active; rerunning it restarts the services with the new code/env/port.

If keys were left empty, edit `/etc/lecture-notes.env` and run:

```bash
systemctl restart lecture-notes-web lecture-notes-worker
```

## Host Tailscale Serve

Tailscale runs on the Proxmox host. Expose the LXC without public ports:

```bash
tailscale serve --bg http://<lxc-ip>:8000
```

Then use `https://<host>.<tailnet>.ts.net` as the server URL in the Android app. Enable MagicDNS + HTTPS certificates in the Tailscale admin console first.

## Update

```bash
sudo bash /path/to/scripts/update.sh
```

Pulls the latest `main` code, updates Python dependencies, applies schema/seed, refreshes the systemd units, restarts services and verifies web health + worker active (exits non-zero on failure). Data, documents, env and the database are preserved. If a release adds new OS packages, rerun the portable installer (it preserves data/env). Use `DRY_RUN=1` to preview.

## Checks

All three scripts are LF-only and pass `bash -n` and `shellcheck` (default severity, 0 findings). Dry-runs verified:

```bash
DRY_RUN=1 NONINTERACTIVE=1 CTID=107 bash scripts/ct/lecture-notes.sh
INSTALL_DRY_RUN=1 NONINTERACTIVE=1 bash scripts/install/lecture-notes-install.sh
mkdir -p /tmp/fake-app/server /tmp/fake-app/phase0
APP_DIR=/tmp/fake-app ENV_FILE=/tmp/fake-app.env DRY_RUN=1 bash scripts/update.sh
```

## Files

```text
scripts/
  ct/lecture-notes.sh              # Proxmox host TUI + create CT + install + host Tailscale Serve
  install/lecture-notes-install.sh # portable Debian/Ubuntu installer
  update.sh                        # update app code + restart (preserves data)
```
