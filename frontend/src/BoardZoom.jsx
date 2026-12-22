import { useCallback, useEffect, useRef, useState } from 'react'
import './BoardZoom.css'

const levels = [25, 30, 40, 50, 60, 75, 90, 100, 110, 125, 150, 175, 200]
const minimum = levels[0], maximum = levels.at(-1)

function distance(a, b) {
  return Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY)
}

// A card can move thousands of pixels vertically when columns wrap. Keep the
// same point of the touched card or dialog content between the fingers.
function anchor(a, b) {
  const y = (a.clientY + b.clientY) / 2
  const hit = document.elementFromPoint((a.clientX + b.clientX) / 2, y)
  const element = hit?.closest('button, input, textarea, select, summary, p, h2, h3, article, section, nav, header, .activity, .project-row')
  if (!element) return null
  const {top, height} = element.getBoundingClientRect()
  return {element, dialog:element.closest('dialog'), fraction:(y - top) / (height || 1), y}
}

function keepInView({element, dialog, fraction, y}, scale) {
  if (!element.isConnected) return
  const {top, height} = element.getBoundingClientRect()
  const delta = top + height * fraction - y
  // Dialog scroll offsets are in its own (zoomed) CSS pixels.
  if (dialog) dialog.scrollBy({top:delta / scale, behavior:'instant'})
  else window.scrollBy({top:delta, behavior:'instant'})
}

export default function BoardZoom() {
  const [percent, setPercent] = useState(100)
  const [pinching, setPinching] = useState(false)
  const level = useRef(100)
  const change = useCallback((value, point) => {
    const next = Math.min(maximum, Math.max(minimum, Math.round(value)))
    if (level.current === next) return
    level.current = next
    document.getElementById('root').style.setProperty('--panel-zoom', next / 100)
    if (point) keepInView(point, next / 100)
    setPercent(next)
  }, [])

  useEffect(() => {
    if (!navigator.maxTouchPoints || !CSS.supports('zoom', '1') || !CSS.supports('container-type', 'inline-size')) return
    let pinch, frame, suppress = false

    function start(event) {
      if (event.touches.length === 1) {
        suppress = false
        return
      }
      // Leave an already magnified browser viewport to its native controls.
      if (event.touches.length !== 2 || !event.cancelable || window.visualViewport?.scale > 1.01) return
      const [a, b] = event.touches
      event.preventDefault()
      suppress = true
      pinch = {start:Math.max(1, distance(a, b)), level:level.current, point:anchor(a, b)}
      setPinching(true)
    }
    function apply() {
      frame = null
      if (pinch?.next != null) change(pinch.next, pinch.point)
    }
    function move(event) {
      if (!pinch || event.touches.length !== 2) return
      if (event.cancelable) event.preventDefault()
      const value = pinch.level * distance(...event.touches) / pinch.start
      pinch.next = Math.abs(value - 100) <= 4 ? 100 : value
      if (!frame) frame = requestAnimationFrame(apply)
    }
    function end(event) {
      if (!pinch || event.touches.length >= 2) return
      cancelAnimationFrame(frame)
      apply()
      pinch = null
      setPinching(false)
    }
    // A browser can send a compatibility click after both fingers lift. A
    // fresh touch or mouse press starts a new action. Keyboard clicks still work.
    function pointer(event) {
      if (event.pointerType !== 'touch') suppress = false
    }
    function guard(event) {
      if (!suppress || (event.type === 'click' && !event.detail)) return
      event.preventDefault()
      event.stopImmediatePropagation()
    }
    const controller = new AbortController()
    const options = {capture:true, signal:controller.signal}
    document.addEventListener('touchstart', start, {...options, passive:false})
    document.addEventListener('touchmove', move, {...options, passive:false})
    document.addEventListener('touchend', end, options)
    document.addEventListener('touchcancel', end, options)
    document.addEventListener('pointerdown', pointer, options)
    for (const type of ['click', 'contextmenu', 'dragstart', 'drop']) document.addEventListener(type, guard, options)
    return () => {
      controller.abort()
      cancelAnimationFrame(frame)
    }
  }, [change])

  return <div className="board-zoom" role="group" aria-label="Board zoom">
    <button type="button" aria-label="Zoom board out" disabled={percent === minimum}
      onClick={() => change(levels.findLast(n => n < percent))}>−</button>
    <button type="button" title="Reset board zoom to 100%" aria-label={`Board zoom ${percent}%, reset to 100%`}
      onClick={() => change(100)}>{percent}%</button>
    <button type="button" aria-label="Zoom board in" disabled={percent === maximum}
      onClick={() => change(levels.find(n => n > percent))}>+</button>
    <span className="zoom-feedback" aria-hidden="true" data-visible={pinching}>{percent}%</span>
  </div>
}
