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
    browser=p.chromium.launch(headless=False,args=['--window-position=20,20'])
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
    mcp('add_idea',dict(text='Global search'))
    approve()
    expect(page.locator('button.idea b')).to_have_text('1')
    page.locator('button.idea').click()
    expect(page.locator('.idea-card h3')).to_have_text('Global search')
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
    page.locator('.planned article h3').drag_to(page.locator('.paused .empty'))
    expect(page.locator('.paused article')).to_have_count(1)
    assert mcp('list_jobs',dict(status='paused'))[0]['id']==job
    page.reload(wait_until='domcontentloaded')
    expect(page.locator('.paused .job-card__badge').first).to_have_text('On pause')
    expect(page.locator('.selected-count')).to_have_text('1 selected')
    page.locator('.paused .job-card__expand').click()
    expect(page.locator('.status-choice select')).to_have_value('paused')
    mcp('update_job_status',dict(id=job,status='inprogress'))
    approve()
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
    mcp('add_blocker',dict(id=job,text='Second blocker'))
    approve()
    page.locator('button.workaround').click()
    expect(page.locator('.problem')).to_have_count(2)
    expect(page.locator('.problem').last.locator('.attempt')).to_have_count(0)
    expect(page.locator('.blocked article')).to_have_count(1)
    page.locator('.job-card__expand').click()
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
    expect(page.locator('.inprogress .resolution')).to_have_count(2)
    expect(page.locator('.inprogress .problem').last.locator('.resolution')).to_contain_text('Fixed directly')
    expect(page.locator('.problem').first.locator('.outcome-trail')).to_contain_text('partial')
    expect(page.locator('.problem').last.locator('.attempt')).to_have_count(0)
    expect(page.locator('.job-card__expand')).to_have_attribute('aria-expanded','false')
    page.get_by_role('button',name='All jobs',exact=False).click()
    for kind in ['blocker','resolved','workaround']:
        page.locator('button.'+kind).click()
        expect(page.locator('.inprogress article')).to_have_count(1)
        expect(page.locator('.problem .attempt')).to_contain_text('Synthetic attempt')
    expect(page.locator('.filter[aria-pressed=true]')).to_have_count(3)
    page.locator('button.missing').click()
    expect(page.locator('article')).to_have_count(0)
    page.locator('button.missing').click()
    expect(page.locator('article')).to_have_count(1)
    page.get_by_role('button',name='Clear filters').click()
    expect(page.locator('.filter[aria-pressed=true]')).to_have_count(1)
    page.set_viewport_size(dict(width=360,height=820))
    assert page.evaluate('document.documentElement.scrollWidth<=innerWidth')
    page.get_by_role('button',name='All jobs',exact=False).click()
    print('drag, linked attempts, outcome and explicit resolution passed')
    expect(page.locator('button.missing + button.finished b')).to_have_text('0')
    page.locator('button.finished').click()
    expect(page.locator('article')).to_have_count(0)
    mcp('update_job_status',dict(id=job,status='done'))
    approve()
    expect(page.locator('button.finished b')).to_have_text('1')
    expect(page.locator('.done article')).to_have_count(1)
    page.locator('button.idea').click()
    picker.select_option(label='Second')
    expect(page.locator('button.idea b')).to_have_text('0')
    page.locator('button.idea').click()
    page.get_by_label('New idea').fill('Another idea')
    page.get_by_role('button',name='Add idea',exact=True).click()
    expect(page.locator('.idea-card h3')).to_have_text('Another idea')
    assert mcp('list_jobs',{})==[]
    assert not errors,errors
    print('projects, selections, move removal, standalone Ideas and Finished passed')
    browser.close()
