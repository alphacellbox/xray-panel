"""Run only from PanelTest with its synthetic PostgreSQL schema and random HTTP port."""
from pathlib import Path
import sys, json, urllib.request
from playwright.sync_api import sync_playwright, expect

port = int(sys.argv[1])
assert port not in [5173,8090] and port>1024
base = f'http://127.0.0.1:{port}'
dist = Path(__file__).resolve().parents[1]/'frontend'/'dist'
def mcp(name,args):
    body=dict(jsonrpc="2.0",id=1,method="tools/call",params=dict(name=name,arguments=args))
    req=urllib.request.Request(base+'/mcp',json.dumps(body).encode(),{'Content-Type':'application/json'})
    with urllib.request.urlopen(req,timeout=6) as response:
        result=json.load(response)['result']
    assert not result['isError']
    return json.loads(result['content'][0]['text'])

with sync_playwright() as p:
    browser=p.chromium.launch(headless=False,args=['--mute-audio','--window-position=20,20'])
    page=browser.new_page(viewport={'width':1250,'height':860},reduced_motion='reduce')
    page.set_default_timeout(15000)
    errors=[]
    page.on('pageerror',lambda error: (print('page error',str(error)[:160]),errors.append(str(error))))
    page.on('console',lambda m:print(m.type,m.text[:170]) if m.type=='error' else None)
    page.on('response',lambda r:print('response',r.url[:100],r.status))
    page.on('requestfailed',lambda r:errors.append((r.url[:100],r.failure)))
    def intercept(route):
        url=route.request.url
        # Serve the browser and API on one intercepted origin. Forward only
        # synthetic requests to the random-port Spring test server.
        if url.startswith('http://localhost:5173/api/'):
            headers={**route.request.headers,'origin':'http://localhost:5173'}
            response=route.fetch(url=base+url.split('5173')[1],headers=headers,timeout=5000)
            return route.fulfill(response=response)
        if url.startswith('http://localhost:5173/'):
            path=(dist/(url.split('5173/')[1] or 'index.html')).resolve()
            if path.is_relative_to(dist) and path.is_file():
                if path.suffix=='.js':
                    bundle=path.read_text(encoding='utf-8').replace('http://127.0.0.1:8090/api','http://localhost:5173/api')
                    return route.fulfill(body=bundle,content_type='application/javascript')
                return route.fulfill(path=path)
        route.abort()
    page.route('**/*',intercept)
    page.on('dialog',lambda d:d.accept())
    pending=mcp('create_job',dict(title='Synthetic job',plan='Review the fixture. '+('text '*50)))
    assert pending['status']=='pending' and mcp('list_jobs',{})==[]
    print('Synthetic browser launching')
    page.emulate_media(reduced_motion='no-preference')
    page.add_init_script("""window.arrivals=[];window.moves=[];
      const animate=Element.prototype.animate;
      Element.prototype.animate=function(frames,options){
        const animation=animate.call(this,frames,options);
        if(animation.id==='approval-arrival')window.arrivals.push({...this.dataset});
        if(animation.id==='status-move')window.moves.push({job:this.dataset.job,start:frames[0].transform});
        return animation;
      }""")
    page.goto('http://localhost:5173/',wait_until='domcontentloaded')

    expect(page.locator('button.finished')).to_be_visible()
    expect(page.locator('button.unfinished')).to_have_count(0)

    def approve():
        page.locator('.pending summary').first.click()
        page.get_by_role('button',name='Approve',exact=True).click()
        expect(page.locator('.pending')).to_have_count(0)
    approve()
    job=mcp('get_request',dict(id=pending['requestId']))['jobId']
    expect(page.locator('article')).to_have_count(1)
    assert page.evaluate('window.arrivals')==[{'job':str(job)}]
    page.emulate_media(reduced_motion='reduce')
    page.locator('article h3').click()
    expect(page.get_by_text('✓ Synced',exact=True)).to_be_visible()
    assert mcp('get_selected_jobs',{})['jobs'][0]['id']==job
    print('browser approval and MCP selection passed')
    mcp('add_job_note',dict(id=job,kind='discovery',text='Synthetic insight'))
    approve()
    page.locator('button.discovery').click()
    page.locator('.job-card__expand').click()
    expect(page.get_by_text('Synthetic insight')).to_be_visible()
    expect(page.locator('.job-card__detail-text')).to_be_visible()
    for width in (1250,360):
        page.set_viewport_size(dict(width=width,height=820))
        assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    print('notes, plan and layout passed')
    page.locator('button.blocker').click()
    expect(page.locator('article')).to_have_count(0)
    page.get_by_role('button',name='All jobs',exact=False).click()
    mcp('delete_job',dict(id=job))
    approve()
    assert mcp('list_jobs',{})==[]
    page.get_by_text('History & undo',exact=False).click()
    page.locator('.history summary').first.click()
    page.get_by_role('button',name='Undo change').first.click()
    expect(page.locator('article')).to_have_count(1)
    assert mcp('get_selected_jobs',{})['count']==1
    assert not errors,errors
    print('delete and undo passed')
    refused=mcp('edit_job',dict(id=job,title='Declined'))
    page.locator('.pending summary').first.click()
    page.get_by_role('button',name='Decline',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    assert mcp('get_request',dict(id=refused['requestId']))['state']=='rejected'
    assert mcp('list_jobs',{})[0]['title']=='Synthetic job'
    assert not errors,errors
    print('decline passed')
    assert len(page.evaluate('window.arrivals'))==1
    page.emulate_media(reduced_motion='no-preference')
    mcp('add_idea',dict(text='Global search'))
    approve()
    expect(page.locator('button.idea b')).to_have_text('1')
    expect(page.locator('.idea-card h3')).to_have_text('Global search')
    assert page.evaluate('window.arrivals.at(-1).idea')==page.locator('.idea-card').get_attribute('data-idea')
    page.emulate_media(reduced_motion='reduce')
    ideas=page.locator('.idea-view')
    def idea_button(name):
        ideas.get_by_role('button',name=name,exact=True).click()
    idea_button('Archive')
    idea_button('Archived (1)')
    idea_button('Restore')
    idea_button('Active (1)')
    idea_button('Delete')
    idea_button('Deleted (1)')
    idea_button('Undo delete')
    idea_button('Active (1)')
    expect(ideas.locator('h3')).to_have_text('Global search')
    ideas.get_by_label('New idea').fill('Temporary idea')
    idea_button('Add idea')
    ideas.locator('article',has_text='Temporary idea').get_by_text('Delete',exact=True).click()
    idea_button('Deleted (1)')
    idea_button('Delete permanently')
    expect(ideas.get_by_text('Deleted (0)',exact=True)).to_be_visible()
    idea_button('Active (1)')
    assert [i['text'] for i in mcp('list_ideas',{})]==['Global search']
    page.get_by_role('button',name='AI Governance').click()
    gov=page.locator('dialog.gov')
    gov.get_by_label('Require job links',exact=False).check()
    gov.get_by_role('button',name='Save rules').click()
    expect(gov).not_to_be_visible()
    assert mcp('get_governance',{})['strict']
    page.get_by_role('button',name='AI Governance').click()
    gov.get_by_role('button',name='This project').click()
    gov.get_by_label('Additional instructions',exact=False).fill('Synthetic instructions')
    gov.get_by_role('button',name='Save rules').click()
    expect(gov).not_to_be_visible()
    assert mcp('get_governance',{})['instructions']=='Synthetic instructions'
    def permissions(mode):
        page.locator('button.access').click()
        page.get_by_role('button',name=mode,exact=True).click()
        if mode=='Custom':
            page.get_by_label('Add ideas',exact=True).check()
            pending=mcp('edit_job',dict(id=job,title='Background change'))
        page.get_by_role('button',name='Save permissions').click()
        expect(page.locator('button.access')).to_contain_text(mode)
    permissions('Custom')
    page.locator('.pending summary').first.click()
    page.get_by_role('button',name='Decline',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    assert mcp('add_idea',dict(text='Approved directly'))['status']=='approved'
    expect(page.locator('button.idea b')).to_have_text('2')
    permissions('Full')
    page.set_viewport_size(dict(width=1450,height=900))
    page.get_by_role('button',name='All jobs',exact=False).click()
    page.emulate_media(reduced_motion='no-preference')
    expect(page.locator('.planned article')).to_be_visible()
    left=page.locator('.planned article').bounding_box()['x']
    assert mcp('update_job_status',dict(id=job,status='done',verify='Synthetic check passed',discoveries='None'))['status']=='approved'
    expect(page.locator('.done article')).to_be_visible()
    moves=page.evaluate('window.moves')
    assert len(moves)==1 and moves[0]['job']==str(job),moves
    dx=float(moves[0]['start'].split('(')[1].split('px')[0])
    assert dx < -300 and abs(left-page.locator('.done').bounding_box()['x']-dx)<30,moves
    page.emulate_media(reduced_motion='reduce')
    assert mcp('update_job_status',dict(id=job,status='planned'))['status']=='approved'
    expect(page.locator('.planned article')).to_be_visible()
    assert page.evaluate('window.moves')==moves
    page.locator('button.idea').click()
    page.set_viewport_size(dict(width=360,height=820))
    permissions('Ask each time')
    expect(page.locator('.columns')).to_have_count(0)
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.get_by_role('button',name='All jobs',exact=False).click()
    page.get_by_role('button',name='+ New project',exact=True).click()
    page.get_by_label('Project name').fill('Second')
    page.get_by_role('button',name='Create and open').click()
    expect(page.locator('article')).to_have_count(0)
    expect(page.locator('button.idea b')).to_have_text('0')
    expect(page.locator('.selected-count')).to_have_text('0 selected')
    picker=page.locator('.project-picker select')
    picker.select_option(value='1')
    expect(page.locator('.selected-count')).to_have_text('1 selected')
    page.locator('.job-card__expand').click()
    expect(page.get_by_label('Move to project')).to_have_count(0)
    expect(page.locator('article')).to_have_count(1)
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.set_viewport_size(dict(width=1450,height=900))
    expect(page.locator('.col-head h2')).to_have_text(['planned','On pause','inprogress','blocked','done'])
    def column_height():
        heights=page.locator('.columns > .col').evaluate_all('(cols)=>cols.map(c=>c.offsetHeight)')
        assert len(heights)==5 and max(heights)-min(heights)<=1,heights
        return max(heights)
    expanded_height=column_height()
    page.locator('.planned .job-card__expand').click()
    assert column_height()<expanded_height
    page.locator('.planned .job-card__expand').click()
    # Simulate a long preceding report without creating another database job.
    page.locator('.planned article').evaluate("""card=>{
        const report=document.createElement('div')
        report.id='long-report'
        report.innerText='Synthetic test result\\n'.repeat(65)
        card.before(report)
    }""")
    for width in (1050,750,360,1450):
        page.set_viewport_size(dict(width=width,height=900))
        assert column_height()>900
    card=page.locator('.planned article h3')
    target=page.locator('.col.paused')
    card.evaluate("el=>el.scrollIntoView({block:'center'})")
    source=card.bounding_box()
    dest=target.bounding_box()
    assert source['y']>target.locator('.empty').bounding_box()['y']+150
    page.mouse.move(source['x']+12,source['y']+10)
    page.mouse.down()
    page.mouse.move(dest['x']+50,source['y']+10,steps=12)
    page.mouse.move(dest['x']+51,source['y']+10)
    page.mouse.up()
    expect(page.locator('.paused article')).to_have_count(1)
    page.locator('#long-report').evaluate('el=>el.remove()')
    assert column_height()<900
    print('equal heights, wrapped layouts and low cross-column drop passed')
    assert mcp('list_jobs',dict(status='paused'))[0]['id']==job
    page.reload(wait_until='domcontentloaded')
    expect(page.locator('.paused .job-card__badge').first).to_have_text('On pause')
    expect(page.locator('.selected-count')).to_have_text('1 selected')
    page.locator('.paused .job-card__expand').click()
    details=page.locator('.paused .job-card__details')
    expect(details.locator('.job-card__detail-text')).to_be_visible()
    expect(details.locator('select')).to_have_count(0)
    expect(details).not_to_contain_text('Blocked requires an open blocker.')
    import subprocess, tempfile, hashlib
    def codex_check(directory):
        return json.loads(subprocess.check_output(['node',str(Path(__file__).with_name('codex-fixture.mjs')),str(port),directory],timeout=9))
    with tempfile.TemporaryDirectory() as cursor:
        assert codex_check(cursor)['hookSpecificOutput']['permissionDecision']=='deny'
        code='codex-'+hashlib.sha256(b'fixture-browser').hexdigest()[:16]
        mcp('update_job_status',dict(projectId=1,id=job,status='inprogress',session=code))
        expect(page.locator('.pending summary')).to_contain_text('link session')
        expect(page.locator('.pending code')).to_have_text(code)
        approve()
        expect(page.locator('.inprogress article')).to_have_count(1)
        result=codex_check(cursor)
        assert 'approved' in result['systemMessage'] and 'inprogress' in result['systemMessage'],result
        assert 'permissionDecision' not in result['hookSpecificOutput']
        assert codex_check(cursor)=={}
        page.locator('.inprogress article h3').drag_to(page.locator('.paused .empty'))
        expect(page.locator('.paused article')).to_have_count(1)
        assert codex_check(cursor)['hookSpecificOutput']['permissionDecision']=='deny'
        page.locator('.paused article h3').drag_to(page.locator('.inprogress .empty'))
        expect(page.locator('.inprogress article')).to_have_count(1)
        resumed=codex_check(cursor)
        assert 'inprogress' in resumed['systemMessage'] and 'permissionDecision' not in resumed['hookSpecificOutput']
        print('Approval linked the session and pause/resume retained its grant')
        page.get_by_role('button',name='AI Governance').click()
        gov.get_by_role('button',name='Sessions').click()
        gov.get_by_role('button',name='Revoke').click()
        expect(gov).not_to_be_visible()
        assert codex_check(cursor)['hookSpecificOutput']['permissionDecision']=='deny'
        print('Codex hook through synthetic MCP: denial, link, event, no replay and revoke passed')
    expect(page.locator('.inprogress article')).to_have_count(1)
    expect(page.locator('.inprogress h2')).to_have_text('inprogress')
    page.set_viewport_size(dict(width=1350,height=870))
    page.locator('.inprogress article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(0)
    mcp('add_blocker',dict(id=job,text='Synthetic blocker'))
    approve()
    page.locator('.inprogress article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(1)
    assert mcp('get_selected_jobs',{})['count']==1
    ref=mcp('list_jobs',{})[0]['notes'][-1]['id']
    mcp('add_workaround',dict(id=job,text='Synthetic attempt',blockerId=ref,outcome='partial'))
    approve()
    page.locator('.blocked article h3').drag_to(page.locator('.done .empty'))
    expect(page.locator('.done article')).to_contain_text('1 open')
    page.locator('.done article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(1)
    queued=mcp('update_job_status',dict(id=job,status='done',verify='Synthetic check',discoveries='None'))
    addition=mcp('add_blocker',dict(id=job,text='Second blocker'))
    entry=page.locator('.pending').filter(has_text='#'+str(addition['requestId'])+' ·')
    entry.locator('summary').click()
    entry.get_by_role('button',name='Approve',exact=True).click()
    expect(page.locator('.blocked article')).to_contain_text('2 open')
    pending_done=page.locator('.pending').filter(has_text='#'+str(queued['requestId'])+' ·')
    pending_done.locator('summary').click()
    expect(pending_done.get_by_role('button',name='Approve',exact=True)).to_be_disabled()
    expect(pending_done).to_contain_text('Done unavailable')
    pending_done.get_by_role('button',name='Decline',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    page.locator('.blocked article h3').drag_to(page.locator('.done .empty'))
    expect(page.locator('.blocked article')).to_have_count(1)
    assert mcp('list_jobs',{})[0]['status']=='blocked'
    print('Partial allowed with open history. Second blocker prevented Done by drag and pending approval.')
    page.locator('button.workaround').click()
    expect(page.locator('.blocked article')).to_have_count(1)
    expect(page.locator('.problem')).to_have_count(0)
    expect(page.locator('.blocked article')).to_contain_text('2 open')
    page.locator('.job-card__expand').click()
    expect(page.locator('.job-card__details .problem')).to_have_count(2)
    expect(page.locator('.problem').last.locator('.attempt')).to_have_count(0)
    expect(page.locator('.problem .attempt select')).to_have_value('partial')
    page.locator('.problem .attempt select').select_option('successful')
    expect(page.locator('.attempt select')).to_have_value('successful')
    expect(page.locator('.problem .open')).to_have_count(2)
    page.get_by_role('button',name='Mark resolved').first.click()
    page.get_by_label('Resolution',exact=True).fill('Verified fix')
    page.get_by_role('button',name='Resolve',exact=True).click()
    expect(page.locator('.blocked .problem').first.locator('.resolution')).to_contain_text('Verified fix')
    expect(page.locator('.blocked .problem').last.locator('.open')).to_have_count(1)
    page.get_by_role('button',name='Mark resolved').click()
    page.get_by_label('Resolution',exact=True).fill('Fixed directly')
    page.get_by_role('button',name='Resolve',exact=True).click()
    expect(page.locator('.inprogress .job-card__expand')).to_have_attribute('aria-expanded','false')
    expect(page.locator('.inprogress .resolution')).to_have_count(0)
    page.locator('.inprogress .job-card__expand').click()
    expect(page.locator('.inprogress .resolution')).to_have_count(2)
    expect(page.locator('.inprogress .problem').last.locator('.resolution')).to_contain_text('Fixed directly')
    expect(page.locator('.problem').first.locator('.outcome-trail')).to_contain_text('partial')
    expect(page.locator('.problem').last.locator('.attempt')).to_have_count(0)
    page.get_by_role('button',name='All jobs',exact=False).click()
    for kind in ['blocker','resolved','workaround']:
        page.locator('button.'+kind).click()
        expect(page.locator('.inprogress article')).to_have_count(1)
        expect(page.locator('.problem .attempt')).to_contain_text('Synthetic attempt')
    expect(page.locator('.filter[aria-pressed=true]')).to_have_count(3)
    expect(page.locator('button.missing,button.unfinished')).to_have_count(0)
    page.locator('button.finished').click()
    expect(page.locator('article')).to_have_count(0)
    page.locator('button.finished').click()
    expect(page.locator('article')).to_have_count(1)
    page.get_by_role('button',name='Clear filters').click()
    expect(page.locator('.filter[aria-pressed=true]')).to_have_count(1)
    page.set_viewport_size(dict(width=360,height=820))
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.get_by_role('button',name='All jobs',exact=False).click()
    print('drag, linked attempts, outcome and explicit resolution passed')
    expect(page.locator('button.discovery + button.finished b')).to_have_text('0')
    page.locator('button.finished').click()
    expect(page.locator('article')).to_have_count(0)
    mcp('update_job_status',dict(id=job,status='done',verify='Synthetic check passed',discoveries='None'))
    approve()
    expect(page.locator('button.finished b')).to_have_text('1')
    expect(page.locator('.done article')).to_have_count(1)
    page.locator('.done .job-card__expand').click()
    page.get_by_role('button',name='Archive',exact=True).click()
    expect(page.locator('button.archived b')).to_have_text('1')
    assert mcp('list_jobs',{})==[]
    page.locator('button.archived').click()
    expect(page.locator('.archived-card h3')).to_be_visible()
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.get_by_role('button',name='Restore to',exact=False).click()
    expect(page.locator('.done article')).to_have_count(1)
    page.locator('.done .job-card__expand').click()
    page.get_by_role('button',name='Delete permanently').click()
    expect(page.locator('.done article')).to_have_count(0)
    assert mcp('list_jobs',{})==[]
    page.locator('button.idea').click()
    picker.select_option(label='Second')
    expect(page.locator('button.idea b')).to_have_text('0')
    page.locator('button.idea').click()
    page.get_by_label('New idea').fill('Another idea')
    page.get_by_role('button',name='Add idea',exact=True).click()
    expect(page.locator('.idea-card h3')).to_have_text('Another idea')
    assert mcp('list_jobs',{})==[]
    page.locator('button.backlog').click()
    page.get_by_label('Backlog title').fill('Later')
    page.get_by_label('Backlog plan').fill('Keep this plan')
    page.get_by_role('button',name='Add to Backlog').click()
    card=page.locator('.backlog-view article')
    expect(card).to_have_count(1)
    expect(card.locator('.job-card__status,.job-card__badge')).to_have_count(0)
    parked=card.get_attribute('data-job')
    expect(card.locator('h3')).to_have_text('Later')
    page.get_by_role('button',name='Move to Planned').click()
    expect(page.locator('.planned article')).to_have_attribute('data-job',parked)
    page.get_by_role('button',name='Move to Backlog').click()
    expect(card).to_have_attribute('data-job',parked)
    expect(card.locator('.job-card__heading p')).to_have_text('Keep this plan')
    expect(page.locator('button.backlog b')).to_have_text('1')
    expect(page.locator('button.idea b')).to_have_text('1')
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    print('Backlog creation and planned round trip retained job ID and plan')
    assert not errors,errors
    print('projects, selections, move removal, standalone Ideas and Finished passed')
    browser.close()
