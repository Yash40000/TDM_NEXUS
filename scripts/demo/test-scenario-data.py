#!/usr/bin/env python3
"""Save and verify a reusable synthetic JSON demo. No Testsigma, AI key or application writes."""
import argparse
import getpass
import http.cookiejar
import json
import os
from pathlib import Path
import urllib.error
import urllib.parse
import urllib.request
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://localhost:8088")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--output", default="target-demo-evidence/scenario-data")
    args = parser.parse_args()
    base = args.url.rstrip("/")
    parsed = urllib.parse.urlparse(base)
    if parsed.scheme != "https" and not (parsed.scheme == "http" and parsed.hostname in ("localhost", "127.0.0.1", "::1")):
        parser.error("Use HTTPS except for a loopback development server")
    if parsed.username or parsed.password or parsed.query or parsed.fragment:
        parser.error("Do not include credentials, query or fragment in the URL")
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def request(path, body=None):
        headers = {"Accept": "application/json", "Origin": base}
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(base + path, data=data, headers=headers)
        try:
            with opener.open(req, timeout=90) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"{req.method} {path}: HTTP {error.code}. Inspect Forge's UI/logs.") from None

    password = os.environ.pop("FORGETDM_DEMO_ADMIN_PASSWORD", None) or getpass.getpass("ForgeTDM password: ")
    request("/api/auth/login", {"username": args.username, "password": password})
    password = None
    endpoint = "/api/self-service/data-specs"
    assert request(endpoint + "/discover", {"enabled": False, "sources": []})["enabled"] is False
    contract = {
        "type": "object", "additionalProperties": False,
        "properties": {
            "accountId": {"type": "string", "format": "uuid"},
            "balance": {"type": "number", "minimum": 100, "maximum": 100},
            "request": {"type": "object", "additionalProperties": False, "properties": {
                "accountId": {"type": "string", "format": "uuid"},
                "amount": {"type": "number", "minimum": 150, "maximum": 150},
                "currency": {"type": "string", "enum": ["USD"]}}},
            "expectedError": {"type": "string", "const": "INSUFFICIENT_FUNDS"}}}
    plan = request(endpoint + "/import-contract", {
        "name": "Portable demo - insufficient funds JSON", "scenario": "Fictional account with balance 100 and a payment of 150. IDs must match; expected error INSUFFICIENT_FUNDS. No real application records exist.",
        "count": 50, "document": contract})
    for field in plan["fields"]:
        if field["path"] == "request.accountId":
            field.update(generator="REFERENCE", reference="accountId", param1="", param2="", unique=True)
        if field["path"] == "request.amount":
            field.update(generator="NUMBER_OFFSET", reference="balance", param1="50", param2="")
    plan["checks"] = [
        {"left": "request.accountId", "operator": "EQ", "rightField": "accountId", "value": None},
        {"left": "request.amount", "operator": "GT", "rightField": "balance", "value": None}]
    assert len(request(endpoint + "/preview", plan)["data"]) == 5
    saved = request(endpoint, {"plan": plan, "reviewed": True})
    body = {"requestKey": str(uuid.uuid4()), "mode": "REPEATABLE", "seed": "portable-demo-v1", "count": 50}
    result = request(endpoint + "/" + saved["id"] + "/runs", body)
    replay = request(endpoint + "/" + saved["id"] + "/runs", body)
    assert result["runId"] == replay["runId"] and result["data"] == replay["data"] and replay["replayed"]
    assert len(result["data"]) == 50 and result["applicationStatePrepared"] is False
    assert len({row["accountId"] for row in result["data"]}) == 50
    for row in result["data"]:
        assert row["request"]["accountId"] == row["accountId"]
        assert row["request"]["amount"] > row["balance"]
        assert row["expectedError"] == "INSUFFICIENT_FUNDS"
    folder = Path(args.output)
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "payloads.json").write_text(json.dumps(result["data"], indent=2), encoding="utf-8")
    (folder / "receipt.json").write_text(json.dumps({k: v for k, v in result.items() if k != "data"}, indent=2), encoding="utf-8")
    print("PASS: 50 validated payloads, linked IDs, repeatable retry; no application writes.")
    print("Saved specification:", saved["id"])
    print("Open Self Service > Data from test cases > Saved specifications.")
    print("JSON and receipt:", str(folder.resolve()))


if __name__ == "__main__":
    main()
