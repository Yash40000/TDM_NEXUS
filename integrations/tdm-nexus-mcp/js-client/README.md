# JavaScript DataConnect adapter for Nexus

Use this from a JavaScript BDD or LangChain agent in place of its
GenRocket-specific MCP calls. It speaks MCP over stdio to the local Nexus
server. It does **not** emulate GenRocket's tool names or create a reviewed
Nexus design from a BDD scenario.

## Set up

Install the Python MCP server from the [parent README](../README.md), then:

```powershell
cd js-client
npm ci
$env:TDM_NEXUS_MCP_PYTHON = (Resolve-Path ..\.venv\Scripts\python.exe).Path
$env:TDM_NEXUS_URL = 'http://127.0.0.1:8088'
$env:TDM_NEXUS_API_TOKEN = Read-Host 'Nexus API token'
npm test
```

Create a reviewed design in Nexus **Self Service → Data from test cases** and
create a user-owned token under **Access Control → API tokens** first. Never put
the token into source code, `.env.example`, chat, or test fixtures.

## Call from your agent

```js
import { NexusDataConnect } from './src/nexus-dataconnect.mjs';

const nexus = await new NexusDataConnect().connect();
try {
  const designs = await nexus.listDesigns('failed card');
  // Your agent selects a matching design. Ask a human when ambiguous.
  const specId = designs.designs[0].id;
  const preview = await nexus.preview(specId, 5);
  // Show the preview for review before generation.
  const run = await nexus.generate({
    specId,
    requestKey: 'bdd-failed-card-case-001',
    mode: 'FRESH',
    count: 50,
  });
  const result = await nexus.exportRun(specId, run.runId, 'JSON');
  console.log({ preview, runId: run.runId, outputFile: result.path });
} finally {
  await nexus.close();
}
```

The saved design sets the maximum count (up to 1,000), fields, generator rules,
and checks. A run may request fewer records. Keep the same `requestKey` and
inputs when retrying an uncertain run. A new key requests a new run. The
result is synthetic data only; no application state or database load occurs.

For a BDD agent, replace its GenRocket discovery/generation/export calls with
`listDesigns`/`describeDesign`/`preview`/`generate`/`page`/`exportRun`.
Preserve its existing BDD interpretation and AI provider. The actual upstream
script still needs its imports and payload mapping changed once available.
