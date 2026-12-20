// Use the whole project's active board, before any card filters are applied.
export function doneProgress(jobs) {
  let measured=0, unmeasured=0, open=0, sum=0
  for(const {status,archived,progress} of jobs) {
    if(status!=='done' || archived) continue
    open+=progress?.open ?? 0
    // The server has already applied the gap penalties to each card's estimate.
    if(Number.isFinite(progress?.estimate)) {
      measured++
      sum+=progress.estimate
    } else {
      unmeasured++
    }
  }
  return {measured,unmeasured,open,sum,average:measured ? sum/measured : null}
}
