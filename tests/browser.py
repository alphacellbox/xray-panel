"""Run only from PanelTest with its synthetic PostgreSQL schema and random HTTP port."""
from pathlib import Path
import sys, json, urllib.request
from urllib.parse import urlsplit, parse_qs
from playwright.sync_api import sync_playwright, expect

port = int(sys.argv[1])
assert port not in [5173,8090] and port>1024
base = f'http://127.0.0.1:{port}'
dist = Path(__file__).resolve().parents[1]/'frontend'/'dist'
headers={'Content-Type':'application/json'}
def connect():
    init=dict(jsonrpc='2.0',id=1,method='initialize',params=dict(clientInfo=dict(name='BrowserFixture')))
    with urllib.request.urlopen(urllib.request.Request(base+'/mcp',json.dumps(init).encode(),{'Content-Type':'application/json'}),timeout=6) as response:
        headers['Mcp-Session-Id']=response.headers['Mcp-Session-Id']
def mcp(name,args):
    if name not in ('list_projects','get_request'):
        args = {'projectId': 1, **args}
    body=dict(jsonrpc="2.0",id=1,method="tools/call",params=dict(name=name,arguments=args))
    req=urllib.request.Request(base+'/mcp',json.dumps(body).encode(),headers)
    with urllib.request.urlopen(req,timeout=6) as response:
        result=json.load(response)['result']
    assert not result['isError']
    return json.loads(result['content'][0]['text'])

with sync_playwright() as p:
    browser=p.chromium.launch(headless=False,args=['--mute-audio','--window-position=20,20'])
    context=browser.new_context(viewport={'width':1250,'height':860},reduced_motion='reduce')
    page=context.new_page()
    page.set_default_timeout(15000)
    errors=[]
    page.on('pageerror',lambda error: (print('page error',str(error)[:160]),errors.append(str(error))))
    page.on('console',lambda m:print(m.type,m.text[:170]) if m.type=='error' else None)
    page.on('response',lambda r:print('response',r.url[:100],r.status))
    page.on('requestfailed',lambda r:errors.append((r.url[:100],r.failure)))
    before_api={}
    def intercept(route):
        url=route.request.url
        # Serve the browser and API on one intercepted origin. Forward only
        # synthetic requests to the random-port Spring test server.
        if url.startswith('http://localhost:5173/api/'):
            # Keep each request in a single route handler, including deliberate
            # stale writes. Page-to-context fallback can reach the real origin.
            hook=before_api.pop((route.request.method,urlsplit(url).path),None)
            if hook:hook(route.request)
            headers={**route.request.headers,'origin':'http://localhost:5173'}
            response=route.fetch(url=base+url.removeprefix('http://localhost:5173'),headers=headers,timeout=5000)
            return route.fulfill(response=response)
        if url.startswith('http://localhost:5173/'):
            path=(dist/(urlsplit(url).path.lstrip('/') or 'index.html')).resolve()
            if path.is_relative_to(dist) and path.is_file():
                return route.fulfill(path=path)
        route.abort()
    context.route('**/*',intercept) # Includes the first navigation of a newly opened tab.
    def close_touch(tab):
        # Stop dashboard polling before removing interception. Browser.new_page
        # disposes its response cache on close, including any unfinished fetches.
        tab.goto('about:blank')
        tab.unroute_all(behavior='wait')
        tab.close()
    confirmations=[]
    decisions=[]
    page.on('request',lambda r: decisions.append(r.url) if r.method=='POST' and '/api/requests/' in r.url else None)
    def confirm(dialog):
        confirmations.append(dialog.message)
        dialog.accept()
    page.on('dialog',confirm)
    if sys.argv[2:] in (['activity'],['zoom'],['tabs'],['approvals'],['overview']):
        connect()
        if sys.argv[2]=='overview':
            from overview_browser import check_overview
            check_overview(page,mcp)
        elif sys.argv[2]=='tabs':
            from tabs_browser import check_tabs
            check_tabs(page,mcp,intercept)
        elif sys.argv[2]=='approvals':
            from approvals_browser import check_approvals
            check_approvals(page,mcp,intercept)
        elif sys.argv[2]=='zoom':
            from zoom_browser import check_zoom
            check_zoom(page,mcp)
        else:
            from activity_browser import check_activity
            check_activity(page,mcp,connect,intercept)
        assert not errors,errors
        browser.close()
        sys.exit(0)
    pending=mcp('create_job',dict(title='Synthetic job',plan='Review the fixture. '+('text '*50)))
    assert pending['status']=='pending' and mcp('list_jobs',{})==[]
    print('Synthetic browser launching')
    page.emulate_media(reduced_motion='no-preference')
    page.add_init_script("""window.arrivals=[];window.moves=[];
      window.desktopAlerts=[];window.simulateHidden=false;
      Object.defineProperty(document,'hidden',{get:()=>window.simulateHidden});
      window.Notification=class {
        static permission='default';
        static async requestPermission(){return this.permission='granted'}
        constructor(title,options){window.desktopAlerts.push({title,...options})}
      };
      const animate=Element.prototype.animate;
      Element.prototype.animate=function(frames,options){
        const animation=animate.call(this,frames,options);
        if(animation.id==='approval-arrival')window.arrivals.push({...this.dataset});
        if(animation.id==='status-move')window.moves.push({job:this.dataset.job,start:frames[0].transform});
        return animation;
      }""")
    page.goto('http://localhost:5173/',wait_until='domcontentloaded')

    expect(page.locator('button.finished')).to_be_visible()
    expect(page.get_by_text('Drag cards to change status',exact=False)).to_have_count(0)
    picker=page.get_by_role('combobox',name='Viewing Project')
    expect(page.locator('.project-row > small')).to_have_count(0)
    expect(picker.locator('option:checked')).to_have_text('#1 — Default Project')
    expect(page).to_have_title('Default Project')
    def check_project_options():
        projects=mcp('list_projects',{})
        options=picker.locator('option')
        expect(options).to_have_count(len(projects))
        actual=options.evaluate_all('items=>items.map(item=>[item.value,item.label])')
        expected=[[str(p['id']),f"#{p['id']} — {p['name']}"] for p in projects]
        assert sorted(actual)==sorted(expected),actual
    project_actions=page.get_by_role('button',name='Project actions',exact=True)
    project_menu=page.get_by_role('menu',name='Project actions')
    project_actions.press('Enter')
    expect(project_menu.get_by_role('menuitem',name='Rename project')).to_be_focused()
    expect(project_menu.get_by_role('menuitem',name='Delete project',exact=True)).to_be_disabled()
    page.keyboard.press('Escape')
    expect(project_actions).to_be_focused()
    project_actions.press('ArrowUp')
    expect(project_menu.get_by_role('menuitem',name='Deleted projects (0)')).to_be_focused()
    page.keyboard.press('Home')
    expect(project_menu.get_by_role('menuitem',name='Rename project')).to_be_focused()
    page.keyboard.press('Tab')
    expect(project_menu).to_have_count(0)
    expect(page.get_by_role('button',name='+ New project')).to_be_focused()
    overall=page.locator('.done-progress')
    bar=overall.locator('[role="progressbar"]')
    expect(overall).to_have_count(1)
    expect(page.locator('.col.done > .done-progress + .col-head')).to_have_count(1)
    expect(overall).to_contain_text('No Done jobs')
    expect(bar).to_have_count(0)
    expect(page.locator('button.unfinished')).to_have_count(0)
    settings=page.get_by_role('dialog',name='Alerts for all projects')
    page.get_by_role('button',name='Alerts',exact=False).first.click()
    settings.get_by_role('button',name='Desktop alerts: Off').click()
    expect(settings.get_by_role('button',name='Desktop alerts: On')).to_be_visible()
    settings.get_by_role('combobox').select_option('approvals')
    settings.get_by_role('slider').fill('35')
    assert page.evaluate("[localStorage['xray-tones'],localStorage['xray-volume']]")==['approvals','35']
    settings.get_by_role('button',name='Close').click()

    def approve():
        page.locator('.pending summary').first.click()
        page.get_by_role('button',name='Approve',exact=True).click()
        expect(page.locator('.pending')).to_have_count(0)
    approve()
    assert not confirmations and len(decisions)==1
    job=mcp('get_request',dict(id=pending['requestId']))['jobId']
    expect(page.locator('article')).to_have_count(1)
    assert page.evaluate('window.arrivals')==[{'job':str(job)}]
    page.emulate_media(reduced_motion='reduce')
    page.locator('article h3').click()
    zoom=page.locator('dialog.job-zoom')
    expect(zoom.locator('h2')).to_have_text('Synthetic job')
    page.keyboard.press('Escape')
    expect(zoom).to_have_count(0)
    expect(page.get_by_text('✓ Synced',exact=True)).to_be_visible()
    assert 'selected' not in mcp('list_jobs',{})[0]
    print('browser approval and open job passed')
    move_menu=page.get_by_role('menu',name='Move job #')
    page.locator('article').press('Shift+F10')
    expect(move_menu).to_contain_text('Create another project first.')
    expect(move_menu.get_by_role('menuitem')).to_have_count(0)
    page.keyboard.press('Escape')
    expect(page.locator('article')).to_be_focused()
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
    assert mcp('list_jobs',{})[0]['id']==job
    assert not errors,errors
    print('delete and undo passed')
    refused=mcp('edit_job',dict(id=job,title='Declined'))
    page.locator('.pending summary').first.click()
    page.get_by_role('button',name='Reject',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    assert mcp('get_request',dict(id=refused['requestId']))['state']=='rejected'
    assert mcp('list_jobs',{})[0]['title']=='Synthetic job'
    assert not errors,errors
    print('decline passed')
    edit=mcp('edit_job',dict(id=job,title='Updated fixture',plan='Check the new plan'))
    assert edit['status']=='pending' and mcp('list_jobs',{})[0]['status']=='planned'
    approve()
    assert mcp('get_request',dict(id=edit['requestId']))['state']=='approved'
    saved=mcp('list_jobs',{})[0]
    assert (saved['id'],saved['title'],saved['plan'],saved['status'])==(job,'Updated fixture','Check the new plan','planned')
    expect(page.locator('article')).to_contain_text('Updated fixture')
    for action in ('edit','command','delegate','other'):
        assert mcp('check_execution',dict(jobId=job,action=action))['allowed'] is False
    print('planned title and plan updated without execution')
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
    expect(gov.get_by_role('button',name='Sessions')).to_have_count(0)
    gov.get_by_label('Require job approval',exact=False).check()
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
    page.get_by_role('button',name='Reject',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    assert mcp('add_idea',dict(text='Approved directly'))['status']=='approved'
    expect(page.locator('button.idea b')).to_have_text('2')
    permissions('Full')
    page.set_viewport_size(dict(width=1450,height=900))
    # Close the history opened by the undo test so its refresh cannot scroll a drag offscreen.
    page.get_by_role('button',name='Hide history').click()
    page.get_by_role('button',name='All jobs',exact=False).click()
    page.emulate_media(reduced_motion='no-preference')
    expect(page.locator('.planned article')).to_be_visible()
    left=page.locator('.planned article').bounding_box()['x']
    for importance in ('low','high'):
        assert mcp('add_gap',dict(id=job,text=importance+' coverage',importance=importance,reason='tool failed',evidence='tests/browser.py',measured='120/135'))['status']=='approved'
    gaps=mcp('list_gaps',dict(id=job,status='open'))
    assert len(gaps)==2
    assert mcp('set_job_progress',dict(id=job,percent=93,reason='Row check',counted='120 of 135 rows'))['status']=='approved'
    summary=page.locator('.job-progress summary')
    expect(summary).to_contain_text('82% estimate')
    expect(summary).to_contain_text('2 open gaps')
    assert 'Row check' in summary.get_attribute('title') and 'high coverage' in summary.get_attribute('title')
    assert summary.locator('.estimate-track div').evaluate('el=>el.style.width')=='82%'
    expect(overall).to_contain_text('No Done jobs')
    expect(overall).to_contain_text('0 open gaps')
    assert mcp('update_job_status',dict(id=job,status='done',gaps=[g['id'] for g in gaps],verify='Synthetic check passed',discoveries='None'))['status']=='approved'
    expect(page.locator('.done article')).to_be_visible()
    moves=page.evaluate('window.moves')
    assert len(moves)==1 and moves[0]['job']==str(job),moves
    dx=float(moves[0]['start'].split('(')[1].split('px')[0])
    assert dx < -300 and abs(left-page.locator('.done').bounding_box()['x']-dx)<30,moves
    expect(page.locator('.done article')).to_contain_text('Done with 2 open gaps')
    expect(bar).to_have_attribute('aria-valuenow','82')
    expect(overall).to_contain_text('2 open gaps')
    assert overall.bounding_box()['y']+overall.bounding_box()['height']<=page.locator('.col.done .col-head').bounding_box()['y']
    page.locator('.gap-filter').click()
    view=page.locator('.gap-view')
    expect(view.locator('.gap-item').first).to_contain_text('high coverage')
    view.get_by_label('Importance').select_option('low')
    expect(view.locator('.gap-item')).to_have_count(1)
    view.get_by_label('Importance').select_option('')
    for decision,expected in [('accepted',92),('dropped',93)]:
        item=view.locator('.gap-item').first
        item.get_by_label('Decision',exact=True).select_option(decision)
        item.get_by_label('Decision reason').fill('Reviewed '+decision)
        item.get_by_role('button',name='Save decision').click()
        expect(summary).to_contain_text(f'{expected}% estimate')
        expect(bar).to_have_attribute('aria-valuenow',str(expected))
        expect(overall).to_contain_text('1 open gap' if expected==92 else '0 open gaps')
        expect(view.locator('.gap-item')).to_have_count(1 if expected==92 else 0)
    view.get_by_role('button',name='Close').click()
    summary.click()
    expect(page.locator('.job-progress')).to_contain_text('82% estimate → 92% estimate')
    summary.click()
    page.emulate_media(reduced_motion='reduce')
    assert mcp('update_job_status',dict(id=job,status='planned'))['status']=='approved'
    expect(page.locator('.planned article')).to_be_visible()
    assert page.evaluate('window.moves')==moves
    mcp('add_gap',dict(id=job,text='Manual drop check',importance='low',reason='other',evidence='tests/browser.py'))
    expect(summary).to_contain_text('1 open gap')
    page.locator('.planned article h3').drag_to(page.locator('.done .empty'))
    expect(page.locator('.done article')).to_contain_text('Done with 1 open gap')
    expect(summary).to_contain_text('92% estimate')
    expect(bar).to_have_attribute('aria-valuenow','92')
    page.locator('.done article h3').drag_to(page.locator('.planned .empty'))
    expect(page.locator('.planned article')).to_be_visible()
    expect(overall).to_contain_text('No Done jobs')
    page.locator('.gap-filter').click()
    view.get_by_label('Decision reason').fill('Manual move verified')
    view.get_by_role('button',name='Save decision').click()
    expect(summary).to_contain_text('0 open gaps')
    view.get_by_role('button',name='Close').click()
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
    expect(page.locator('.selected-count')).to_have_count(0)
    second=int(picker.input_value())
    expect(page).to_have_title('Second')
    check_project_options()
    switches=[]
    def record_switch(request):
        if request.method=='POST' and request.url.endswith('/api/project'):
            switches.append('unexpected POST')
        if urlsplit(request.url).path=='/api/board':
            query=parse_qs(urlsplit(request.url).query)
            if 'since' not in query:switches.append(query.get('projectId'))
    page.on('request',record_switch)
    picker.click()
    page.keyboard.press('Escape')
    expect(picker).to_have_value(str(second))
    assert not switches,switches
    picker.select_option(value='1')
    expect(page.locator(f'article[data-job="{job}"] .job-card__zoom')).to_be_visible()
    page.remove_listener('request',record_switch)
    assert switches==[['1']],switches
    expect(page).to_have_title('Default Project')
    original=mcp('list_jobs',{'projectId':1})
    label=f'Second (#{second})'
    assert page.evaluate('window.desktopAlerts')==[]
    page.evaluate('window.simulateHidden=true')
    for decision,state in [('Approve','approved'),('Reject','rejected')]:
        proposal=mcp('create_job',dict(projectId=second,title=decision+' across boards',plan='Scope test'))
        item=page.locator('.pending').filter(has_text=decision+' across boards')
        expect(item.locator('.project-badge')).to_have_text(label)
        item.locator('summary').click()
        before=len(confirmations)
        sent=len(decisions)
        button=item.get_by_role('button',name=decision,exact=True)
        if decision=='Approve':
            button.evaluate('(button)=>{ button.click(); button.click() }')
        else:
            button.click()
        expect(item).to_have_count(0)
        assert len(decisions)==sent+1 and decisions[-1].endswith(f'?projectId={second}')
        if decision=='Approve':
            assert len(confirmations)==before
        else:
            assert len(confirmations)==before+1 and label in confirmations[-1]
        expect(page.locator('.decision')).to_contain_text(label)
        expect(picker).to_have_value('1')
        assert mcp('get_request',dict(id=proposal['requestId']))['state']==state
        assert mcp('list_jobs',{'projectId':1})==original
    assert [j['title'] for j in mcp('list_jobs',{'projectId':second})]==['Approve across boards']
    page.wait_for_function("window.desktopAlerts.some(e=>e.body.startsWith('Request declined'))")
    page.evaluate('window.simulateHidden=false')
    alerts=page.evaluate('window.desktopAlerts')
    assert len({a['tag'] for a in alerts})==len(alerts)
    assert any(a['title']==label and 'Job added' in a['body'] for a in alerts),alerts
    page.get_by_role('button',name='Alerts',exact=False).first.click()
    expect(settings.locator('.entry').filter(has_text='Job added').filter(has_text=label)).to_have_count(1)
    settings.get_by_role('button',name='Close').click()
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.locator('.job-card__expand').click()
    expect(page.get_by_role('button',name='Move to project')).to_be_visible()
    page.locator('article h3').click(button='right')
    expect(move_menu.get_by_role('menuitem')).to_have_count(1)
    expect(move_menu.get_by_role('menuitem',name='Second')).to_be_focused()
    page.keyboard.press('Escape')
    expect(move_menu).to_have_count(0)
    assert mcp('list_jobs',{'projectId':1})==original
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
    expect(page).to_have_title('Default Project')
    expect(page.locator('.paused .job-card__badge').first).to_have_text('On pause')
    expect(page.locator('.paused .job-card__zoom')).to_be_visible()
    page.locator('.paused .job-card__expand').click()
    details=page.locator('.paused .job-card__details')
    expect(details.locator('.job-card__detail-text')).to_be_visible()
    expect(details.locator('select')).to_have_count(0)
    expect(details).not_to_contain_text('Blocked requires an open blocker.')
    import subprocess, tempfile
    def codex_check(directory):
        return json.loads(subprocess.check_output(['node',str(Path(__file__).with_name('codex-fixture.mjs')),str(port),directory,str(job)],timeout=9))
    with tempfile.TemporaryDirectory() as cursor:
        assert codex_check(cursor)['hookSpecificOutput']['permissionDecision']=='deny'
        mcp('update_job_status',dict(projectId=1,id=job,status='inprogress'))
        expect(page.locator('.pending summary')).not_to_contain_text('link session')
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
        print('Explicit job approval and pause/resume passed')
        page.get_by_role('button',name='AI Governance').click()
        gov.get_by_role('button',name='Revoke').click()
        expect(gov).not_to_be_visible()
        assert codex_check(cursor)['hookSpecificOutput']['permissionDecision']=='deny'
        print('Codex hook through synthetic MCP: denial, approval, event, no replay and revoke passed')
    expect(page.locator('.inprogress article')).to_have_count(1)
    expect(page.locator('.inprogress h2')).to_have_text('inprogress')
    page.set_viewport_size(dict(width=1350,height=870))
    page.locator('.inprogress article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(0)
    mcp('add_blocker',dict(id=job,text='Synthetic blocker'))
    approve()
    page.locator('.inprogress article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(1)
    expect(zoom).to_have_count(0)
    ref=mcp('list_jobs',{})[0]['notes'][-1]['id']
    mcp('add_workaround',dict(id=job,text='Synthetic attempt',blockerId=ref,outcome='partial'))
    approve()
    page.locator('.blocked article h3').drag_to(page.locator('.done .empty'))
    expect(page.locator('.done article')).to_contain_text('1 open')
    page.locator('.done article h3').drag_to(page.locator('.blocked .empty'))
    expect(page.locator('.blocked article')).to_have_count(1)
    queued=mcp('update_job_status',dict(id=job,status='done',gaps=[],verify='Synthetic check',discoveries='None'))
    addition=mcp('add_blocker',dict(id=job,text='Second blocker'))
    entry=page.locator(f'.pending[data-request="{addition["requestId"]}"]')
    entry.locator('summary').click()
    entry.get_by_role('button',name='Approve',exact=True).click()
    expect(page.locator('.blocked article')).to_contain_text('2 open')
    pending_done=page.locator(f'.pending[data-request="{queued["requestId"]}"]')
    pending_done.locator('summary').click()
    expect(pending_done.get_by_role('button',name='Approve',exact=True)).to_be_disabled()
    expect(pending_done).to_contain_text('Done unavailable')
    pending_done.get_by_role('button',name='Reject',exact=True).click()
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
    mcp('update_job_status',dict(id=job,status='done',gaps=[],verify='Synthetic check passed',discoveries='None'))
    approve()
    expect(page.locator('button.finished b')).to_have_text('1')
    expect(page.locator('.done article')).to_have_count(1)
    page.locator('.done .job-card__expand').click()
    page.get_by_role('button',name='Archive',exact=True).click()
    expect(page.locator('button.archived b')).to_have_text('1')
    expect(overall).to_contain_text('No Done jobs')
    assert mcp('list_jobs',{})==[]
    page.locator('button.archived').click()
    expect(overall).to_have_count(0)
    expect(page.locator('.archived-card h3')).to_be_visible()
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.get_by_role('button',name='Restore to',exact=False).click()
    expect(page.locator('.done article')).to_have_count(1)
    expect(bar).to_have_attribute('aria-valuenow','93')
    page.locator('.done .job-card__expand').click()
    page.get_by_role('button',name='Delete permanently').click()
    expect(page.locator('.done article')).to_have_count(0)
    assert mcp('list_jobs',{})==[]
    page.locator('button.idea').click()
    picker.select_option(label=f'#{second} — Second')
    expect(page).to_have_title('Second')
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
    planned=page.get_by_role('article',name='Later',exact=True)
    expect(page.locator('.planned article')).to_have_count(2)
    expect(planned).to_have_attribute('data-job',parked)
    expect(page.get_by_role('article',name='Approve across boards',exact=True)).to_be_visible()
    planned.get_by_role('button',name='Move to Backlog').click()
    expect(card).to_have_attribute('data-job',parked)
    expect(card.locator('.job-card__heading p')).to_have_text('Keep this plan')
    expect(page.locator('button.backlog b')).to_have_text('1')
    expect(page.locator('button.idea b')).to_have_text('1')
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    print('Backlog creation and planned round trip retained job ID and plan')
    expect(overall).to_have_count(0)
    page.get_by_role('button',name='All jobs',exact=False).click()
    permissions('Full')
    def done_job(title):
        return mcp('create_job',dict(projectId=second,title=title,plan='Summary test',status='done',
            gaps=[],verify='Synthetic check',discoveries='None'))['jobId']
    unknown=done_job('No estimate')
    mcp('add_gap',dict(projectId=second,id=unknown,text='Missing check',importance='low',reason='other',evidence='tests/browser.py'))
    expect(overall).to_contain_text('Unmeasured')
    expect(overall).to_contain_text('1 open gap')
    expect(bar).to_have_count(0)
    for title,value in [('First',100),('Second',80)]:
        mcp('set_job_progress',dict(projectId=second,id=done_job(title),percent=value,reason='Synthetic',counted='One job'))
    expect(bar).to_have_attribute('aria-valuenow','90')
    expect(overall).to_contain_text('2 measured')
    expect(overall).to_contain_text('1 unmeasured')
    expect(overall).to_contain_text('1 open gap')
    page.locator('button.discovery').click()
    expect(page.locator('.done article')).to_have_count(0)
    expect(bar).to_have_attribute('aria-valuenow','90')
    overall.locator('summary').click()
    expect(overall.get_by_text('180 ÷ 2 = 90%',exact=True)).to_be_visible()
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    picker.select_option(value='1')
    expect(overall).to_contain_text('No Done jobs')
    expect(bar).to_have_count(0)
    picker.select_option(value=str(second))
    expect(bar).to_have_attribute('aria-valuenow','90')
    expect(overall.locator('details')).not_to_have_attribute('open','')
    page.set_viewport_size(dict(width=1450,height=900))
    page.get_by_role('button',name='All jobs',exact=False).click()
    page.locator('.gap-filter').click()
    view.get_by_label('Decision',exact=True).select_option('moved')
    view.get_by_label('Decision reason').fill('Track separately')
    view.get_by_role('button',name='Save decision').click()
    expect(overall).to_contain_text('0 open gaps')
    expect(bar).to_have_attribute('aria-valuenow','90')
    view.get_by_role('button',name='Close').click()
    # Exercise the taller Done column with History open and a populated destination.
    page.get_by_text('History & undo',exact=False).click()
    expect(page.locator('.history summary').first).to_be_visible()
    page.locator('.columns').evaluate("el=>el.scrollIntoView({block:'start'})")
    source=page.locator('.done article').get_by_role('heading',name='Second',exact=True)
    source.drag_to(page.locator('.planned .col-head'))
    expect(page.locator('.planned article').get_by_role('heading',name='Second',exact=True)).to_be_visible()
    expect(bar).to_have_attribute('aria-valuenow','100')
    expect(overall).to_contain_text('1 measured')
    print('Moved gap and drag from Done with History open passed')
    print('Done summary: gaps, archives, mobile, filters and project switching passed')
    # Rename and delete only in this synthetic project, then recover its exact jobs.
    def project_option(label):
        project_actions.click()
        project_menu.get_by_role('menuitem',name=label,exact=True).click()
    expect(picker).to_have_value(str(second))
    saved_jobs=mcp('list_jobs',{'projectId':second})
    # Folder membership edits use a board snapshot and are independent of the viewed project.
    folders=page.get_by_role('dialog',name='Project folders')
    folder_name=folders.get_by_label('Folder name',exact=True)
    def folder_button(label):
        return folders.get_by_role('button',name=label,exact=True)
    def member(label):
        return folders.get_by_role('checkbox',name=label,exact=True)
    def show_folders():
        project_option('Project folders')
        expect(folders).to_be_visible()
    def group_names():
        return picker.locator('optgroup').evaluate_all('groups=>groups.map(g=>g.label)')
    expect(picker.locator('optgroup')).to_have_count(0)
    project_actions.press('ArrowDown')
    page.keyboard.press('ArrowDown')
    expect(project_menu.get_by_role('menuitem',name='Project folders')).to_be_focused()
    page.keyboard.press('Enter')
    expect(folder_name).to_be_focused()
    expect(folder_button('Create folder')).to_be_disabled()
    folder_name.fill('  Website  ')
    folder_name.press('Tab')
    expect(member('Default Project')).to_be_focused()
    page.keyboard.press('Space')
    page.keyboard.press('Tab')
    expect(member('Second')).to_be_focused()
    page.keyboard.press('Space')
    folder_button('Create folder').press('Enter')
    expect(folders).to_have_count(0)
    expect(page.locator('.project-folder-name')).to_have_text('Folder: Website')
    assert group_names()==['Folder: Website']
    expect(picker.locator('optgroup option')).to_have_count(2)
    show_folders()
    folder_button('New folder').click()
    folder_name.fill(' weBsite ')
    expect(folders.get_by_role('alert')).to_contain_text('already in use')
    expect(folder_button('Create folder')).to_be_disabled()
    folder_name.fill('Other site')
    expect(member('Default Project')).not_to_be_checked()
    member('Default Project').check()
    expect(folders).to_contain_text('Move from Website')
    folder_button('Create folder').click()
    expect(folders).to_have_count(0)
    assert group_names()==['Folder: Other site','Folder: Website']
    expect(picker.locator('optgroup').first.locator('option')).to_have_text('#1 — Default Project')
    expect(picker).to_have_value(str(second))
    show_folders()
    folder_button('Edit Other site').click()
    expect(folder_name).to_be_focused()
    expect(folder_button('Save changes')).to_be_disabled()
    expect(member('Default Project')).to_be_checked()
    member('Default Project').uncheck()
    expect(folders).to_contain_text('Will be ungrouped')
    folder_name.fill('Empty group')
    folder_button('Save changes').click()
    expect(folders).to_have_count(0)
    assert group_names()==['Folder: Website','Ungrouped']
    check_project_options()
    show_folders()
    folder_button('Remove Empty group').click()
    expect(folder_button('Cancel')).to_be_focused()
    folder_button('Cancel').click()
    folder_button('Remove Empty group').click()
    folder_button('Remove folder').click()
    expect(folders).to_have_count(0)
    show_folders()
    expect(folder_button('Edit Empty group')).to_have_count(0)
    page.keyboard.press('Escape')
    expect(folders).to_have_count(0)
    expect(project_actions).to_be_focused()
    assert mcp('list_jobs',{'projectId':second})==saved_jobs
    print('Folders: keyboard, multi-project assignment, duplicate, reassignment, ungroup, rename and empty removal passed')
    project_actions.press('ArrowDown')
    page.keyboard.press('Enter')
    rename=page.get_by_role('dialog',name='Rename project')
    new_name=rename.get_by_label('New project name')
    expect(new_name).to_have_value('Second')
    new_name.fill('  default PROJECT  ')
    expect(rename.get_by_role('button',name='Save name')).to_be_disabled()
    new_name.fill('  Renamed QA  ')
    new_name.press('Enter')
    expect(rename).to_have_count(0)
    expect(page).to_have_title('Renamed QA')
    expect(picker.locator('option:checked')).to_have_text(f'#{second} — Renamed QA')
    expect(picker).to_have_value(str(second))
    assert mcp('list_jobs',{'projectId':second})==saved_jobs
    for width in (1450,810,360,320):
        page.set_viewport_size(dict(width=width,height=820))
        project_actions.click()
        bounds=project_menu.bounding_box()
        assert project_actions.bounding_box()['width']<=40 and 0<=bounds['x'] and bounds['x']+bounds['width']<=width
        assert page.locator('.project-chooser').evaluate('el=>el.scrollWidth<=el.clientWidth')
        page.keyboard.press('Escape')
    project_option('Delete project')
    remove=page.get_by_role('dialog',name='Delete project')
    expect(remove).to_contain_text(f'Renamed QA · #{second}')
    remove.get_by_role('button',name='Cancel').click()
    expect(picker).to_have_value(str(second))
    project_option('Delete project')
    remove.get_by_role('button',name='Delete project').click()
    expect(picker).to_have_value('1')
    expect(page).to_have_title('Default Project')
    expect(picker.locator('option')).to_have_count(1)
    assert group_names()==['Ungrouped']
    show_folders()
    expect(folders).to_contain_text('1 deleted')
    folder_button('Edit Website').click()
    expect(folders.get_by_role('checkbox')).to_have_count(1)
    member('Default Project').check()
    folder_button('Save changes').click()
    expect(folders).to_have_count(0)
    assert [p['id'] for p in mcp('list_projects',{})]==[1]
    page.get_by_role('button',name='+ New project').click()
    page.get_by_label('Project name',exact=True).fill('renamed qa')
    expect(page.get_by_role('button',name='Create and open')).to_be_disabled()
    expect(page.locator('.project-row form')).to_contain_text('That name is reserved')
    page.locator('.project-row').get_by_role('button',name='Cancel').click()
    project_option('Deleted projects (1)')
    recover=page.get_by_role('dialog',name='Deleted projects')
    expect(recover).to_contain_text(f'Renamed QA #{second}')
    assert recover.evaluate('el=>el.scrollWidth<=el.clientWidth')
    recover.get_by_role('button',name='Restore and open').click()
    expect(picker).to_have_value(str(second))
    expect(page).to_have_title('Renamed QA')
    expect(picker.locator('option:checked')).to_have_text(f'#{second} — Renamed QA')
    expect(page.locator('.project-folder-name')).to_have_text('Folder: Website')
    expect(picker.locator('optgroup option')).to_have_count(2)
    assert group_names()==['Folder: Website']
    assert mcp('list_jobs',{'projectId':second})==saved_jobs
    expect(bar).to_have_attribute('aria-valuenow','100')
    print('Compact project menu: keyboard, sizes, rename, cancel, delete and restore passed')
    # A second touch-capable tab changes the name while the first tab is asking to delete.
    project_option('Delete project')
    expect(remove).to_contain_text('Renamed QA')
    touch=browser.new_page(viewport={'width':320,'height':720},is_mobile=True,has_touch=True,reduced_motion='reduce')
    touch.set_default_timeout(10000)
    touch.on('pageerror',lambda error: errors.append(str(error)))
    touch.route('**/*',intercept)
    touch.goto(f'http://localhost:5173/?projectId={second}',wait_until='domcontentloaded')
    touch_actions=touch.get_by_role('button',name='Project actions',exact=True)
    touch_actions.tap()
    touch.get_by_role('menuitem',name='Rename project').tap()
    long_name='Q'*120
    touch.get_by_label('New project name').fill(long_name)
    touch.get_by_role('button',name='Save name').tap()
    expect(touch.locator('.project-picker option:checked')).to_have_text(f'#{second} — {long_name}')
    expect(touch).to_have_title(long_name)
    assert touch.locator('.project-chooser').evaluate('el=>el.scrollWidth<=el.clientWidth')
    touch_actions.tap()
    touch.get_by_role('menuitem',name='Delete project',exact=True).tap()
    assert touch.get_by_role('dialog',name='Delete project').evaluate('el=>el.scrollWidth<=el.clientWidth')
    touch.get_by_role('dialog',name='Delete project').get_by_role('button',name='Cancel').tap()
    page.bring_to_front()
    expect(remove.get_by_role('alert')).to_contain_text('The board changed',timeout=10000)
    expect(remove.get_by_role('button',name='Delete project')).to_be_disabled()
    remove.get_by_role('button',name='Cancel').click()
    expect(picker.locator('option:checked')).to_have_text(f'#{second} — {long_name}')
    expect(page).to_have_title(long_name)
    assert mcp('list_jobs',{'projectId':second})==saved_jobs
    print('Touch controls, 120-character name, reserved name and stale delete passed')
    show_folders()
    folder_button('Remove Website').click()
    expect(folders).to_contain_text('All projects and jobs will be kept')
    touch.bring_to_front()
    touch_actions.tap()
    touch.get_by_role('menuitem',name='Project folders').tap()
    mobile_folders=touch.get_by_role('dialog',name='Project folders')
    mobile_folders.get_by_role('button',name='Edit Website').tap()
    expect(mobile_folders.get_by_role('checkbox',name=long_name)).to_be_checked()
    long_folder='A'*120
    mobile_folders.get_by_label('Folder name').fill(long_folder)
    assert mobile_folders.evaluate('el=>el.scrollWidth<=el.clientWidth')
    mobile_folders.get_by_role('button',name='Save changes').tap()
    expect(mobile_folders).to_have_count(0)
    expect(touch.locator('.project-folder-name')).to_have_text('Folder: '+long_folder)
    assert touch.evaluate('document.documentElement.scrollWidth<=innerWidth')
    close_touch(touch)
    page.bring_to_front()
    expect(folders.get_by_role('alert')).to_contain_text('The board changed',timeout=10000)
    expect(folder_button('Remove folder')).to_be_disabled()
    page.keyboard.press('Escape')
    expect(folders).to_have_count(0)
    assert group_names()==['Folder: '+long_folder]
    print('Folder membership after project restore, touch editing and stale removal protection passed')
    print('projects, standalone Ideas and Finished passed')

    # Only synthetic jobs on the random-port server. Keep the real UI and the real DB untouched.
    page.set_viewport_size(dict(width=1450,height=900))
    for n in range(11):
        assert mcp('create_project',dict(projectId=second,name=f'Project {n:02}'))['status']=='approved'
    def fixture(title,status='planned'):
        return mcp('create_job',dict(projectId=second,title=title,status=status,plan='Move the same job'))['jobId']
    paused=fixture('Move paused','paused')
    blocked=fixture('Move blocked')
    mcp('add_blocker',dict(projectId=second,id=blocked,text='Do not lose this blocker'))
    mcp('update_job_status',dict(projectId=second,id=blocked,status='blocked'))
    archived=fixture('Move archived')
    active_request=mcp('create_job',dict(projectId=second,title='Move running',status='inprogress',plan='Keep my approval separate'))
    approve()
    running=mcp('get_request',dict(id=active_request['requestId']))['jobId']
    pending=mcp('update_job_status',dict(projectId=second,id=running,status='inprogress'))
    expect(page.locator('.pending summary')).to_contain_text('Move running')
    expect(picker.locator('option')).to_have_count(13)
    check_project_options()
    def numbered(i):
        return page.locator(f'article[data-job="{i}"]')
    def in_view(menu):
        assert menu.evaluate('''el=>{const r=el.getBoundingClientRect();return r.left>=0 && r.top>=0 &&
            r.right<=innerWidth && r.bottom<=innerHeight && el.scrollWidth<=el.clientWidth &&
            document.documentElement.scrollWidth<=innerWidth}''')
    destination=move_menu.get_by_role('menuitem',name='Default Project',exact=True)
    items=move_menu.get_by_role('menuitem')
    expect(numbered(running)).to_be_visible()
    show_folders()
    folder_button('New folder').click()
    folder_name.fill('Website B')
    member('Project 01').check()
    member('Project 02').check()
    folder_button('Create folder').click()
    expect(folders).to_have_count(0)
    assert group_names()==['Folder: '+long_folder,'Folder: Website B','Ungrouped']
    for width in (1450,810,360,320):
        page.set_viewport_size(dict(width=width,height=480))
        show_folders()
        in_view(folders)
        folder_button('Edit '+long_folder).click()
        in_view(folders)
        expect(folders.get_by_role('checkbox')).to_have_count(13)
        assert folders.locator('.folder-list').evaluate('el=>el.scrollWidth<=el.clientWidth && el.scrollHeight>el.clientHeight')
        page.keyboard.press('Escape')
        expect(folders).to_have_count(0)
        numbered(running).dispatch_event('contextmenu',dict(clientX=width-1,clientY=479,button=2))
        expect(items).to_have_count(12)
        expect(move_menu.get_by_role('group',name='Folder: '+long_folder).get_by_role('menuitem')).to_have_count(1)
        expect(move_menu.get_by_role('group',name='Folder: Website B').get_by_role('menuitem')).to_have_count(2)
        expect(move_menu.get_by_role('group',name='Ungrouped').get_by_role('menuitem')).to_have_count(9)
        expect(destination).to_be_focused()
        expect(move_menu).not_to_contain_text(long_name)
        expect(move_menu).to_contain_text('Execution approval will end.')
        expect(move_menu).to_contain_text('Pending changes for this job will be declined.')
        in_view(move_menu)
        expect(items.first).to_be_focused()
        for key,index in [('ArrowUp',-1),('ArrowDown',0),('End',-1),('Home',0)]:
            page.keyboard.press(key)
            expect(items.nth(index)).to_be_focused()
        page.keyboard.press('Escape')
        expect(numbered(running)).to_be_focused()
    page.set_viewport_size(dict(width=1450,height=900))
    numbered(running).press('Shift+F10')
    expect(move_menu).to_be_visible()
    page.mouse.click(3,3)
    expect(move_menu).to_have_count(0)
    numbered(running).evaluate("el=>el.scrollIntoView({block:'center'})")
    numbered(running).press('Shift+F10')
    page.evaluate("document.dispatchEvent(new Event('scroll'))")
    expect(move_menu).to_be_visible()
    page.evaluate('scrollBy(0,scrollY>0 ? -60 : 60)')
    expect(move_menu).to_have_count(0)
    numbered(running).press('Shift+F10')
    def rename_paused(title):
        revision=mcp('get_job_activity',dict(projectId=second,id=paused))['planRevision']
        assert mcp('edit_job',dict(projectId=second,id=paused,planRevision=revision,title=title))['status']=='approved'
    rename_paused('Paused after refresh')
    expect(numbered(paused)).to_contain_text('Paused after refresh')
    expect(move_menu).to_have_count(0)
    # Change another card after choosing a destination, just before the server receives the move.
    def stale_move(request):
        assert request.post_data_json['action']=='move_job'
        rename_paused('Fresh paused job')
    before_api['POST',f'/api/jobs/{running}/action']=stale_move
    numbered(running).locator('h3').click(button='right')
    destination.click()
    expect(page.locator('main > .error')).to_contain_text('Board changed')
    assert not before_api
    expect(numbered(running)).to_be_visible()
    expect(numbered(paused)).to_contain_text('Fresh paused job')
    page.locator('main > .error button').click()
    print('Job menu: no targets, overflow, keyboard, dismissal, refresh and stale write passed')

    numbered(archived).locator('.job-card__expand').click()
    numbered(archived).get_by_role('button',name='Archive',exact=True).click()
    expect(numbered(archived)).to_have_count(0)
    numbered(running).locator('h3').click()
    expect(zoom.locator('.job-zoom__bar')).to_contain_text(f'Job #{running}')
    zoom.get_by_role('button',name='Close',exact=True).click()
    expect(zoom).to_have_count(0)
    expect(page.get_by_text('✓ Synced',exact=True)).to_be_visible()
    planned_id=next(j['id'] for j in saved_jobs if j['title']=='Approve across boards')
    measured=next(j['id'] for j in saved_jobs if j['title']=='First')
    moves={running:'inprogress',paused:'paused',blocked:'blocked',planned_id:'planned',measured:'done',int(parked):'backlog'}
    before={j['id']:j for j in mcp('list_jobs',dict(projectId=second))}
    for i,status in moves.items():
        print('Moving synthetic job',i,status)
        if status=='backlog':
            page.locator('button.backlog').click()
        card=numbered(i)
        expect(card).to_be_visible()
        if status=='paused':
            card.press('Shift+F10')
            expect(destination).to_be_focused()
            page.keyboard.press('Enter')
        else:
            card.locator('h3').click(button='right')
            destination.click()
        expect(card).to_have_count(0)
        expect(picker).to_have_value(str(second))
        moved=next(row for row in mcp('list_jobs',{}) if row['id']==i)
        assert moved['status']==status and 'selected' not in moved
        for key in ('title','plan','notes'):
            assert moved[key]==before[i][key]
        if status=='inprogress':
            expect(zoom).to_have_count(0)
            assert mcp('get_request',dict(id=pending['requestId']))['state']=='rejected'
            assert not mcp('check_execution',dict(jobId=i,action='command'))['allowed']
    assert not set(moves).intersection(j['id'] for j in mcp('list_jobs',dict(projectId=second)))
    page.locator('button.archived').click()
    numbered(archived).locator('h3').click(button='right')
    destination.click()
    expect(numbered(archived)).to_have_count(0)
    expect(page.locator('button.archived b')).to_have_text('0')
    page.get_by_text('History & undo',exact=False).click()
    latest=page.locator('.history .entry').first
    expect(latest.locator('summary')).to_contain_text(f'Move job · #{archived}')
    latest.locator('summary').click()
    expect(latest).to_contain_text(f'{long_name} (#{second}) · Archived')
    expect(latest).to_contain_text('Default Project (#1) · Archived')
    expect(latest.get_by_role('button',name='Undo change')).to_have_count(0)
    picker.select_option(value='1')
    expect(bar).to_have_attribute('aria-valuenow','100')
    expect(page.locator('button.archived b')).to_have_text('1')
    page.locator('button.archived').click()
    expect(numbered(archived)).to_contain_text('Move archived')
    print('Right-click and keyboard moves: all six statuses, archive, approvals, Done summary and history passed')

    touch=browser.new_page(viewport={'width':320,'height':640},is_mobile=True,has_touch=True,reduced_motion='reduce')
    touch.set_default_timeout(10000)
    touch.on('pageerror',lambda error: errors.append(str(error)))
    touch.route('**/*',intercept)
    touch.goto('http://localhost:5173/?projectId=1',wait_until='domcontentloaded')
    touch_card=touch.locator(f'article[data-job="{planned_id}"]')
    touch_card.locator('.job-card__expand').tap()
    touch_card.get_by_role('button',name='Move to project').tap()
    touch_menu=touch.get_by_role('menu',name=f'Move job #{planned_id} to project')
    expect(touch_menu).to_be_visible()
    in_view(touch_menu)
    long_target=touch_menu.get_by_role('menuitem',name=long_name,exact=True)
    expect(long_target).to_have_count(1)
    assert long_target.evaluate('el=>el.scrollWidth<=el.clientWidth')
    long_target.tap()
    expect(touch_card).to_have_count(0)
    assert planned_id in [j['id'] for j in mcp('list_jobs',dict(projectId=second))]
    close_touch(touch)
    print('Touch transfer to a 120-character destination on a 320px viewport passed')
    page.bring_to_front()
    # The other tab changed the revision. Reload before issuing a fresh owner action;
    # this also verifies that group membership survives a full page load.
    page.reload(wait_until='domcontentloaded')
    expect(picker).to_have_value('1')
    expect(picker.locator('option')).to_have_count(13)
    assert group_names()==['Folder: '+long_folder,'Folder: Website B','Ungrouped']
    expect(numbered(planned_id)).to_have_count(0)
    saved_projects=mcp('list_projects',{})
    saved_jobs=mcp('list_jobs',{})
    show_folders()
    folder_button('Remove '+long_folder).click()
    folder_button('Remove folder').click()
    expect(folders).to_have_count(0)
    assert group_names()==['Folder: Website B','Ungrouped']
    expect(page.locator('.project-folder-name')).to_have_count(0)
    show_folders()
    folder_button('Remove Website B').click()
    folder_button('Remove folder').click()
    expect(folders).to_have_count(0)
    assert group_names()==[]
    expect(picker.locator('option')).to_have_count(13)
    assert mcp('list_projects',{})==saved_projects and mcp('list_jobs',{})==saved_jobs
    print('Folder removal kept all projects and jobs; grouped job moves, keyboard and four sizes passed')
    # Make an actual hole in the ID sequence and give a two-digit project a long name.
    by_id={p['id']:p['name'] for p in saved_projects}
    removed,large=sorted(by_id)[-3:-1]
    assert large>=10 and removed>second
    picker.click()
    picker.select_option(str(removed))
    page.keyboard.press('Escape')
    expect(page).to_have_title(by_id[removed])
    project_option('Delete project')
    remove.get_by_role('button',name='Delete project').click()
    expect(picker.locator('option')).to_have_count(12)
    expect(picker.locator(f'option[value="{removed}"]')).to_have_count(0)
    check_project_options()
    picker.select_option(str(large))
    expect(page).to_have_title(by_id[large])
    project_option('Rename project')
    name='X-Ray '+('long name '*11)+'QA'
    new_name.fill(name)
    new_name.press('Enter')
    expect(rename).to_have_count(0)
    expect(page).to_have_title(name)
    page.reload(wait_until='domcontentloaded')
    expect(page).to_have_title(name)
    check_project_options()
    expected=[str(p['id']) for p in mcp('list_projects',{})]
    assert picker.locator('option').evaluate_all('items=>items.map(o=>o.value)')==expected
    for width in (1450,320):
        page.set_viewport_size(dict(width=width,height=720))
        expect(picker.locator('option:checked')).to_have_text(f'#{large} — {name}')
        assert picker.evaluate('el=>el.clientWidth>=125 && el.getBoundingClientRect().right<=innerWidth')
        assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    touch=browser.new_page(viewport={'width':320,'height':720},is_mobile=True,has_touch=True,reduced_motion='reduce')
    touch.on('pageerror',lambda error: errors.append(str(error)))
    touch.route('**/*',intercept)
    touch.goto('http://localhost:5173/?projectId=1')
    mobile=touch.get_by_role('combobox',name='Viewing Project')
    expect(mobile).to_have_value('1')
    mobile.tap()
    mobile.select_option(str(large))
    touch.keyboard.press('Escape')
    expect(touch).to_have_title(name)
    expect(touch).to_have_url(f'http://localhost:5173/?projectId={large}')
    expect(mobile.locator('option:checked')).to_have_text(f'#{large} — {name}')
    assert touch.evaluate('document.documentElement.scrollWidth<=innerWidth')
    close_touch(touch)
    print('Nonconsecutive IDs, numeric values, server ordering, mouse/touch picker, long X-Ray name, 320px, rename and exact-title reload passed')
    assert not errors,errors
    browser.close()
