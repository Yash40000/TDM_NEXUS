# TDM Nexus DataConnect MCP

A local MCP server for **deterministic, on-demand synthetic test data**. It connects
to TDM Nexus's existing reviewed **Self Service → Data from test cases**
specifications. An agent can find an appropriate design, preview it, generate a
bounded run, retrieve pages, and export JSON, CSV or XLSX. The same Nexus
generator catalog, validation, permissions, audit, count cap, idempotency key
and verification receipt are used. The MCP server has no database connection.

The [JavaScript client](js-client/README.md) can call these tools from another
agent. The [BDD agent adaptation](bdd-agent/README.md) applies that client to
the supplied GenRocket BDD script while retaining its scenario parsing,
validation, relationship linking and output formats.

The server intentionally does **not** create or change designs, run AI planning,
extract real data, execute an API flow, or load a database. Review and save the
design in Nexus first. Application setup remains a separate governed action.

## Set up on Windows

Python 3.11 or later is required. From this directory:

```powershell
py -3.11 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e .
```

1. In TDM Nexus, open **Self Service → Data from test cases**. Use **Try banking
   example**, review the fields/checks and save a specification. No source
   database or AI provider is needed.
2. In **Access Control → API tokens**, create a token for that same account.
   It needs `provision.read` to browse and `provision.run` to preview or generate.
   Treat the token like a password; it is only shown once and expires after 30 days.
3. Supply these environment variables to the MCP host process:

   - `TDM_NEXUS_URL=http://127.0.0.1:8088` (default; use HTTPS for a remote Nexus)
   - `TDM_NEXUS_API_TOKEN` = your token, supplied through your secret manager
   - `TDM_NEXUS_OUTPUT_DIR` = optional local directory for exported files

The host launches `.venv\Scripts\python.exe -m tdm_nexus_mcp.server` from this
directory over **stdio**. Configure the MCP host's command/args accordingly;
keep the token out of committed configuration and chat messages. Stdio does
not open another network port. The bridge only calls the configured Nexus URL.

## Agent workflow

1. Call `list_data_designs` and `describe_data_design` to choose a reviewed
   design. `list_generation_rules` helps explain available rules but does not
   create a design.
2. Call `preview_data_design` (at most five records) and inspect shape/rules.
3. Call `generate_test_data` with an explicit request key, mode and count.
   `FRESH` uses a new seed; `REPEATABLE` needs a supplied seed. The count may
   be lower than the saved maximum, never higher. A retry of an uncertain run
   must use the **same request key and inputs**.
4. The generation result includes the run ID, output hash, verification status
   and at most 20 inline records. Use `get_test_data_page` for more records or
   `export_test_data` to save the complete JSON/CSV/XLSX file locally.

Exports contain only synthetic records. CSV/XLSX flatten nested JSON paths and
prefix formula-like strings with an apostrophe for spreadsheet safety; JSON
preserves exact values. Each export uses a generated filename inside the
configured output directory. A generated payload is **not proof that an
application accepted it**.

The underlying [Data from test cases API](../../docs/enterprise/SCENARIO_DATA_SERVICE.md)
limits each reviewed design to 1,000 records and 20 scalar fields. This MCP
server does not claim GenRocket's volume, industry coverage or remote DaaS
capabilities. REST access already exists in Nexus; this package adds a local MCP
interface. A remote MCP endpoint requires a separate authenticated deployment.

## Test

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
```

The tests use a fake local Nexus HTTP endpoint and an in-memory MCP client.
They do not create an API token, call a model, touch a source database or alter
your Nexus metadata.
