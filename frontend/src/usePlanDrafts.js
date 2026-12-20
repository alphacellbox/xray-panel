import { useEffect, useState } from 'react'

// Cards remount when a collaborator changes status, or a filter hides a card.
// Keep drafts in this tab only, scoped to the project and job they were written for.
export function usePlanDrafts() {
  const [drafts, setDrafts] = useState({})
  const dirty = Object.values(drafts).some(d => d.text !== d.original)
  useEffect(()=>{
    if (!dirty) return
    const warn = e => { e.preventDefault(); e.returnValue = true }
    window.addEventListener('beforeunload', warn)
    return ()=>window.removeEventListener('beforeunload', warn)
  }, [dirty])
  return job => {
    const key = `${job.projectId}/${job.id}`
    return { draft:drafts[key], setDraft:value=>setDrafts(prev=>{
      if (value) return {...prev, [key]:value}
      const next = {...prev}
      delete next[key]
      return next
    }) }
  }
}
