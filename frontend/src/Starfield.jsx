import { useEffect, useRef } from 'react'

// Slow drifting stars on a canvas. Reacts a little to the mouse. Static if "reduce motion" is on.
export default function Starfield() {
  const ref = useRef(null)

  useEffect(() => {
    const canvas = ref.current
    const ctx = canvas.getContext('2d')
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    let w = 0, h = 0, raf = 0
    const mouse = { x: 0, y: 0, tx: 0, ty: 0 }
    const stars = Array.from({ length: 150 }, () => ({
      x: Math.random(), y: Math.random(),
      z: Math.random() * 0.9 + 0.1,
      tw: Math.random() * Math.PI * 2,
    }))

    function resize() {
      const dpr = Math.min(window.devicePixelRatio || 1, 2)
      w = window.innerWidth; h = window.innerHeight
      canvas.width = w * dpr; canvas.height = h * dpr
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    }

    function frame(t) {
      ctx.clearRect(0, 0, w, h)
      mouse.x += (mouse.tx - mouse.x) * 0.05
      mouse.y += (mouse.ty - mouse.y) * 0.05
      for (const s of stars) {
        if (!reduce) {
          s.y -= 0.00004 * s.z
          s.x += 0.00002 * s.z
          if (s.y < 0) s.y = 1
          if (s.x > 1) s.x = 0
        }
        const px = s.x * w + mouse.x * 30 * s.z
        const py = s.y * h + mouse.y * 30 * s.z
        const a = 0.35 + 0.35 * Math.sin(t / 900 + s.tw)
        ctx.beginPath()
        ctx.fillStyle = `rgba(190, 210, 255, ${reduce ? 0.6 : a * s.z + 0.15})`
        ctx.arc(px, py, s.z * 1.4, 0, Math.PI * 2)
        ctx.fill()
      }
      if (!reduce && !document.hidden) raf = requestAnimationFrame(frame)
    }

    function onMove(e) {
      mouse.tx = e.clientX / w - 0.5
      mouse.ty = e.clientY / h - 0.5
    }
    function onVis() {
      if (!document.hidden && !reduce) { cancelAnimationFrame(raf); raf = requestAnimationFrame(frame) }
    }

    resize()
    raf = requestAnimationFrame(frame)
    window.addEventListener('resize', resize)
    window.addEventListener('mousemove', onMove)
    document.addEventListener('visibilitychange', onVis)
    return () => {
      cancelAnimationFrame(raf)
      window.removeEventListener('resize', resize)
      window.removeEventListener('mousemove', onMove)
      document.removeEventListener('visibilitychange', onVis)
    }
  }, [])

  return <canvas ref={ref} className="starfield" aria-hidden="true" />
}
