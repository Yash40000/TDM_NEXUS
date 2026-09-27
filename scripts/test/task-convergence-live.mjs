// Explicit local acceptance run. Source/target must be the fictional fixture database above.
// Credentials come from the invoking shell; neither credentials nor cookies are written to reports.
import assert from 'node:assert/strict';
import fs from 'node:fs';
const base=process.env.SCENARA_TEST_BASE_URL || 'http://127.0.0.1:8088';
const jdbc=process.env.SCENARA_TEST_FIXTURE_URL;
if (!jdbc?.includes('/scenara_task_demo')) throw new Error('Only an explicitly named scenara_task_demo fixture database is allowed');
let cookie=''; const suffix=process.env.SCENARA_TEST_LABEL || Date.now().toString();
const report={label:suffix,checks:[],ids:{}};
fs.mkdirSync('target-data-spec/environment-tasks',{recursive:true});
function record(name,id){report.ids[name]=id;fs.writeFileSync(`target-data-spec/environment-tasks/live-${suffix}.json`,JSON.stringify(report,null,2));}
async function api(path,body,method=body===undefined?'GET':'POST') {
 const response=await fetch(base+path,{method,headers:{'Content-Type':'application/json',Cookie:cookie},body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(90000)});
 if(path==='/api/auth/login' && response.ok)cookie=response.headers.get('set-cookie').split(';')[0];
 const text=await response.text(); const value=text?JSON.parse(text):null;
 if(!response.ok)throw new Error(`${path}: HTTP ${response.status}: ${value?.message||value?.error||'Request failed'}`);
 return value;
}
async function eventually(path,done){for(let n=0;n<70;n++){const value=await api(path);if(done(value))return value;await new Promise(r=>setTimeout(r,1500));}throw new Error('Timed out: '+path);}
async function task(engine,name,parameters,more={}){return api('/api/tasks',{name:`Acceptance ${name} ${suffix}`,type:engine==='INDEX_EXTRACT'?'EXTRACT':engine==='INDEX_CLONE'?'CLONE':'LOAD',engine,referenceId:null,entityId:report.ids.entity,environmentId:report.ids.environment,parameters,hooks:[],cron:'',zone:'UTC',...more});}
async function run(task,options={}){return api(`/api/tasks/${task.id}/runs`,{requestKey:crypto.randomUUID(),...options});}
async function finished(task,r){return eventually(`/api/tasks/${task.id}/runs/${r.id}`,v=>['COMPLETED','FAILED','PARTIAL','UNCERTAIN','BLOCKED','HOOKS_FAILED'].includes(v.status));}
try {
 const auth=await api('/api/auth/login',{username:process.env.SCENARA_TEST_USER||'admin',password:process.env.SCENARA_TEST_PASSWORD});assert.equal(auth.authenticated,true);
 const source=await api('/api/datasources',{name:`Task acceptance source ${suffix}`,kind:'POSTGRES',jdbcUrl:jdbc,username:process.env.SCENARA_TEST_DB_USER||'postgres',password:process.env.SCENARA_TEST_DB_PASSWORD||'',role:'BOTH',environment:'QA',visibility:'PRIVATE'});record('source',source.id);
 const target=await api('/api/datasources',{name:`Task acceptance target ${suffix}`,kind:'POSTGRES',jdbcUrl:jdbc,username:process.env.SCENARA_TEST_DB_USER||'postgres',password:process.env.SCENARA_TEST_DB_PASSWORD||'',role:'BOTH',environment:'QA',visibility:'PRIVATE'});record('target',target.id);
 const policy=await api('/api/policies',{name:`TASK_ACCEPTANCE_${suffix}`,dataSourceId:source.id,schemaName:'task_source',description:'Fictional non-PII acceptance fixture only'});record('policy',policy.id);
 const environment=await api('/api/environments',{name:`Task acceptance QA ${suffix}`,maxEntitiesPerTask:10,maxReservationDays:2,defaultPolicyId:policy.id,active:true,members:[],connections:[{applicationKey:'Core',dataSourceId:target.id,schemaName:'task_target'},{applicationKey:'Accounts',dataSourceId:target.id,schemaName:'task_target'}]});record('environment',environment.id);
 let aliasError;try{await api('/api/mappings/load',{dataSourceId:source.id,sql:"INSERT INTO task_target.pipeline_evidence(id,label) VALUES(99999999,'MUST_NOT_EXECUTE')"});}catch(error){aliasError=error;}assert.match(aliasError?.message||'',/Choose an environment/);report.checks.push('Physical PostgreSQL alias cannot bypass environment');
 const architecture=await api('/api/business-entities/architecture',{name:`Task acceptance customers ${suffix}`,description:'Fictional off-source index and lifecycle acceptance',rootTable:'customers',businessKeyColumns:'customer_id',members:[
  {systemName:'Core',applicationId:'Core',dataSourceId:source.id,schemaName:'task_source',logicalRole:'customer',tableName:'customers',keyColumns:'customer_id',ordinalNo:0},
  {systemName:'Accounts',applicationId:'Accounts',dataSourceId:source.id,schemaName:'task_source',logicalRole:'account',tableName:'accounts',keyColumns:'account_id',joinToRole:'customer',relationshipJson:JSON.stringify({parentTable:'customers',parentColumns:'customer_id',childTable:'accounts',childColumns:'customer_id'}),ordinalNo:1}
 ]});record('entity',architecture.entity.id);
 const customer=architecture.members.find(m=>m.tableName==='customers'),account=architecture.members.find(m=>m.tableName==='accounts');
 const index=`/api/business-entities/${architecture.entity.id}/parameter-index`;
 await api(index,[{memberId:customer.id,column:'region',label:'Customer region',reviewedNonPii:true},{memberId:account.id,column:'status',label:'Account status',reviewedNonPii:true}],'PUT');
 const acquire=await api(index+'/acquisitions',{policyId:policy.id,limit:2,confirmSourceRead:true});record('acquisition',acquire.id);
 const acquisitions=await eventually(index+'/acquisitions',rows=>rows.some(r=>r.id===acquire.id && !['QUEUED','RUNNING'].includes(r.status)));
 assert.equal(acquisitions.find(r=>r.id===acquire.id).status,'COMPLETED',JSON.stringify(acquisitions));report.checks.push('Live bounded source capture');
 const selection={conditions:[{memberId:customer.id,column:'region',operator:'EQ',value:'NY'},{memberId:account.id,column:'status',operator:'EQ',value:'ACTIVE'}],minimumMatchingRows:{[account.id]:2}};
 const matches=await api(index+'/count',selection);assert.equal(matches.count,1);report.checks.push('SQL index: NY with 2 active accounts');
 const extract=await task('INDEX_EXTRACT','indexed extract',{count:1,selection});record('extractTask',extract.id);
 let quotaError;try{await task('INDEX_EXTRACT','must not be saved',{count:11,selection});}catch(error){quotaError=error;}assert.match(quotaError?.message||'',/Environment allows/);report.checks.push('Environment quota enforced before task save');
 const extracted=await finished(extract,await run(extract));assert.equal(extracted.status,'COMPLETED',JSON.stringify(extracted));
 const output=await api(`/api/tasks/${extract.id}/runs/${extracted.id}/download`);assert.equal(output.entityCount,1);assert.equal(output.rowCount,3);report.checks.push('Saved extract, run history and JSON download');
 const clone=await task('INDEX_CLONE','indexed clone',{count:1,selection,targetDataSourceId:target.id,targetSchema:'task_target'});record('cloneTask',clone.id);
 const preview=await run(clone,{previewOnly:true});assert.equal(preview.status,'PREVIEW',JSON.stringify(preview));
 const cloned=await finished(clone,await run(clone,{selectionPreviewId:preview.id}));assert.equal(cloned.status,'COMPLETED',JSON.stringify(cloned));report.checks.push('Indexed clone: exact-version preview and governed target write');
 let refused=false;try{await run(clone,{selectionPreviewId:preview.id});}catch{refused=true;}assert.ok(refused);report.checks.push('Single-use indexed preview enforced');
 const pipeline=await api('/api/mappings/workflows',{name:`Task acceptance pipeline ${suffix}`,stepsJson:JSON.stringify([{type:'SQL',dataSourceId:target.id,sql:`INSERT INTO task_target.pipeline_evidence(id,label) VALUES (${Date.now()},'TASK_ACCEPTANCE')`}])});record('pipeline',pipeline.id);
 const adopted=await api('/api/tasks/adopt',{name:`Task acceptance adopted pipeline ${suffix}`,type:'LOAD',engine:'PIPELINE',referenceId:String(pipeline.id),environmentId:environment.id,parameters:{count:1},hooks:[],cron:'',zone:'UTC'});record('pipelineTask',adopted.id);
 const loaded=await finished(adopted,await run(adopted));assert.equal(loaded.status,'COMPLETED',JSON.stringify(loaded));
 const again=await api('/api/tasks/adopt',{name:'Ignored duplicate adoption',type:'LOAD',engine:'PIPELINE',referenceId:String(pipeline.id),environmentId:environment.id,parameters:{count:1},hooks:[]});assert.equal(again.id,adopted.id);report.checks.push('Pipeline adoption, execution and idempotent re-adoption');
 let legacyRefused=false;try{await api(`/api/mappings/workflows/${pipeline.id}/run`,{});}catch{legacyRefused=true;}assert.ok(legacyRefused);report.checks.push('Legacy pipeline replay blocked after adoption');
 record('finishedAt',new Date().toISOString());console.log(JSON.stringify(report,null,2));
}catch(error){record('failedAt',new Date().toISOString());console.error(error.message);process.exitCode=1;}
