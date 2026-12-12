#!/usr/bin/env python3
"""ProManage SPEC-scale load probe (standalone; not part of mvn verify).

Three limits apply to the seeding phase:

* ``app.security.login-rate-limit.max-attempts`` (default 10/minute) -
  environment ``APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS``.
* ``app.security.endpoint-rate-limits.activate.max`` (default 20/hour per IP) -
  environment ``APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX``.
* ``app.security.endpoint-rate-limits.ws-ticket.max`` (default 30/minute per IP) -
  environment ``APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX``.

An older probe used ``APP_AUTH_LOGIN_RATE_LIMIT_MAX_ATTEMPTS``, which does not bind
to any property. Start the Compose backend with raised limits before running:

    APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS=1000 \
    APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX=1000 \
    APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX=1000 \
        docker compose -f deploy/docker-compose.yml up -d --build backend

``deploy/docker-compose.yml`` forwards the variables only when they are set, so the
production defaults are unchanged.

The probe fails when the intended workload is not delivered. It does not hide
WebSocket errors, NOT_FOUND frames, duplicates or lost messages.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import hashlib
import hmac
import json
import os
import platform
import re
import statistics
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

WS_USERS = 120
TEAMS = 30
EMPLOYEES = 200
WEBHOOKS_PER_MIN = 100
MAX_LOSS_PCT = 1.0


class ProbeError(RuntimeError):
    pass


# --------------------------------------------------------------------------- #
# HTTP helpers
# --------------------------------------------------------------------------- #

def request(
    base_url: str,
    path: str,
    method: str = "GET",
    body: bytes | dict | None = None,
    headers: dict[str, str] | None = None,
    timeout: int = 30,
) -> tuple[int, bytes]:
    hdrs = dict(headers or {})
    if isinstance(body, dict):
        body = json.dumps(body).encode()
        hdrs.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(base_url + path, data=body, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


def expect(res: tuple[int, bytes], want: int | tuple[int, ...], what: str) -> bytes:
    wanted = want if isinstance(want, tuple) else (want,)
    status, raw = res
    if status not in wanted:
        raise ProbeError(f"{what}: HTTP {status}, body={raw[:300]!r}")
    return raw


def bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


# --------------------------------------------------------------------------- #
# Mailpit seeding helpers
# --------------------------------------------------------------------------- #

def mailpit_messages(mailpit_url: str) -> list[dict]:
    raw = expect(request(mailpit_url, "/api/v1/messages?limit=500"), 200, "mailpit list")
    return json.loads(raw).get("messages", [])


def mailpit_token(mailpit_url: str, email: str, timeout: float = 180.0) -> str:
    deadline = time.time() + timeout
    target = email.lower()
    while time.time() < deadline:
        for message in mailpit_messages(mailpit_url):
            recipients = [str(to.get("Address", "")).lower() for to in message.get("To", [])]
            if target not in recipients:
                continue
            raw = expect(
                request(mailpit_url, f"/api/v1/message/{message['ID']}"), 200, "mailpit detail"
            )
            text = json.loads(raw).get("Text", "")
            hit = re.search(r"^([A-Za-z0-9_-]{24,})\s*$", text, re.M)
            if hit is None:
                hit = re.search(r"([A-Za-z0-9_-]{24,})", text)
            if hit:
                return hit.group(1)
        time.sleep(1.0)
    raise ProbeError(f"No activation token for {email} after {timeout:.0f}s")


def activate_and_login(
    base_url: str, mailpit_url: str, email: str, password: str, full_name: str | None = None
) -> str:
    token = mailpit_token(mailpit_url, email)
    body: dict[str, object] = {"token": token, "password": password}
    if full_name:
        body["fullName"] = full_name
    expect(request(base_url, "/api/v1/auth/activate", "POST", body), 200, f"activate {email}")
    raw = expect(
        request(base_url, "/api/v1/auth/login", "POST", {"email": email, "password": password}),
        200,
        f"login {email}",
    )
    return json.loads(raw)["accessToken"]


# --------------------------------------------------------------------------- #
# Seeding
# --------------------------------------------------------------------------- #

def seed_spec_data(
    base_url: str, mailpit_url: str, pm_password: str
) -> tuple[str, list[dict], list[str], dict[str, str], str, str]:
    pm_token = activate_and_login(
        base_url, mailpit_url, "pm@promanage.local", pm_password, "Load PM"
    )
    pm_hdr = bearer(pm_token)
    expect(
        request(
            base_url,
            "/api/v1/projects",
            "POST",
            {"name": "Load Proj", "slug": "load-proj"},
            pm_hdr,
        ),
        (200, 201),
        "create project",
    )

    print(f"SEED: creating {EMPLOYEES} employees and inviting {WS_USERS}", flush=True)
    employees: list[tuple[str, str]] = []
    for i in range(EMPLOYEES):
        email = f"load{i:03d}@promanage.local"
        raw = expect(
            request(
                base_url,
                "/api/v1/employees",
                "POST",
                {"email": email, "fullName": f"Load {i:03d}", "jobTitle": "Engineer"},
                pm_hdr,
            ),
            201,
            f"create employee {i}",
        )
        employees.append((json.loads(raw)["id"], email))
        if i < WS_USERS:
            expect(
                request(
                    base_url, f"/api/v1/employees/{employees[-1][0]}/invite", "POST", {}, pm_hdr
                ),
                (200, 201, 202),
                f"invite employee {i}",
            )

    # Wait for every invite, then activate and log in exactly once per user.
    print("SEED: waiting for activation tokens and logging in users", flush=True)
    users: list[dict] = []
    for i, (employee_id, email) in enumerate(employees[:WS_USERS]):
        token = activate_and_login(base_url, mailpit_url, email, "UserPass123!")
        users.append({"employee_id": employee_id, "email": email, "token": token, "hdr": bearer(token)})
        if (i + 1) % 30 == 0:
            print(f"SEED: {i + 1}/{WS_USERS} users active", flush=True)
    if len(users) != WS_USERS:
        raise ProbeError(f"expected {WS_USERS} active users, got {len(users)}")

    print(f"SEED: creating {TEAMS} teams and assigning 4 members each", flush=True)
    team_ids: list[str] = []
    for t in range(TEAMS):
        raw = expect(
            request(
                base_url,
                "/api/v1/teams",
                "POST",
                {"name": f"Load Team {t:02d}", "slug": f"load-team-{t:02d}"},
                pm_hdr,
            ),
            201,
            f"create team {t}",
        )
        team_ids.append(json.loads(raw)["id"])

    for i, user in enumerate(users):
        expect(
            request(
                base_url,
                f"/api/v1/teams/{team_ids[i % TEAMS]}/members",
                "POST",
                {"employeeId": user["employee_id"], "role": "ENGINEER"},
                pm_hdr,
            ),
            (200, 201),
            f"add user {i} to team",
        )

    raw = expect(
        request(
            base_url,
            "/api/v1/github/connections",
            "POST",
            {"name": "Load Conn", "notifyUnassignedRepoEvents": False},
            pm_hdr,
        ),
        (200, 201),
        "create github connection",
    )
    conn = json.loads(raw)
    cid = conn["connection"]["id"]
    wh_secret = conn["secret"]
    raw = expect(
        request(
            base_url,
            f"/api/v1/github/connections/{cid}/repositories",
            "POST",
            {"githubRepoId": 1, "fullName": "acme/load"},
            pm_hdr,
        ),
        (200, 201),
        "register repo",
    )
    rid = json.loads(raw)["id"]
    expect(
        request(
            base_url,
            f"/api/v1/github/repositories/{rid}/mappings/{team_ids[0]}",
            "PUT",
            {"eventTypes": ["push"]},
            pm_hdr,
        ),
        (200, 201),
        "add mapping",
    )

    return pm_token, users, team_ids, cid, wh_secret


def wait_for_room_membership(
    base_url: str, users: list[dict], team_ids: list[str], timeout: float = 180.0
) -> dict[str, str]:
    """Block until every user sees the team room they will send to."""
    intended_team = {u["email"]: team_ids[i % TEAMS] for i, u in enumerate(users)}
    expected_members = WS_USERS // TEAMS
    deadline = time.time() + timeout
    last_state = ""
    while time.time() < deadline:
        room_by_team: dict[str, tuple[str, int]] = {}
        missing: list[str] = []
        for user in users:
            status, raw = request(base_url, "/api/v1/chats?page=0&size=50", headers=user["hdr"])
            if status != 200:
                missing.append(f"{user['email']}(https {status})")
                continue
            wanted_team = intended_team[user["email"]]
            hit = next(
                (
                    room
                    for room in json.loads(raw)
                    if room.get("roomType") == "TEAM" and str(room.get("teamId")) == wanted_team
                ),
                None,
            )
            if hit is None:
                missing.append(user["email"])
                continue
            user["room_id"] = str(hit["id"])
            room_by_team[wanted_team] = (str(hit["id"]), int(hit.get("memberCount", 0)))
        state = f"{len(users) - len(missing)}/{len(users)} users have their room; missing={missing[:3]}"
        if not missing and len(room_by_team) == TEAMS:
            counts = sorted({count for _, count in room_by_team.values()})
            # The room also holds the project manager, so the count must be at
            # least the four engineers and must be the same for every room.
            if len(counts) == 1 and counts[0] >= expected_members:
                print(f"SEED: all {len(room_by_team)} team rooms have {counts[0]} members", flush=True)
                return {team: room_id for team, (room_id, _) in room_by_team.items()}
            state = f"room member counts differ or are too small: {counts}"
        if state != last_state:
            print(f"SEED: {state}", flush=True)
            last_state = state
        time.sleep(3.0)
    raise ProbeError(f"chat membership did not reconcile: {last_state}")


# --------------------------------------------------------------------------- #
# WebSocket framing
# --------------------------------------------------------------------------- #

async def ws_send_text(writer, text: str) -> None:
    await ws_send_frame(writer, 0x1, text.encode())


async def ws_send_frame(writer, opcode: int, data: bytes) -> None:
    mask = os.urandom(4)
    header = bytearray([0x80 | opcode])
    if len(data) < 126:
        header.append(0x80 | len(data))
    elif len(data) < 65536:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", len(data)))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", len(data)))
    header.extend(mask)
    writer.write(bytes(header) + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))
    await writer.drain()


async def ws_read_frame(reader) -> tuple[int, bytes] | None:
    try:
        head = await reader.readexactly(2)
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        return None
    opcode = head[0] & 0x0F
    length = head[1] & 0x7F
    try:
        if length == 126:
            length = struct.unpack("!H", await reader.readexactly(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", await reader.readexactly(8))[0]
        if head[1] & 0x80:
            mask = await reader.readexactly(4)
            payload = bytes(
                b ^ mask[i % 4] for i, b in enumerate(await reader.readexactly(length))
            )
        else:
            payload = await reader.readexactly(length)
    except (asyncio.IncompleteReadError, ConnectionError, OSError):
        return None
    return opcode, payload


def envelope(msg_type: str, payload: dict) -> str:
    return json.dumps(
        {
            "type": msg_type,
            "id": str(uuid.uuid4()),
            "ts": "2026-12-11T00:00:00Z",
            "payload": payload,
        }
    )


async def ws_connect(host: str, port: int) -> tuple[object, object]:
    reader, writer = await asyncio.open_connection(host, port)
    key = base64.b64encode(os.urandom(16)).decode()
    writer.write(
        (
            f"GET /ws/chat HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n"
        ).encode()
    )
    await writer.drain()
    head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=10.0)
    status_line = head.split(b"\r\n", 1)[0].decode(errors="replace")
    if " 101 " not in status_line:
        raise ProbeError(f"WebSocket upgrade refused: {status_line}")
    return reader, writer


async def await_type(reader, writer, wanted: str, timeout: float = 10.0):
    """Return (message, None) on success, (None, error_frame) on an error frame."""
    loop = asyncio.get_running_loop()
    deadline = loop.time() + timeout
    while loop.time() < deadline:
        try:
            frame = await asyncio.wait_for(
                ws_read_frame(reader), timeout=max(0.1, deadline - loop.time())
            )
        except asyncio.TimeoutError:
            return None, None
        if frame is None:
            return None, None
        opcode, data = frame
        if opcode == 0x9:
            await ws_send_frame(writer, 0xA, data)
            continue
        if opcode == 0x8:
            return None, None
        if opcode != 0x1:
            continue
        try:
            message = json.loads(data)
        except Exception:
            continue
        kind = message.get("type")
        if kind == "error":
            return None, message
        if kind == wanted:
            return message, None
    return None, None


# --------------------------------------------------------------------------- #
# Benchmark
# --------------------------------------------------------------------------- #

async def run_benchmark(
    base_url: str,
    pm_token: str,
    users: list[dict],
    cid: str,
    wh_secret: str,
    duration_sec: int,
    ws_rate: int,
    webhook_per_min: int,
    deploy_dir: str,
) -> int:
    parsed = urllib.parse.urlparse(base_url)
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or 8080

    print(
        f"WS_CONNECT: opening {len(users)} sessions and waiting for auth.ok + room.synced",
        flush=True,
    )
    sessions: list[dict] = []
    conn_failures = 0
    auth_failures = 0
    sync_failures = 0
    setup_errors: Counter[str] = Counter()

    for index, user in enumerate(users):
        try:
            raw = expect(
                request(base_url, "/api/v1/ws/ticket", "POST", {}, user["hdr"]),
                200,
                f"ws ticket {index}",
            )
            ticket = json.loads(raw)["ticket"]
            reader, writer = await ws_connect(host, port)
        except Exception as exc:  # transport, ticket or upgrade failure
            conn_failures += 1
            setup_errors[f"connect: {type(exc).__name__}"] += 1
            if conn_failures <= 5:
                print(f"WS_CONNECT: session {index} failed: {exc}", flush=True)
            continue

        try:
            await ws_send_text(writer, envelope("auth", {"ticket": ticket}))
            auth_ok, auth_error = await await_type(reader, writer, "auth.ok", timeout=10.0)
            if auth_ok is None:
                auth_failures += 1
                code = (auth_error or {}).get("payload", {}).get("code", "NO_AUTH_OK")
                setup_errors[f"auth: {code}"] += 1
                writer.close()
                continue

            await ws_send_text(
                writer, envelope("room.sync", {"roomId": user["room_id"], "afterSeq": 0})
            )
            sync_ok, sync_error = await await_type(reader, writer, "room.synced", timeout=15.0)
            if sync_ok is None:
                sync_failures += 1
                code = (sync_error or {}).get("payload", {}).get("code", "NO_ROOM_SYNCED")
                setup_errors[f"sync: {code}"] += 1
                if sync_failures <= 5:
                    print(f"WS_CONNECT: room sync failed for {user['email']}: {code}", flush=True)
                writer.close()
                continue
        except Exception as exc:
            sync_failures += 1
            setup_errors[f"sync: {type(exc).__name__}"] += 1
            writer.close()
            continue

        sessions.append(
            {
                "index": index,
                "email": user["email"],
                "room_id": user["room_id"],
                "reader": reader,
                "writer": writer,
                "seen": set(),
                "closed": False,
            }
        )
        if (index + 1) % 30 == 0:
            print(f"WS_CONNECT: {index + 1}/{len(users)} processed, ready={len(sessions)}", flush=True)

    print(
        f"WS_READY: expected={len(users)} ready={len(sessions)} connect_failures={conn_failures} "
        f"auth_failures={auth_failures} sync_failures={sync_failures}",
        flush=True,
    )
    if len(sessions) != len(users):
        print(f"FAIL: only {len(sessions)}/{len(users)} WebSocket sessions are ready: {dict(setup_errors)}")
        for session in sessions:
            session["writer"].close()
        return 1

    room_members = Counter(session["room_id"] for session in sessions)
    print(f"WS_ROOMS: {len(room_members)} rooms with members {sorted(set(room_members.values()))}", flush=True)

    stop_at = time.perf_counter() + duration_sec
    send_times: dict[str, float] = {}
    latencies: list[float] = []
    error_frames: Counter[str] = Counter()
    stats = {"delivered": 0, "duplicates": 0, "acks": 0}

    async def reader_loop(session: dict) -> None:
        while True:
            try:
                frame = await asyncio.wait_for(ws_read_frame(session["reader"]), timeout=0.5)
            except asyncio.TimeoutError:
                continue
            except Exception:
                session["closed"] = True
                return
            if frame is None:
                session["closed"] = True
                return
            opcode, data = frame
            if opcode == 0x9:
                try:
                    await ws_send_frame(session["writer"], 0xA, data)
                except Exception:
                    session["closed"] = True
                    return
                continue
            if opcode == 0x8:
                session["closed"] = True
                return
            if opcode != 0x1:
                continue
            try:
                message = json.loads(data)
            except Exception:
                continue
            kind = message.get("type")
            if kind == "error":
                code = str((message.get("payload") or {}).get("code", "UNKNOWN"))
                error_frames[code] += 1
            elif kind == "ack":
                stats["acks"] += 1
            elif kind == "message.new":
                payload = message.get("payload") or {}
                client_id = payload.get("clientMessageId")
                if not client_id:
                    continue
                if client_id in session["seen"]:
                    stats["duplicates"] += 1
                else:
                    session["seen"].add(client_id)
                    stats["delivered"] += 1
                    sent = send_times.get(client_id)
                    if sent is not None:
                        latencies.append((time.perf_counter() - sent) * 1000.0)

    readers = [asyncio.create_task(reader_loop(session)) for session in sessions]

    def webhook_worker() -> tuple[int, int]:
        ok, err = 0, 0
        secret = wh_secret.encode()
        interval = 60.0 / max(1, webhook_per_min)
        k = 0
        next_at = time.perf_counter()
        while next_at < stop_at:
            payload = json.dumps(
                {
                    "ref": "refs/heads/main",
                    "repository": {
                        "id": 1,
                        "full_name": "acme/load",
                        "html_url": "https://github.com/acme/load",
                    },
                    "after": "%040x" % k,
                    "head_commit": {
                        "id": "%040x" % k,
                        "message": "m",
                        "author": {"username": "u"},
                    },
                    "pusher": {"name": "u"},
                }
            ).encode()
            signature = "sha256=" + hmac.new(secret, payload, hashlib.sha256).hexdigest()
            status, _ = request(
                base_url,
                f"/api/v1/github/webhooks/{cid}",
                "POST",
                payload,
                {
                    "Content-Type": "application/json",
                    "X-GitHub-Event": "push",
                    "X-GitHub-Delivery": f"perf-{k}-{time.time_ns()}",
                    "X-Hub-Signature-256": signature,
                },
            )
            if status == 202:
                ok += 1
            else:
                err += 1
            k += 1
            next_at += interval
            time.sleep(max(0.0, next_at - time.perf_counter()))
        return ok, err

    def rest_worker() -> tuple[int, int]:
        ok, err = 0, 0
        paths = [
            "/api/v1/chats?page=0&size=50",
            "/api/v1/tasks",
            "/api/v1/notifications",
            "/api/v1/dashboard/summary",
        ]
        idx = 0
        while time.perf_counter() < stop_at:
            status, _ = request(base_url, paths[idx % len(paths)], headers=bearer(pm_token))
            if status == 200:
                ok += 1
            else:
                err += 1
            idx += 1
            time.sleep(0.2)
        return ok, err

    def sampler_worker() -> list[tuple[float, int, str]]:
        samples: list[tuple[float, int, str]] = []
        project = os.path.basename(os.path.abspath(deploy_dir))
        containers = [
            f"{project}-backend-1",
            f"{project}-postgres-1",
            f"{project}-mongo-1",
            f"{project}-redis-1",
        ]
        start = time.perf_counter()
        while time.perf_counter() < stop_at:
            try:
                raw = subprocess.check_output(
                    [
                        "docker",
                        "compose",
                        "exec",
                        "-T",
                        "postgres",
                        "psql",
                        "-U",
                        "promanage_migrator",
                        "-d",
                        "promanage",
                        "-t",
                        "-A",
                        "-c",
                        "SELECT COALESCE(MAX(EXTRACT(EPOCH FROM (now() - created_at))), 0)"
                        " || '|' || COUNT(*) FILTER (WHERE status = 'DEAD')"
                        " FROM outbox_events WHERE status <> 'DONE';",
                    ],
                    cwd=deploy_dir,
                    stderr=subprocess.DEVNULL,
                ).decode().strip()
                lag_s, dlq_s = raw.split("|")
                try:
                    stats_raw = subprocess.check_output(
                        [
                            "docker",
                            "stats",
                            "--no-stream",
                            "--format",
                            "{{.Name}}={{.CPUPerc}}/{{.MemUsage}}",
                            *containers,
                        ],
                        stderr=subprocess.DEVNULL,
                    ).decode().strip().replace("\n", " ")
                except subprocess.SubprocessError:
                    stats_raw = "stats-unavailable"
                elapsed = int(time.perf_counter() - start)
                line = (
                    f"t={elapsed}s ws_ready={len(sessions)} lag_s={float(lag_s):.3f} "
                    f"dlq={dlq_s} {stats_raw}"
                )
                print("SAMPLE:", line, flush=True)
                samples.append((float(lag_s), int(dlq_s), line))
            except (subprocess.SubprocessError, ValueError) as exc:
                print(f"SAMPLE: sampler error: {exc}", flush=True)
            time.sleep(10)
        return samples

    pool = ThreadPoolExecutor(max_workers=3)
    futures = [pool.submit(webhook_worker), pool.submit(rest_worker), pool.submit(sampler_worker)]

    print(
        f"LOAD: {ws_rate} msg/s for {duration_sec}s across {len(sessions)} sessions, "
        f"{webhook_per_min} webhooks/min, concurrent REST",
        flush=True,
    )
    interval = 1.0 / max(1, ws_rate)
    sent_ok = 0
    send_errors = 0
    expected_deliveries = 0
    planned = ws_rate * duration_sec
    schedule_start = time.perf_counter()
    for idx in range(planned):
        # Absolute schedule: per-message work does not shrink the offered rate.
        target = schedule_start + idx * interval
        now = time.perf_counter()
        if now < target:
            await asyncio.sleep(target - now)
        if time.perf_counter() >= stop_at:
            break
        session = sessions[idx % len(sessions)]
        client_id = str(uuid.uuid4())
        try:
            await ws_send_text(
                session["writer"],
                envelope(
                    "message.send",
                    {
                        "roomId": session["room_id"],
                        "body": f"perf-{idx}",
                        "clientMessageId": client_id,
                    },
                ),
            )
        except Exception:
            send_errors += 1
            session["closed"] = True
            continue
        send_times[client_id] = time.perf_counter()
        sent_ok += 1
        expected_deliveries += room_members[session["room_id"]]

    await asyncio.sleep(5.0)
    for task in readers:
        task.cancel()
    for session in sessions:
        try:
            session["writer"].close()
        except Exception:
            pass

    wh_ok, wh_err = futures[0].result()
    rest_ok, rest_err = futures[1].result()
    samples = futures[2].result()
    pool.shutdown()

    delivered = stats["delivered"]
    duplicates = stats["duplicates"]
    lost = max(0, expected_deliveries - delivered)
    loss_pct = (lost / expected_deliveries * 100.0) if expected_deliveries else 0.0
    ordered = sorted(latencies)

    def pct(p: float) -> float:
        if not ordered:
            return 0.0
        return ordered[min(len(ordered) - 1, int(round((p / 100.0) * (len(ordered) - 1))))]

    lags = [sample[0] for sample in samples] or [0.0]
    dlq_max = max((sample[1] for sample in samples), default=0)
    print(f"HARDWARE: {platform.platform()} {platform.machine()} python={platform.python_version()}")
    print(
        f"WS_SUMMARY: expected_clients={len(users)} connected_clients={len(sessions)} "
        f"sent={sent_ok} sent_errors={send_errors} expected_deliveries={expected_deliveries} "
        f"delivered={delivered} lost={lost} loss_pct={loss_pct:.3f} "
        f"duplicates={duplicates} acks={stats['acks']} "
        f"error_frames={dict(error_frames)} "
        f"p50={pct(50):.1f}ms p95={pct(95):.1f}ms p99={pct(99):.1f}ms "
        f"max={ordered[-1] if ordered else 0:.1f}ms"
    )
    print(
        f"OUTBOX_LAG_SUMMARY: min={min(lags):.3f}s avg={statistics.fmean(lags):.3f}s "
        f"max={max(lags):.3f}s dlq_count_max={dlq_max}"
    )
    print(f"WEBHOOKS: ok={wh_ok} err={wh_err}")
    print(f"REST: ok={rest_ok} err={rest_err}")

    failures: list[str] = []
    if len(sessions) != len(users):
        failures.append(f"only {len(sessions)}/{len(users)} WebSocket sessions ready")
    if sent_ok < int(planned * 0.98):
        failures.append(f"sustained only {sent_ok}/{planned} sends")
    if expected_deliveries == 0 or delivered == 0:
        failures.append("no WebSocket deliveries")
    if loss_pct > MAX_LOSS_PCT:
        failures.append(f"lost {loss_pct:.3f}% of deliveries (limit {MAX_LOSS_PCT}%)")
    if duplicates:
        failures.append(f"{duplicates} duplicate deliveries")
    if error_frames:
        failures.append(f"{sum(error_frames.values())} error frames: {dict(error_frames)}")
    if dlq_max:
        failures.append(f"{dlq_max} dead outbox events")
    if wh_err or rest_err:
        failures.append(f"webhook errors={wh_err}, REST errors={rest_err}")

    if failures:
        for reason in failures:
            print(f"FAIL: {reason}", file=sys.stderr)
        return 1
    print("PASS: WebSocket fan-out, webhooks, REST and outbox are within limits")
    return 0


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    parser.add_argument("--mailpit-url", default="http://127.0.0.1:8025")
    parser.add_argument("--pm-password", default="PmPassword123!")
    parser.add_argument("--duration", type=int, default=300)
    parser.add_argument("--ws-rate", type=int, default=50)
    parser.add_argument("--webhook-per-min", type=int, default=WEBHOOKS_PER_MIN)
    parser.add_argument("--deploy-dir", default="deploy")
    args = parser.parse_args()

    try:
        pm_token, users, team_ids, cid, wh_secret = seed_spec_data(
            args.base_url, args.mailpit_url, args.pm_password
        )
        print(
            f"SEED: {len(users)} active WS users, {len(team_ids)} teams, connection {cid}",
            flush=True,
        )
        wait_for_room_membership(args.base_url, users, team_ids)
        print("SEED: every user is a member of their intended team room", flush=True)
        rc = asyncio.run(
            run_benchmark(
                args.base_url,
                pm_token,
                users,
                cid,
                wh_secret,
                args.duration,
                args.ws_rate,
                args.webhook_per_min,
                args.deploy_dir,
            )
        )
    except ProbeError as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        rc = 1
    raise SystemExit(rc)


if __name__ == "__main__":
    main()
