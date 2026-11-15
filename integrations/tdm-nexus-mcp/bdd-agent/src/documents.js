import { extname } from 'node:path';
import { WorkflowError, assert, countConfig } from './utils.js';

/** Import common text formats. Image-only/scanned PDFs require an explicit OCR integration. */
export async function readDocument(filename, buffer) {
  assert(buffer && buffer.length > 0 && buffer.length <= 10_000_000, 'DOCUMENT_ERROR', 'File must be non-empty and <= 10 MB');
  const extension = extname(filename ?? '').toLowerCase();
  let value;
  if (['.feature','.txt','.md','.json','.csv','.xml'].includes(extension)) value = buffer.toString('utf8');
  else if (extension === '.docx') {
    const { default: mammoth } = await import('mammoth');
    value = (await mammoth.extractRawText({ buffer })).value;
  } else if (extension === '.pdf') {
    const pdfjs = await import('pdfjs-dist/legacy/build/pdf.mjs');
    const doc = await pdfjs.getDocument({ data: new Uint8Array(buffer), useSystemFonts: true, disableFontFace: true }).promise;
    const pages = [];
    for (let i=1; i<=Math.min(doc.numPages, 100); i++) {
      const content = await (await doc.getPage(i)).getTextContent();
      pages.push(content.items.map(x => x.str).join(' '));
    }
    value = pages.join('\n');
    if (!value.trim()) throw new WorkflowError('DOCUMENT_ERROR', 'Scanned PDF has no extractable text. Integrate OCR before planning.');
  } else if (extension === '.xlsx') {
    const ExcelJS = (await import('exceljs')).default;
    const wb = new ExcelJS.Workbook(); await wb.xlsx.load(buffer);
    value = wb.worksheets.map(ws => {
      const lines = [];
      ws.eachRow(row => lines.push(row.values.slice(1).map(v => typeof v === 'object' && v?.text ? v.text : String(v ?? '')).join(' | ')));
      return `Worksheet: ${ws.name}\n${lines.join('\n')}`;
    }).join('\n\n');
  } else throw new WorkflowError('DOCUMENT_ERROR', `Unsupported input file: ${extension}; supported .feature/.txt/.md/.json/.csv/.xml/.docx/.pdf/.xlsx`);
  assert(value.trim(), 'DOCUMENT_ERROR', 'Document contains no extractable text');
  assert(value.length <= countConfig('MAX_INPUT_CHARS', 60000), 'LIMIT_EXCEEDED', 'Document too long; split it into smaller scenario files');
  return value;
}

/** Fully expands Gherkin Scenario Outline examples; keeps the Background and step tables. */
export function splitScenarios(text, filename = 'input') {
  const lines = text.split(/\r?\n/);
  const isScenario = line => /^\s*(?:#{1,4}\s*)?(Scenario|Scenario Outline):/i.test(line);
  const firstScenario = lines.findIndex(isScenario);
  if (firstScenario === -1) {
    // Plain test-case documents (not BDD): split common TC-123 / Test Case ID: anchors.
    const isCase = line => /^\s*(?:#{1,4}\s*)?(?:Test Case(?: ID)?\s*[:#-]\s*|TC[-_ ]?\d{2,}\b|Scenario ID\s*:\s*)/i.test(line);
    const boundaries = lines.flatMap((line,i)=>isCase(line)?[i]:[]);
    if (!boundaries.length) return [{scenarioId:'SC-001',title:filename,text}];
    return boundaries.map((start,i)=>({
      scenarioId:`SC-${String(i+1).padStart(3,'0')}`,
      title:lines[start].trim(),
      text:lines.slice(0,boundaries[0]).join('\n')+'\n'+lines.slice(start,boundaries[i+1]??lines.length).join('\n')
    }));
  }
  const background = lines.slice(0,firstScenario).filter(x=>!/^\s*@/.test(x)).join('\n');
  const chunks=[]; let current=[];
  for (const line of lines.slice(firstScenario)) {
    if (isScenario(line) && current.length) {chunks.push(current);current=[];}
    current.push(line);
  }
  if (current.length) chunks.push(current);
  const expanded=[];
  for (const chunk of chunks) {
    const heading=chunk[0].trim();
    const outline=/Scenario Outline:/i.test(heading);
    const indexes=chunk.flatMap((line,i)=>/^\s*Examples:/i.test(line)?[i]:[]);
    if (!outline || indexes.length===0) {
      expanded.push({scenarioId:`SC-${String(expanded.length+1).padStart(3,'0')}`,title:heading,text:`${background}\n${chunk.join('\n')}`});
      continue;
    }
    const template=chunk.slice(0,indexes[0]).join('\n');
    let rowIndex=0;
    for (const [group,start] of indexes.entries()) {
      const next=indexes[group+1]??chunk.length;
      const table=chunk.slice(start+1,next).filter(line=>/^\s*\|/.test(line)).map(line=>line.trim().replace(/^\||\|$/g,'').split('|').map(v=>v.trim()));
      if (table.length<2) continue;
      const [keys,...rows]=table;
      for (const values of rows) {
        if (values.length!==keys.length) throw new WorkflowError('DOCUMENT_ERROR',`Scenario Outline row ${rowIndex+1} does not match Examples header`);
        const filled=template.replace(/<([^>]+)>/g,(full,key)=>{
          const idx=keys.indexOf(key);return idx===-1?full:values[idx];
        });
        expanded.push({scenarioId:`SC-${String(expanded.length+1).padStart(3,'0')}`,title:`${heading} [example ${++rowIndex}]`,text:`${background}\n${filled}\nExample row: ${keys.map((k,j)=>`${k}=${values[j]}`).join('; ')}`});
      }
    }
    if (!rowIndex) expanded.push({scenarioId:`SC-${String(expanded.length+1).padStart(3,'0')}`,title:heading,text:`${background}\n${chunk.join('\n')}`});
  }
  return expanded;
}
