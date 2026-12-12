#!/usr/bin/env python3
"""Live Docker Compose WebSocket end-to-end verification script for Phase 3b."""

import base64
import http.client
import json
import os
import re
import socket
import struct
import subprocess
import time
import urllib.error
import urllib.request
import uuid


def http_req(method, url, body=None, token=None):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json"} if body is not None else {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req) as resp:
            raw = resp.read().decode()
            return resp.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        return e.code, (json.loads(raw) if raw else None)


def mailpit_token(email):
    deadline = time.time() + 15.0
    while time.time() < deadline:
        msgs = json.loads(urllib.request.urlopen("http://localhost:8025/api/v1/messages").read())["messages"]
        for m in msgs:
            if any(email.lower() == to["Address"].lower() for to in m.get("To", [])):
                detail = json.loads(urllib.request.urlopen(f"http://localhost:8025/api/v1/message/{m['ID']}").read())
                tok = re.search(r"([A-Za-z0-9_-]{20,})", detail.get("Text", ""))
                if tok:
                    return tok.group(1)
        time.sleep(0.5)
    raise RuntimeError(f"No token for {email}")


class PyWs:
    def __init__(self, host="127.0.0.1", port=8080, path="/ws/chat"):
        self.sock = socket.create_connection((host, port), timeout=5)
        key = base64.b64encode(os.urandom(16)).decode()
        req = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host}:{port}\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\n"
            "Sec-WebSocket-Version: 13\r\n\r\n"
        )
        self.sock.sendall(req.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = self.sock.recv(1024)
            if not chunk:
                raise RuntimeError("EOF during WS upgrade")
            buf += chunk
        assert b"101" in buf.split(b"\r\n", 1)[0], buf

    def send_json(self, msg_type, payload):
        text = json.dumps({
            "type": msg_type,
            "id": str(uuid.uuid4()),
            "ts": "2026-12-09T09:19:00Z",
            "payload": payload,
        }).encode()
        mask = os.urandom(4)
        header = bytearray([0x81])
        n = len(text)
        if n < 126:
            header.append(0x80 | n)
        elif n < 65536:
            header.append(0x80 | 126)
            header.extend(struct.pack("!H", n))
        else:
            header.append(0x80 | 127)
            header.extend(struct.pack("!Q", n))
        header.extend(mask)
        masked = bytes(text[i] ^ mask[i % 4] for i in range(n))
        self.sock.sendall(bytes(header) + masked)

    def _recv_exact(self, n):
        out = bytearray()
        while len(out) < n:
            chunk = self.sock.recv(n - len(out))
            if not chunk:
                raise RuntimeError("WS closed")
            out.extend(chunk)
        return bytes(out)

    def recv_json(self, timeout=5.0):
        self.sock.settimeout(timeout)
        while True:
            b1, b2 = self._recv_exact(2)
            opcode = b1 & 0x0F
            length = b2 & 0x7F
            if length == 126:
                length = struct.unpack("!H", self._recv_exact(2))[0]
            elif length == 127:
                length = struct.unpack("!Q", self._recv_exact(8))[0]
            if b2 & 0x80:
                _ = self._recv_exact(4)
            data = self._recv_exact(length)
            if opcode == 0x8:
                raise RuntimeError(f"WS closed by server: {data}")
            if opcode == 0x9:
                continue
            if opcode == 0x1:
                return json.loads(data.decode())

    def await_type(self, expected_type, timeout=5.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            msg = self.recv_json(max(0.2, deadline - time.time()))
            if msg.get("type") == expected_type:
                return msg
        raise AssertionError(f"Timed out waiting for {expected_type}")

    def close(self):
        try:
            self.sock.close()
        except Exception:
            pass


def main():
    pm_tok = mailpit_token("pm@promanage.local")
    http_req("POST", "http://localhost:8080/api/v1/auth/activate", {"token": pm_tok, "password": "PmComposePass123!"})
    _, login_pm = http_req("POST", "http://localhost:8080/api/v1/auth/login", {"email": "pm@promanage.local", "password": "PmComposePass123!"})
    pm_jwt = login_pm["accessToken"]

    http_req("POST", "http://localhost:8080/api/v1/projects", {"name": "Live WS3b", "slug": "live-ws3b"}, pm_jwt)

    def invite_activate(email, name):
        _, inv = http_req("POST", "http://localhost:8080/api/v1/users/invite", {"email": email, "fullName": name, "jobTitle": "Engineer"}, pm_jwt)
        tok = mailpit_token(email)
        http_req("POST", "http://localhost:8080/api/v1/auth/activate", {"token": tok, "password": "EmpComposePass123!"})
        _, login = http_req("POST", "http://localhost:8080/api/v1/auth/login", {"email": email, "password": "EmpComposePass123!"})
        return inv["employeeId"], inv["userId"], login["accessToken"]

    e1_emp, _, e1_jwt = invite_activate("wse1@promanage.local", "WS One")
    e2_emp, _, e2_jwt = invite_activate("wse2@promanage.local", "WS Two")

    _, t1 = http_req("POST", "http://localhost:8080/api/v1/teams", {"name": "WsLiveTeam", "slug": "ws-live-team"}, pm_jwt)
    http_req("POST", f"http://localhost:8080/api/v1/teams/{t1['id']}/members", {"employeeId": e1_emp, "role": "ENGINEER"}, pm_jwt)
    http_req("POST", f"http://localhost:8080/api/v1/teams/{t1['id']}/members", {"employeeId": e2_emp, "role": "ENGINEER"}, pm_jwt)

    room_id = None
    for _ in range(20):
        _, rooms = http_req("GET", "http://localhost:8080/api/v1/chats", token=e1_jwt)
        if rooms:
            room_id = rooms[0]["id"]
            break
        time.sleep(0.5)
    assert room_id, "Room not reconciled"

    _, t_e1 = http_req("POST", "http://localhost:8080/api/v1/ws/ticket", token=e1_jwt)
    _, t_e2 = http_req("POST", "http://localhost:8080/api/v1/ws/ticket", token=e2_jwt)
    ws1, ws2 = PyWs(), PyWs()
    ws1.send_json("auth", {"ticket": t_e1["ticket"]})
    ws2.send_json("auth", {"ticket": t_e2["ticket"]})
    print("=== WS_AUTH ===", ws1.await_type("auth.ok")["type"], ws2.await_type("auth.ok")["type"])

    ws1.send_json("room.sync", {"roomId": room_id, "afterSeq": 0})
    ws2.send_json("room.sync", {"roomId": room_id, "afterSeq": 0})
    s1_sync = ws1.await_type("room.synced")
    ws2.await_type("room.synced")
    print("=== INITIAL_SYNC ===", s1_sync["payload"])

    ws1.send_json("message.send", {"roomId": room_id, "body": "Live WS hello", "clientMessageId": str(uuid.uuid4())})
    ack1 = ws1.await_type("ack")
    m_on_ws2 = ws2.await_type("message.new")
    last_seq = ack1["payload"]["seq"]
    print("=== WS_LIVE_SEND ===", ack1["payload"]["seq"], m_on_ws2["payload"]["body"])

    http_req("DELETE", f"http://localhost:8080/api/v1/teams/{t1['id']}/members/{e2_emp}", token=pm_jwt)
    revoked = ws2.await_type("access.revoked", timeout=6.0)
    ws2.send_json("message.send", {"roomId": room_id, "body": "Should fail"})
    err_removed = ws2.await_type("error", timeout=3.0)
    print("=== REMOVAL_WHILE_CONNECTED ===", revoked["payload"], err_removed["payload"]["code"])
    ws2.close()
    ws1.close()

    http_req("POST", f"http://localhost:8080/api/v1/chats/{room_id}/messages", {"body": "Missed before restart"}, pm_jwt)
    subprocess.run(["docker", "compose", "restart", "backend"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    # Wait for two consecutive readiness checks: one UP response can come from the
    # old process during a graceful shutdown.
    consecutive_up = 0
    for _ in range(90):
        try:
            st, r = http_req("GET", "http://localhost:8080/actuator/health/readiness", token=pm_jwt)
            consecutive_up = consecutive_up + 1 if (st == 200 and r and r.get("status") == "UP") else 0
            if consecutive_up >= 2:
                break
        except (urllib.error.URLError, http.client.HTTPException, OSError):
            consecutive_up = 0
        time.sleep(1.0)
    assert consecutive_up >= 2, "backend did not become ready after restart"

    # The first POST can still race a closing connector; retry the transport error only.
    for attempt in range(30):
        try:
            http_req("POST", f"http://localhost:8080/api/v1/chats/{room_id}/messages", {"body": "Missed after restart"}, pm_jwt)
            break
        except (urllib.error.URLError, http.client.HTTPException, OSError):
            if attempt == 29:
                raise
            time.sleep(1.0)

    _, t_e1_new = http_req("POST", "http://localhost:8080/api/v1/ws/ticket", token=e1_jwt)
    ws1_re = PyWs()
    ws1_re.send_json("auth", {"ticket": t_e1_new["ticket"]})
    ws1_re.await_type("auth.ok")
    ws1_re.send_json("room.sync", {"rooms": [{"roomId": room_id, "afterSeq": last_seq}]})
    missed = []
    while True:
        f = ws1_re.recv_json(timeout=5.0)
        if f["type"] == "message.new":
            missed.append((f["payload"]["seq"], f["payload"]["body"], f["payload"]["messageId"]))
        elif f["type"] == "room.synced":
            synced_payload = f["payload"]
            break
    ws1_re.close()
    print("=== CATCHUP_AFTER_RESTART ===", missed, synced_payload)
    seqs = [s for s, _, _ in missed]
    bodies = [b for _, b, _ in missed]
    mids = [m for _, _, m in missed]
    assert seqs == sorted(seqs) and all(s > last_seq for s in seqs), seqs
    assert "Missed before restart" in bodies and "Missed after restart" in bodies, bodies
    assert len(mids) == len(set(mids)), mids
    print("=== ALL_LIVE_WS_CHECKS_PASSED ===")


if __name__ == "__main__":
    main()
