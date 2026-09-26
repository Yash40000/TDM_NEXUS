/* Scenara client deck. Install pptxgenjs outside the product dependency tree.
   NODE_PATH=<build-directory>/node_modules node scripts/docs/build-technical-deck.cjs
   Source notes are drawn from the accompanying specification; no credentials. */
const pptxgen = require('pptxgenjs');
const fs = require('fs');
const path = require('path');
const root = path.resolve(__dirname, '../..');
const out = path.join(root, process.env.SCENARA_DECK_QA_LIMIT ? 'target-data-spec/docs-qa/partial.pptx' : 'docs/client/SCENARA_TECHNICAL_SPECIFICATION.pptx');
const spec = fs.readFileSync(path.join(root, 'docs/client/SCENARA_TECHNICAL_SPECIFICATION.md'), 'utf8');
const sections = new Map([...spec.matchAll(/^## (\d+)\. ([\s\S]*?)(?=^## |$(?![\s\S]))/gm)].map(m => [+m[1], m[2]]));
const p = new pptxgen(); p.layout = 'LAYOUT_WIDE';
p.author = 'Scenara Engineering'; p.subject = 'Technical specification and client deployment';
p.title = 'Scenara | Technical architecture and client deployment'; p.company = 'Scenara'; p.lang = 'en-US';
p.theme = { headFontFace: 'Arial', bodyFontFace: 'Arial', lang: 'en-US' };
const C = { ink:'12242C', dark:'102D32', teal:'006D72', mint:'A8E6D3', light:'EFF6F5', white:'FFFFFF', gray:'52656E', amber:'8A4B00', pale:'FFF1DB' };
let n = 0;
function text(s,t,x,y,w,h,size=16,color=C.ink,bold=false){s.addText(t,{x,y,w,h,fontFace:'Arial',fontSize:size,color,bold,margin:0,breakLine:false,valign:'mid'});}
function base(title,tag='TECHNICAL SPECIFICATION',dark=false,sec=[]){
 const s=p.addSlide();n++;s.background={color:dark?C.dark:C.white};
 text(s,tag.toUpperCase(),.55,.38,12,.25,11,dark?C.mint:C.teal,true);
 text(s,title,.55,.95,12.2,1.05,34,dark?C.white:C.ink,true);
 text(s,'SCENARA  /  SOURCE SNAPSHOT 26 SEP 2026',.55,7.03,10,.2,9,dark?C.mint:C.gray);
 text(s,String(n).padStart(2,'0'),12.1,7.01,.6,.23,11,dark?C.mint:C.gray);
 s.addNotes('Source-grounded specification, not client certification. See docs/client/SCENARA_TECHNICAL_SPECIFICATION.md.\n\n'+sec.map(i=>sections.get(i)||'').join('\n\n'));
 return s;
}
function card(s,x,y,w,h,title,body,dark=false){
 s.addShape(p.ShapeType.roundRect,{x,y,w,h,rectRadius:.12,fill:{color:dark?'1C4348':C.light},line:{color:dark?'1C4348':C.light},radius:.1});
 text(s,title,x+.22,y+.2,w-.44,.6,20,dark?C.mint:C.teal,true);
 text(s,body,x+.22,y+.97,w-.44,h-1.17,16,dark?C.white:C.ink);
}
function grid(title,items,sec=[],dark=false){
 const s=base(title,'IMPLEMENTATION & BOUNDARIES',dark,sec);const rows=items.length>3?2:1;const cols=rows===2?2:items.length;
 const w=(12.23-(cols-1)*.32)/cols,h=rows===2?2.05:3.85;
 items.forEach((a,i)=>card(s,.55+(i%cols)*(w+.32),2.28+Math.floor(i/cols)*(h+.3),w,h,a[0],a[1],dark));return s;
}
function flow(title,steps,foot,sec=[]){
 const s=base(title,'EXECUTION CONTRACT',false,sec);const w=(12.23-(steps.length-1)*.34)/steps.length;
 steps.forEach((a,i)=>{card(s,.55+i*(w+.34),2.6,w,2.8,a[0],a[1]);if(i<steps.length-1)text(s,'›',.55+w+i*(w+.34)+.07,3.6,.2,.4,24,C.teal,true);});
 text(s,foot,.65,5.95,12, .7,17,C.gray);return s;
}
function table(title,headers,rows,sec=[]){
 const s=base(title,'REFERENCE MATRIX',false,sec);
 s.addTable([headers.map(text=>({text,options:{bold:true,color:C.white,fill:C.teal}})),...rows],{x:.55,y:2.25,w:12.23,h:4.1,border:{type:'solid',color:'DCE8E6',pt:1},fontFace:'Arial',fontSize:14,color:C.ink,fill:C.white,margin:.14,rowH:.58,colW:headers.length===3?[2.25,4.7,5.28]:[3.8,8.43],autoPage:false, valign:'mid'});return s;
}

let s=base('Scenara','TECHNICAL ARCHITECTURE & CLIENT DEPLOYMENT',true,[1,2]);
text(s,'From requirements to governed test data',.6,2.22,11.8,.7,28,C.mint,true);
card(s,.6,3.4,3.8,2.15,'Design','Metadata • relationships\nPolicies • reviewed specifications',true);
card(s,4.74,3.4,3.8,2.15,'Execute','Mask • subset • generate\nDatabase • file • API delivery',true);
card(s,8.88,3.4,3.8,2.15,'Prove','Validation • lineage\nDiagnostics • recovery evidence',true);
text(s,'Engineering reference • September 2026 • Not a production certification',.6,6.22,12,.35,14,C.white);

grid('Read the capability labels correctly',[
 ['Implemented','Code and a bounded execution contract exist. Tests may use fixtures or mocks.'],
 ['Pilot','Restricted behavior that still needs installation-specific acceptance.'],
 ['Client-qualified','Exact engine, version, schema, scale and recovery evidence must be retained.']],[1]);

s=base('One platform; distinct trust boundaries','SYSTEM CONTEXT',false,[2,15]);
card(s,.55,2.28,3.35,1.65,'User / CI','HTTPS and scoped identity');
card(s,4.35,2.28,3.6,1.65,'Next.js workspace','Server-side /api proxy');
card(s,8.4,2.28,4.38,1.65,'Spring Boot','Control + execution services');
text(s,'→',4,2.87,.3,.35,24,C.teal,true);text(s,'→',8.04,2.87,.3,.35,24,C.teal,true);
card(s,.55,4.48,3.85,1.85,'Control database','PostgreSQL metadata, approvals, run records');
card(s,4.73,4.48,3.85,1.85,'Data plane','JDBC sources/targets and protected artifacts');
card(s,8.91,4.48,3.87,1.85,'External services','Allowlisted APIs and optional AI providers');

table('Runtime and build stack',['Layer','Repository definition','Client implication'],[
 ['Java','Spring Boot 3.5.16; target bytecode 17','JDK 21 / 25 build lanes; qualify selected runtime'],
 ['Web','Next.js 16 / React 19 / TypeScript','Separate Node build and runtime; lockfile is authority'],
 ['Metadata','PostgreSQL + Flyway + JPA','Persistent control DB; migrations before release'],
 ['UI / files','Mantine, React Flow; POI, Tika, CSV','Format-specific behavior and limits'],
 ['Operations','Actuator / Prometheus / diagnostics','Restrict management network and evidence access']],[2]);

table('Database adapters are not certifications',['Engine','Available path','Qualification required'],[
 ['PostgreSQL','Dedicated dialect; JDBC / COPY','Types, TLS, scale, cancel/restart'],
 ['Oracle','Dedicated dialect; JDBC / optional SQL*Loader','LOBs/XML, privileges, native tools, recovery'],
 ['SQL Server','Dedicated dialect; JDBC / optional bcp','Identity/computed columns, collation, limits'],
 ['MySQL / MariaDB','MySQL-family JDBC / LOAD DATA','Separate product lanes and live evidence'],
 ['Db2 LUW / z/OS','JCC / Db2 dialect','Separate platforms, character sets and grants'],
 ['H2 / generic JDBC','Tests / experimental engines','H2 is not production; generic is not vendor parity']],[3]);

flow('Discovery is a reviewed evidence pipeline',[
 ['Scope','Authorized source, schema, tables and sample budget'],
 ['Inspect','Catalog metadata and bounded value signals'],
 ['Review','PII classifications, coverage and uncertainty'],
 ['Bind','Policies and relationships for a saved design']
],'No findings does not mean no PII. A visible edge is not proof of business semantics.',[4]);

grid('How masking rules are built',[
 ['Policy and binding','Physical field/subfield → function → validated parameters → identity domain.'],
 ['Shared runtime','Database and compatible file workflows reuse the masking engine.'],
 ['Contextual rules','Indicator/split-field rules require row context; scripts require trusted authors.'],
 ['Validation','Review length, type, nulls, privacy, collisions and linked-key consistency.']],[5]);

table('Masking function families',['Family','Examples','Do not assume'],[
 ['Identity / contact','Name, email, phone, address','Complete privacy from realistic-looking replacements'],
 ['Financial / identifiers','Card, IBAN, account, UUID','Checksum means issued or application-valid'],
 ['Mapping','Tokenize, direct/hash/secure lookup','Determinism means uniqueness or universal irreversibility'],
 ['Generalization','Date shift, age band, numeric bucket','Quantified anonymity or preserved exact analytics'],
 ['Control / custom','Redact, nullify, passthrough, Lua','Passthrough is masking; preview is certification']],[5]);

grid('Consistency is a data contract',[
 ['Stable domains','Linked keys require matching policies, parameters and coordinated salt domains.'],
 ['Preserved information','BINs, suffixes, dates, IDs and free text may remain sensitive. Review explicitly.'],
 ['Test beyond shape','Check PK/UK/FK, collisions, leakage and business invariants after delivery.']],[5,8]);

grid('Files and mainframe: separate contracts',[
 ['File profiles','Regex/capture groups, selectors, compatible shared functions and job-ready scripts.'],
 ['Format fidelity','Native logical structure versus extracted/rebuilt text. Do not assume OCR or layout preservation.'],
 ['Copybooks','Validate code page, record length, numeric encodings and representative layouts.'],
 ['Transport','Zowe/z/OSMF grants, TLS and transfer integrity need their own live acceptance.']],[6]);

s=base('Generation: count capabilities honestly','SHARED CATALOG',false,[7]);
[['181','Shared entries'],['51','Vocabulary presets'],['4','Legacy aliases']].forEach((a,i)=>{card(s,.55+i*4.18,2.35,3.87,2.3,a[1],'');text(s,a[0],.8+i*4.18,3.15,3.35,1.0,58,C.teal,true);});
text(s,'179 shared entries + 6 scenario controls in bounded JSON',.65,5.13,12,.55,23,C.ink,true);
text(s,'Presets and aliases are not independent algorithms. This is not a GenRocket parity claim.',.65,5.95,12,.55,17,C.gray);

flow('A generator is more than a picker entry',[
 ['Register','Kind, types, parameters and bounds'],
 ['Compile','Validated configuration and seeded factory'],
 ['Compose','Explicit references and relationship rules'],
 ['Verify','Boundary, repeatability and domain tests']
],'Fresh seeds can repeat constants and small domains. External uniqueness needs its own controls.',[7]);

flow('Entity Architecture to governed delivery',[
 ['Design','Tables, links, field rules and criteria'],
 ['Plan','Routes, mappings, counts and preflight'],
 ['Approve','Frozen design and authorized action'],
 ['Deliver','Per-application result and reconciliation']
],'Saved jobs reduce repeated configuration. A source ZIP does not contain saved runtime records.',[8,9]);

grid('Subsetting across applications',[
 ['Root once','Select approved driver rows, then propagate keys across reachable applications.'],
 ['Closure','Frontier expansion follows reviewed relationships; child/parent counts can exceed root count.'],
 ['Frozen plans','Encrypted retained manifests support bounded restart-safe reuse; secrets/storage must persist.'],
 ['Limits','No composite cross-app keys or global source snapshot; live target validation remains a gate.']],[8]);

table('Choose the delivery contract',['Receiver','Meaning','Client checks'],[
 ['Database','Actual load with explicit preparation/mode','Privileges, types, constraints, commit/retry semantics'],
 ['CSV / XLSX','Managed downloadable artifacts','Size/format limits, spreadsheet safety, access/retention'],
 ['JSON / SQL output','Payload or script artifact','Schema/encoding; script creation is not execution'],
 ['Approved API','Explicit external operation','Auth, allowlist, mapping and idempotency'],
 ['In-place','Changes existing selected data','Extra care: approval, recovery and affected scope']],[9]);

grid('AI plans; deterministic services enforce',[
 ['Understand','Interpret a requirement, propose cases, identify data needs and missing details.'],
 ['Validate','Check catalog membership, types, bounds, permissions and supported structures.'],
 ['Human review','Resolve ambiguity, review proposals and approve consequential actions.'],
 ['Execute','Use governed generators, extraction and tools—not arbitrary model-produced code.']],[10]);

table('Providers and data-sharing boundaries',['Surface','Supported pattern','Guardrail'],[
 ['Configured AI','OpenAI/Groq-compatible; local Ollama/vLLM','Exact provider/model configuration; no silent fallback'],
 ['Architecture AI','Session OpenAI/Groq or server catalog','Selected metadata/signals; review before draft apply'],
 ['Hosted requirements','Server enablement + origin/model allowlist','Explicit consent; synthetic requirements policy'],
 ['Agent tools','Configured model and approved tools','Tool outputs can contain data; review the flow'],
 ['Credentials','Server secret or transient session input','Never Git, deck, sample payload or diagnostics']],[10]);

flow('Self-service: from case to JSON',[
 ['Describe','Case/BRD, optional contract and metadata opt-in'],
 ['Review','Rules, dependencies, questions and assertions'],
 ['Save','Immutable reviewed specification'],
 ['Generate','Validated JSON, receipt and download']
],'1–1,000 records per case; up to 20 scalar fields. Optional API setup is a separate explicit action.',[11]);

grid('BDD and test design are not test execution',[
 ['Import','Cucumber grammar expands features/examples and retains source references.'],
 ['Design','AI/manual reviewed cases, classifications, expected results and immutable revisions.'],
 ['Fixture ≠ pass','JSON validation does not execute the application. Managed test runners remain separate work.']],[11]);

grid('Visual API and multi-agent execution',[
 ['Graph','Prompts, typed model/memory/tool attachments, HTTP and specialist delegation.'],
 ['Control flow','Conditional branches and bounded repeat; not arbitrary nested/concurrent graphs.'],
 ['Evidence','Recorded node activity, durable review checkpoints and uncertain-write protection.'],
 ['Export','Standalone Python runtime for supported flow semantics; server executor remains Java.']],[12]);

grid('Agent boundaries to state explicitly',[
 ['Knowledge','Markdown tools use bounded cited lexical retrieval, not a vector-store RAG platform.'],
 ['Integrations','Managed HTTP presets are not a full native OAuth connector catalog.'],
 ['Still separate','MCP, general parallel reducers, long-term memory, token streaming and universal n8n parity.']],[12]);

flow('Temenos: meaning comes from metadata',[
 ['Positional XML','c1/c2 are positions, not business names'],
 ['Dictionary','Reviewed release/company mappings or conservative view proposals'],
 ['Mask / subset','Explicit identity and relationship rules'],
 ['Validate','Clone read-back, application tests and COB acceptance']
],'Oracle/PostgreSQL pilot. Fictional fixtures cannot certify a real T20–T24 installation.',[13]);

grid('Temenos delivery and lifecycle limits',[
 ['Implemented pilot','Encrypted bounded snapshots; explicit existing-table clone delivery and read-back verification.'],
 ['Refresh / rewind','Guarded same-key XML updates, drift detection, reservations and uncertain-commit reconciliation.'],
 ['Not claimed','Resumable production-volume source scan, arbitrary cyclic/key-changing loads or application certification.']],[13]);

grid('CDC and snapshots: recover only what is proved',[
 ['Evidence','Content hashes, manifests, counts, dependency checks and compensation journals.'],
 ['Durability','PostgreSQL CDC buffer/checkpoint before acknowledgement; preserve shared history.'],
 ['Boundary','Exact snapshot/log alignment and every-engine atomic recovery are not established.'],
 ['Reservations','Cooperative scope controls—not permanent locks against outside applications.']],[14]);

table('Security: product plus deployment controls',['Boundary','Control / obligation'],[
 ['Identity and scope','RBAC, resource checks, token lifecycle and configured approval policies'],
 ['Tenant separation','Isolated deployment cells and control databases; not shared-row SaaS isolation'],
 ['Secrets and storage','Stable private keys; encrypted paths; protect volumes and backups separately'],
 ['Network / AI','TLS, restricted management, allowlisted egress, explicit data-sharing review'],
 ['Code / evidence','Trusted scripts, untrusted imports, sanitized diagnostics, dependency review']],[15]);

grid('Production settings must be deliberate',[
 ['Replace defaults','Database, masking/capsule and example utility credentials must not remain shipped values.'],
 ['Approval posture','Explicitly review admin agent testing bypass and production-copy policies.'],
 ['Key lifecycle','Retain required old key versions until controlled re-encryption or artifact expiry.']],[15,19]);

grid('Persistent diagnostics for users and developers',[
 ['Investigate','Module, severity, run context, timeline, developer detail and bounded JSON export.'],
 ['Trace safely','Admin Debug/Trace for 1–60 minutes; no raw rows, prompts, SQL binds or credentials.'],
 ['Retention','45-day query window with bounded cleanup; recovery holds and other stores differ.'],
 ['Gaps','DB outages have no durable spool; not every internal engine path is instrumented.']],[16]);

table('What a client must provide',['Owner','Required inputs'],[
 ['Platform / DBA','Hosts, PostgreSQL, TLS/DNS, persistent storage, source/target versions and grants'],
 ['Security','Roles, secrets, network/AI approvals, retention and data-residency decisions'],
 ['Application team','Business rules, representative fixtures, expected results and Temenos dictionaries'],
 ['QA / operations','Acceptance scope, scale targets, RPO/RTO, backup and incident ownership'],
 ['Scenara team','Versioned build, fit-gap record, connector tests, runbooks and evidence handover']],[17]);

flow('Client deployment sequence',[
 ['Prepare','Infrastructure, grants, secrets, TLS and backups'],
 ['Build','Maven verify; npm ci and production build'],
 ['Deploy','Migrations, backend, frontend and protected volumes'],
 ['Accept','Health, auth, safe demo, connector and recovery tests']
],'Reference ports: web 3000, backend 8088, management 8090. Actual deployment may use TLS ingress.',[18,19]);

grid('Keep the control plane and data recoverable',[
 ['Backup together','Metadata, artifacts/manifests and required secret versions; source code alone is insufficient.'],
 ['HA boundary','Replicas keep control services available. Active JDBC transactions do not migrate between pods.'],
 ['Restore drill','Isolate production routes; restore the recorded build and verify safe synthetic output first.']],[20]);

grid('Demos travel through installers, not local DBs',[
 ['Included','Source, migrations, fictional fixtures, authenticated installers and technical documentation.'],
 ['Not included','Local keys, customer data, DB backups, historical runs and user-created saved records.'],
 ['Verify on arrival','Install demo definitions in the new environment; configure providers before agent runs.']],[21]);

table('Release acceptance gates',['Gate','Evidence required'],[
 ['Build / security','Revision, dependencies/SBOM, tests, least privilege, secret and egress checks'],
 ['Connector / data','Exact vendor lane, formats, constraints, privacy, RI and count semantics'],
 ['Failure / scale','Worker loss, uncertain commit, idempotency, memory, DB pressure and throughput'],
 ['Application','Functional/business acceptance; Temenos transaction/COB checks where relevant'],
 ['Operations','Restore drill, migrations, monitoring, ownership and documented limitations']],[22]);

grid('Engineering priorities after the pilot',[
 ['Qualify','Real-engine, real-provider, native-loader and client application evidence.'],
 ['Recover','Large-volume resume, cross-system validation, retention and key rotation.'],
 ['Extend','Richer agent semantics, managed test runners and complete diagnostics instrumentation.']],[23]);

s=base('A clear contract is the enterprise feature','HANDOFF',true,[24]);
text(s,'Design clearly. Execute deliberately. Verify with evidence.',.6,2.25,12,1.1,28,C.mint,true);
card(s,.6,3.85,5.9,2.0,'Detailed specification','Setup commands, settings, limits and source links:\ndocs/client/SCENARA_TECHNICAL_SPECIFICATION.md',true);
card(s,6.88,3.85,5.9,2.0,'Client readiness','Agree exact lanes and acceptance criteria.\nDo not replace production evidence with demo success.',true);
if (process.env.SCENARA_DECK_QA_LIMIT) p._slides = p._slides.slice(0, Number(process.env.SCENARA_DECK_QA_LIMIT));
p.writeFile({fileName:out}).then(()=>console.log(JSON.stringify({file:out,slides:p._slides.length,notesSections:sections.size})));
