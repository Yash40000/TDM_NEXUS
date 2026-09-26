import { useQuery } from '@tanstack/react-query';

export const studioHandoffKey = ['masking-studio', 'tested-rule'] as const;
export type StudioRuleHandoff = { functionName: string; param1: string; param2: string };

// In-memory, current-tab handoff only. Never put samples, seeds or rule parameters
// into URLs/localStorage. The authentication shell clears this cache on logout.
export function useStudioHandoff() {
  return useQuery<StudioRuleHandoff | null>({ queryKey: studioHandoffKey, queryFn: async () => null,
    enabled: false, initialData: null, gcTime: 15 * 60 * 1000 });
}
