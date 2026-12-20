import { useEffect, useState } from 'react'

// Cards remount when a collaborator changes status, or a filter hides a card.
// Keep drafts in this tab only, scoped to the project and job they were written for.
export function useJobDrafts() {
  const [drafts, setDrafts] = useState({})
  const [resolutions, setResolutions] = useState({})
  const dirty = Object.values(drafts).some(d => d.text !== d.original) || Object.values(resolutions).some(Boolean)
  useEffect(()=>{
    if (!dirty) return
    const warn = e => { e.preventDefault(); e.returnValue = true }
    window.addEventListener('beforeunload', warn)
    return ()=>window.removeEventListener('beforeunload', warn)
  }, [dirty])
  function update(set, key, value) {
    set(prev=>{
      if (value != null) return {...prev, [key]:value}
      const next = {...prev}
      delete next[key]
      return next
    })
  }
  return job => {
    const key = `${job.projectId}/${job.id}`
    return {
      draft:drafts[key], setDraft:value=>update(setDrafts, key, value),
      resolution:id=>resolutions[`${key}/${id}`],
      setResolution:(id,value)=>update(setResolutions, `${key}/${id}`, value)
    }
  }
}
