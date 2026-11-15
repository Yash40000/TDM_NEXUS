import { resolve } from 'node:path';
import { WorkflowError, jobId, countConfig } from './utils.js';
import { readDocument, splitScenarios } from './documents.js';
import { planScenario } from './llm.js';
import { validatePlan, sortEntities, buildGenerationPayload, checkCatalog } from './plan.js';
import { fillDependentFields, validateEntityRows } from './validate.js';
import { exportResult } from './formatter.js';
import { GenRocketClient, MockGenRocketClient } from './dataconnect.js';
import { NexusClient } from './nexus.js';
import { loadGenRocketSecrets, uploadToS3 } from './cloud.js';

/** Same orchestration path is used from CLI and API. */
export async function generateJob({ plans, documentText, filename='scenarios.feature', industry, domain, model, mock=false, dryRun=false, formats=['json'], outputRoot, profile={}, provider='nexus', specMap={}, requestKeyPrefix='', uploadS3=false } = {}) {
  const run = jobId();
  if (!mock && provider === 'genrocket') await loadGenRocketSecrets();
  if (!mock && !['nexus', 'genrocket'].includes(provider)) throw new WorkflowError('VALIDATION_ERROR', 'Provider must be nexus or genrocket');
  const client = mock ? new MockGenRocketClient() : provider === 'nexus'
    ? new NexusClient({specMap,requestKeyPrefix}) : new GenRocketClient();
  try {
    if (uploadS3 && !process.env.S3_BUCKET) throw new WorkflowError('VALIDATION_ERROR', 'Set S3_BUCKET before requesting S3 delivery');
    let catalog; let industries;
    if (mock) { catalog = await client.listGenerators(); industries = await client.listIndustries(); }
    else { catalog=await client.listGenerators(); industries=await client.listIndustries(); }
    let validatedPlans;
    const reviewQueue = [];
    if (plans) {
      validatedPlans = (Array.isArray(plans)?plans:[plans]).map(validatePlan);
    } else {
      if (!documentText?.trim()) throw new WorkflowError('DOCUMENT_ERROR', 'Provide a non-empty scenario document or a prevalidated plan');
      const scenarios = splitScenarios(documentText,filename);
      if (scenarios.length > countConfig('MAX_SCENARIOS',30)) throw new WorkflowError('LIMIT_EXCEEDED', `Too many scenarios: ${scenarios.length}`);
      validatedPlans = [];
      for (const scenario of scenarios) {
        try { validatedPlans.push(await planScenario(scenario,catalog,{industry,domain,model})); }
        catch (err) {
          if (err.code === 'NEEDS_REVIEW') reviewQueue.push({scenarioId:scenario.scenarioId,title:scenario.title,reason:err.message});
          else throw err;
        }
      }
    }
    if (validatedPlans.length > countConfig('MAX_SCENARIOS',30)) throw new WorkflowError('LIMIT_EXCEEDED', 'Maximum scenario plan count exceeded');
    const requestedRecords=validatedPlans.reduce((sum,plan)=>sum+plan.cases.reduce((c,tc)=>c+tc.entities.reduce((e,entity)=>e+entity.count,0),0),0);
    if (requestedRecords > countConfig('MAX_TOTAL_RECORDS',1000)) throw new WorkflowError('LIMIT_EXCEEDED', `Requested ${requestedRecords} rows exceeds MAX_TOTAL_RECORDS; split or approve a larger limit`);
    for (const plan of validatedPlans) checkCatalog(plan,catalog,industries);
    const bindings = [];
    const byKey = new Map();
    if (!mock && provider === 'nexus') for (const plan of validatedPlans) for (const testCase of plan.cases)
      for (const entity of sortEntities(testCase.entities)) {
        const context={scenarioId:plan.scenarioId,caseId:testCase.caseId};
        const binding=await client.bind(entity,context);
        bindings.push(binding);
        byKey.set(binding.key,binding);
      }
    if (dryRun) return { jobId:run, status:reviewQueue.length?'NEEDS_REVIEW':'PLANNED', plans:validatedPlans, reviews:reviewQueue, bindings, actualGenerationCalls:0 };
    if (!validatedPlans.length) return {jobId:run,status:'NEEDS_REVIEW',reviews:reviewQueue,totalRecords:0,files:[]};
    const uniqueness = new Map();
    const result={jobId:run,status:reviewQueue.length?'PARTIAL':'COMPLETED',reviews:reviewQueue,bindings,scenarios:[],totalRecords:0,engine:mock?'MOCK':provider==='nexus'?'NEXUS_MCP':'GENROCKET_MCP'};
    for (const plan of validatedPlans) {
      const current={scenarioId:plan.scenarioId,title:plan.title,domain:plan.domain,industry:plan.industry,cases:[]};
      for (const testCase of plan.cases) {
        const output={caseId:testCase.caseId,title:testCase.title,expectedOutcome:testCase.expectedOutcome,expectedError:testCase.expectedError??null,entities:[]};
        const generatedByName={};
        for (const entity of sortEntities(testCase.entities)) {
          const payload=buildGenerationPayload(plan,entity);
          const context={scenarioId:plan.scenarioId,caseId:testCase.caseId};
          const generated=provider==='nexus' && !mock
            ? await client.generate(payload,entity,context,byKey.get(`${plan.scenarioId}/${testCase.caseId}/${entity.name}`))
            : await client.generate(payload);
          const baseRows=Array.isArray(generated)?generated:generated.rows;
          fillDependentFields(entity,baseRows,generatedByName);
          const rows=validateEntityRows(entity,baseRows,uniqueness);
          generatedByName[entity.name]=rows;
          output.entities.push({name:entity.name,count:rows.length,rows,
            ...(Array.isArray(generated)?{}:{nexusReceipt:generated.receipt})});
          result.totalRecords+=rows.length;
        }
        current.cases.push(output);
      }
      result.scenarios.push(current);
    }
    const outputPath=resolve(outputRoot||process.env.OUTPUT_DIR||'./outputs', run);
    result.files=await exportResult(result,{outputDir:outputPath,formats,profile});
    result.outputPath=outputPath;
    if (!mock && uploadS3) result.s3=await uploadToS3(outputPath,result.files,run);
    return result;
  } finally {
    await client.close();
  }
}

export async function generateFromFile(path,options={}) {
  const {readFile} = await import('node:fs/promises');
  const buffer=await readFile(path);
  const documentText=await readDocument(path,buffer);
  return generateJob({documentText,filename:path,...options});
}
