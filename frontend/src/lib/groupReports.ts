/** One project's reports, split by month (newest month first). Rows keep the order they came in (the server sends newest date first). */
export interface ProjectGroup<T> {
  projectId: number;
  projectName: string;
  count: number;
  months: { key: string; /** yyyy-MM */ date: string; rows: T[] }[];
}

/**
 * Project (A to Z) > month (newest first) > date (newest first), the PM's Status Reports layout. The list is sorted here as well as by the
 * server, so the layout never depends on the order of the response.
 */
export function groupByProjectMonth<T extends { projectId: number; projectName: string; reportDate: string; id: number }>(rows: T[]): ProjectGroup<T>[] {
  const byProject = new Map<number, T[]>();
  for (const r of rows) {
    const list = byProject.get(r.projectId);
    if (list) list.push(r); else byProject.set(r.projectId, [r]);
  }
  const groups: ProjectGroup<T>[] = [];
  for (const [projectId, list] of byProject) {
    const sorted = [...list].sort((a, b) => (a.reportDate < b.reportDate ? 1 : a.reportDate > b.reportDate ? -1 : b.id - a.id));
    const months = new Map<string, T[]>();
    for (const r of sorted) {
      const key = r.reportDate.slice(0, 7);
      const m = months.get(key);
      if (m) m.push(r); else months.set(key, [r]);
    }
    groups.push({
      projectId,
      projectName: list[0].projectName,
      count: list.length,
      months: [...months.entries()].map(([key, rs]) => ({ key, date: `${key}-01`, rows: rs })),
    });
  }
  return groups.sort((a, b) => a.projectName.localeCompare(b.projectName) || a.projectId - b.projectId);
}
