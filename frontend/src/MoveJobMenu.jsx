import { useLayoutEffect, useRef } from 'react'
import { projectGroups } from './projectGroups'
import './MoveJobMenu.css'

// One menu outside the cards, so neither column animations nor overflow can clip it.
export default function MoveJobMenu({ move, board, action, setMove }) {
  const menu = useRef(null)
  const { job, trigger, revision } = move
  const groups = projectGroups(board.projects.filter(p => p.id !== job.projectId), board.folders)
  // The pending inbox is global, but approvedJobs only describes the viewer's project.
  const approved = job.projectId===board.projectId ? board.approvedJobs.includes(job.id) : job.activity?.authorized
  const pending = board.pending.some(p => p.projectId === job.projectId && p.args.id === job.id)

  useLayoutEffect(() => {
    const element = menu.current
    // A scroll event queued while bringing the card into view can arrive after the menu opens.
    const {scrollX, scrollY} = window
    function scrolled() {
      if (window.scrollX !== scrollX || window.scrollY !== scrollY) setMove(null)
    }
    function position() {
      const scale = Number(getComputedStyle(element).getPropertyValue('--panel-zoom')) || 1
      const x = Math.min(move.x / scale, document.documentElement.clientWidth / scale - element.offsetWidth - 8)
      const y = Math.min(move.y / scale, window.innerHeight / scale - element.offsetHeight - 8)
      element.style.left = Math.max(8, x) + 'px'
      element.style.top = Math.max(8, y) + 'px'
    }
    function outside(e) {
      if (!element.contains(e.target)) setMove(null)
    }
    position()
    const observer = new ResizeObserver(position)
    observer.observe(document.getElementById('root'))
    const first = element.querySelector('button') || element
    first.focus({ preventScroll: true })
    document.addEventListener('pointerdown', outside)
    document.addEventListener('focusin', outside)
    window.addEventListener('scroll', scrolled)
    window.addEventListener('resize', position)
    return () => {
      observer.disconnect()
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('focusin', outside)
      window.removeEventListener('scroll', scrolled)
      window.removeEventListener('resize', position)
    }
  }, [move, setMove])

  function navigate(e) {
    if (e.key === 'Escape' || e.key === 'Tab') {
      if (e.key === 'Escape') e.preventDefault()
      setMove(null)
      trigger.focus({ preventScroll: true })
      return
    }
    const items = [...menu.current.querySelectorAll('button')]
    if (!items.length || !['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
    e.preventDefault()
    const next = items.indexOf(e.target) + (e.key === 'ArrowUp' ? -1 : 1)
    items[e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1 : (next + items.length) % items.length].focus()
  }

  async function choose(targetProjectId) {
    setMove(null)
    const card = trigger.closest('article')
    const next = card.nextElementSibling?.closest('[data-job]') || card.previousElementSibling?.closest('[data-job]')
    const ok = await action(job.id, 'move_job', { targetProjectId }, revision)
    requestAnimationFrame(() => {
      if (document.activeElement !== document.body) return
      const focus = ok ? next : trigger
      const destination = focus?.isConnected ? focus : document.querySelector('.project-picker select')
      destination?.focus({ preventScroll: true })
    })
  }

  return <div className="job-move" ref={menu} role="menu" tabIndex={-1}
    aria-label={`Move job #${job.id} to project`} onKeyDown={navigate} onContextMenu={e => e.preventDefault()}>
    <div className="job-move-title">Move to project <span>#{job.id}</span></div>
    {(approved || pending) && <small className="job-move-notice">
      {approved && 'Execution approval will end. '}{pending && 'Pending changes for this job will be declined.'}
    </small>}
    {!groups.length && <small>Create another project first.</small>}
    <div className="job-move-list" role="none">
      {groups.map(group => <div key={group.id} role={group.label ? 'group' : 'none'} aria-label={group.label || undefined}>
        {group.label && <div className="job-move-folder" aria-hidden="true">{group.label}</div>}
        {group.projects.map(p => <button type="button" key={p.id} role="menuitem" tabIndex={-1}
          onClick={() => choose(p.id)}>
          <svg viewBox="0 0 20 20" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true">
            <path d="M2 5a2 2 0 0 1 2-2h4l2 2h6a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2Z"/>
          </svg>
          <span>{p.name}</span><small aria-hidden="true">#{p.id}</small>
        </button>)}
      </div>)}
    </div>
  </div>
}
