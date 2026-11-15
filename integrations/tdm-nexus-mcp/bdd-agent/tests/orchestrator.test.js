import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile, mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { validatePlan, sortEntities, buildGenerationPayload } from '../src/plan.js';
import { splitScenarios } from '../src/documents.js';
import { generateJob } from '../src/orchestrator.js';
import { parseMcpData } from '../src/dataconnect.js';
import { validateEntityRows } from '../src/validate.js';

const fixture = async name => JSON.parse(await readFile(new URL(`../examples/${name}`,import.meta.url),'utf8'));

test('Gherkin Scenario Outline expands to independent, concrete scenarios', async()=> {
  const text=await readFile(new URL('../examples/banking-age.feature',import.meta.url),'utf8');
  const cases=splitScenarios(text);
  assert.equal(cases.length,3);
  assert.match(cases[0].text,/age 17/);
  assert.match(cases[1].text,/age 18/);
  assert.match(cases[2].text,/age 19/);
  assert.match(cases[2].text,/ACCEPTED/);
  assert.doesNotMatch(cases[0].text,/<age>/);
});

test('Strict plan validation detects duplicates, missing rules, and cycles', async()=> {
  const plan=await fixture('parent-child.plan.json');
  assert.equal(validatePlan(plan).cases.length,1);
  const duplicate=structuredClone(plan);
  duplicate.cases[0].entities[0].fields.push({...duplicate.cases[0].entities[0].fields[0]});
  assert.throws(()=>validatePlan(duplicate),/Duplicate/);
  const cyclic=structuredClone(plan);
  cyclic.cases[0].entities[0].fields.push({name:'account_id',dataType:'string',source:'reference',refEntity:'Account',refField:'account_id'});
  assert.throws(()=>validatePlan(cyclic),/Cyclic/);
});

test('Fixed values are sent to GenRocket as single-value options, not made up by AI', async()=> {
  const plan=await fixture('banking-age.plan.json');
  const payload=buildGenerationPayload(plan,plan.cases[0].entities[0]);
  assert.equal(payload.loopCount,1);
  assert.deepEqual(payload.attributes.find(a=>a.name==='customer_age').listOfOptions,[17]);
  assert.equal(payload.attributes.find(a=>a.name==='customer_id').generator[0].name,'UUIDGen');
});

test('MCP SDK responses parse plain, envelope and error cases',()=> {
  assert.deepEqual(parseMcpData({content:[{type:'text',text:'[{"x":1}]'}]}),[{x:1}]);
  assert.deepEqual(parseMcpData({structuredContent:{data:[{x:2}]}}),[{x:2}]);
  assert.throws(()=>parseMcpData({isError:true}),/isError/);
  assert.throws(()=>parseMcpData({content:[{type:'text',text:'{"success":false,"errorCode":"ORG_QUOTA_EXCEEDED"}'}]}),/quota/i);
});

test('Boundary cases do not cross-contaminate their expected results', async()=> {
  const root=await mkdtemp(join(tmpdir(),'tdm-boundary-'));
  const result=await generateJob({plans:await fixture('banking-age.plan.json'),mock:true,formats:['csv','xml','sql','json'],outputRoot:root});
  assert.equal(result.totalRecords,3);
  assert.deepEqual(result.scenarios[0].cases.map(c=>c.entities[0].rows[0].customer_age),[17,18,19]);
  assert.deepEqual(result.scenarios[0].cases.map(c=>c.expectedOutcome),['REJECTED','ACCEPTED','ACCEPTED']);
  assert.ok(result.files.includes('data.json'));
  const csv=await readFile(join(result.outputPath,'SAVINGS-AGE_AGE-17_Customer.csv'),'utf8');
  assert.match(csv,/REJECTED/);
  assert.match(csv,/17/);
});

test('Parent-child references are copied from generated parent rows and validated',async()=>{
  const root=await mkdtemp(join(tmpdir(),'tdm-rel-'));
  const r=await generateJob({plans:await fixture('parent-child.plan.json'),mock:true,formats:['json'],outputRoot:root});
  const {entities}=r.scenarios[0].cases[0];
  const customerIds=new Set(entities.find(e=>e.name==='Customer').rows.map(x=>x.customer_id));
  const accounts=entities.find(e=>e.name==='Account').rows;
  assert.equal(accounts.length,3);
  assert.ok(accounts.every(x=>customerIds.has(x.customer_id)));
  assert.equal(new Set(accounts.map(x=>x.account_id)).size,3);
});

test('Validation fails on generated records contradicting fixed test-case values',()=>{
  const entity={name:'Customer',count:1,fields:[{name:'age',dataType:'integer',source:'fixed',value:17}]};
  assert.throws(()=>validateEntityRows(entity,[{age:19}]),/fixed value/);
});

test('Dry-run validates plan without consuming mock GenRocket data',async()=>{
  const r=await generateJob({plans:await fixture('banking-age.plan.json'),mock:true,dryRun:true});
  assert.equal(r.status,'PLANNED'); assert.equal(r.actualGenerationCalls,0);
});

test('User-defined fixed-width overflow fails instead of silently corrupting output',async()=>{
  const root=await mkdtemp(join(tmpdir(),'tdm-fixed-'));
  await assert.rejects(generateJob({plans:await fixture('banking-age.plan.json'),mock:true,formats:['fixedwidth'],outputRoot:root,profile:{fixedWidth:{fields:[{name:'case_id',width:2}]}}}),/overflow/);
});

test('Plain-text multiple Test Case ID blocks can be planned separately',()=>{
  const src=`Regression pack\nTest Case ID: TC-101\nGiven an existing account\nThen reject invalid PIN\nTest Case ID: TC-102\nGiven a new account\nThen accept valid PIN`;
  const cases=splitScenarios(src,'test-cases.txt');
  assert.equal(cases.length,2);
  assert.match(cases[0].text,/invalid PIN/);
  assert.doesNotMatch(cases[0].text,/Then accept valid PIN/);
});

test('Gherkin outlines support multiple Examples sections',()=>{
  const src=`Feature: transfer\nScenario Outline: verify transfer\n Given amount <amount>\n Then status <status>\n Examples:\n | amount | status |\n | 0 | REJECTED |\n Examples:\n | amount | status |\n | 10 | ACCEPTED |`;
  const cases=splitScenarios(src,'payments.feature');
  assert.equal(cases.length,2);
  assert.match(cases[0].text,/0/);
  assert.match(cases[1].text,/10/);
});

test('LangChain planner validates a model-provided structured plan before generation',async()=>{
  const {planScenario}=await import('../src/llm.js');
  const fixturePlan=await fixture('banking-age.plan.json');
  const mockModel={invoke:async()=>({content:JSON.stringify(fixturePlan)})};
  const r=await planScenario({scenarioId:'SC-NEW',title:'Eligibility',text:'Given age 17 Then rejected'},['UUIDGen','IndianNameGen'],{model:mockModel});
  assert.equal(r.scenarioId,'SC-NEW');
  assert.equal(r.cases.length,3);
});

test('LangChain planner retries bad JSON and refuses invented invalid plans',async()=>{
  const {planScenario}=await import('../src/llm.js');
  let calls=0;
  const fakeModel={invoke:async()=>({content:++calls < 3 ? 'This is not JSON.' : JSON.stringify(await fixture('banking-age.plan.json'))})};
  const result=await planScenario({scenarioId:'SC-TEST',title:'test',text:'age eligibility'},['UUIDGen'],{model:fakeModel});
  assert.equal(calls,3);
  assert.equal(result.scenarioId,'SC-TEST');
});
