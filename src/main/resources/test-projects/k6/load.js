import http from 'k6/http';
import {check,sleep} from 'k6';
if(__ENV.FORGE_ALLOW_LOAD_TEST!=='true')throw new Error('Review target/capacity and set FORGE_ALLOW_LOAD_TEST=true.');
const base=__ENV.FORGE_TEST_BASE_URL;
if(!base||!/^https?:\/\/[^/@\s]+(?::\d+)?\/?$/.test(base))throw new Error('Set an authorized HTTP(S) origin without credentials.');
const path=__ENV.FORGE_TEST_PATH||'/';
if(!path.startsWith('/')||path.startsWith('//')||path.includes('\\'))throw new Error('Use an origin-relative test path.');
const profile=__ENV.FORGE_LOAD_PROFILE||'smoke';
if(!['smoke','load'].includes(profile))throw new Error('Choose smoke or load. Larger tests need a reviewed profile.');
export const options={vus:profile==='smoke'?1:5,duration:profile==='smoke'?'10s':'30s',maxRedirects:0,
  thresholds:{http_req_failed:[{threshold:'rate<0.01',abortOnFail:true}],http_req_duration:['p(95)<1000'],checks:['rate==1']}};
export default function(){const response=http.get(base.replace(/\/$/,'')+path,{timeout:'10s'});check(response,{'status is 200':r=>r.status===200});sleep(1);}
export function handleSummary(data){return {'reports-summary.json':JSON.stringify(data,null,2)};}
