import { useCallback, useEffect, useRef, useState } from 'react'
import { AnimatePresence, animate, motion, useReducedMotion } from 'motion/react'
import Starfield from './Starfield'
import './App.css'

const API = 'http://localhost:8090/api'
const STATUSES = ['planned', 'running', 'done']

// --- tiny sound (off by default) -------------------------------------------
let audioCtx
function blip(up) {
  try {
    audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)()
    const o = audioCtx.createOscillator()
    const g = audioCtx.createGain()
    o.type = 'sine'
    o.frequency.value = up ? 880 : 520
    g.gain.setValueAtTime(0.0001, audioCtx.currentTime)
    g.gain.exponentialRampToValueAtTime(0.05, audioCtx.currentTime + 0.01)
    g.gain.exponentialRampToValueAtTime(0.0001, audioCtx.currentTime + 0.14)
    o.connect(g).connect(audioCtx.destination)
    o.start()
    o.stop(audioCtx.currentTime + 0.15)
  } catch { /* sound is optional */ }
}

function Counter({ value }) {
  const [shown, setShown] = useState(value)
  const from = useRef(value)
  useEffect(() => {
    const c = animate(from.current, value, {
      duration: 0.4,
      onUpdate: v => setShown(Math.round(v)),
    })
    from.current = value
    return () => c.stop()
  }, [value])
  return <span className="counter-num">{shown}</span>
}

function ago(iso, now) {
  const s = Math.max(0, Math.floor((now - new Date(iso).getTime()) / 1000))
  if (s < 10) return 'just now'
  if (s < 60) return `${s}s ago`
  const m = Math.floor(s / 60)
  if (m < 60) return `${m} min ago`
  const h = Math.floor(m / 60)
  if (h < 24) return `${h} h ago`
  return `${Math.floor(h / 24)} d ago`
}

function Card({ job, checked, onToggle, index, now, selectedAt }) {
  const reduce = useReducedMotion()
  function move(e) {
    const r = e.currentTarget.getBoundingClientRect()
    e.currentTarget.style.setProperty('--mx', `${e.clientX - r.left}px`)
    e.currentTarget.style.setProperty('--my', `${e.clientY - r.top}px`)
  }
  return (
    <motion.article
      layout={!reduce}
      initial={reduce ? false : { opacity: 0, y: 18, scale: 0.97 }}
      animate={{ opacity: 1, y: 0, scale: 1 }}
      exit={reduce ? undefined : { opacity: 0, scale: 0.95 }}
      transition={{ type: 'spring', stiffness: 260, damping: 26, delay: reduce ? 0 : Math.min(index * 0.04, 0.4) }}
      whileHover={reduce ? undefined : { y: -3 }}
      onMouseMove={move}
      onClick={() => onToggle(job.id)}
      className={`card ${job.status} ${checked ? 'selected' : ''}`}
    >
      <label className="check" onClick={e => e.stopPropagation()}>
        <input type="checkbox" checked={checked} onChange={() => onToggle(job.id)} aria-label={`Select ${job.title}`} />
        <span className="box" />
      </label>
      <span className="id">#{job.id}</span>
      <h3>{job.title}</h3>
      <p>{job.plan}</p>
      <AnimatePresence>
        {checked && selectedAt && (
          <motion.span
            className="ticked"
            initial={{ opacity: 0, height: 0 }}
            animate={{ opacity: 1, height: 'auto' }}
            exit={{ opacity: 0, height: 0 }}
          >
            ticked {ago(selectedAt, now)}
          </motion.span>
        )}
      </AnimatePresence>
    </motion.article>
  )
}

export default function App() {
  const [jobs, setJobs] = useState([])
  const [selected, setSelected] = useState(() => new Set())
  const [error, setError] = useState('')
  const [sound, setSound] = useState(() => localStorage.getItem('xray-sound') === '1')
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 15000)
    return () => clearInterval(t)
  }, [])
  const pending = useRef(0)
  const soundRef = useRef(sound)
  soundRef.current = sound

  const load = useCallback(async () => {
    try {
      const r = await fetch(`${API}/jobs`)
      if (!r.ok) throw new Error('HTTP ' + r.status)
      const data = await r.json()
      setJobs(data)
      if (pending.current === 0) setSelected(new Set(data.filter(j => j.selected).map(j => j.id)))
      setError('')
    } catch (e) {
      setError('Cannot reach the backend: ' + e.message)
    }
  }, [])

  useEffect(() => {
    load()
    const t = setInterval(load, 3000) // jobs are changed from chat, so keep the page fresh
    return () => clearInterval(t)
  }, [load])

  async function save(next) {
    setSelected(next)
    pending.current++
    try {
      await fetch(`${API}/selection`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ids: [...next] }),
      })
    } catch (e) {
      setError('Could not save selection: ' + e.message)
    } finally {
      pending.current--
    }
  }

  function toggle(id) {
    const next = new Set(selected)
    const on = !next.has(id)
    on ? next.add(id) : next.delete(id)
    if (soundRef.current) blip(on)
    save(next)
  }

  function toggleColumn(status) {
    const ids = jobs.filter(j => j.status === status).map(j => j.id)
    const all = ids.length > 0 && ids.every(id => selected.has(id))
    const next = new Set(selected)
    ids.forEach(id => (all ? next.delete(id) : next.add(id)))
    if (soundRef.current) blip(!all)
    save(next)
  }

  function toggleSound() {
    const v = !sound
    setSound(v)
    localStorage.setItem('xray-sound', v ? '1' : '0')
    if (v) blip(true)
  }

  return (
    <>
      <Starfield />
      <main>
        <header>
          <h1><span>X-Ray</span> Panel</h1>
          <div className="toolbar">
            <div className={`selected-count ${selected.size ? 'on' : ''}`}>
              <Counter value={selected.size} /> selected
            </div>
            <AnimatePresence>
              {selected.size > 0 && (
                <motion.button
                  className="ghost"
                  initial={{ opacity: 0, x: 10 }}
                  animate={{ opacity: 1, x: 0 }}
                  exit={{ opacity: 0, x: 10 }}
                  onClick={() => save(new Set())}
                >
                  Clear selection
                </motion.button>
              )}
            </AnimatePresence>
            <button className={`ghost ${sound ? 'active' : ''}`} onClick={toggleSound} title="Selection sound">
              Sound: {sound ? 'on' : 'off'}
            </button>
          </div>
        </header>

        <p className="hint">Tick jobs here, then tell the AI in chat: “look at my selected jobs”. Jobs are added and changed only from chat.</p>
        {error && <p className="error">{error}</p>}

        <div className="columns">
          {STATUSES.map(s => {
            const list = jobs.filter(j => j.status === s)
            const n = list.filter(j => selected.has(j.id)).length
            return (
              <section key={s} className={`col ${s}`}>
                <div className="col-head">
                  <label className="check">
                    <input
                      type="checkbox"
                      checked={list.length > 0 && n === list.length}
                      ref={el => el && (el.indeterminate = n > 0 && n < list.length)}
                      onChange={() => toggleColumn(s)}
                      disabled={list.length === 0}
                      aria-label={`Select all ${s}`}
                    />
                    <span className="box" />
                  </label>
                  <h2>{s}</h2>
                  <span className="pill">{list.length}</span>
                </div>
                <AnimatePresence mode="popLayout">
                  {list.map((j, i) => (
                    <Card key={j.id} job={j} index={i} checked={selected.has(j.id)} onToggle={toggle} now={now} selectedAt={j.selectedAt} />
                  ))}
                </AnimatePresence>
                {list.length === 0 && <div className="empty">nothing here</div>}
              </section>
            )
          })}
        </div>
      </main>
    </>
  )
}
