'use client';

import { createContext, useContext, useState, type ReactNode } from 'react';
import { Button } from '@mantine/core';

// Page-scoped only: never local/session storage, query cache or saved definitions.
// The Studio wrapper remounts this provider when the authenticated user changes.
const TestingKeys = createContext({
  values: {} as Record<string, string>,
  remember: (_values: Record<string, string>) => {},
  clear: () => {}
});

export function FlowTestingKeysProvider({ children }: { children: ReactNode }) {
  const [values, setValues] = useState<Record<string, string>>({});
  return <TestingKeys.Provider value={{ values, remember: next => setValues(current => ({ ...current, ...next })), clear: () => setValues({}) }}>{children}</TestingKeys.Provider>;
}

export const useFlowTestingKeys = () => useContext(TestingKeys);

export function ClearFlowTestingKeys() {
  const keys = useFlowTestingKeys();
  return Object.keys(keys.values).length ? <Button size="compact-xs" variant="subtle" onClick={keys.clear} title="Forget provider keys retained in this Studio page's memory">Clear keys</Button> : null;
}
