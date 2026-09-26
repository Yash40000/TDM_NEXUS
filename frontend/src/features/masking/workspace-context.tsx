'use client';
import { createContext, useContext } from 'react';
export type MaskingTab = 'policies' | 'functions' | 'scripts';
export const MaskingWorkspaceContext = createContext<{ tab: MaskingTab; navigate: (tab: MaskingTab) => void } | null>(null);
export const useMaskingWorkspace = () => useContext(MaskingWorkspaceContext);
