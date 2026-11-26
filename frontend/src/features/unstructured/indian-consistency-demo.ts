import type { UnstructuredRule } from './types';

export const indianConsistencyDemoRows = [
  { gstin: '27ABCPR1234K1Z0', pan: 'ABCPR1234K', surname: 'Fictional One', full_name_hi: 'Fictional Person One', full_address: 'Fictional premises one', state_code: '27', personid: 'DEMO-P001', addressid: 'DEMO-A001' },
  { gstin: '27DEFPK5678L1Z0', pan: 'DEFPK5678L', surname: 'Fictional Two', full_name_hi: 'Fictional Person Two', full_address: 'Fictional premises two', state_code: '27', personid: 'DEMO-P002', addressid: 'DEMO-A002' }
];

const rule = (name: string, selector: string, fn: string, param1: string, param2 = ''): UnstructuredRule => ({
  name, selector, function: fn, param1, param2, piiType: fn, pattern: '^[\\s\\S]*$', enabled: true, valueGroup: 0
});

export const indianConsistencyDemoRules: UnstructuredRule[] = [
  rule('GSTIN linked to surname and Maharashtra fixture state', 'gstin', 'NATIONAL_ID', 'IN_GSTIN', 'SURNAME=surname;GST_STATE=state_code'),
  rule('PAN linked to masked surname', 'pan', 'NATIONAL_ID', 'IN_PAN', 'SURNAME=surname'),
  rule('Latin companion surname', 'surname', 'LAST_NAME', '', 'PERSON_IN_LATIN;KEY=personid'),
  rule('Hindi full name', 'full_name_hi', 'FULL_NAME', 'FIRST MIDDLE LAST', 'PERSON_IN_HI;KEY=personid'),
  rule('Coherent Maharashtra fixture address', 'full_address', 'ADDRESS_IN', 'FULL', 'KEY=addressid;STATE=Maharashtra'),
  rule('Reviewed Maharashtra fixture GST state', 'state_code', 'FIXED', '27')
];

export function downloadIndianConsistencyDemo() {
  const blob = new Blob([JSON.stringify(indianConsistencyDemoRows, null, 2)], { type: 'application/json' });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a'); anchor.href = url; anchor.download = 'scenara-indian-consistency-demo.json';
  anchor.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
}
