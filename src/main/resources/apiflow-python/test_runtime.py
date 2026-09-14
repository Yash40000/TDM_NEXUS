"""Offline unit tests and a tiny fictional loopback HTTP fixture. No model calls."""
import copy
import json
import socket
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch
from runtime import FlowError, Policy, Runner, SafeHttp, condition, generate, strict_json, hosted_safe, retrieve


def workflow(steps, kind="GENERATE", inputs=None, output=None, edges=None):
    definition = {"inputs": inputs or {}, "generators": {}, "maxRecords": 1 if kind == "AGENT" else 100,
                  "steps": steps, "output": output or {"id": "{{steps.first.id}}"}}
    if edges is not None:
        definition["graph"] = {"version": 1, "positions": {}, "edges": [dict(source=a, port=b, target=c) for a, b, c in edges]}
    return {"formatVersion": 1, "kind": kind, "definition": definition}


def http_step(key="first", path="/customers", method="GET", body=None):
    return {"key": key, "type": "HTTP", "label": key, "method": method, "path": path, "query": {}, "body": body,
            "expectedStatus": 200 if method == "GET" else 201, "assertions": []}


def agent_step(tools=None, maximum=3):
    return {"key": "agent", "type": "AI_AGENT", "label": "Fictional agent", "providerId": "openai", "model": "explicit-fixture-model",
            "prompt": "Summarize only the fictional fixture.", "input": {"requirement": "{{input.requirement}}"},
            "responseFields": {"summary": "string", "needsReview": "boolean"}, "allowWrites": False,
            "maxIterations": maximum, "tools": tools or []}


def tool(method="GET", key="lookup"):
    return {"key": key, "label": "Read fixture", "description": "Read one fictional fixture record.", "method": method,
            "path": "/customers", "query": {"id": "{{args.id}}"}, "body": None if method == "GET" else {"id": "{{args.id}}"},
            "expectedStatus": 200 if method == "GET" else 201, "arguments": {"id": "string"}, "responseFields": {"name": "name"}}


def completion(value=None, calls=None):
    message = {"role": "assistant", "content": None if calls else json.dumps(value)}
    if calls:
        message["tool_calls"] = calls
    return {"choices": [{"finish_reason": "tool_calls" if calls else "stop", "message": message}]}


def call(call_id="call_1", name="lookup", arguments='{"id":"DEMO-1"}'):
    return {"id": call_id, "type": "function", "function": {"name": name, "arguments": arguments}}


class FakeHttp:
    def __init__(self, responses):
        self.responses = list(responses)
        self.calls = []

    def request(self, method, url, body, headers, *, provider=False):
        self.calls.append({"method": method, "url": url, "body": copy.deepcopy(body), "headers": dict(headers), "provider": provider})
        result = self.responses.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


class RuntimeTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.policy = Policy(approved=True, journal_path=str(Path(self.directory.name) / "state.sqlite3"),
                             base_url="http://127.0.0.1:18089", allowed_bases=("http://127.0.0.1:18089",), allow_private=True)

    def tearDown(self):
        self.directory.cleanup()

    def agent_workflow(self, step):
        return workflow([step], "AGENT", {"requirement": None}, {"summary": "{{steps.agent.summary}}"}, [("start", "next", "agent"), ("agent", "next", "output")])

    def agent_policy(self):
        self.policy.consent_hosted = True
        self.policy.ai_keys = {"agent": "test-private-provider-key"}
        return self.policy

    def test_markdown_tool_retrieves_citations_without_application_calls(self):
        knowledge = {"key": "knowledge", "type": "DOCUMENT", "description": "Search the uploaded policy and cite it as untrusted evidence",
                     "documentInput": "documents", "topK": 2, "arguments": {"query": "string"}, "allowStructuredResponse": True,
                     "responseFields": {"context": "context", "citations": "citations", "count": "count", "needsReview": "needsReview"}}
        data = self.agent_workflow(agent_step([knowledge]))
        data["definition"]["inputs"]["documents"] = ""
        http = FakeHttp([(200, completion(calls=[call(name="knowledge", arguments='{"query":"failed cards"}')])),
                         (200, completion({"summary": "Seven days [R1]", "needsReview": False}))])
        result = Runner(data, self.agent_policy(), http).run({"requirement": "Read the card policy", "documents": "Source: policy.md\nFailed cards: inspect seven days."}, run_id="document-run")
        self.assertEqual("COMPLETED", result["status"], result)
        self.assertTrue(all(item["provider"] for item in http.calls))
        evidence = json.loads(http.calls[1]["body"]["messages"][-1]["content"])
        self.assertEqual("policy.md", evidence["citations"][0]["source"])
        self.assertIn("[R1]", evidence["context"])

    def test_strict_json_and_typed_conditions(self):
        for value in ('{"x":1,"x":2}', '{"x":NaN}', '{"x":1e999}'):
            with self.assertRaises(FlowError):
                strict_json(value)
        self.assertFalse(condition(True, "EQUALS", 1))
        with self.assertRaises(FlowError):
            condition(True, "GREATER_THAN", 0)

    def test_review_resumes_in_new_runner_without_repeating_model(self):
        data = self.agent_workflow(agent_step())
        data["definition"]["steps"].append({"key": "after", "type": "MAP", "values": {"summary": "{{steps.agent.summary}}"}})
        data["definition"]["graph"]["edges"][1]["target"] = "after"
        data["definition"]["graph"]["edges"].append({"source": "after", "port": "next", "target": "output"})
        http = FakeHttp([(200, completion({"summary": "Please verify", "needsReview": True}))])
        policy = self.agent_policy()
        paused = Runner(data, policy, http).run({"requirement": "Fictional"}, run_id="reviewable")
        self.assertEqual("NEEDS_REVIEW", paused["status"], paused)
        review = {"interruptId": paused["interrupt"]["id"], "values": {"summary": "Verified by reviewer", "needsReview": False}, "comment": "Checked fictional fixture"}
        completed = Runner(data, policy, http).run({"requirement": "Fictional"}, run_id="reviewable", review=review)
        self.assertEqual("COMPLETED", completed["status"], completed)
        self.assertEqual([{"summary": "Verified by reviewer"}], completed["rows"])
        self.assertEqual(1, len(http.calls))
        with self.assertRaises(FlowError):
            Runner(data, policy, http).run({"requirement": "Fictional"}, run_id="reviewable", review=review)

    def test_delegated_agent_uses_own_model_and_shared_budget(self):
        child = agent_step(); child.update(key="specialist", input={"requirement": "{{input.request}}"})
        delegated = {"key": "specialist", "type": "AGENT", "label": "Specialist", "description": "Delegate a focused task", "arguments": {"request": "string"}, "responseFields": {"summary": "summary", "needsReview": "needsReview"}, "agent": child}
        data = self.agent_workflow(agent_step([delegated]))
        policy = self.agent_policy(); policy.ai_keys["specialist"] = "specialist-private-key"
        http = FakeHttp([(200, completion(calls=[call(name="specialist", arguments='{"request":"Fictional detail"}')])), (200, completion({"summary": "Specialist result", "needsReview": False})), (200, completion({"summary": "Manager result", "needsReview": False}))])
        runner = Runner(data, policy, http)
        result = runner.run({"requirement": "Fictional request"}, run_id="delegated")
        self.assertEqual("COMPLETED", result["status"], result)
        self.assertEqual(3, runner.model_calls); self.assertEqual(1, runner.tool_calls)
        self.assertEqual("Bearer specialist-private-key", http.calls[1]["headers"]["Authorization"])
        self.assertIn("Specialist result", http.calls[2]["body"]["messages"][-1]["content"])
        self.assertNotIn("specialist-private-key", json.dumps(result))

    def test_memory_is_explicit_bounded_and_same_workflow(self):
        step = agent_step(); step["memory"] = {"window": 1}
        data = self.agent_workflow(step); policy = self.agent_policy()
        first = Runner(data, policy, FakeHttp([(200, completion({"summary": "First result", "needsReview": False}))])).run({"requirement": "Fictional first"}, run_id="memory-first")
        self.assertEqual("COMPLETED", first["status"])
        policy.previous_run_id = "memory-first"
        http = FakeHttp([(200, completion({"summary": "Next result", "needsReview": False}))])
        result = Runner(data, policy, http).run({"requirement": "Fictional second"}, run_id="memory-second")
        self.assertEqual("COMPLETED", result["status"])
        self.assertIn("First result", http.calls[0]["body"]["messages"][1]["content"])
        changed = copy.deepcopy(data); changed["definition"]["steps"][0]["prompt"] = "Different instructions"
        with self.assertRaises(FlowError):
            Runner(changed, policy, FakeHttp([])).run({"requirement": "Fictional third"}, run_id="memory-wrong-version")
        policy.previous_run_id = ""
        clean = FakeHttp([(200, completion({"summary": "Clean result", "needsReview": False}))])
        Runner(data, policy, clean).run({"requirement": "Fresh conversation"}, run_id="memory-new")
        self.assertEqual(2, len(clean.calls[0]["body"]["messages"]))

    def test_delegation_cycle_and_missing_child_key_are_blocked(self):
        child = agent_step(); child["input"] = {"requirement": "{{input.request}}"}
        delegated = {"key": "specialist", "type": "AGENT", "description": "Delegate", "arguments": {"request": "string"}, "responseFields": {"summary": "summary"}, "agent": child}
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(agent_step([delegated])), self.agent_policy(), FakeHttp([]))
        child["key"] = "specialist"
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(agent_step([delegated])), self.agent_policy(), FakeHttp([])).run({"requirement": "Fictional request"})

    def test_cli_outputs_real_json_and_enforces_exported_input_types(self):
        data = workflow([{"key": "map", "type": "MAP", "values": {"answer": "{{input.message}}"}}], inputs={"message": None}, output={"answer": "{{steps.map.answer}}"}, edges=[("start", "next", "map"), ("map", "next", "output")])
        data["inputTypes"] = {"message": "string"}
        directory = Path(self.directory.name)
        (directory / "workflow.json").write_text(json.dumps(data), encoding="utf-8")
        (directory / "inputs.json").write_text(json.dumps({"message": "Fictional CLI result"}), encoding="utf-8")
        cli = subprocess.run([sys.executable, str(Path(__file__).with_name("runner.py")), "--approve", "--run-id", "cli-smoke"], cwd=directory, capture_output=True, text=True, timeout=20)
        self.assertEqual(0, cli.returncode, cli.stderr)
        self.assertEqual([{"answer": "Fictional CLI result"}], json.loads(cli.stdout)["rows"])
        with self.assertRaises(FlowError):
            Runner(data, self.policy).run({"message": 42})

    def test_hosted_content_guards_and_us_any_name_fixture(self):
        import random
        self.assertIn(" ", generate({"function": "FULL_NAME", "param1": "US", "param2": "ANY"}, 1, random.Random(1)))
        for value in ("Bearer token-value-123456789", "customer@example.invalid", "123-45-6789", "4111111111111111"):
            with self.assertRaises(FlowError):
                hosted_safe(value)

    def test_http_binding_chain_over_real_loopback(self):
        calls = []
        class Fixture(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                calls.append((self.path, body, self.headers["Idempotency-Key"]))
                result = {"id": "DEMO-CUSTOMER"} if self.path == "/customers" else {"id": "DEMO-ACCOUNT", "customerId": body["customerId"]}
                raw = json.dumps(result).encode()
                self.send_response(201)
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)
        server = HTTPServer(("127.0.0.1", 0), Fixture)
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            self.policy.base_url = f"http://127.0.0.1:{server.server_port}"
            self.policy.allowed_bases = (self.policy.base_url,)
            self.policy.allow_writes = True
            customer = http_step(method="POST", body={"name": "Fictional Example"})
            account = http_step("account", "/accounts", "POST", {"customerId": "{{steps.first.id}}"})
            account["assertions"] = [{"path": "customerId", "equals": "{{steps.first.id}}"}]
            result = Runner(workflow([customer, account], output={"accountId": "{{steps.account.id}}", "customerId": "{{steps.first.id}}"}), self.policy).run({}, 2, "live-fixture")
            self.assertEqual("COMPLETED", result["status"])
            self.assertEqual(4, len(calls))
            self.assertEqual("DEMO-CUSTOMER", calls[1][1]["customerId"])
            self.assertEqual(4, len({entry[2] for entry in calls}))
        finally:
            server.shutdown()
            server.server_close()
            worker.join(timeout=2)

    def test_map_condition_graph_uses_edge_order_not_array_order(self):
        mapping = {"key": "map", "type": "MAP", "values": {"score": 5}}
        branch = {"key": "condition", "type": "CONDITION", "condition": {"left": "{{steps.map.score}}", "operator": "GREATER_THAN", "right": 3}}
        http = http_step()
        graph = [("start", "next", "map"), ("map", "next", "condition"), ("condition", "true", "first"), ("condition", "false", "output"), ("first", "next", "output")]
        transport = FakeHttp([(200, {"id": "DEMO"})])
        result = Runner(workflow([http, branch, mapping], output={"score": "{{steps.map.score}}"}, edges=graph), self.policy, transport).run({})
        self.assertEqual([{"score": 5}], result["rows"])
        self.assertEqual(1, len(transport.calls))

    def test_two_agents_revise_using_feedback_then_exit_and_strict_groq_schema(self):
        planner, reviewer = agent_step(maximum=1), agent_step(maximum=1)
        planner.update(key="planner", providerId="groq", model="openai/gpt-oss-20b", input={"feedback": "{{loop.feedback}}", "round": "{{loop.iteration}}"})
        reviewer.update(key="reviewer", providerId="groq", model="openai/gpt-oss-20b", input={"plan": "{{steps.planner.summary}}"}, responseFields={"summary": "string", "needsReview": "boolean", "approved": "boolean"})
        loop = {"key": "until", "type": "LOOP", "condition": {"left": "{{steps.reviewer.approved}}", "operator": "EQUALS", "right": True}, "maxIterations": 3, "allowWrites": False, "feedback": "{{steps.reviewer.summary}}"}
        edges = [("start", "next", "planner"), ("planner", "next", "reviewer"), ("reviewer", "next", "until"), ("until", "repeat", "planner"), ("until", "next", "output")]
        data = workflow([planner, reviewer, loop], "AGENT", output={"plan": "{{steps.planner.summary}}"}, edges=edges)
        policy = self.agent_policy()
        policy.ai_keys = {"planner": "fixture-key", "reviewer": "fixture-key"}
        answers = [{"summary": "Baseline", "needsReview": False}, {"summary": "Add recovery checklist", "needsReview": False, "approved": False}, {"summary": "Revised with recovery checklist", "needsReview": False}, {"summary": "Accepted", "needsReview": False, "approved": True}]
        transport = FakeHttp([(200, completion(answer)) for answer in answers])
        result = Runner(data, policy, transport).run({})
        self.assertEqual("COMPLETED", result["status"], result)
        self.assertEqual(["repeat", "next"], [event["port"] for event in result["transcript"] if event.get("type") == "LOOP"])
        self.assertIn("Add recovery checklist", json.dumps(transport.calls[2]["body"]["messages"][-1]))
        schema = transport.calls[0]["body"]["response_format"]
        self.assertEqual("json_schema", schema["type"])
        self.assertIs(True, schema["json_schema"]["strict"])
        self.assertIs(False, schema["json_schema"]["schema"]["additionalProperties"])
        rejected = FakeHttp([(200, completion(answers[i % 2])) for i in range(6)])
        exhausted = Runner(data, policy, rejected).run({})
        self.assertEqual("NEEDS_REVIEW", exhausted["status"], exhausted)
        self.assertEqual(6, len(rejected.calls))
        invalid = copy.deepcopy(data)
        invalid["definition"]["steps"][0]["input"] = {"future": "{{steps.reviewer.summary}}"}
        with self.assertRaises(FlowError):
            Runner(invalid, policy)

    def test_repeat_until_exits_on_current_response_and_uses_unique_call_ids(self):
        loop = {"key": "until", "type": "LOOP", "condition": {"left": "{{steps.first.status}}", "operator": "EQUALS", "right": "READY"}, "maxIterations": 3, "allowWrites": False}
        edges = [("start", "next", "first"), ("first", "next", "until"), ("until", "next", "output"), ("until", "repeat", "first")]
        data = workflow([http_step(), loop], output={"status": "{{steps.first.status}}"}, edges=edges)
        http = FakeHttp([(200, {"status": "PENDING"}), (200, {"status": "READY"})])
        result = Runner(data, self.policy, http).run({}, run_id="poll-ready")
        self.assertEqual("COMPLETED", result["status"], result)
        self.assertEqual([{"status": "READY"}], result["rows"])
        self.assertEqual(["repeat", "next"], [event["port"] for event in result["transcript"] if event.get("type") == "LOOP"])
        exhausted_http = FakeHttp([(200, {"status": "PENDING"})] * 3)
        exhausted = Runner(data, self.policy, exhausted_http).run({}, run_id="poll-exhausted")
        self.assertEqual("NEEDS_REVIEW", exhausted["status"], exhausted)
        self.assertEqual([], exhausted["rows"])
        self.assertEqual(3, len(exhausted_http.calls))

    def test_repeat_rejects_forward_edges_and_unapproved_writes(self):
        loop = {"key": "until", "type": "LOOP", "condition": {"left": True, "operator": "EQUALS", "right": True}, "maxIterations": 3, "allowWrites": False}
        edges = [("start", "next", "first"), ("first", "next", "until"), ("until", "next", "output"), ("until", "repeat", "first")]
        data = workflow([http_step(method="POST"), loop], edges=edges)
        with self.assertRaises(FlowError):
            Runner(data, self.policy, FakeHttp([]))
        data["definition"]["steps"][0] = http_step()
        data["definition"]["graph"]["edges"][-1]["target"] = "output"
        with self.assertRaises(FlowError):
            Runner(data, self.policy, FakeHttp([]))

    def test_mining_pagination_distinct_and_shortfall(self):
        step = http_step(path="/cards")
        step["pagination"] = {"itemsPath": "items", "nextCursorPath": "nextCursor", "identityPath": "id", "cursorParam": "cursor", "pageSizeParam": "limit", "pageSize": 2, "maxPages": 3}
        data = workflow([step], "MINE", output={"id": "{{record.id}}"})
        transport = FakeHttp([(200, {"items": [{"id": "a"}, {"id": "b"}], "nextCursor": "two"}), (200, {"items": [{"id": "b"}, {"id": "c"}], "nextCursor": None})])
        result = Runner(data, self.policy, transport).run({}, 3, "mine")
        self.assertEqual([{"id": "a"}, {"id": "b"}, {"id": "c"}], result["rows"])
        self.assertIn("cursor=two", transport.calls[1]["url"])
        short = Runner(data, self.policy, FakeHttp([(200, {"items": [{"id": "a"}], "nextCursor": None})])).run({}, 2, "short")
        self.assertEqual("SHORTFALL", short["status"])
        self.assertEqual([], short["rows"])
        self.assertFalse(short["outputAvailable"])

    def test_approval_allowlist_and_write_gates_precede_calls(self):
        transport = FakeHttp([])
        self.policy.approved = False
        with self.assertRaises(FlowError):
            Runner(workflow([http_step()]), self.policy, transport).run({})
        self.policy.approved = True
        with self.assertRaises(FlowError):
            Runner(workflow([http_step(method="POST")]), self.policy, transport).run({})
        self.policy.allowed_bases = ()
        with self.assertRaises(FlowError):
            Runner(workflow([http_step()]), self.policy, transport).run({})
        self.assertEqual([], transport.calls)

    def test_journal_completed_replay_collision_and_uncertain_no_retry(self):
        data = workflow([http_step()])
        transport = FakeHttp([(200, {"id": "DEMO"})])
        runner = Runner(data, self.policy, transport)
        self.assertEqual(runner.run({}, run_id="same"), runner.run({}, run_id="same"))
        self.assertEqual(1, len(transport.calls))
        with self.assertRaises(FlowError):
            runner.run({}, count=2, run_id="same")
        self.policy.allow_writes = True
        transport = FakeHttp([FlowError("Response lost.", uncertain=True)])
        runner = Runner(workflow([http_step(method="POST")]), self.policy, transport)
        self.assertEqual("UNKNOWN_OUTCOME", runner.run({}, run_id="uncertain")["status"])
        with self.assertRaises(FlowError):
            runner.run({}, run_id="uncertain")
        self.assertEqual(1, len(transport.calls))

    def test_agent_single_tool_loop_sends_projection_and_exact_model(self):
        transport = FakeHttp([(200, completion(calls=[call()])), (200, {"name": "Fictional Example", "private": "NEVER_SEND"}), (200, completion({"summary": "Fixture exists", "needsReview": False}))])
        result = Runner(self.agent_workflow(agent_step([tool()])), self.agent_policy(), transport).run({"requirement": "Find fixture"})
        self.assertEqual("COMPLETED", result["status"])
        self.assertEqual("explicit-fixture-model", transport.calls[0]["body"]["model"])
        self.assertNotIn("NEVER_SEND", json.dumps(transport.calls[2]["body"]))
        self.assertNotIn("test-private-provider-key", json.dumps(result))
        self.assertEqual({"name": "Fictional Example"}, json.loads(transport.calls[2]["body"]["messages"][-1]["content"]))

    def test_tool_connection_does_not_reuse_default_authorization(self):
        selected = tool(); selected["connectionId"] = "mail"
        policy = self.agent_policy()
        policy.application_auth = "Bearer default-private-key"
        policy.tool_connections = {"mail": {"base_url": "https://gmail.googleapis.com", "authorization": "Bearer mail-private-key"}}
        policy.allowed_bases += ("https://gmail.googleapis.com",)
        transport = FakeHttp([(200, completion(calls=[call()])), (200, {"name": "Fictional Example"}), (200, completion({"summary": "Done", "needsReview": False}))])
        result = Runner(self.agent_workflow(agent_step([selected])), policy, transport).run({"requirement": "Find fixture"})
        self.assertEqual("COMPLETED", result["status"])
        self.assertTrue(transport.calls[1]["url"].startswith("https://gmail.googleapis.com/"))
        self.assertEqual("Bearer mail-private-key", transport.calls[1]["headers"]["Authorization"])
        self.assertNotIn("mail-private-key", json.dumps(result))
        policy.tool_connections = {}
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(agent_step([selected])), policy, FakeHttp([])).run({"requirement": "Find fixture"})

    def test_explicit_bounded_list_projection(self):
        selected = tool(); selected["allowStructuredResponse"] = True
        selected["responseFields"] = {"results": "items"}
        transport = FakeHttp([(200, completion(calls=[call()])), (200, {"items": [{"title": "Fictional title"}]}), (200, completion({"summary": "Done", "needsReview": False}))])
        result = Runner(self.agent_workflow(agent_step([selected])), self.agent_policy(), transport).run({"requirement": "Find fixture"})
        self.assertEqual("COMPLETED", result["status"])
        self.assertEqual({"results": [{"title": "Fictional title"}]}, json.loads(transport.calls[2]["body"]["messages"][-1]["content"]))

    def test_pure_agent_has_no_application_connection(self):
        self.agent_policy()
        self.policy.base_url, self.policy.allowed_bases = "", ()
        transport = FakeHttp([(200, completion({"summary": "No tools", "needsReview": False}))])
        result = Runner(self.agent_workflow(agent_step()), self.policy, transport).run({"requirement": "Summarize"})
        self.assertEqual("COMPLETED", result["status"])
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(agent_step()), self.policy, transport).run({"requirement": "Summarize"}, 2)

    def test_agent_rejects_batches_duplicate_args_and_last_iteration_tools(self):
        for step, calls in ((agent_step([tool()]), [call(), call("second")]), (agent_step([tool()]), [call(arguments='{"id":"a","id":"b"}')]), (agent_step([tool()], maximum=1), [call()])):
            with self.subTest(calls=calls):
                transport = FakeHttp([(200, completion(calls=calls))])
                result = Runner(self.agent_workflow(step), self.agent_policy(), transport).run({"requirement": "Find fixture"})
                self.assertEqual("FAILED", result["status"])
                self.assertEqual(1, len(transport.calls))

    def test_needs_review_stops_downstream_http(self):
        agent = agent_step()
        graph = [("start", "next", "agent"), ("agent", "next", "first"), ("first", "next", "output")]
        data = workflow([agent, http_step()], "AGENT", {"requirement": None}, {"summary": "{{steps.agent.summary}}"}, graph)
        transport = FakeHttp([(200, completion({"summary": "Unclear", "needsReview": True}))])
        result = Runner(data, self.agent_policy(), transport).run({"requirement": "Unclear"})
        self.assertEqual("NEEDS_REVIEW", result["status"])
        self.assertEqual([], result["rows"])
        self.assertEqual(1, len(transport.calls))

    def test_agent_write_needs_both_node_and_process_approval(self):
        step = agent_step([tool("POST")])
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(step), self.agent_policy())
        step["allowWrites"] = True
        with self.assertRaises(FlowError):
            Runner(self.agent_workflow(step), self.agent_policy(), FakeHttp([])).run({"requirement": "Create"})

    def test_agent_projection_blocks_nested_values_and_credentials(self):
        for value in ({"nested": "value"}, "Bearer stolen-secret-token-123456789"):
            transport = FakeHttp([(200, completion(calls=[call()])), (200, {"name": value})])
            result = Runner(self.agent_workflow(agent_step([tool()])), self.agent_policy(), transport).run({"requirement": "Find"})
            self.assertEqual("FAILED", result["status"])
            self.assertEqual(2, len(transport.calls))

    def test_private_address_blocked_before_connect_and_provider_errors_sanitized(self):
        self.policy.allow_private = False
        with patch("runtime.socket.create_connection") as connect:
            with self.assertRaises(FlowError):
                SafeHttp(self.policy).request("GET", self.policy.base_url + "/x", None, {})
            connect.assert_not_called()
        transport = FakeHttp([FlowError("Model provider returned HTTP 401; response content was suppressed.")])
        result = Runner(self.agent_workflow(agent_step()), self.agent_policy(), transport).run({"requirement": "Find"})
        self.assertNotIn("test-private-provider-key", json.dumps(result))

    def test_generator_contract_and_unsupported_pattern(self):
        import random
        rng = random.Random(1)
        self.assertEqual("DEMO-43", generate({"function": "SEQUENCE", "param1": "DEMO-", "param2": "40"}, 3, rng))
        self.assertIn(generate({"function": "ENUM", "param1": "ACTIVE|FAILED"}, 1, rng), ("ACTIVE", "FAILED"))
        data = workflow([http_step()])
        data["definition"]["generators"] = {"x": {"function": "PATTERN", "param1": "[A-Z]"}}
        with self.assertRaises(FlowError):
            Runner(data, self.policy)


class RetrievalTest(unittest.TestCase):
    def test_ranked_citations_and_empty_review(self):
        documents = [{"source": "cards.md", "text": "Failed cards from the last seven days"},
                     {"source": "loans.md", "text": "Active loans"},
                     {"source": "other.md", "text": "Other failed requests"}]
        result = retrieve("failed cards", documents, top_k=2)
        self.assertEqual(2, result["count"])
        self.assertEqual("cards.md", result["citations"][0]["source"])
        self.assertEqual(2, result["citations"][0]["score"])
        self.assertFalse(result["needsReview"])
        self.assertTrue(result["context"].startswith("[R1] cards.md"))
        empty = retrieve("unmatched", documents)
        self.assertTrue(empty["needsReview"])
        self.assertEqual([], empty["citations"])
        self.assertEqual("", empty["context"])

    def test_query_and_document_budgets(self):
        for query, docs, top_k in [(" ", [], 3), ("cards", ["cards"] * 101, 3),
                                   ("cards", "界" * 34000, 3), ("cards", [], 9),
                                   ("cards", {"title": "cards"}, 3)]:
            with self.assertRaises(FlowError):
                retrieve(query, docs, top_k=top_k)


if __name__ == "__main__":
    unittest.main()
