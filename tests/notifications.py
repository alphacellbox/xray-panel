"""Visible Chromium with a synthetic board. No requests reach the real API."""
from pathlib import Path
from playwright.sync_api import sync_playwright, expect
import json

dist=Path(__file__).resolve().parents[1]/'frontend'/'dist'
notes=[dict(id='1',kind='blocker',text='Database connection failed')]
for i,(outcome,text) in enumerate(zip(['failed','partial','successful'],['Restart database','Temporary database','Correct configuration']),2):
    notes.append(dict(id=str(i),kind='workaround',blockerId='1',outcome=outcome,text=text))
job=dict(id=14,projectId=1,title='Sync database',status='blocked',notes=notes,plan='Check the connection.')
board=dict(revision=1,projectId=1,projects=[dict(id=1,name='Demo')],jobs=[job],ideas=[],pending=[])
alerts=[]
def intercept(route):
    url=route.request.url.split('?')[0]
    if url.endswith('/api/board'):
        return route.fulfill(json=board)
    if url.endswith('/api/alerts'):
        after=int(route.request.url.split('after=')[1])
        return route.fulfill(json=[event for event in alerts if event['id']>after])
    if url.startswith('http://localhost:5173/'):
        path=(dist/(url.split('5173/')[1] or 'index.html')).resolve()
        if path.is_relative_to(dist) and path.is_file():
            if path.suffix=='.js':
                return route.fulfill(body=path.read_text(encoding='utf8').replace('http://127.0.0.1:8090/api','http://localhost:5173/api'),content_type='application/javascript')
            return route.fulfill(path=path)
    route.abort()

with sync_playwright() as pw:
    w=pw.chromium.launch(headless=False,args=['--mute-audio','--window-position=10,10'])
    page=w.new_page(viewport={'width':1460,'height':870})
    page.set_default_timeout(8000)
    page.route('**/*',intercept)
    page.add_init_script("""window.samples=[]
    const start=AudioBufferSourceNode.prototype.start
    const connect=AudioBufferSourceNode.prototype.connect
    AudioBufferSourceNode.prototype.connect=function(dest){this.output=dest;return connect.apply(this,arguments)}
    AudioBufferSourceNode.prototype.start=function(){
      let samples=this.buffer.getChannelData(0)
      window.samples.push({duration:this.buffer.duration,gain:this.output.gain.value,peak:Math.max(...samples.map(Math.abs))})
      this.output.disconnect()
      return start.apply(this,arguments)
    }""")
    page.goto('http://localhost:5173/',wait_until='domcontentloaded')
    page.locator('article .job-card__expand').click()
    expect(page.locator('.attempt')).to_have_count(3)
    expect(page.locator('.attempt-text')).to_have_text(['W-02 — Restart database · Failed','W-03 — Temporary database · Partial','W-04 — Correct configuration · Successful'])
    expect(page.locator('.ocean-notice')).to_have_count(0)
    page.locator('article h3').click()
    page.locator('.job-zoom').get_by_role('button',name='Close').click()
    expect(page.locator('.ocean-notice')).to_have_count(0)
    assert page.evaluate('window.samples.length')==0
    job['plan']='Check the connection again.'
    board['revision']+=1
    expect(page.locator('.ocean-copy strong')).to_have_text('Job edited',timeout=7500)
    page.wait_for_function('window.samples.length===1')
    assert page.evaluate('window.samples[0].gain')==1
    board['pending']=[dict(id=99,operation='add_blocker',args=dict(currentTitle='Sync database',text='Test'),createdAt='2026-12-17T08:00:00Z')]
    board['revision']+=1
    expect(page.locator('.ocean-copy strong')).to_have_text('Approval needed',timeout=7500)
    page.wait_for_function('window.samples.length===2')
    samples=page.evaluate('window.samples')
    assert samples[0]['duration']==.48 and samples[1]['duration']==.46
    assert samples[1]['gain']==1 and all(0<s['peak']<=.0451 and s['duration']<=.5 for s in samples)
    assert page.locator('.ocean-notice').evaluate("e=>getComputedStyle(e).animationName")=='tide-enter'
    page.wait_for_timeout(750)
    out=dist.parents[1]/'.agent-state'
    if out.exists():
        page.locator('article').screenshot(path=out/'ocean-card.png')
        page.locator('.ocean-notice').screenshot(path=out/'ocean-note.png')
    page.get_by_label('Dismiss notification').click()
    page.get_by_role('button',name='Sound on').click()
    page.emulate_media(reduced_motion='reduce')
    page.set_viewport_size(dict(width=360,height=810))
    expect(page.locator('.ocean-copy strong')).to_have_text('Sound muted')
    assert page.locator('.ocean-notice').evaluate("e=>getComputedStyle(e).animationName")=='none'
    job['plan']='Verify the connection.'
    board['revision']+=1
    expect(page.locator('.ocean-copy strong')).to_have_text('Job edited',timeout=7500)
    assert page.evaluate('window.samples.length')==2
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    expect(page.locator('.ocean-notice')).to_have_count(0,timeout=7500)
    page.reload(wait_until='domcontentloaded')
    expect(page.locator('.ocean-copy strong')).to_have_text('Approval needed')
    expect(page.get_by_role('button',name='Sound off')).to_be_visible()
    page.locator('h1').click()
    assert page.evaluate('window.samples.length')==0
    page.get_by_role('button',name='Sound off').click()
    page.reload(wait_until='domcontentloaded')
    expect(page.locator('.ocean-copy strong')).to_have_text('Approval needed')
    assert page.evaluate('window.samples.length')==0
    page.locator('h1').click()
    page.wait_for_function('window.samples.length===1')
    assert page.evaluate('window.samples[0].duration')==.46
    page.locator('h1').click()
    page.wait_for_timeout(650)
    assert page.evaluate('window.samples.length')==1
    # Deliver two approvals in a single refresh after the sound preview.
    page.get_by_role('button',name='Sound on').click()
    page.get_by_role('button',name='Sound off').click()
    board['pending']+=[dict(board['pending'][0],id=i) for i in [100,101]]
    board['revision']+=1
    expect(page.locator('.ocean-copy strong')).to_have_text('Approval needed',timeout=7500)
    expect(page.locator('.ocean-copy span')).to_contain_text('#100')
    page.wait_for_function('window.samples.length===3')
    assert page.evaluate('window.samples[2].duration')==.46
    page.wait_for_timeout(3250)
    assert page.evaluate('window.samples.length')==3
    board.update(pending=[],revision=board['revision']+1)
    expect(page.locator('.ocean-copy strong')).to_have_text('Request closed',timeout=7500)
    page.wait_for_function('window.samples.length===4')
    assert abs(page.evaluate('window.samples[3].gain')-.4)<.001
    print('Approval chime, muted startup, deferred unlock and batching passed')
    print('Tree, animation, reduced motion, dismissal, timeout, mute and audio passed',samples)
    # An owner transfer should produce a single destination alert, not a second removal alert.
    board.update(alertCursor=0,pending=[],projects=[*board['projects'],dict(id=2,name='QA')])
    page.reload(wait_until='domcontentloaded')
    expect(page.locator('article h3')).to_have_text(job['title'])
    expect(page.locator('.ocean-notice')).to_have_count(0)
    alerts.append(dict(id=1,operation='move_job',projectId=2,projectName='QA',jobId=job['id'],
                       title=job['title'],createdAt='2026-12-17T08:01:00Z'))
    board.update(jobs=[],revision=board['revision']+1,alertCursor=1)
    expect(page.locator('article')).to_have_count(0)
    expect(page.locator('.ocean-copy small')).to_have_text('QA (#2)')
    expect(page.locator('.ocean-copy strong')).to_have_text('Job moved to this project')
    expect(page.locator('.ocean-copy span')).to_have_text('Job #14 · Sync database')
    page.get_by_role('button',name='Alerts · 1',exact=True).click()
    expect(page.locator('.alert-settings .entry')).to_have_count(1)
    expect(page.locator('.alert-settings .entry')).to_contain_text('Job moved to this project')
    expect(page.locator('.project-picker select')).to_have_value('1')
    print('Single transfer notice and activity entry name the receiving project; owner remains on source')
    w.close()
