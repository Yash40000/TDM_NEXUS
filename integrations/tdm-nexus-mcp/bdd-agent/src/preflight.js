import { GenRocketClient } from './dataconnect.js';
import { loadGenRocketSecrets } from './cloud.js';
import { NexusClient } from './nexus.js';
try { process.loadEnvFile('.env'); } catch {}
const provider=process.env.TDM_PROVIDER || 'nexus';
const client=provider==='genrocket'?new GenRocketClient():new NexusClient();
try {
  if (provider==='genrocket') await loadGenRocketSecrets();
  const [gens,industries]=await Promise.all([client.listGenerators(),client.listIndustries()]);
  console.log(`Catalog check: ${gens.length} ${provider} generators${industries?.length?`; industries: ${industries.join(', ')}`:''}`);
  if (provider==='genrocket') await client.authenticate();
  await client.connect();
  console.log(`${provider} MCP: connected (no generation call made)`);
} catch(err) { console.error(`Preflight failed: ${err.code||'DEPENDENCY_ERROR'} - ${err.message}`); process.exitCode=1; }
finally { await client.close(); }
