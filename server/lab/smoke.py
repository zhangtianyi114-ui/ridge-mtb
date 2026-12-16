"""Exercise two disposable lab identities only. Arguments are paths, never invite values."""
import base64
import hashlib
import http.client
import json
from pathlib import Path
import struct
import sys
import time
import uuid

HOST = "trails.maplezhang.top"
PREFIX = "/ridge-lab"
RIDES = "/v2/rides/backup"


def request(path, body=None, token=None, expected=200):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    conn = http.client.HTTPSConnection(HOST, timeout=15)
    try:
        conn.request("GET" if body is None else "POST", PREFIX + path,
                     None if body is None else json.dumps(body), headers)
        result = conn.getresponse()
        if result.status != expected:
            raise RuntimeError(f"{path} returned {result.status}, expected {expected}")
        return json.loads(result.read() or b"{}")
    finally:
        conn.close()


def login(file, alias):
    data = request("/v1/auth/invite", {"code": Path(file).read_text().strip()})
    if data["account"]["lastFour"] != alias:
        raise RuntimeError("Requires the disposable lab invites")
    return data["sessionToken"]


def sample():
    start = int(time.time() * 1000) - 60000
    packet = struct.pack(">4sqqi", b"RGT1", start, 12500, 4)
    for i in range(4):
        packet += struct.pack(">iiiqB", 10000000 + 375*i, -1400000000, 1200+i, start+i*1000, int(i == 0))
    report = json.dumps({"duration": 3100, "ascent": 0.03, "top": 15.2, "stats": {
        "mode": "ROAD", "bike": "公路车", "metrics": True, "moving": 3000, "elapsed": 5000,
        "laps": [{"from": 0, "to": 3100, "a": 0, "b": 12.5, "path": []}]}}).encode()
    return {"action": "put", "recordId": str(uuid.uuid4()), "confirmed": True,
            "packet": base64.b64encode(packet).decode(), "report": base64.b64encode(report).decode(),
            "sha256": hashlib.sha256(packet).hexdigest(), "reportSha256": hashlib.sha256(report).hexdigest()}


def check(value):
    if not value:
        raise RuntimeError("Lab response mismatch")


def run(first, second):
    check(request("/readyz")["status"] == "ready")
    request("/v1/auth/invite", {"code": "invalid"}, expected=401)
    request("/v1/auth/sms/send", {}, expected=404)
    request(RIDES, {"action": "list"}, expected=401)
    a, b = login(first, "9001"), login(second, "9002")
    who = request("/v1/auth/me", token=a)
    check(who["id"] != request("/v1/auth/me", token=b)["id"])
    track = sample()
    request(RIDES, dict(track, confirmed=False), a, 400)
    request(RIDES, dict(track, reportSha256="0"*64), a, 400)
    saved = request(RIDES, track, a)
    target = saved["id"]
    try:
        check(request(RIDES, track, a)["id"] == target)
        check(sum(row["id"] == target for row in request(RIDES, {"action": "list"}, a)["items"]) == 1)
        check(not any(row["id"] == target for row in request(RIDES, {"action": "list"}, b)["items"]))
        get = {"action": "get", "id": target}
        request(RIDES, get, b, 404)
        delete = {"action": "delete", "id": target, "confirmed": True}
        request(RIDES, delete, b, 404)
        new = login(first, "9001")
        check(request("/v1/auth/me", token=new)["id"] == who["id"])
        request("/v1/auth/logout", {}, a, 400)
        # Logout has no JSON body.
        logout(a)
        request(RIDES, {"action": "list"}, a, 401)
        a = new
        restored = request(RIDES, get, a)
        for key in ("packet", "report", "sha256", "reportSha256", "recordId"):
            check(restored[key] == track[key])
    finally:
        request(RIDES, {"action": "delete", "id": target, "confirmed": True}, a)
        request(RIDES, {"action": "get", "id": target}, a, 404)
        logout(a)
        logout(b)
    print("PASS HTTPS / two identities / consent / checksum / duplicate / privacy / renewed login / restore / delete")


def logout(token):
    conn = http.client.HTTPSConnection(HOST, timeout=15)
    try:
        conn.request("POST", PREFIX + "/v1/auth/logout", b"", {"Authorization": "Bearer " + token})
        check(conn.getresponse().status == 204)
    finally:
        conn.close()


if __name__ == "__main__":
    run(*sys.argv[1:])
