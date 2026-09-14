#!/usr/bin/env python3
"""Run a reviewed standalone workflow. No Forge server is required."""
import argparse
import json
import os
import re
import sys
from runtime import FlowError, Policy, Runner, load_json


def parser():
    result = argparse.ArgumentParser(description=__doc__)
    result.add_argument("--workflow", default="workflow.json")
    result.add_argument("--inputs", default="inputs.json")
    result.add_argument("--count", type=int, default=1)
    result.add_argument("--review", help="JSON file containing interruptId, reviewed values and comment; resumes an explicitly paused agent without replaying completed calls.")
    result.add_argument("--previous-run-id", default="", help="Continue a completed conversation in this local journal, same workflow, within 24 hours.")
    result.add_argument("--run-id", help="Stable request ID. Completed identical requests return cached results; interrupted/failed requests cannot replay.")
    result.add_argument("--base-url", default=os.environ.get("FORGE_APP_BASE_URL", ""))
    result.add_argument("--tool-connection", action="append", default=[], help="Tool connection id=https://host (repeatable). Supply its Authorization header in FORGE_TOOL_AUTH_<ID>, uppercase with hyphens replaced by underscores.")
    result.add_argument("--allow-base-url", action="append", default=[], help="Explicitly allow this exact application base URL (repeatable).")
    result.add_argument("--allow-private", action="store_true", help="Explicitly permit private/loopback application addresses.")
    result.add_argument("--approve", action="store_true", help="I reviewed the exported workflow, parameters and local execution policy.")
    result.add_argument("--allow-writes", action="store_true", help="Additionally authorize declared application POST/PUT calls.")
    result.add_argument("--consent-hosted", action="store_true", help="Consent to sending explicit AI inputs and projected tool results to the configured hosted providers.")
    result.add_argument("--journal", default=".flow-state.sqlite3")
    return result


def policy_from(args, interactive=False):
    tool_connections = {}
    for entry in args.tool_connection:
        alias, separator, base = entry.partition("=")
        if not separator or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}", alias) or alias in tool_connections:
            raise FlowError("Use unique --tool-connection id=https://host entries.")
        tool_connections[alias] = {"base_url": base, "authorization": os.environ.get("FORGE_TOOL_AUTH_" + alias.upper().replace("-", "_"), "")}
    return Policy(previous_run_id=args.previous_run_id, base_url=args.base_url, allowed_bases=tuple(args.allow_base_url), allow_private=args.allow_private,
                  approved=args.approve, allow_writes=args.allow_writes, consent_hosted=args.consent_hosted,
                  interactive_keys=interactive, journal_path=args.journal,
                  application_auth=os.environ.get("FORGE_APP_AUTHORIZATION", ""), tool_connections=tool_connections)


def main():
    args = parser().parse_args()
    try:
        runner = Runner(load_json(args.workflow), policy_from(args, interactive=sys.stdin.isatty()))
        result = runner.run(load_json(args.inputs), args.count, args.run_id, load_json(args.review) if args.review else None)
        print(json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2))
        return 0 if result["status"] == "COMPLETED" else 2
    except FlowError as failure:
        print(json.dumps({"status": "BLOCKED", "message": str(failure)}), file=sys.stderr)
        return 2
    except (OSError, ValueError):
        print('{"status":"BLOCKED","message":"Local runtime configuration or journal is unavailable."}', file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
