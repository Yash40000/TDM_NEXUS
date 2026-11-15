"""Local stdio MCP server for reviewed, synthetic-only TDM Nexus generation."""

from __future__ import annotations

from mcp.server import MCPServer
from mcp.server.mcpserver.exceptions import ToolError

from .bridge import DataConnect, DataConnectError


mcp = MCPServer("TDM Nexus DataConnect")


def _bridge() -> DataConnect:
    try:
        return DataConnect()
    except DataConnectError as error:
        raise ToolError(str(error)) from error


def _call(method: str, *args: object, **kwargs: object) -> dict:
    try:
        return getattr(_bridge(), method)(*args, **kwargs)
    except DataConnectError as error:
        raise ToolError(str(error)) from error


@mcp.tool()
def list_data_designs(search: str = "", limit: int = 20) -> dict:
    """Find reviewed synthetic-only data designs owned by the Nexus API-token account.

    Search design names and scenario descriptions before requesting generation.
    This does not access source databases or create application records.
    """
    return _call("list_specs", search, limit)


@mcp.tool()
def describe_data_design(spec_id: str) -> dict:
    """Inspect the fields, generator names and checks of one reviewed data design."""
    return _call("describe_spec", spec_id)


@mcp.tool()
def list_generation_rules(search: str = "", limit: int = 30, offset: int = 0) -> dict:
    """Search the Nexus generator catalog; new rules must be reviewed in the Nexus UI."""
    return _call("list_generators", search, limit, offset)


@mcp.tool()
def preview_data_design(spec_id: str, count: int = 5) -> dict:
    """Preview up to five records from a reviewed design without creating a run."""
    return _call("preview_spec", spec_id, count)


@mcp.tool()
def generate_test_data(spec_id: str, request_key: str, mode: str = "FRESH",
                       seed: str = "", count: int | None = None,
                       inline_limit: int = 10) -> dict:
    """Generate validated synthetic JSON using a reviewed design.

    The caller supplies an 8–100 character request_key. If the outcome is
    uncertain, retry with the SAME request_key and inputs; Nexus returns the
    original run. Use a new key only for a new run. FRESH uses a new random seed;
    REPEATABLE requires seed. Count cannot exceed the saved design's limit.
    Only inline_limit records are returned here; page or export the full run.
    This never loads a database or launches application setup.
    """
    return _call("generate", spec_id, request_key, mode, seed, count, inline_limit)


@mcp.tool()
def get_test_data_page(spec_id: str, run_id: str, offset: int = 0,
                       limit: int = 20) -> dict:
    """Read 1–50 validated records from a saved generation run.

    Nexus recomputes and verifies the run against its stored output hash.
    """
    return _call("get_run_page", spec_id, run_id, offset, limit)


@mcp.tool()
def export_test_data(spec_id: str, run_id: str, file_format: str = "JSON") -> dict:
    """Write a saved run as JSON, CSV or XLSX into the configured local output directory.

    The model cannot choose a file path. JSON preserves exact values; CSV/XLSX
    protect spreadsheet readers from formula-like strings.
    """
    return _call("export_run", spec_id, run_id, file_format)


def main() -> None:
    mcp.run()


if __name__ == "__main__":
    main()
