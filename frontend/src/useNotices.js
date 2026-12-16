import { useCallback, useEffect, useRef, useState } from 'react'
import { changes, quietGate, surf } from './notices'

let context, buffer, current
function unlock() {
  try {
    context ||= new AudioContext()
    if(context.state==='suspended') context.resume().catch(()=>{})
  } catch { /* Keep visual notices available when browser audio is disabled. */ }
}
function stopSound() {
  if(!current) return
  current.stop()
  current=null
}
function play(level=1) {
  if(!context || context.state==='closed') return
  try {
    if(!buffer) {
      const samples=surf(context.sampleRate)
      buffer=context.createBuffer(1,samples.length,context.sampleRate)
      buffer.copyToChannel(samples,0)
    }
    stopSound()
    current=context.createBufferSource()
    current.buffer=buffer
    const volume=context.createGain()
    volume.gain.value=level
    current.connect(volume).connect(context.destination)
    current.start()
  } catch { /* Sound is optional. */ }
}

const priority=['quiet','info','idea','good','waiting','danger']
export function useNotices(board,offline,error) {
  const [notice,setNotice]=useState(null)
  const [sound,setSound]=useState(()=>localStorage.getItem('xray-sound')!=='0')
  const [canPlay]=useState(()=>quietGate())
  const prior=useRef({})
  const timer=useRef()
  const enabled=useRef(sound)
  const dismiss=useCallback(()=>{
    clearTimeout(timer.current)
    setNotice(null)
  },[])
  useEffect(()=>{
    if(!sound) return
    window.addEventListener('pointerdown',unlock,{once:true})
    window.addEventListener('keydown',unlock,{once:true})
    return ()=>{
      window.removeEventListener('pointerdown',unlock)
      window.removeEventListener('keydown',unlock)
    }
  },[sound])
  useEffect(()=>()=>{clearTimeout(timer.current);stopSound()},[])
  const announce=useCallback(events=>{
    if(!events.length) return
    const now=performance.now()
    const top=events.reduce((a,b)=>priority.indexOf(a.tone)>priority.indexOf(b.tone)?a:b)
    if(enabled.current && canPlay(now)) play(top.tone==='quiet' ? .4 : 1)
    const duration=top.tone==='quiet'?2600:5400
    clearTimeout(timer.current)
    setNotice(old=>{
      const batch=old && !old.leaving && now-old.time<1500 && top.title!=='Project opened'
      const keep=batch && priority.indexOf(old.tone)>priority.indexOf(top.tone)
      return {...(keep?old:top),time:now,key:batch?old.key:now,duration,leaving:false,
        count:events.length+(batch?old.count:0)}
    })
    timer.current=setTimeout(()=>{
      setNotice(old=>old && {...old,leaving:true})
      timer.current=setTimeout(dismiss,260)
    },duration)
  },[canPlay,dismiss])
  useEffect(()=>{
    const previous=prior.current
    prior.current={board,offline,error}
    const events=changes(previous.board,board)
    if(offline && !previous.offline) events.push({title:'Panel offline',detail:'Retrying the connection…',tone:'danger'})
    if(!offline && previous.offline) events.push({title:'Back online',detail:'Panel connected',tone:'good'})
    if(error && error!==previous.error) events.push({title:'Change needs attention',detail:error,tone:'danger'})
    if(!events.length) return
    announce(events)
  },[board,offline,error,announce])
  function toggleSound(){
    const next=!sound
    enabled.current=next
    setSound(next)
    localStorage.setItem('xray-sound',next?'1':'0')
    if(next){unlock();canPlay(performance.now());play()}
    else stopSound()
    announce([{title:next?'Ocean sound on':'Sound muted',detail:next?'One soft wave after 500 ms of calm':'Visual notifications stay on',tone:'quiet'}])
  }
  return {notice,dismiss,sound,toggleSound,announce}
}
