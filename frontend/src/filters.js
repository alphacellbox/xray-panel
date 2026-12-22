export const filters = {'':'All jobs',blocker:'Blockers',workaround:'Workarounds',resolved:'Resolved',idea:'Ideas',discovery:'Discoveries',finished:'Finished'}

export function toggleFilter(active,key) {
  if(!key) return []
  if(active.includes(key)) return active.filter(k=>k!==key)
  const separate=k=>k==='backlog'||k==='idea'||k==='archived'||k==='overview'
  return separate(key) || active.some(separate) ? [key] : [...active,key]
}

export function matches(job,key) {
  if(key==='finished') return job.status==='done'
  if(key==='resolved') return job.notes.some(n=>n.kind==='blocker' && n.resolvedAt)
  return job.notes.some(n=>n.kind===key)
}

export function filteredJobs(jobs,active){
  return active.length ? jobs.filter(job=>active.every(key=>matches(job,key))) : jobs
}
