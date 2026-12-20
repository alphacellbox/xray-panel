// Dates are for display only. The server revision orders reports.
export function freshness(job, now) {
  const { activity: a, offline, status } = job
  if (offline) return 'Offline · last saved update'
  if (job.archived || !['running', 'inprogress'].includes(status)) return ''
  if (!a.authorized) return 'Execution approval required'
  const time = Date.parse(a.reportedAt || a.updatedAt)
  if (!Number.isFinite(time)) return 'No step reported yet'
  if (now - time >= 10 * 60_000) return 'Stale · 10 min or more'
  if (a.delayed) return 'Delayed report'
  return ''
}

export function currentPage(page, job) {
  return page?.projectId === job.projectId && page.jobId === job.id &&
    page.revision === job.activity.revision && page.planRevision === job.activity.planRevision
}
