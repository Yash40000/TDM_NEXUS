import { WorkflowError } from './utils.js';
import { validatePlan } from './plan.js';

const RULES = `You are a senior test-data requirements analyst for a Test Data Management platform.
Transform ONE test scenario (BDD/Gherkin or ordinary test-case text) into an EXECUTABLE JSON TEST DATA PLAN.
You make the plan; the reviewed TDM Nexus data design generates synthetic source values later. NEVER invent final customer names, UUIDs, account numbers, etc.

Rules:
1. Output precisely ONE JSON object. No markdown or commentary. Required top-level keys: scenarioId, title, domain, industry, reviewRequired, issues, cases.
2. cases must be independently executable. Each case: caseId, title, expectedOutcome, expectedError (string or null), entities (array).
3. Each entity: name (alphanumeric underscore, start letter), count (integer), fields (array), checks (array). Fields: name, dataType (string/integer/decimal/number/boolean/date/datetime), source (fixed/options/generator/infer/regex/reference/copy/calculate).
4. A fixed field has value; options has options [values]; generator has generatorName; infer has description; regex has pattern; reference has refEntity and refField (for related entities); copy has fromField; calculate has operation (add/subtract/multiply/divide/concat) and operands [{field:"x"},{value:1}]. Optional unique:true.
5. For correlated business cases, create SEPARATE cases, NEVER combine age=[17,18] and outcome=[ACCEPTED,REJECTED] independently. All expectedOutcome values are METADATA, NOT fields to generate randomly.
6. For boundary tests use exact fixed values, not inferred amounts or random ranges. For invalid inputs (negative testing) represent the exact invalid input as fixed, if possible. Do not fabricate test assertions.
7. For business fields with an allowed set, use options. For UUIDs or names, use only generator names from the catalog supplied below; if none is suitable, use infer for noncritical fields with description or set reviewRequired.
8. Explicit relationships: e.g. Account.customer_id -> Customer.customer_id: use source=reference, refEntity="Customer", refField="customer_id". Parent entity must exist in same case. The orchestrator assigns children to parent rows round-robin; if this cannot satisfy expected relationship distribution, flag NEEDS_REVIEW.
9. Required expected outcome MUST be grounded in the input scenario. If rules contradict each other, missing values prevent a correct test, environmental preconditions such as an account already in a real bank are required, or mandatory cross-field logic cannot be expressed, set reviewRequired=true and include concrete issues. Do not bluff.
10. Any field whose value must exactly match another field uses copy or reference, not two independent generators.
11. If the input asks for N records, honor it within limits. Unless specified, count=1.
12. A check is {type:"equals"|"notEquals"|"oneOf"|"min"|"max"|"regex"|"notNull"|"unique",field:"fieldname",value:literal,values:[...]}. Include checks for crucial business constraints.
13. Do not add secrets, real PII, production data, database credentials, or hidden user input. If a case requires real system state, mark reviewRequired.
14. Default industry Banking only if input is clearly banking, otherwise NO_INDUSTRY. Domain should identify the business entity.

EXACT example shape:
{
"scenarioId":"SC-001","title":"Age eligibility","domain":"Customer","industry":"Banking","reviewRequired":false,"issues":[],
"cases":[{"caseId":"AGE-17","title":"Minor rejected","expectedOutcome":"REJECTED","expectedError":null,
"entities":[{"name":"Customer","count":1,"fields":[
{"name":"customer_id","dataType":"string","source":"generator","generatorName":"UUID","unique":true},
{"name":"customer_age","dataType":"integer","source":"fixed","value":17}],
"checks":[{"type":"equals","field":"customer_age","value":17}]}]}]}
`;

function extractJson(content) {
  const s = typeof content === 'string' ? content : Array.isArray(content) ? content.filter(x=>x.type==='text').map(x=>x.text).join('\n') : JSON.stringify(content);
  const stripped = s.trim().replace(/^```(?:json)?\s*/i,'').replace(/\s*```$/,'');
  const first = stripped.indexOf('{'); const last = stripped.lastIndexOf('}');
  if (first === -1 || last < first) throw new Error('Model did not produce a JSON object');
  return JSON.parse(stripped.slice(first, last+1));
}

/** LangChain is used only to extract a plan, not to supply synthetic final data values. */
export async function planScenario(scenario, availableGenerators = [], options = {}) {
  let model = options.model;
  if (!model) {
    const { ChatBedrockConverse } = await import('@langchain/aws');
    model = new ChatBedrockConverse({
      model: process.env.BEDROCK_MODEL_ID || 'us.anthropic.claude-sonnet-4-6',
      region: process.env.AWS_REGION || 'us-east-1',
      temperature: 0,
      maxTokens: 6500,
      maxRetries: 1
    });
  }
  const available = availableGenerators.length ? availableGenerators.slice(0,300).join(', ') : 'None known. Only use source=infer or fixed/options; flag strict generator requirements for review.';
  let repair = '';
  for (let attempt = 1; attempt <= 3; attempt++) {
    try {
      const response = await model.invoke([
        ['system', RULES + `\nLive verified TDM Nexus generator catalog: ${available}. A saved, reviewed Nexus design must exactly match every entity before generation.`],
        ['human', `SCENARIO ID: ${scenario.scenarioId}\nSCENARIO TITLE: ${scenario.title}\nSCENARIO SOURCE:\n${scenario.text}\n${repair}\nReturn JSON only.`]
      ]);
      const result = extractJson(response.content);
      // Stable source scenario identity; don't allow model to substitute scenario IDs.
      result.scenarioId = scenario.scenarioId;
      if (options.industry) result.industry = options.industry;
      if (options.domain) result.domain = options.domain;
      return validatePlan(result);
    } catch (error) {
      if (error.code === 'NEEDS_REVIEW') throw error;
      repair = `PREVIOUS OUTPUT INVALID: ${String(error.message).slice(0,500)}. Correct the structure and all contract violations. If missing information makes it impossible, set reviewRequired=true with specific issues.`;
      if (attempt === 3) throw new WorkflowError('BEDROCK_PLAN_FAILED', `Could not produce a validated plan for ${scenario.scenarioId}; inspect scenario or model permissions.`);
    }
  }
}
