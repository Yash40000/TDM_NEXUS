import os
import sys
import unittest
from unittest.mock import patch

from mcp import Client, StdioServerParameters

from tdm_nexus_mcp.bridge import DataConnectError
from tdm_nexus_mcp import server


class FakeBridge:
    def list_specs(self, search="", limit=20):
        return {"designs": [{"id": "reviewed-design"}], "shown": 1, "available": 1}

    def generate(self, spec_id, request_key, mode, seed, count, inline_limit):
        return {"runId": "saved-run", "count": 2, "records": [{"id": "A1"}],
                "applicationStatePrepared": False}

    def preview_spec(self, spec_id, count):
        raise DataConnectError("Preview failed safely")


class McpProtocolTest(unittest.IsolatedAsyncioTestCase):
    async def test_tools_are_discoverable_and_callable_over_mcp(self):
        with patch.object(server, "_bridge", return_value=FakeBridge()):
            async with Client(server.mcp) as client:
                names = {tool.name for tool in (await client.list_tools()).tools}
                self.assertEqual({
                    "list_data_designs", "describe_data_design", "list_generation_rules",
                    "preview_data_design", "generate_test_data", "get_test_data_page",
                    "export_test_data"}, names)
                listed = await client.call_tool("list_data_designs", {"search": "banking"})
                self.assertFalse(listed.is_error)
                self.assertIn("reviewed-design", str(listed.content))
                generated = await client.call_tool("generate_test_data", {
                    "spec_id": "reviewed-design", "request_key": "build-1234"})
                self.assertFalse(generated.is_error)
                self.assertIn("saved-run", str(generated.content))
                failed = await client.call_tool("preview_data_design", {
                    "spec_id": "reviewed-design"})
                self.assertTrue(failed.is_error)
                self.assertIn("Preview failed safely", str(failed.content))

    async def test_server_starts_over_stdio(self):
        params = StdioServerParameters(
            command=sys.executable,
            args=["-m", "tdm_nexus_mcp.server"],
            env={**os.environ, "TDM_NEXUS_API_TOKEN": ""},
        )
        async with Client(params) as client:
            names = {tool.name for tool in (await client.list_tools()).tools}
            self.assertIn("generate_test_data", names)
            denied = await client.call_tool("list_data_designs", {})
            self.assertTrue(denied.is_error)
            self.assertIn("TDM_NEXUS_API_TOKEN", str(denied.content))


if __name__ == "__main__":
    unittest.main()
