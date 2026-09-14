#!/usr/bin/env python3
"""A loopback-only HTTP backend for one reviewed exported workflow."""
import dataclasses
import hmac
import os
from http.server import BaseHTTPRequestHandler, HTTPServer
from runner import parser, policy_from
from runtime import FlowError, Runner, encode, load_json, strict_json


def serve(workflow, policy, token, port=8081):
    if len(token) < 24 or any(ord(char) < 33 or ord(char) == 127 for char in token):
        raise FlowError("Set FORGE_EXPORT_SERVER_TOKEN to a private random token of at least 24 characters.")

    class Handler(BaseHTTPRequestHandler):
        server_version = "WorkflowBackend/1"
        sys_version = ""

        def setup(self):
            super().setup()
            self.connection.settimeout(30)

        def log_message(self, *_):
            pass  # Never log request headers, inputs, provider data, or credentials.

        def reply(self, status, body):
            raw = encode(body, 4 * 1024 * 1024)
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def authorized(self):
            supplied = self.headers.get("Authorization", "")
            return hmac.compare_digest(supplied.encode("utf-8"), ("Bearer " + token).encode("utf-8"))

        def do_GET(self):
            if not self.authorized():
                return self.reply(401, {"message": "Authentication required."})
            return self.reply(200, {"status": "ready"}) if self.path == "/health" else self.reply(404, {"message": "Not found."})

        def do_POST(self):
            if not self.authorized():
                return self.reply(401, {"message": "Authentication required."})
            if self.path != "/run":
                return self.reply(404, {"message": "Not found."})
            try:
                if self.headers.get("Transfer-Encoding") or len(self.headers.get_all("Content-Length", [])) != 1:
                    raise FlowError("A single bounded Content-Length is required.")
                length = int(self.headers.get("Content-Length", "0"))
                if not 1 <= length <= 65536:
                    raise FlowError("Request must be 1 to 65536 bytes.")
                body = strict_json(self.rfile.read(length), 65536)
                allowed = {"inputs", "count", "requestId", "previousRunId", "approve", "allowWrites", "consentHosted", "review"}
                if not isinstance(body, dict) or set(body) - allowed or not isinstance(body.get("requestId"), str):
                    raise FlowError("Use inputs, count, requestId and explicit approval flags only.")
                for flag in ("approve", "allowWrites", "consentHosted"):
                    if flag in body and type(body[flag]) is not bool:
                        raise FlowError("Approval flags must be JSON booleans.")
                effective = dataclasses.replace(policy, approved=policy.approved and body.get("approve") is True,
                                                allow_writes=policy.allow_writes and body.get("allowWrites") is True,
                                                consent_hosted=policy.consent_hosted and body.get("consentHosted") is True,
                                                interactive_keys=False, previous_run_id=body.get("previousRunId", ""))
                result = Runner(workflow, effective).run(body.get("inputs"), body.get("count", 1), body["requestId"], body.get("review"))
                return self.reply(200 if result["status"] == "COMPLETED" else 409, result)
            except FlowError as failure:
                return self.reply(400, {"status": "BLOCKED", "message": str(failure)})
            except (OSError, ValueError):
                return self.reply(400, {"status": "BLOCKED", "message": "Invalid local configuration, journal, or request."})

    # Single active request by design. This local backend is not an Internet production server.
    server = HTTPServer(("127.0.0.1", port), Handler)
    server.request_queue_size = 2
    try:
        server.serve_forever()
    finally:
        server.server_close()


def main():
    args_parser = parser()
    args_parser.description = __doc__
    args_parser.add_argument("--port", type=int, default=8081)
    args = args_parser.parse_args()
    try:
        serve(load_json(args.workflow), policy_from(args), os.environ.get("FORGE_EXPORT_SERVER_TOKEN", ""), args.port)
    except (FlowError, OSError, ValueError):
        raise SystemExit("Backend could not start. Check its local token, policy, workflow, and port; no credentials are logged.") from None


if __name__ == "__main__":
    main()
