import { createContext, useContext, useState } from "react";

export const WorkspacePreferences = createContext<Map<string, string> | null>(
  null,
);

// Preferences live only as long as the authenticated application shell.
export function useWorkspacePreference(
  projectId: string,
  field: string,
  fallback = "",
) {
  const preferences = useContext(WorkspacePreferences);
  const key = `${projectId}/${field}`;
  const [value, update] = useState(() => preferences?.get(key) ?? fallback);
  function setValue(next: string) {
    preferences?.set(key, next);
    update(next);
  }
  return [value, setValue] as const;
}
