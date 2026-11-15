"""Bounded, generation-only bridge to TDM Nexus's reviewed data specifications."""

from __future__ import annotations

import csv
import hashlib
import ipaddress
import json
import os
import re
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path
from typing import Any


MAX_RESPONSE_BYTES = 32 * 1024 * 1024
KEY_PATTERN = re.compile(r"^[A-Za-z0-9_-]{8,100}$")
API_ROOT = "/api/self-service/data-specs"


class DataConnectError(Exception):
    """A safe, actionable MCP tool failure."""


def _bounded_int(value: int, low: int, high: int, name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        raise DataConnectError(f"{name} must be between {low} and {high}")
    return value


def _uuid(value: str, name: str) -> str:
    try:
        if not isinstance(value, str) or str(uuid.UUID(value)) != value.lower():
            raise ValueError("noncanonical UUID")
    except (ValueError, AttributeError):
        raise DataConnectError(f"Choose a valid {name}")
    return value


def _safe_base_url(value: str) -> str:
    parsed = urllib.parse.urlsplit(value.rstrip("/"))
    if parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ("", "/"):
        raise DataConnectError("TDM_NEXUS_URL must be a server origin without credentials, path or query")
    try:
        port = parsed.port
    except ValueError as error:
        raise DataConnectError("TDM_NEXUS_URL has an invalid port") from error
    if parsed.scheme not in ("http", "https") or not parsed.hostname or port == 0:
        raise DataConnectError("TDM_NEXUS_URL must include an http(s) server origin")
    if parsed.scheme == "http":
        try:
            loopback = ipaddress.ip_address(parsed.hostname).is_loopback
        except ValueError:
            loopback = parsed.hostname.lower() == "localhost"
        if not loopback:
            raise DataConnectError("Use HTTPS when TDM Nexus is not on this computer")
    return f"{parsed.scheme}://{parsed.netloc}"


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request: Any, fp: Any, code: int, msg: str,
                         headers: Any, newurl: str) -> None:
        return None


class NexusClient:
    def __init__(self, base_url: str | None = None, token: str | None = None) -> None:
        self.base_url = _safe_base_url(base_url or os.getenv("TDM_NEXUS_URL", "http://127.0.0.1:8088"))
        self.token = token if token is not None else os.getenv("TDM_NEXUS_API_TOKEN", "")
        if not self.token.strip():
            raise DataConnectError("Set TDM_NEXUS_API_TOKEN to an API token for the account that owns the data designs")
        self.opener = urllib.request.build_opener(_NoRedirect)

    def request(self, method: str, path: str, body: dict[str, Any] | None = None) -> Any:
        if not path.startswith(API_ROOT) or ".." in path or "?" in path or "#" in path:
            raise DataConnectError("Invalid TDM Nexus API route")
        raw = None if body is None else json.dumps(body, separators=(",", ":")).encode("utf-8")
        request = urllib.request.Request(
            self.base_url + path,
            data=raw,
            method=method,
            headers={
                "Authorization": "Bearer " + self.token,
                "Accept": "application/json",
                "Content-Type": "application/json",
            },
        )
        try:
            with self.opener.open(request, timeout=30) as response:
                payload = response.read(MAX_RESPONSE_BYTES + 1)
        except urllib.error.HTTPError as error:
            if error.code in (301, 302, 303, 307, 308):
                raise DataConnectError("TDM Nexus redirected the API call; check TDM_NEXUS_URL") from error
            if error.code in (401, 403):
                raise DataConnectError("TDM Nexus denied the token; check its owner and provision permissions") from error
            if error.code == 404:
                raise DataConnectError("Data design or run was not found for this account") from error
            if error.code == 409:
                raise DataConnectError("TDM Nexus rejected a conflicting or changed run; reuse the original request key and inputs") from error
            raise DataConnectError(f"TDM Nexus API returned HTTP {error.code}; inspect its audit log") from error
        except urllib.error.URLError as error:
            raise DataConnectError("TDM Nexus is unreachable; check the backend URL and service status") from error
        if len(payload) > MAX_RESPONSE_BYTES:
            raise DataConnectError("The TDM Nexus response exceeded the MCP bridge limit")
        try:
            return json.loads(payload)
        except (ValueError, UnicodeDecodeError) as error:
            raise DataConnectError("TDM Nexus returned an invalid JSON response") from error


class DataConnect:
    def __init__(self, client: NexusClient | None = None, output_dir: Path | None = None) -> None:
        self.client = client or NexusClient()
        configured = os.getenv("TDM_NEXUS_OUTPUT_DIR")
        self.output_dir = output_dir or (Path(configured) if configured else Path.home() / "TDM-Nexus-DataConnect")

    def list_specs(self, search: str = "", limit: int = 20) -> dict[str, Any]:
        _bounded_int(limit, 1, 50, "limit")
        if len(search) > 100:
            raise DataConnectError("Search is limited to 100 characters")
        rows = self.client.request("GET", API_ROOT)
        if not isinstance(rows, list):
            raise DataConnectError("TDM Nexus returned an invalid data-design list")
        query = search.casefold().strip()
        matches = [
            self._summary(row)
            for row in rows
            if isinstance(row, dict) and query in
            (str(row.get("name", "")) + " " + str((row.get("plan") or {}).get("scenario", ""))).casefold()
        ]
        return {"designs": matches[:limit], "shown": min(limit, len(matches)),
                "available": len(matches), "note": "Only reviewed designs owned by this API-token account are listed."}

    def describe_spec(self, spec_id: str) -> dict[str, Any]:
        spec = self._spec(spec_id)
        plan = spec["plan"]
        return {
            **self._summary(spec),
            "fields": [
                {"path": f.get("path"), "type": f.get("type"), "generator": f.get("generator"),
                 "param1": f.get("param1"), "param2": f.get("param2"),
                 "unique": f.get("unique"), "reference": f.get("reference")}
                for f in plan.get("fields", []) if isinstance(f, dict)
            ],
            "checks": plan.get("checks", []),
            "delivery": "JSON records; optional local JSON, CSV or XLSX export",
            "applicationStatePrepared": False,
        }

    def list_generators(self, search: str = "", limit: int = 30, offset: int = 0) -> dict[str, Any]:
        _bounded_int(limit, 1, 100, "limit")
        _bounded_int(offset, 0, 1000, "offset")
        if len(search) > 100:
            raise DataConnectError("Search is limited to 100 characters")
        catalog = self.client.request("GET", API_ROOT + "/catalog")
        entries = catalog.get("generatorDetails", [])
        query = search.casefold().strip()
        matches = [entry for entry in entries if isinstance(entry, dict)
                   and query in json.dumps(entry, ensure_ascii=False).casefold()]
        page = matches[offset:offset + limit]
        return {"generators": page, "shown": len(page), "offset": offset,
                "hasMore": offset + len(page) < len(matches),
                "available": len(matches), "maxCount": catalog.get("maxCount"),
                "note": "Design or change generation rules in TDM Nexus, then review and save the specification."}

    def preview_spec(self, spec_id: str, count: int = 5) -> dict[str, Any]:
        _bounded_int(count, 1, 5, "count")
        plan = dict(self._spec(spec_id)["plan"])
        plan["count"] = min(count, int(plan["count"]))
        result = self.client.request("POST", API_ROOT + "/preview", plan)
        if not isinstance(result, dict) or not isinstance(result.get("data"), list):
            raise DataConnectError("TDM Nexus returned an invalid preview")
        return {"records": result["data"], "count": len(result["data"]),
                "note": "Preview only. No application or database records were created."}

    def generate(self, spec_id: str, request_key: str, mode: str = "FRESH",
                 seed: str = "", count: int | None = None, inline_limit: int = 10) -> dict[str, Any]:
        _uuid(spec_id, "data design ID")
        if not KEY_PATTERN.fullmatch(request_key or ""):
            raise DataConnectError("request_key must contain 8–100 letters, digits, underscores or hyphens")
        if mode not in ("FRESH", "REPEATABLE"):
            raise DataConnectError("mode must be FRESH or REPEATABLE")
        if mode == "REPEATABLE" and not 1 <= len(seed) <= 128:
            raise DataConnectError("Repeatable generation requires a seed of 1–128 characters")
        if count is not None:
            _bounded_int(count, 1, 1000, "count")
        _bounded_int(inline_limit, 0, 20, "inline_limit")
        body: dict[str, Any] = {"requestKey": request_key, "mode": mode}
        if mode == "REPEATABLE":
            body["seed"] = seed
        if count is not None:
            body["count"] = count
        result = self.client.request("POST", f"{API_ROOT}/{spec_id}/runs", body)
        data = self._validated_run(result)
        return self._receipt(result, data, data[:inline_limit], 0)

    def get_run_page(self, spec_id: str, run_id: str, offset: int = 0,
                     limit: int = 20) -> dict[str, Any]:
        _bounded_int(offset, 0, 1000, "offset")
        _bounded_int(limit, 1, 50, "limit")
        result = self._run(spec_id, run_id)
        data = self._validated_run(result)
        return self._receipt(result, data, data[offset:offset + limit], offset)

    def export_run(self, spec_id: str, run_id: str, file_format: str = "JSON") -> dict[str, Any]:
        if file_format not in ("JSON", "CSV", "XLSX"):
            raise DataConnectError("file_format must be JSON, CSV or XLSX")
        result = self._run(spec_id, run_id)
        data = self._validated_run(result)
        suffix = {"JSON": "json", "CSV": "csv", "XLSX": "xlsx"}[file_format]
        output = self.output_dir.resolve()
        output.mkdir(parents=True, exist_ok=True)
        destination = output / f"{spec_id}_{run_id}_{uuid.uuid4().hex[:8]}.{suffix}"
        with tempfile.NamedTemporaryFile(dir=output, prefix=".nexus-", suffix="." + suffix,
                                         delete=False) as temporary:
            staged = Path(temporary.name)
        try:
            if file_format == "JSON":
                staged.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            elif file_format == "CSV":
                self._write_csv(staged, data)
            else:
                self._write_xlsx(staged, data)
            staged.replace(destination)
        finally:
            staged.unlink(missing_ok=True)
        return self._file_receipt(destination, result, file_format)

    def _spec(self, spec_id: str) -> dict[str, Any]:
        spec = self.client.request("GET", f"{API_ROOT}/{_uuid(spec_id, 'data design ID')}")
        if not isinstance(spec, dict) or not isinstance(spec.get("plan"), dict):
            raise DataConnectError("TDM Nexus returned an invalid reviewed data design")
        return spec

    def _run(self, spec_id: str, run_id: str) -> dict[str, Any]:
        result = self.client.request("GET", f"{API_ROOT}/{_uuid(spec_id, 'data design ID')}/runs/{_uuid(run_id, 'run ID')}")
        if not isinstance(result, dict):
            raise DataConnectError("TDM Nexus returned an invalid generation receipt")
        return result

    @staticmethod
    def _summary(spec: dict[str, Any]) -> dict[str, Any]:
        plan = spec.get("plan") or {}
        return {"id": spec.get("id"), "name": spec.get("name"),
                "scenario": str(plan.get("scenario", ""))[:800],
                "maxCount": plan.get("count"), "fieldCount": len(plan.get("fields") or []),
                "fingerprint": spec.get("fingerprint"), "createdAt": spec.get("createdAt")}

    @staticmethod
    def _validated_run(result: Any) -> list[dict[str, Any]]:
        if not isinstance(result, dict) or not isinstance(result.get("data"), list) or result.get("validation") != "PASSED":
            raise DataConnectError("TDM Nexus did not return a validated data run")
        if result.get("count") != len(result["data"]) or result.get("applicationStatePrepared") is not False:
            raise DataConnectError("TDM Nexus returned an inconsistent generation receipt")
        return result["data"]

    @staticmethod
    def _receipt(result: dict[str, Any], data: list[dict[str, Any]],
                 page: list[dict[str, Any]], offset: int) -> dict[str, Any]:
        return {"runId": result.get("runId"), "specId": result.get("specId"),
                "count": len(data), "sha256": result.get("sha256"),
                "fingerprint": result.get("fingerprint"), "engineVersion": result.get("engineVersion"),
                "validation": result.get("validation"), "replayed": result.get("replayed"),
                "applicationStatePrepared": False, "offset": offset,
                "records": page, "hasMore": offset + len(page) < len(data)}

    @staticmethod
    def _flatten(value: Any, prefix: str = "") -> dict[str, Any]:
        if isinstance(value, dict):
            result: dict[str, Any] = {}
            for key, item in value.items():
                result.update(DataConnect._flatten(item, f"{prefix}.{key}" if prefix else str(key)))
            return result
        if isinstance(value, list):
            result = {}
            for index, item in enumerate(value):
                result.update(DataConnect._flatten(item, f"{prefix}[{index}]"))
            return result
        return {prefix: value}

    @staticmethod
    def _spreadsheet_value(value: Any) -> Any:
        if isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@")):
            return "'" + value
        return value

    @staticmethod
    def _write_csv(path: Path, data: list[dict[str, Any]]) -> None:
        flat = [DataConnect._flatten(row) for row in data]
        columns = list(dict.fromkeys(key for row in flat for key in row))
        with path.open("w", encoding="utf-8-sig", newline="") as file:
            writer = csv.DictWriter(file, fieldnames=columns)
            writer.writeheader()
            for row in flat:
                writer.writerow({key: DataConnect._spreadsheet_value(value) for key, value in row.items()})

    @staticmethod
    def _write_xlsx(path: Path, data: list[dict[str, Any]]) -> None:
        from openpyxl import Workbook

        flat = [DataConnect._flatten(row) for row in data]
        columns = list(dict.fromkeys(key for row in flat for key in row))
        workbook = Workbook(write_only=True)
        sheet = workbook.create_sheet("Generated data")
        sheet.append(columns)
        for row in flat:
            sheet.append([DataConnect._spreadsheet_value(row.get(key)) for key in columns])
        workbook.save(path)

    @staticmethod
    def _file_receipt(path: Path, result: dict[str, Any], file_format: str) -> dict[str, Any]:
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        return {"path": str(path), "format": file_format, "bytes": path.stat().st_size,
                "fileSha256": digest, "dataSha256": result.get("sha256"), "count": result.get("count"),
                "runId": result.get("runId"),
                "note": "Local export of synthetic records. CSV/XLSX prefix formula-like strings with an apostrophe; JSON preserves exact values."}
