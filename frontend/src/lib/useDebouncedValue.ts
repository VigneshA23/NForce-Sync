import { useEffect, useState } from 'react';

/**
 * `value`, but only after it has stopped changing for `delayMs` — for firing a server search once typing pauses.
 * (ProjectDashboard.tsx and ProjectsAllocation.tsx each keep a private copy of this; new code shares this one.)
 */
export function useDebouncedValue<T>(value: T, delayMs: number): T {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delayMs);
    return () => clearTimeout(timer);
  }, [value, delayMs]);
  return debounced;
}
