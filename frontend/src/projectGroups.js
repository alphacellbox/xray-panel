// Use the server's order. Only the caller's visible projects may appear in a group:
// a folder may also contain a deleted project or the source of a job transfer.
export function projectGroups(projects, folders = []) {
  if (!folders.length) return projects.length ? [{ id: null, label: '', projects }] : []
  const byProject = new Map()
  const groups = folders.map(folder => {
    const group = { id: folder.id, label: `Folder: ${folder.name}`, projects: [] }
    for (const id of folder.projectIds) byProject.set(id, group)
    return group
  })
  const ungrouped = { id: null, label: 'Ungrouped', projects: [] }
  for (const project of projects) (byProject.get(project.id) ?? ungrouped).projects.push(project)
  return [...groups, ungrouped].filter(group => group.projects.length)
}
