import { mkdir, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { assert, slug, WorkflowError } from './utils.js';

export const SUPPORTED_FORMATS = ['json','csv','xml','sql','xlsx','fixedwidth','api'];
const xmlEscape = x => String(x ?? '').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;').replaceAll("'",'&apos;');
const csvValue = value => {
  if (value === undefined || value === null) return '';
  let s = typeof value === 'object' ? JSON.stringify(value) : String(value);
  // Spreadsheet formula injection protection for CSV consumers.
  if (typeof value === 'string' && /^[=+@\-\t\r]/.test(s)) s = `'${s}`;
  return /[",\n\r]/.test(s) ? `"${s.replaceAll('"','""')}"` : s;
};
const formatCSV = rows => {
  const headers = [...new Set(rows.flatMap(x => Object.keys(x)))];
  return [headers.map(csvValue).join(','), ...rows.map(row => headers.map(h=>csvValue(row[h])).join(','))].join('\r\n')+'\r\n';
};
const formatXML = (entity, rows) => `<?xml version="1.0" encoding="UTF-8"?>\n<dataset entity="${xmlEscape(entity)}">\n` + rows.map(row=>`  <record>\n` + Object.entries(row).map(([k,v])=>`    <${k}>${xmlEscape(v)}</${k}>\n`).join('') + `  </record>\n`).join('') + '</dataset>\n';
const sqlIdent = x => { assert(/^[A-Za-z][A-Za-z0-9_]*$/.test(x), 'FORMAT_ERROR', `Unsafe SQL identifier ${x}`); return `"${x}"`; };
const sqlLiteral = x => x == null ? 'NULL' : typeof x === 'boolean' ? (x?'TRUE':'FALSE') : typeof x === 'number' ? (Number.isFinite(x)?String(x):'NULL') : `'${String(x).replaceAll("'","''")}'`;
const formatSQL = (entity, rows) => rows.map(row=>`INSERT INTO ${sqlIdent(entity)} (${Object.keys(row).map(sqlIdent).join(', ')}) VALUES (${Object.values(row).map(sqlLiteral).join(', ')});`).join('\n')+'\n';
const fixedWidth = (rows, profile) => {
  const cols = profile?.fixedWidth?.fields;
  assert(Array.isArray(cols) && cols.length, 'FORMAT_ERROR', 'fixedwidth output requires profile.fixedWidth.fields');
  return rows.map(row=> cols.map(col=> {
    assert(Number.isInteger(col.width) && col.width>=1 && col.width<=10000, 'FORMAT_ERROR', 'Invalid fixed-width field size');
    const v = row[col.name] == null ? '' : String(row[col.name]);
    assert(v.length <= col.width, 'FORMAT_ERROR', `Fixed-width overflow ${col.name}: ${v.length}>${col.width}; refusing truncation`);
    const pad = (col.pad ?? ' ').slice(0,1);
    return (col.align === 'right' ? v.padStart(col.width,pad) : v.padEnd(col.width,pad));
  }).join('')).join('\n')+'\n';
};

/** Formats are adapters: add any proprietary file type here without touching MCP or Bedrock. */
export async function exportResult(result, {outputDir,formats=['json'],profile={}} = {}) {
  const files = [];
  await mkdir(outputDir,{recursive:true});
  const formatsNormalized = [...new Set(formats.map(f=>f.toLowerCase()))];
  for (const format of formatsNormalized) assert(SUPPORTED_FORMATS.includes(format), 'FORMAT_ERROR', `Unknown output format ${format}`);
  const save = async (filename, data) => { await writeFile(join(outputDir,filename), data); files.push(filename); };
  if (formatsNormalized.some(f=>f==='json'||f==='api')) {
    if (formatsNormalized.includes('json')) await save('data.json', JSON.stringify(result,null,2));
    if (formatsNormalized.includes('api')) await save('api-payload.json', JSON.stringify({ scenarios:result.scenarios },null,2));
  }
  for (const format of formatsNormalized.filter(f => ['csv','xml','sql','fixedwidth'].includes(f))) {
    for (const s of result.scenarios) for (const c of s.cases) for (const e of c.entities) {
      const meta = e.rows.map(row => ({ scenario_id:s.scenarioId, case_id:c.caseId, expected_outcome:c.expectedOutcome, ...row }));
      const base = `${slug(s.scenarioId,25)}_${slug(c.caseId,25)}_${slug(e.name,25)}`;
      const ext = {csv:'csv',xml:'xml',sql:'sql',fixedwidth:'txt'}[format];
      const content = format === 'csv' ? formatCSV(meta) : format==='xml' ? formatXML(e.name,meta) : format==='sql' ? formatSQL(e.name,e.rows) : fixedWidth(meta,profile);
      await save(`${base}.${ext}`,content);
    }
  }
  if (formatsNormalized.includes('xlsx')) {
    const ExcelJS = (await import('exceljs')).default;
    const workbook = new ExcelJS.Workbook();
    let sheetNum = 0;
    for (const s of result.scenarios) for (const c of s.cases) for (const e of c.entities) {
      const sheet = workbook.addWorksheet(`${++sheetNum}_${slug(c.caseId,16)}_${slug(e.name,9)}`.slice(0,31));
      const data = e.rows.map(row => ({scenario_id:s.scenarioId,case_id:c.caseId, expected_outcome:c.expectedOutcome,...row}));
      const headers=[...new Set(data.flatMap(r=>Object.keys(r)))];
      sheet.columns = headers.map(h=>({header:h,key:h,width:Math.min(34,Math.max(15,h.length+5))}));
      data.forEach(row=>sheet.addRow(row));
      sheet.getRow(1).font={bold:true}; sheet.views=[{state:'frozen',ySplit:1}];
      sheet.autoFilter={from:'A1',to:{row:1,column:headers.length}};
    }
    const bytes=await workbook.xlsx.writeBuffer();
    await save('test-data.xlsx',Buffer.from(bytes));
  }
  await save('manifest.json', JSON.stringify({jobId:result.jobId,status:result.status, reviews:result.reviews??[], totalRecords:result.totalRecords, formats:formatsNormalized, files},null,2));
  return files;
}
