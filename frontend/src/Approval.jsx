import { describeApproval } from './approvalSummary'
import './Approval.css'

const icons = {
  Create: 'M12 4v16M4 12h16',
  Edit: 'M4 16 16 4a2.8 2.8 0 0 1 4 4L8 20l-5 1zM14 6l4 4',
  Start: 'M6 3.5 21 12 6 20.5z',
  Update: 'M4 3v17h17M9 15v-4m5 4V5m5 10V8',
  Delete: 'M3 6h18M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7m4-7v7',
  Permissions: 'M12 2 3.5 5v6c0 5 4 9 8.5 11 4.5-2 8.5-6 8.5-11V5zM8.5 11.5l2.5 2.5 5-5',
}

function Labels({types}) {
  return types.map(type=><span key={type} className="approval-type" data-type={type}>
    <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill={type==='Start' ? 'currentColor' : 'none'}
      stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d={icons[type]}/></svg>
    {type}
  </span>)
}

export default function Approval({proposal, label, time, children}) {
  const { types, action, change, impact } = describeApproval(proposal)
  return <details className="entry pending" data-request={proposal.id} style={{'--hue':(proposal.projectId*137+102)%360}}>
    <summary>
      <span className="approval-head">
        <Labels types={types}/>
        <strong>{action}</strong>
        <span className="project-badge">{label}</span>
      </span>
      <span className="approval-line">
        {change && <span className="approval-change">{change}</span>}
        <span className="approval-impact">{impact}</span>
        <span className="approval-toggle">#{proposal.id} · Details <span aria-hidden="true">⌄</span></span>
      </span>
    </summary>
    <div className="approval-body">
      <div className="approval-head"><Labels types={types}/><small>Request #{proposal.id} · {proposal.actor} · {time}</small></div>
      {proposal.currentPlan!=null && <><b>Current plan</b><p>{proposal.currentPlan}</p><b>Proposed changes</b></>}
      {children}
    </div>
  </details>
}
