import { WorkflowError, assert, countConfig } from './utils.js';

const LOGIN_URL = () => process.env.DATACONNECT_LOGIN_URL || 'https://dataconnect.genrocket.com/daas/login';
const API_URL = () => process.env.DATACONNECT_API_URL || 'https://dataconnect.genrocket.com';
const MCP_URL = () => process.env.DATACONNECT_MCP_URL || 'https://dataconnect-mcp.genrocket.com/mcp';

async function fetchJson(url, options = {}, expected = 'object') {
  const res = await fetch(url, { ...options, signal: AbortSignal.timeout(countConfig('HTTP_TIMEOUT_MS', 20000, 1000, 120000)) });
  const raw = await res.text();
  let body;
  try { body = JSON.parse(raw); } catch { throw new WorkflowError('GENROCKET_GENERATION_FAILED', `GenRocket returned non-JSON HTTP ${res.status}`); }
  if (!res.ok || (body?.success === false)) {
    const code = String(body?.errorCode || 'UNKNOWN');
    if (code.includes('QUOTA')) throw new WorkflowError('QUOTA_EXCEEDED', `GenRocket quota issue: ${code}`);
    throw new WorkflowError('GENROCKET_GENERATION_FAILED', `GenRocket API HTTP ${res.status}: ${code}`);
  }
  if (expected === 'array') assert(Array.isArray(body), 'GENROCKET_GENERATION_FAILED', 'Generation response must be a JSON array');
  return body;
}

/** MCP SDK abstracts session IDs, JSON-RPC, SSE, and initialized notifications. */
export class GenRocketClient {
  constructor() { this.token = null; this.expiresAt = 0; this.mcp = null; this.transport = null; this.connectedToken = null; this.catalog = null; this.industriesCache = null; }
  async authenticate() {
    if (this.token && Date.now() + 120000 < this.expiresAt) return this.token;
    const names = ['DATACONNECT_ORG_EXTERNAL_ID','DATACONNECT_CLIENT_EXTERNAL_ID','DATACONNECT_USER_EXTERNAL_ID','DATACONNECT_ORG_API_KEY'];
    for (const name of names) assert(process.env[name], 'GENROCKET_AUTH_FAILED', `Missing ${name}; configure .env or secret manager`);
    const body = {
      orgExternalId: process.env.DATACONNECT_ORG_EXTERNAL_ID,
      clientExternalId: process.env.DATACONNECT_CLIENT_EXTERNAL_ID,
      userExternalId: process.env.DATACONNECT_USER_EXTERNAL_ID,
      orgApiKey: process.env.DATACONNECT_ORG_API_KEY
    };
    let result;
    try { result = await fetchJson(LOGIN_URL(), { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify(body) }); }
    catch { throw new WorkflowError('GENROCKET_AUTH_FAILED', 'GenRocket login failed; verify identity, quota and credentials'); }
    assert(typeof result.token === 'string' && result.token.length > 20, 'GENROCKET_AUTH_FAILED', 'GenRocket login returned no token');
    this.token = result.token;
    this.expiresAt = Date.now() + 60*60*1000;
    return this.token;
  }
  async listGenerators() {
    if (this.catalog) return this.catalog;
    const data = await fetchJson(`${API_URL()}/daas/generators`);
    assert(Array.isArray(data.generators), 'GENROCKET_GENERATION_FAILED', 'Invalid generator catalog');
    this.catalog = data.generators.map(x => x.name).filter(Boolean);
    return this.catalog;
  }
  async listIndustries() {
    if (this.industriesCache) return this.industriesCache;
    const result = await fetchJson(`${API_URL()}/daas/industries`);
    this.industriesCache = result.industries;
    return this.industriesCache;
  }
  async connect() {
    await this.authenticate();
    if (this.mcp && this.connectedToken === this.token && Date.now() + 120000 < this.expiresAt) return;
    await this.close();
    let client; let transport;
    try {
      const [{ Client }, { StreamableHTTPClientTransport }] = await Promise.all([
        import('@modelcontextprotocol/sdk/client/index.js'),
        import('@modelcontextprotocol/sdk/client/streamableHttp.js')
      ]);
      transport = new StreamableHTTPClientTransport(new URL(MCP_URL()), {
        requestInit: { headers: { Authorization: `Bearer ${this.token}` } }
      });
      client = new Client({ name: 'bdd-test-data-orchestrator', version: '1.0.0' }, { capabilities: {} });
      await client.connect(transport);
      const tools = await client.listTools();
      assert(tools.tools?.some(t => t.name === 'generate_data'), 'MCP_CONNECTION_FAILED', 'GenRocket MCP does not expose generate_data');
      this.mcp = client; this.transport = transport; this.connectedToken = this.token;
    } catch (e) {
      try { await client?.close(); } catch {}
      try { await transport?.close(); } catch {}
      await this.close();
      throw new WorkflowError('MCP_CONNECTION_FAILED', `Could not initialize GenRocket MCP: ${e.code || 'connection error'}`);
    }
  }
  async generate(payload) {
    assert(payload.loopCount >= 1 && payload.loopCount <= 10000, 'VALIDATION_ERROR', 'GenRocket request must contain 1..10000 records');
    let connected = false;
    try { await this.connect(); connected = true; }
    catch (err) {
      // REST fallback only if MCP never successfully connected; no retry after an ambiguous tool timeout.
      if (process.env.DATACONNECT_REST_FALLBACK === 'true' && err.code === 'MCP_CONNECTION_FAILED') return this.generateViaRest(payload);
      throw err;
    }
    try {
      const response = await this.mcp.callTool({ name: 'generate_data', arguments: payload });
      return parseMcpData(response);
    } catch (err) {
      // No automatic retry: we cannot know whether a failed/timeout request consumed billable GB.
      if (err instanceof WorkflowError) throw err;
      throw new WorkflowError('MCP_GENERATION_FAILED', 'GenRocket MCP generation failed or has uncertain execution status; do not automatically retry.', {connected});
    }
  }
  async generateViaRest(payload) {
    const token = await this.authenticate();
    return fetchJson(`${API_URL()}/daas/generate`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Daas-Token': token }, body: JSON.stringify(payload) }, 'array');
  }
  async close() { const c = this.mcp; const t = this.transport; this.mcp = null; this.transport = null; this.connectedToken = null; try { await c?.close(); } catch {} try { await t?.close(); } catch {} }
}

export function parseMcpData(response) {
  if (response?.isError) throw new WorkflowError('MCP_GENERATION_FAILED', 'GenRocket MCP returned isError=true');
  const candidate = response?.structuredContent;
  const values = [];
  if (candidate !== undefined) values.push(candidate);
  for (const item of response?.content ?? []) if (item.type === 'text') {
    try { values.push(JSON.parse(item.text)); } catch {
      const i = item.text.indexOf('['); const j = item.text.lastIndexOf(']');
      if (i>=0 && j>i) { try { values.push(JSON.parse(item.text.slice(i,j+1))); } catch {} }
    }
  }
  for (const val of values) {
    if (Array.isArray(val)) return val;
    if (val?.success === false) {
      const code = String(val.errorCode || 'MCP_TOOL_ERROR');
      if (code.includes('QUOTA')) throw new WorkflowError('QUOTA_EXCEEDED', `GenRocket quota issue: ${code}`);
      throw new WorkflowError('MCP_GENERATION_FAILED', `GenRocket tool returned ${code}`);
    }
    if (Array.isArray(val?.records)) return val.records;
    if (Array.isArray(val?.data)) return val.data;
    if (Array.isArray(val?.result)) return val.result;
    if (Array.isArray(val?.rows)) return val.rows;
    if (Array.isArray(val?.result?.records)) return val.result.records;
  }
  throw new WorkflowError('MCP_GENERATION_FAILED', 'MCP tool did not return a recognizable JSON array');
}

/** Offline demo. NOT real GenRocket output; used solely for integration/unit tests. */
export class MockGenRocketClient {
  constructor() { this.seq = 0; this.calls = []; }
  async authenticate() { return 'mock'; }
  async listGenerators() { return ['UUIDGen','NameGen','IndianNameGen','FullNameGen','UsernameGen','FirstNameGen']; }
  async listIndustries() { return ['Banking','Insurance','Healthcare','NO_INDUSTRY']; }
  async generate(payload) {
    this.calls.push(payload);
    return Array.from({length: payload.loopCount}, (_,i) => Object.fromEntries(payload.attributes.map(a => {
      const n = this.seq++;
      if (Array.isArray(a.listOfOptions)) return [a.name, a.listOfOptions[i % a.listOfOptions.length]];
      const gen = a.generator?.[0]?.name;
      if (gen === 'UUIDGen') return [a.name, `00000000-0000-4000-8000-${String(n+1).padStart(12, '0')}`];
      if (gen?.includes('Name')) return [a.name, ['Aarav Sharma','Maya Patel','Liam Jones'][i%3]];
      if (gen === 'UsernameGen') return [a.name, `testuser${n}@example.invalid`];
      if (a.regex) return [a.name, 'MOCK_REGEX_VALUE'];
      return [a.name, a.dataType === 'integer' ? 42 : a.dataType === 'decimal' ? 12.5 : a.dataType === 'boolean' ? true : `mock_${a.name}_${n}`];
    })));
  }
  async close() {}
}
