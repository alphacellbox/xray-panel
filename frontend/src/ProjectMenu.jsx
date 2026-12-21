import { useEffect, useRef, useState } from 'react'
import ProjectFolders from './ProjectFolders'
import { projectUrl } from './panel'

const titles = { rename: 'Rename project', folders: 'Project folders', delete: 'Delete project', restore: 'Deleted projects' }

export default function ProjectMenu({ board, busy, change }) {
  const trigger = useRef(null)
  const menu = useRef(null)
  const dialog = useRef(null)
  const [startAt, setStartAt] = useState(null)
  const open = startAt !== null
  const [draft, setDraft] = useState(null)
  const [name, setName] = useState('')
  const [error, setError] = useState('')
  const project = board.projects.find(p => p.id === board.projectId)
  const next = board.projects.find(p => p.id !== board.projectId)

  useEffect(() => {
    if (startAt === null) return
    const items = menu.current.querySelectorAll('button:enabled')
    items[startAt === 'last' ? items.length - 1 : 0].focus()
    function outside(e) {
      if (!menu.current?.contains(e.target) && !trigger.current?.contains(e.target)) setStartAt(null)
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('focusin', outside)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('focusin', outside)
    }
  }, [startAt])

  useEffect(() => {
    if (!draft) return
    dialog.current.showModal()
    if (draft.action === 'rename') dialog.current.querySelector('input').select()
  }, [draft])

  function onKey(e) {
    if (e.key === 'Escape' || e.key === 'Tab') {
      setStartAt(null)
      if (e.key === 'Escape') trigger.current.focus()
    } else if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) {
      e.preventDefault()
      const items = [...menu.current.querySelectorAll('button:enabled')]
      const index = items.indexOf(e.target) + (e.key === 'ArrowUp' ? -1 : 1)
      items[e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1 : (index + items.length) % items.length].focus()
    }
  }

  function begin(action) {
    setStartAt(null)
    trigger.current.focus()
    setName(project.name)
    setError('')
    setDraft({ action, project, next, revision: board.revision })
  }

  async function save(target) {
    const { action, revision } = draft
    const ok = await change('/project/manage', {
      action, revision, targetProjectId: target.id, confirmName: target.name,
      ...(action === 'rename' && { name: name.trim() }),
    })
    if (ok) dialog.current?.close()
    else setError('Could not confirm the change. Check the project and try again.')
  }

  const stale = draft && draft.revision !== board.revision
  const duplicate = draft?.action === 'rename' && [...board.projects, ...board.deletedProjects]
    .some(p => p.id !== project.id && p.name.toLowerCase() === name.trim().toLowerCase())
  return <div className="project-tools">
    <button className="ghost project-more" ref={trigger} type="button" aria-label="Project actions"
      title="Project actions" aria-haspopup="menu" aria-expanded={open} aria-controls={open ? 'project-menu' : undefined} disabled={busy}
      onClick={() => setStartAt(open ? null : 'first')} onKeyDown={e => {
        if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
          e.preventDefault()
          setStartAt(e.key === 'ArrowDown' ? 'first' : 'last')
        }
      }}>⋯</button>
    {open && <div className="project-menu" role="menu" id="project-menu" aria-label="Project actions" ref={menu} onKeyDown={onKey}>
      <button role="menuitem" tabIndex={-1} onClick={() => begin('rename')}>Rename project</button>
      {board.folders && <button role="menuitem" tabIndex={-1} onClick={() => begin('folders')}>Project folders</button>}
      <button role="menuitem" tabIndex={-1} onClick={() => {
        setStartAt(null)
        trigger.current.focus({preventScroll:true})
        window.open(projectUrl(project.id), '_blank', 'noopener,noreferrer')
      }}>Open in new tab</button>
      <button role="menuitem" tabIndex={-1} onClick={() => begin('restore')}>Deleted projects ({board.deletedProjects.length})</button>
      <button role="menuitem" tabIndex={-1} className="remove" disabled={!next} onClick={() => begin('delete')}>Delete project</button>
      {!next && <small>Create another project before deleting this one.</small>}
    </div>}
    {draft && <dialog className="access-dialog project-dialog" ref={dialog} aria-labelledby="project-dialog-title"
      onClose={() => setDraft(null)}>
      <h2 id="project-dialog-title">{titles[draft.action]}</h2>
      {draft.action === 'folders' ? <ProjectFolders board={board} busy={busy} change={change} close={() => dialog.current?.close()}/>
        : draft.action === 'restore' ? <>
        {!board.deletedProjects.length && <p>No deleted projects.</p>}
        {board.deletedProjects.map(p => <div className="project-recover" key={p.id}>
          <span>{p.name} <small>#{p.id}</small></span>
          <button className="ghost" disabled={busy || stale} onClick={() => save(p)}>Restore and open</button>
        </div>)}
        <div className="actions"><button className="ghost" onClick={() => dialog.current.close()}>Close</button></div>
      </> : <form onSubmit={e => { e.preventDefault(); save(draft.project) }}>
        <p><strong>{draft.project.name}</strong> · #{draft.project.id}</p>
        {draft.action === 'rename' ? <>
          <input aria-label="New project name" value={name} maxLength={120} required onChange={e => setName(e.target.value)}/>
          {duplicate && <small role="alert">Name already in use. Check Deleted projects too.</small>}
        </> : <p>Open <strong>{draft.next.name}</strong> instead. You can restore this project and its jobs from Deleted projects. Pending requests will be declined and execution approvals revoked.</p>}
        <div className="actions">
          <button type="button" className="ghost" onClick={() => dialog.current.close()}>Cancel</button>
          {draft.action === 'rename'
            ? <button className="ghost accept" disabled={busy || stale || duplicate || !name.trim() || name.trim() === draft.project.name}>Save name</button>
            : <button className="ghost danger" disabled={busy || stale}>Delete project</button>}
        </div>
      </form>}
      {(stale || error) && <p role="alert">{stale ? 'The board changed. Reopen project actions to review it.' : error}</p>}
    </dialog>}
  </div>
}
