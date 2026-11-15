import { Client } from '@modelcontextprotocol/client';
import { StdioClientTransport } from '@modelcontextprotocol/client/stdio';

const DEFAULT_PYTHON = process.platform === 'win32' ? 'python.exe' : 'python3';

/**
 * MCP adapter for JavaScript BDD/test-data agents.
 * The agent interprets a scenario; a saved Nexus design generates the data.
 */
export class NexusDataConnect {
  constructor({
    python = process.env.TDM_NEXUS_MCP_PYTHON || DEFAULT_PYTHON,
    nexusUrl = process.env.TDM_NEXUS_URL || 'http://127.0.0.1:8088',
    token = process.env.TDM_NEXUS_API_TOKEN,
    outputDir = process.env.TDM_NEXUS_OUTPUT_DIR,
  } = {}) {
    if (!token?.trim()) throw new Error('TDM_NEXUS_API_TOKEN is required');
    this.python = python;
    this.nexusUrl = nexusUrl;
    this.token = token;
    this.outputDir = outputDir;
    this.client = null;
  }

  async connect() {
    if (this.client) return this;
    const client = new Client({ name: 'tdm-nexus-dataconnect-js-client', version: '0.1.0' });
    const transport = new StdioClientTransport({
      command: this.python,
      args: ['-m', 'tdm_nexus_mcp.server'],
      env: {
        ...process.env,
        TDM_NEXUS_URL: this.nexusUrl,
        TDM_NEXUS_API_TOKEN: this.token,
        ...(this.outputDir ? { TDM_NEXUS_OUTPUT_DIR: this.outputDir } : {}),
      },
    });
    try {
      await client.connect(transport);
      this.client = client;
      return this;
    } catch (error) {
      await client.close().catch(() => {});
      throw error;
    }
  }

  async close() {
    const client = this.client;
    this.client = null;
    if (client) await client.close();
  }

  async call(name, args = {}) {
    if (!this.client) throw new Error('Connect to the Nexus MCP server first');
    const result = await this.client.callTool({ name, arguments: args });
    if (result.isError) {
      const message = result.content?.filter((item) => item.type === 'text').map((item) => item.text).join('\n');
      throw new Error(message || `${name} failed`);
    }
    if (result.structuredContent && typeof result.structuredContent === 'object') {
      return result.structuredContent;
    }
    const text = result.content?.find((item) => item.type === 'text')?.text;
    if (!text) throw new Error(`${name} returned no JSON result`);
    try {
      return JSON.parse(text);
    } catch {
      throw new Error(`${name} returned invalid JSON`);
    }
  }

  listDesigns(search = '', limit = 20) {
    return this.call('list_data_designs', { search, limit });
  }

  describeDesign(specId) {
    return this.call('describe_data_design', { spec_id: specId });
  }

  listRules(search = '', limit = 30, offset = 0) {
    return this.call('list_generation_rules', { search, limit, offset });
  }

  preview(specId, count = 5) {
    return this.call('preview_data_design', { spec_id: specId, count });
  }

  generate({ specId, requestKey, mode = 'FRESH', seed = '', count, inlineLimit = 10 }) {
    return this.call('generate_test_data', {
      spec_id: specId,
      request_key: requestKey,
      mode,
      seed,
      ...(count === undefined ? {} : { count }),
      inline_limit: inlineLimit,
    });
  }

  page(specId, runId, offset = 0, limit = 20) {
    return this.call('get_test_data_page', {
      spec_id: specId, run_id: runId, offset, limit,
    });
  }

  exportRun(specId, runId, format = 'JSON') {
    return this.call('export_test_data', {
      spec_id: specId, run_id: runId, file_format: format,
    });
  }
}
