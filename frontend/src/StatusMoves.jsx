import { Component } from 'react'

// React remounts a card when it changes columns. Measure the old element
// immediately before the DOM update, then animate its replacement before paint.
export default class StatusMoves extends Component {
  getSnapshotBeforeUpdate(previous) {
    const {board,arrival}=this.props
    const old=previous.board
    if(!old || !board || old.projectId!==board.projectId || old.revision===board.revision ||
       matchMedia('(prefers-reduced-motion: reduce)').matches)return []

    const statuses=new Map(old.jobs.map(job=>[job.id,job.status]))
    const moves=[]
    for(const {id,status} of board.jobs){
      if(!statuses.has(id) || statuses.get(id)===status)continue
      const selector=`[data-job="${id}"]`
      if(arrival.current?.selector===selector)continue
      // A local drop already showed the movement. Only highlight the landing.
      const source=previous.changing ? null : document.querySelector(selector)?.getBoundingClientRect()
      moves.push({selector,source})
    }
    return moves
  }

  componentDidUpdate(previous,state,moves) {
    for(const {selector,source} of moves){
      const card=document.querySelector(selector)
      if(!card)continue
      const dest=card.getBoundingClientRect()
      const start=source
        ? `translate(${source.left-dest.left}px,${source.top-dest.top}px)`
        : 'scale(.96)'
      card.animate([
        {transform:start,zIndex:2},
        {transform:'scale(1.035)',boxShadow:'0 0 28px var(--c)',borderColor:'var(--c)',zIndex:2,offset:.72},
        {transform:'scale(1)',zIndex:2}
      ],{duration:source?900:550,easing:'cubic-bezier(.25,.58,.32,1)',id:'status-move'})
    }
  }

  render(){return this.props.children}
}
