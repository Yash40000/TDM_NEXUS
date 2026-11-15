import csv
import json
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from openpyxl import load_workbook

from tdm_nexus_mcp.bridge import DataConnect, DataConnectError, NexusClient


SPEC_ID = "ae97a8e9-9829-43af-bc1d-6092675da905"
RUN_ID = "9437988e-a17c-4271-829a-e89f8d7619d7"
DATA = [
    {"account": {"id": "A001"}, "label": "=HYPERLINK(\"https://example.invalid\")"},
    {"account": {"id": "A002"}, "label": "normal"},
    {"account": {"id": "A003"}, "label": "normal"},
]
PLAN = {"name": "Fictional accounts", "scenario": "Three linked test accounts",
        "count": 3, "fields": [
            {"path": "account.id", "type": "string", "generator": "SEQUENCE",
             "unique": True, "reference": ""},
            {"path": "label", "type": "string", "generator": "CHOICE",
             "unique": False, "reference": ""},
        ], "checks": []}
SPEC = {"id": SPEC_ID, "name": PLAN["name"], "fingerprint": "fingerprint",
        "engineVersion": "json-v1", "plan": PLAN, "createdAt": "2026-11-14T10:00:00Z"}


class FakeNexus(BaseHTTPRequestHandler):
    calls = []

    def log_message(self, format, *args):
        pass

    def respond(self, status, value):
        raw = json.dumps(value).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def route(self):
        if self.headers.get("Authorization") != "Bearer test-token":
            return self.respond(403, {"message": "denied"})
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
        self.calls.append((self.command, self.path, body))
        root = "/api/self-service/data-specs"
        if self.command == "GET" and self.path == root:
            return self.respond(200, [SPEC])
        if self.command == "GET" and self.path == root + "/catalog":
            return self.respond(200, {"maxCount": 1000, "generatorDetails": [
                {"name": "SEQUENCE", "category": "Identifier", "available": True},
                {"name": "CHOICE", "category": "Value list", "available": True},
            ]})
        if self.command == "GET" and self.path == root + "/" + SPEC_ID:
            return self.respond(200, SPEC)
        if self.command == "POST" and self.path == root + "/preview":
            return self.respond(200, {"data": DATA[:body["count"]], "note": "Synthetic preview"})
        if self.command == "POST" and self.path == root + "/" + SPEC_ID + "/runs":
            if body["count"] > 3:
                return self.respond(400, {"message": "count too high"})
            if body["requestKey"] == "same-key-different-inputs":
                return self.respond(409, {"message": "conflict"})
            return self.respond(200, self.run_result(False))
        if self.command == "GET" and self.path == root + "/" + SPEC_ID + "/runs/" + RUN_ID:
            return self.respond(200, self.run_result(True))
        return self.respond(404, {"message": "not found"})

    @staticmethod
    def run_result(replayed):
        return {"runId": RUN_ID, "specId": SPEC_ID, "count": 3,
                "sha256": "test-output-hash", "fingerprint": "fingerprint",
                "engineVersion": "json-v1", "validation": "PASSED",
                "replayed": replayed, "applicationStatePrepared": False, "data": DATA}

    do_GET = route
    do_POST = route


class BridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), FakeNexus)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def setUp(self):
        FakeNexus.calls.clear()
        self.temp = tempfile.TemporaryDirectory()
        url = f"http://127.0.0.1:{self.server.server_port}"
        self.bridge = DataConnect(NexusClient(url, "test-token"), Path(self.temp.name))

    def tearDown(self):
        self.temp.cleanup()

    def test_browse_preview_generate_and_page_use_reviewed_design(self):
        listed = self.bridge.list_specs("linked")
        self.assertEqual([SPEC_ID], [row["id"] for row in listed["designs"]])
        self.assertEqual("account.id", self.bridge.describe_spec(SPEC_ID)["fields"][0]["path"])
        self.assertEqual("SEQUENCE", self.bridge.list_generators("sequence")["generators"][0]["name"])
        self.assertEqual(2, self.bridge.preview_spec(SPEC_ID, 2)["count"])
        generated = self.bridge.generate(SPEC_ID, "build-1234", "REPEATABLE", "regression-1", 3, 1)
        self.assertEqual(3, generated["count"])
        self.assertEqual(DATA[:1], generated["records"])
        self.assertTrue(generated["hasMore"])
        self.assertFalse(generated["applicationStatePrepared"])
        self.assertEqual(DATA[1:], self.bridge.get_run_page(SPEC_ID, RUN_ID, 1, 2)["records"])
        post = [call for call in FakeNexus.calls if call[0] == "POST" and call[1].endswith("/runs")][0]
        self.assertEqual({"requestKey": "build-1234", "mode": "REPEATABLE",
                          "seed": "regression-1", "count": 3}, post[2])
        self.assertFalse(any("/setup" in path for _, path, _ in FakeNexus.calls))

    def test_exports_preserve_json_and_protect_spreadsheets(self):
        json_file = Path(self.bridge.export_run(SPEC_ID, RUN_ID, "JSON")["path"])
        csv_file = Path(self.bridge.export_run(SPEC_ID, RUN_ID, "CSV")["path"])
        xlsx_file = Path(self.bridge.export_run(SPEC_ID, RUN_ID, "XLSX")["path"])
        self.assertEqual(DATA, json.loads(json_file.read_text(encoding="utf-8")))
        with csv_file.open(encoding="utf-8-sig", newline="") as file:
            rows = list(csv.DictReader(file))
        self.assertEqual("A001", rows[0]["account.id"])
        self.assertTrue(rows[0]["label"].startswith("'="))
        workbook = load_workbook(xlsx_file, read_only=True)
        self.assertTrue(workbook.active.cell(row=2, column=2).value.startswith("'="))
        workbook.close()
        self.assertEqual(3, len({json_file, csv_file, xlsx_file}))

    def test_rejects_unsafe_inputs_before_network(self):
        with self.assertRaises(DataConnectError):
            NexusClient("http://example.com:8088", "test-token")
        with self.assertRaises(DataConnectError):
            NexusClient("https://example.com:8088/path", "test-token")
        self.assertEqual("https://example.com", NexusClient("https://example.com", "test-token").base_url)
        with self.assertRaises(DataConnectError):
            self.bridge.generate(SPEC_ID, "short")
        with self.assertRaises(DataConnectError):
            self.bridge.generate(SPEC_ID, "build-1234", "REPEATABLE")
        with self.assertRaises(DataConnectError):
            self.bridge.generate(SPEC_ID, "build-1234", count=1001)
        with self.assertRaises(DataConnectError):
            self.bridge.describe_spec("../etc/passwd")
        self.assertEqual([], FakeNexus.calls)

    def test_token_denial_and_conflict_are_not_replayed(self):
        wrong = DataConnect(NexusClient(self.bridge.client.base_url, "wrong-token"), Path(self.temp.name))
        with self.assertRaisesRegex(DataConnectError, "denied"):
            wrong.list_specs()
        with self.assertRaisesRegex(DataConnectError, "conflicting"):
            self.bridge.generate(SPEC_ID, "same-key-different-inputs", count=3)


if __name__ == "__main__":
    unittest.main()
