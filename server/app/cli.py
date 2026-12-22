"""CLI for initialization, seeding and admin/device credentials."""

from __future__ import annotations

import argparse
import json
import secrets
import sys

from sqlalchemy import func, select

from . import config, security
from .db import init_db, session_scope
from .models import Device, Lecture, Subject, User
from .seed import seed_subjects


def ensure_admin(session, username: str | None = None, password: str | None = None):
    username = username or config.admin_username()
    existing = session.scalar(select(User).where(User.username == username))
    if existing is not None:
        return existing, None
    pwd = password or config.admin_password() or secrets.token_urlsafe(16)
    user = User(username=username, password_hash=security.hash_password(pwd))
    session.add(user)
    session.flush()
    return user, pwd


def create_device(session, name: str = "device"):
    token = security.generate_token()
    dev = Device(name=name or "device", token_hash=security.hash_token(token))
    session.add(dev)
    session.flush()
    return dev, token


def bootstrap(
    session,
    *,
    year: int | None = None,
    admin_username: str | None = None,
    admin_password: str | None = None,
    device_name: str | None = None,
) -> dict:
    year = year or config.seed_year()
    created_subjects = seed_subjects(session, year)
    target_username = admin_username or config.admin_username()
    admin_existed = session.scalar(select(User).where(User.username == target_username)) is not None
    admin, generated_password = ensure_admin(session, username=admin_username, password=admin_password)
    device_token = None
    if device_name:
        _dev, device_token = create_device(session, device_name)
    session.commit()
    return {
        "year": year,
        "subjects_created": created_subjects,
        "admin_username": admin.username,
        "admin_password": generated_password,
        "admin_created": not admin_existed,
        "device_name": device_name,
        "device_token": device_token,
    }


def main() -> None:
    ap = argparse.ArgumentParser(description="Lecture Notes CLI")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p_boot = sub.add_parser("bootstrap", help="init DB, seed 2026 subjects, create admin/device")
    p_boot.add_argument("--year", type=int, default=None)
    p_boot.add_argument("--admin-username", default=None)
    p_boot.add_argument("--admin-password", default=None)
    p_boot.add_argument("--device-name", default=None)
    p_boot.add_argument("--json", action="store_true")
    p_init = sub.add_parser("init-db", help="create database tables")
    p_seed = sub.add_parser("seed", help="seed 2026 subjects and teachers")
    p_seed.add_argument("--year", type=int, default=None)
    p_admin = sub.add_parser("create-admin", help="create/reset admin user")
    p_admin.add_argument("--username", default=None)
    p_admin.add_argument("--password", default=None)
    p_admin.add_argument("--reset", action="store_true")
    p_dev = sub.add_parser("create-device", help="create a device API token (shown once)")
    p_dev.add_argument("--name", default="device")
    p_stats = sub.add_parser("stats", help="print basic DB counts")
    args = ap.parse_args()

    if args.cmd == "init-db":
        init_db()
        print("database initialized")
        return

    init_db()
    if args.cmd == "seed":
        with session_scope() as session:
            n = seed_subjects(session, args.year or config.seed_year())
        print(f"seeded subjects (new: {n})")
    elif args.cmd == "bootstrap":
        with session_scope() as session:
            info = bootstrap(
                session,
                year=args.year,
                admin_username=args.admin_username,
                admin_password=args.admin_password,
                device_name=args.device_name,
            )
        if args.json:
            print(json.dumps(info, ensure_ascii=False))
        else:
            print(f"ADMIN_USER={info['admin_username']}")
            print(f"ADMIN_CREATED={1 if info.get('admin_created') else 0}")
            if info.get("admin_password"):
                print(f"ADMIN_PASSWORD={info['admin_password']}")
            if info.get("device_token"):
                print(f"DEVICE_TOKEN={info['device_token']}")
            print(f"SUBJECTS_CREATED={info['subjects_created']}")
    elif args.cmd == "create-admin":
        with session_scope() as session:
            username = args.username or config.admin_username()
            existing = session.scalar(select(User).where(User.username == username))
            pwd = args.password or secrets.token_urlsafe(16)
            if existing is None:
                session.add(User(username=username, password_hash=security.hash_password(pwd)))
                print(f"ADMIN_USER={username}")
                print(f"ADMIN_PASSWORD={pwd}")
            elif args.reset:
                existing.password_hash = security.hash_password(pwd)
                print(f"ADMIN_USER={username} (password reset)")
                print(f"ADMIN_PASSWORD={pwd}")
            else:
                print(f"admin user {username!r} already exists (use --reset to change password)")
                sys.exit(1)
    elif args.cmd == "create-device":
        with session_scope() as session:
            dev, token = create_device(session, args.name)
            print(f"DEVICE_ID={dev.id}")
            print(f"DEVICE_TOKEN={token}")
    elif args.cmd == "stats":
        with session_scope() as session:
            print(
                json.dumps(
                    {
                        "users": session.scalar(select(func.count()).select_from(User)),
                        "subjects": session.scalar(select(func.count()).select_from(Subject)),
                        "lectures": session.scalar(select(func.count()).select_from(Lecture)),
                        "devices": session.scalar(select(func.count()).select_from(Device)),
                    },
                    ensure_ascii=False,
                )
            )


if __name__ == "__main__":
    main()
