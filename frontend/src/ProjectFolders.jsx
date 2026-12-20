import { useEffect, useRef, useState } from 'react'
import './ProjectFolders.css'

export default function ProjectFolders({ board, busy, change, close }) {
  // Keep the names, checkboxes and revision together if another tab edits the board.
  const [snapshot] = useState(board)
  const { folders, projects, revision } = snapshot
  const [screen, setScreen] = useState(folders.length ? 'list' : 'create')
  const [folder, setFolder] = useState(null)
  const [name, setName] = useState('')
  const [members, setMembers] = useState(new Set())
  const [error, setError] = useState('')
  const root = useRef(null)
  const stale = revision !== board.revision
  const locked = busy || stale
  const parent = new Map()
  for (const item of folders) for (const id of item.projectIds) parent.set(id, item)

  useEffect(() => {
    const focus = root.current.querySelector('[data-focus]')
    focus?.focus()
    if (focus?.type === 'text') focus.select()
  }, [screen])

  function open(next, item = null) {
    setFolder(item)
    setName(item?.name ?? '')
    setMembers(new Set(projects.filter(p => parent.get(p.id) === item).map(p => p.id)))
    setError('')
    setScreen(next)
  }

  function toggle(id) {
    const next = new Set(members)
    if (next.has(id)) next.delete(id)
    else next.add(id)
    setMembers(next)
  }

  const trimmed = name.trim()
  const duplicate = folders.some(f => f.id !== folder?.id && f.name.toLowerCase() === trimmed.toLowerCase())
  const changed = trimmed !== folder?.name || projects.some(p => members.has(p.id) !== (parent.get(p.id) === folder))
  const valid = !!trimmed && !duplicate && changed
  async function save(e) {
    e.preventDefault()
    if (locked || (screen !== 'remove' && !valid)) return
    const ok = await change('/project/folder', {
      action: screen, revision,
      ...(folder && { folderId: folder.id, confirmName: folder.name }),
      ...(screen !== 'remove' && { name: trimmed, projectIds: [...members] }),
    })
    if (ok) close()
    else setError('Could not confirm this folder change. Check the board before trying again.')
  }

  return <div ref={root} className="project-folders">
    {screen === 'list' ? <>
      <p>Edit a folder to rename it or choose its projects.</p>
      <div className="folder-list">
        {folders.map(item => {
          const active = projects.filter(p => parent.get(p.id) === item)
          const hidden = item.projectIds.length - active.length
          return <div className="folder-row" key={item.id}>
            <div><strong>{item.name}</strong>
              <small>{active.length ? active.map(p => p.name).join(', ') : 'No active projects'}
                {hidden > 0 && ` · ${hidden} deleted`}</small>
            </div>
            <button type="button" className="ghost" disabled={locked} aria-label={`Edit ${item.name}`}
              onClick={() => open('update', item)}>Edit</button>
            <button type="button" className="ghost" disabled={locked} aria-label={`Remove ${item.name}`}
              onClick={() => open('remove', item)}>Remove</button>
          </div>
        })}
      </div>
      <div className="actions">
        <button type="button" className="ghost" onClick={close}>Close</button>
        <button type="button" className="ghost accept" data-focus disabled={locked} onClick={() => open('create')}>New folder</button>
      </div>
    </> : <form onSubmit={save}>
      {screen === 'remove' ? <>
        <p>Remove <strong>{folder.name}</strong>?</p>
        <p>{folder.projectIds.length > 0 && 'Projects in this folder will be ungrouped, including any deleted projects. '}
          All projects and jobs will be kept.</p>
      </> : <>
        <label className="folder-name">Folder name
          <input type="text" data-focus required maxLength={120} value={name} disabled={locked}
            onChange={e => setName(e.target.value)} placeholder="Website name"/>
        </label>
        {duplicate && <small role="alert">This folder name is already in use.</small>}
        <p>Check projects to move them here. Uncheck to ungroup. Jobs stay with their projects.</p>
        <div role="group" aria-label="Projects in this folder" className="folder-list">
          {projects.map(p => {
            const current = parent.get(p.id)
            const checked = members.has(p.id)
            return <label className="folder-member" key={p.id}>
              <input type="checkbox" checked={checked} disabled={locked} aria-label={p.name}
                aria-describedby={`folder-from-${p.id}`} onChange={() => toggle(p.id)}/>
              <span>{p.name} <small>#{p.id}</small>
                <small id={`folder-from-${p.id}`}>{current === folder
                  ? (checked ? 'In this folder' : 'Will be ungrouped')
                  : current ? `${checked ? 'Move from' : 'In'} ${current.name}`
                  : checked ? 'Will join this folder' : 'Ungrouped'}</small>
              </span>
            </label>
          })}
        </div>
      </>}
      <div className="actions">
        <button type="button" className="ghost" data-focus={screen === 'remove' ? '' : undefined}
          onClick={folders.length ? () => open('list') : close}>Cancel</button>
        {screen === 'remove'
          ? <button className="ghost danger" disabled={locked}>Remove folder</button>
          : <button className="ghost accept" disabled={locked || !valid}>{screen === 'create' ? 'Create folder' : 'Save changes'}</button>}
      </div>
    </form>}
    {error && !stale && <p role="alert">{error}</p>}
  </div>
}
