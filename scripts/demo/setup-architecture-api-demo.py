#!/usr/bin/env python3
"""Install portable architecture/API examples through normal authenticated ForgeTDM APIs.

Standard library only. No direct metadata writes, embedded platform passwords or AI keys.
--run explicitly approves and launches bounded fictional demos as the authenticated admin.
"""
import argparse
import getpass
import http.cookiejar
import json
import os
from pathlib import Path
import time
import urllib.error
import urllib.parse
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://localhost:8088")
    parser.add_argument("--username", default="admin")
    parser.add_argument("--run", action="store_true", help="Approve, run and verify both fictional demos")
    parser.add_argument("--agent", action="store_true", help="Also install architecture-discovery agent and reusable mining flows; enter a Groq session key in Studio to run")
    parser.add_argument("--output", default="target-demo-evidence/architecture-api")
    args = parser.parse_args()
    base = args.url.rstrip("/")
    url = urllib.parse.urlparse(base)
    if url.scheme != "https" and not (url.scheme == "http" and url.hostname in ("localhost", "127.0.0.1", "::1")):
        parser.error("Use HTTPS except for a loopback development server")
    if url.username or url.password or url.query or url.fragment:
        parser.error("The server URL must not contain credentials, query or fragment")
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def request(path, data=None, binary=False):
        headers = {"Accept": "application/json", "Origin": base}
        payload = None
        if data is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(data).encode()
        req = urllib.request.Request(base + path, data=payload, headers=headers)
        try:
            with opener.open(req, timeout=90) as response:
                raw = response.read()
                return raw if binary else json.loads(raw)
        except urllib.error.HTTPError as error:
            # No passwords, cookies, provider keys, or raw server bodies in setup logs.
            raise RuntimeError(f"{req.method} {path}: HTTP {error.code}. Check the ForgeTDM UI/server logs.") from None

    password = os.environ.pop("FORGETDM_DEMO_ADMIN_PASSWORD", None) or getpass.getpass("ForgeTDM admin password: ")
    request("/api/auth/login", {"username": args.username, "password": password})
    password = None
    installed = request("/api/api-flows/demo/architecture", {})
    if args.agent:
        agent_demo = request("/api/api-flows/demo/architecture/agent", {})
        print("Agent demo:", agent_demo["agentFlow"]["name"])
        print("Open /agent-studio?flowId=" + agent_demo["agentFlow"]["id"])
        print("Enter a Groq session key in Run / Test. The installer never receives or saves provider keys.")
    print("Installed architecture:", installed["entityName"], "(id", str(installed["entityId"])+")")
    print("Open /entity-architecture?entityId=" + str(installed["entityId"]))
    evidence = {"entityId": installed["entityId"], "dataSourceId": installed["dataSourceId"], "flows": []}
    for flow in installed["flows"]:
        print(flow["name"], "=> /flow-studio?flowId=" + flow["id"])
        item = {"id": flow["id"], "name": flow["name"], "kind": flow["kind"]}
        evidence["flows"].append(item)
        if not args.run:
            continue
        if flow["id"] not in installed.get("runEligibleFlowIds", []):
            raise RuntimeError("This saved demo was modified. Review and run it manually in the UI; setup will not automatically execute edited workflows.")
        if flow["status"] != "PUBLISHED":
            raise RuntimeError("An existing demo is an edited draft. Publish it in the UI; setup will not overwrite it.")
        count = 3 if flow["kind"] == "GENERATE" else 50
        inputs = {"cardStatus": "ACTIVE", "currency": "USD"} if flow["kind"] == "GENERATE" else {"since": "2020-01-01T00:00:00Z", "status": "FAILED"}
        run = request("/api/api-flows/"+flow["id"]+"/runs", {
            "count": count, "inputs": inputs, "clientRequestId": "arch-demo-v1-"+flow["id"]+"-"+str(flow["version"]),
            "hostedAiConsent": False,
        })
        run_id = run["id"]
        path = "/api/api-flows/runs/"+run_id
        if run["status"] == "PENDING_APPROVAL":
            run = request(path+"/approve", {})
        if run["status"] == "APPROVED":
            request(path+"/launch", {})
        deadline = time.monotonic()+180
        while time.monotonic() < deadline:
            run = request(path)
            if run["status"] not in ("RUNNING", "APPROVED", "QUEUED"):
                break
            time.sleep(1)
        if run["status"] != "COMPLETED":
            raise RuntimeError("Demo run "+run_id+" ended in "+run["status"]+". Inspect Runs & output; no writes will be replayed automatically.")
        rows = json.loads(request(path+"/download?format=json", binary=True))
        if len(rows) != count or len({row["cardId"] for row in rows}) != count:
            raise RuntimeError("Demo output did not contain the exact distinct requested card count")
        if any(not row.get("customerId") or not row.get("accountId") for row in rows):
            raise RuntimeError("Missing related business identities in API output")
        if flow["kind"] == "MINE" and any(row["status"] != "FAILED" for row in rows):
            raise RuntimeError("The API subset returned a non-failed card")
        folder = Path(args.output) / flow["kind"].lower()
        folder.mkdir(parents=True, exist_ok=True)
        for fmt in ("csv", "json", "xlsx"):
            (folder / ("records."+fmt)).write_bytes(request(path+"/download?format="+fmt, binary=True))
        item.update(runId=run_id, status=run["status"], verifiedRows=len(rows))
        print("Verified", count, "distinct related cards. Saved run:", run_id)
    if args.run:
        folder = Path(args.output)
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "manifest.json").write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    request("/api/auth/logout", {})


if __name__ == "__main__":
    main()
