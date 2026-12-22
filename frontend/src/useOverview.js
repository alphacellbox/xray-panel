import { useEffect, useState } from 'react'
import { request } from './panel'

// Keep one snapshot for the list, the move menu and the zoomed card. Only load
// it while Overview is open. Superseded requests must not replace a newer view.
export function useOverview(board,offline) {
  const viewer=board?.projectId
  const revision=board?.revision
  const [state,setState]=useState({})
  const [attempt,retry]=useState(0)
  if(state.viewer!==viewer)setState({viewer})
  useEffect(()=>{
    if(!viewer || offline)return
    let current=true
    request('/overview').then(data=>{
      if(!current)return
      if(!data.jobs.every(job=>Array.isArray(job.notes) && job.activity))throw Error('Incomplete Overview')
      setState({viewer,snapshot:data})
    }).catch(()=>{if(current)setState(old=>({...old,failed:true}))})
    return ()=>{current=false}
  },[viewer,revision,attempt,offline])
  const {snapshot,failed}=state
  const jobs=(snapshot?.jobs || []).map(job=>({...job,offline:offline||failed,sentToOverview:job.sent}))
  return {snapshot,jobs,failed,retry:()=>retry(n=>n+1),stale:!!failed || snapshot?.revision!==revision}
}
