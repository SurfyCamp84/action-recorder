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
- optional Groq API key and OpenCode Go API key (can also be added later to `/etc/lecture-notes.env`)

It creates an unprivileged Debian LXC (`nesting=1,keyctl=1`), pushes the portable installer inside, seeds the 14 subjects for 2026 with their main teachers, creates the admin user + first device token, installs systemd services (`lecture-notes-web`, `lecture-notes-worker`), and prints the LAN URL (`http://<lxc-ip>:8000`), admin password and device token once. The service is **plain HTTP** — no Tailscale or built-in HTTPS; put your own reverse proxy + certificate in front.

### Non-interactive overrides

```bash
CTID=107 CT_HOSTNAME=lecture-notes CPU=2 RAM=2048 SWAP=2048 DISK=32 \
STORAGE=local-lvm TEMPLATE_STORAGE=local BRIDGE=vmbr0 IP=dhcp \
APP_PORT=8000 NONINTERACTIVE=1 \
GROQ_API_KEY=... OPENCODE_API_KEY=... \
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

Dry-run without changing anything:

```bash
DRY_RUN=1 NONINTERACTIVE=1 CTID=107 bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

The installer validates CT ID / CPU / RAM / swap / disk / port / hostname / static CIDR+gateway, supports Debian 12 or 13 templates (prefers 13), cleans up temporary key files on exit (including failures), and stores the LAN URL (or optional `PUBLIC_URL`) in `/etc/lecture-notes.env` for display in Settings/health. If the LXC uses DHCP, set a static IP or DHCP reservation so your reverse proxy target stays valid after reboot.

Useful env vars: `CTID`, `CT_HOSTNAME`, `CPU`, `RAM`, `SWAP`, `DISK`, `STORAGE`, `TEMPLATE_STORAGE`, `BRIDGE`, `IP` (`dhcp` or CIDR), `GATEWAY`, `DNS`, `ROOT_PASSWORD`, `SSH_KEY`, `UNPRIVILEGED`, `APP_PORT`, `PUBLIC_URL` (optional display URL), `GROQ_API_KEY`, `OPENCODE_API_KEY`, `NONINTERACTIVE=1`, `FORCE=1`, `DRY_RUN=1`, `TEMPLATE`, `REPO_URL`, `BRANCH`.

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

## Reverse proxy / HTTPS (bring your own)

The service listens as **plain HTTP** on `http://<lxc-ip>:8000` (Uvicorn bound to `0.0.0.0`, port `APP_PORT`). Point your own reverse proxy and HTTPS certificate at it, for example Caddy:

```caddyfile
notes.example.com {
    reverse_proxy 192.168.1.50:8000
}
```

or nginx:

```nginx
server {
    listen 443 ssl http2;
    server_name notes.example.com;
    # ssl_certificate ...; ssl_certificate_key ...;
    location / {
        proxy_pass http://192.168.1.50:8000;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Real-IP $remote_addr;
        client_max_body_size 250m;
    }
}
```

Uvicorn runs with `--proxy-headers --forwarded-allow-ips=*`, so forwarded protocol/host headers are honored and the login cookie becomes `Secure` when your proxy terminates HTTPS. Use `https://notes.example.com` (or the direct `http://192.168.x.x:8000` on LAN) in the Android app.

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
  ct/lecture-notes.sh              # Proxmox host TUI + create CT + install (plain HTTP on LAN)
  install/lecture-notes-install.sh # portable Debian/Ubuntu installer
  update.sh                        # update app code + restart (preserves data)
```
