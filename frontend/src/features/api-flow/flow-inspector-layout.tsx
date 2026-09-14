'use client';

import type { ReactNode } from 'react';
import { Badge, Group, Text } from '@mantine/core';
import { DataFieldsView, responseOptions, type BindingOption } from './flow-editor-fields';
import type { RunEvidence } from './types';
import './flow-studio-workbench.css';

/** Side panels never manufacture previews or perform requests when an editor opens. */
export function FlowInspectorLayout({ children, inputs, stepKey, result, showData = true }: {
  children: ReactNode; inputs: BindingOption[]; stepKey: string; result?: RunEvidence; showData?: boolean;
}) {
  return <div className={`flow-inspector-layout ${showData ? '' : 'is-data-tab'}`}>
    {showData ? <aside className="flow-inspector-data" aria-label="Available input fields">
      <Text component="h3" fw={700} size="sm">Input</Text>
      <Text size="xs" c="dimmed" mb="md">Declared inputs and connected predecessors. Copy a binding into a parameter.</Text>
      <DataFieldsView options={inputs} empty="No input fields are available yet. Configure Start or connect an earlier node." />
    </aside> : null}
    <div className="flow-inspector-parameters">{children}</div>
    {showData ? <aside className="flow-inspector-data" aria-label="Recorded node output">
      <Group justify="space-between"><Text component="h3" fw={700} size="sm">Output</Text>{result ? <Badge size="xs" color={result.status === 'PASSED' ? 'teal' : 'orange'}>{result.status}</Badge> : null}</Group>
      <Text size="xs" c="dimmed" mb="md">{result ? 'Recorded run evidence, not a preview of unsaved edits.' : 'Run the published workflow to inspect actual results.'}</Text>
      <DataFieldsView options={responseOptions(stepKey, result?.response)} empty="No recorded output for this node." />
    </aside> : null}
  </div>;
}
