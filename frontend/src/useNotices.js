import { useCallback, useEffect, useRef, useState } from 'react'
import { changes, quietGate, softTone, approvalChime, projectAlert, desktopAlert } from './notices'
import { request } from './panel'

let context, current
const buffers=new Map()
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
function play(level=1, approval=false) {
  if(!context || context.state==='closed') return
  try {
    let buffer=buffers.get(approval)
    if(!buffer) {
      const samples=(approval ? approvalChime : softTone)(context.sampleRate)
      buffer=context.createBuffer(1,samples.length,context.sampleRate)
      buffer.copyToChannel(samples,0)
      buffers.set(approval,buffer)
    }
    stopSound()
    current=context.createBufferSource()
    current.buffer=buffer
    const volume=context.createGain()
    volume.gain.value=level
    current.connect(volume).connect(context.destination)
    current.start()
    return true
  } catch { /* Sound is optional. */ }
}

const priority=['quiet','info','idea','good','waiting','danger']
export function useNotices(board,offline,error) {
  const [notice,setNotice]=useState(null)
  const [sound,setSound]=useState(()=>localStorage.getItem('xray-sound')!=='0')
  const [volume,setVolume]=useState(()=>Number(localStorage.getItem('xray-volume')??100))
  const [mode,setMode]=useState(()=>localStorage.getItem('xray-tones')||'both')
  const [desktop,setDesktop]=useState(()=>localStorage.getItem('xray-desktop')==='1' && window.Notification?.permission==='granted')
  const [recent,setRecent]=useState([])
  const [feedError,setFeedError]=useState(false)
  const cursor=useRef(null)
  const [canPlay]=useState(()=>quietGate())
  const prior=useRef({})
  const queued=useRef([])
  const soundTimer=useRef()
  const lastSound=useRef(-Infinity)
  const hidden=useRef(false)
  const timer=useRef()
  const enabled=useRef(sound)
  const dismiss=useCallback(()=>{
    clearTimeout(timer.current)
    setNotice(null)
  },[])
  // One chime per batch. Hold it across autoplay restrictions or a recent tone.
  const flush=useCallback(function flushApproval(){
    clearTimeout(soundTimer.current)
    if(!enabled.current || !queued.current.length || context?.state!=='running') return
    const now=performance.now()
    const remaining=500-(now-lastSound.current)
    if(remaining>0){
      soundTimer.current=setTimeout(flushApproval,Math.ceil(remaining))
      return
    }
    if(play(volume/100,true)){
      queued.current=[]
      lastSound.current=now
      canPlay(now)
    }
  },[canPlay,volume])
  useEffect(()=>{
    if(!sound) return
    function activate(e){
      if(e.target.closest?.('[data-sound-toggle]'))return
      unlock()
      if(context)context.onstatechange=flush
      flush()
    }
    window.addEventListener('pointerdown',activate)
    window.addEventListener('keydown',activate)
    return ()=>{
      window.removeEventListener('pointerdown',activate)
      window.removeEventListener('keydown',activate)
      if(context)context.onstatechange=null
    }
  },[sound,flush])
  useEffect(()=>()=>{clearTimeout(timer.current);clearTimeout(soundTimer.current);stopSound()},[])
  const announce=useCallback((events,visualOnly=false)=>{
    if(!events.length) return
    const now=performance.now()
    const approvals=events.filter(e=>e.approvalId)
    const top=approvals[0] || events.reduce((a,b)=>priority.indexOf(a.tone)>priority.indexOf(b.tone)?a:b)
    if(top.approvalId && document.hidden)hidden.current=true
    if(enabled.current && !visualOnly){
      if(approvals.length && mode!=='updates'){
        queued.current=approvals.map(e=>e.approvalId)
        flush()
      } else if(mode!=='approvals' && events.length>approvals.length && !queued.current.length && canPlay(now) && play((top.tone==='quiet' ? .4 : 1)*volume/100)){
        lastSound.current=now
      }
    }
    const duration=top.approvalId?8500:top.tone==='quiet'?2600:5400
    clearTimeout(timer.current)
    setNotice(old=>{
      const batch=old && !top.approvalId && !old.approvalId && !old.leaving && now-old.time<1500 && top.title!=='Project opened'
      const keep=batch && priority.indexOf(old.tone)>priority.indexOf(top.tone)
      return {...(keep?old:top),time:now,key:batch?old.key:now,duration,leaving:false,
        count:events.length+(batch?old.count:0)}
    })
    timer.current=setTimeout(()=>{
      setNotice(old=>old && {...old,leaving:true})
      timer.current=setTimeout(dismiss,260)
    },duration)
  },[canPlay,dismiss,flush,mode,volume])
  useEffect(()=>{
    const previous=prior.current
    // A tab changing views briefly has no board. Keep the shared inbox baseline
    // so existing requests aren't announced again when its next view loads.
    prior.current={board:board ?? previous.board,offline,error}
    if(board){
      queued.current=queued.current.filter(id=>board.pending.some(p=>p.id===id))
      if(!board.pending.length)hidden.current=false
    }
    const events=board?.alertCursor==null || !previous.board ? changes(previous.board,board) : []
    if(offline && !previous.offline) events.push({title:'Panel offline',detail:'Retrying the connection…',tone:'danger'})
    if(!offline && previous.offline) events.push({title:'Back online',detail:'Panel connected',tone:'good'})
    if(error && error!==previous.error) events.push({title:'Change needs attention',detail:error,tone:'danger'})
    if(!events.length) return
    announce(events)
  },[board,offline,error,announce])
  const head=board?.alertCursor
  useEffect(()=>{
    if(head==null)return
    // Start at the first consistent board snapshot. Subsequent reads use the last delivered ID.
    cursor.current??=head
    let cancelled=false,retry
    async function drain(){
      try {
        while(!cancelled && cursor.current<head){
          const rows=await request('/alerts?after='+cursor.current)
          if(cancelled)return
          if(!rows?.length || rows.at(-1).id<=cursor.current)throw Error('Invalid alert page')
          const events=rows.map(projectAlert)
          cursor.current=rows.at(-1).id
          setRecent(old=>[...events.slice().reverse(),...old].slice(0,100))
          if(desktop)events.forEach(event=>desktopAlert(event))
          announce(events)
        }
        if(!cancelled)setFeedError(false)
      } catch {
        if(!cancelled){setFeedError(true);retry=setTimeout(drain,3000)}
      }
    }
    drain()
    return ()=>{cancelled=true;clearTimeout(retry)}
  },[head,announce,desktop])
  useEffect(()=>{
    function showWaiting(){
      if(document.hidden || !hidden.current)return
      hidden.current=false
      announce(changes(null,prior.current.board),true)
    }
    document.addEventListener('visibilitychange',showWaiting)
    return ()=>document.removeEventListener('visibilitychange',showWaiting)
  },[announce])
  function toggleSound(){
    const next=!sound
    enabled.current=next
    setSound(next)
    localStorage.setItem('xray-sound',next?'1':'0')
    queued.current=[]
    clearTimeout(soundTimer.current)
    if(next){
      unlock()
      lastSound.current=performance.now()
      canPlay(lastSound.current)
      play(volume/100,mode==='approvals'||(mode==='both' && !!board?.pending.length))
    }else stopSound()
    announce([{title:next?'Sound on':'Sound muted',detail:'Visual notifications stay on',tone:'quiet'}],true)
  }
  function configureVolume(value){setVolume(value);localStorage.setItem('xray-volume',String(value))}
  function configureMode(value){queued.current=[];setMode(value);localStorage.setItem('xray-tones',value)}
  async function toggleDesktop(){
    let next=false
    if(!desktop && window.Notification){
      try {next=await Notification.requestPermission()==='granted'} catch { /* Show instructions below. */ }
      if(!next)announce([{title:'Desktop alerts disabled',detail:'Allow notifications in browser site settings.',tone:'waiting'}],true)
    }
    localStorage.setItem('xray-desktop',next?'1':'0');setDesktop(next)
  }
  return {notice,dismiss,sound,toggleSound,announce,alerts:{recent,feedError,volume,configureVolume,mode,configureMode,desktop,toggleDesktop}}
}
