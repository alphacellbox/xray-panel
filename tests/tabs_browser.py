"""Three tabs of the intercepted local panel, using disposable projects only."""
import os
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from playwright.sync_api import expect
from phone_zoom import pinch, check_layout


def check_tabs(page, mcp, intercept):
    expect.set_options(timeout=11000)
    home='http://localhost:5173/'
    generic='X-Ray Panel · Job board'
    context=page.context
    names={1:'Default Project'}
    jobs={}
    errors=[]
    posts=[]
    def url(project):return f'{home}?projectId={project}'
    def picker(tab):return tab.get_by_role('combobox',name='Viewing Project')
    def menu(tab):return tab.get_by_role('button',name='Project actions',exact=True)
    def opener(tab):return tab.get_by_role('menuitem',name='Open in new tab',exact=True)
    def card(tab,project):return tab.locator(f'article[data-job="{jobs[project]}"]')
    def watch(tab):
        tab.set_default_timeout(11000)
        tab.on('pageerror',lambda e:errors.append(str(e)))
        tab.on('dialog',lambda dialog:dialog.accept())
    context.on('page',watch)
    context.on('request',lambda r:posts.append(r.url) if r.method=='POST' else None)
    def assert_view(tab,project):
        expect(tab).to_have_url(url(project))
        expect(tab).to_have_title(names[project])
        expect(picker(tab)).to_have_value(str(project))
        expect(picker(tab).locator('option:checked')).to_have_text(f'#{project} — {names[project]}')
        expect(card(tab,project).locator('h3')).to_have_text('Work for '+names[project])
        for other in jobs:
            if other!=project:expect(card(tab,other)).to_have_count(0)
    def switch(tab,project):
        picker(tab).select_option(str(project))
        assert_view(tab,project)
    def check_reconnect(tab,project):
        tab.route('**/api/board*',lambda r:r.fulfill(status=503,body='Temporary outage'),times=1)
        expect(tab.locator('main > .error')).to_contain_text('Panel offline')
        expect(tab.locator('button.access')).to_be_disabled()
        with tab.expect_request(lambda r:urlsplit(r.url).path=='/api/board') as retry:
            expect(tab.locator('main > .error')).to_have_count(0)
        assert parse_qs(urlsplit(retry.value.url).query)=={'projectId':[str(project)]}
        assert_view(tab,project)
    def decide(tab,proposal,answer='Approve'):
        rid=proposal['requestId']
        item=tab.locator(f'[data-request="{rid}"]')
        item.locator('summary').click()
        item.get_by_role('button',name=answer,exact=True).click()
        expect(item).to_have_count(0)
        receipt=mcp('get_request',dict(id=rid))
        assert receipt['state']==('approved' if answer=='Approve' else 'rejected'),receipt
        assert posts[-1].endswith(f"/requests/{rid}/{answer.lower()}?projectId={receipt['projectId']}")
        return receipt
    def edit(tab,project,text):
        item=card(tab,project)
        item.locator('.job-card__expand').click()
        expect(item.locator('.work-plans')).to_be_visible()
        item.get_by_role('button',name='Edit plan',exact=True).click()
        form=item.locator('.work-editor')
        form.locator('textarea').fill(text)
        return form
    def snapshot(tab,label):
        if 'PANEL_TEST_EVIDENCE' in os.environ:
            tab.screenshot(path=Path(os.environ['PANEL_TEST_EVIDENCE'])/f'tabs-{label}.png',animations='disabled')

    proposals=[mcp('create_project',dict(name=name)) for name in ['Second X-Ray','Third project']]
    page.goto(home)
    expect(page).to_have_url(url(1))
    for proposal in proposals:decide(page,proposal)
    names.update({p['id']:p['name'] for p in mcp('list_projects',{})})
    two,three=sorted(k for k in names if k!=1)
    proposals={pid:mcp('create_job',dict(projectId=pid,title='Work for '+name,plan=f'Plan {pid}')) for pid,name in names.items()}
    for pid,proposal in proposals.items():jobs[pid]=decide(page,proposal)['jobId']
    decide(page,mcp('add_job_note',dict(id=jobs[1],kind='discovery',text='Keep this filter')))
    assert_view(page,1)
    expect(page.get_by_text('Open in new tab',exact=True)).to_have_count(0)
    page.locator('button.discovery').click()
    draft=edit(page,1,'Do not overwrite this draft')
    page.set_viewport_size(dict(width=1250,height=580))
    page.evaluate('scrollTo(0,48)')
    y=page.evaluate('scrollY')
    assert y>0
    menu(page).click()
    expect(opener(page)).to_be_visible()
    expect(page.get_by_text('Open in new tab',exact=True)).to_have_count(1)
    assert opener(page).evaluate("el=>el.closest('[role=menu]').id==='project-menu'")
    with context.expect_page() as opened:
        opener(page).click()
    other=opened.value
    assert_view(other,1)
    assert other.evaluate('window.opener===null')
    expect(other.locator('.work-editor')).to_have_count(0)
    expect(other.locator('button.discovery')).to_have_attribute('aria-pressed','false')
    expect(page.get_by_text('Open in new tab',exact=True)).to_have_count(0)
    expect(menu(page)).to_be_focused()
    start=len(posts)
    picker(other).focus()
    other.keyboard.press('ArrowDown')
    assert_view(other,two)
    expect(picker(other)).to_be_focused()
    third=context.new_page()
    third.goto(url(three))
    assert_view(third,three)
    assert len(context.pages)==3
    for tab,pid in [(page,1),(other,two),(third,three)]:
        assert_view(tab,pid)
        snapshot(tab,str(pid))
    expect(page.locator('button.discovery')).to_have_attribute('aria-pressed','true')
    expect(draft.locator('textarea')).to_have_value('Do not overwrite this draft')
    assert page.evaluate('scrollY')==y
    print('Three tabs, menu-only mouse open, exact titles, focused keyboard switch, original filter, draft and scroll passed')

    other.bring_to_front()
    other.reload()
    assert_view(other,two)
    other.go_back()
    assert_view(other,1)
    other.go_forward()
    assert_view(other,two)
    third.reload()
    assert_view(third,three)
    # Hold an actual response until the next keyboard selection has already rendered.
    other.evaluate('''id=>{
      const fetchNow=window.fetch
      window.fetch=async(...args)=>{
        const address=new URL(args[0],location.href)
        if(address.pathname==='/api/board' && address.search===`?projectId=${id}`){
          window.fetch=fetchNow
          const response=await fetchNow(...args)
          await new Promise(resolve=>{window.releaseOld=resolve})
          window.oldReleased=true
          return response
        }
        return fetchNow(...args)
      }
    }''',three)
    picker(other).focus()
    other.keyboard.press('ArrowDown')
    other.wait_for_function('typeof window.releaseOld==="function"')
    expect(other).to_have_url(url(three))
    expect(other).to_have_title(generic)
    expect(other.locator('article')).to_have_count(0)
    expect(picker(other)).to_be_focused()
    other.keyboard.press('ArrowUp')
    assert_view(other,two)
    other.evaluate('window.releaseOld()')
    other.wait_for_function('window.oldReleased')
    check_reconnect(other,two)
    for tab,pid in [(page,1),(other,two),(third,three)]:assert_view(tab,pid)
    assert len(posts)==start
    assert page.evaluate('scrollY')==y
    print('Reload, Back/Forward, late response, rapid keyboard switches, offline controls and complete scoped reconnect passed; zero selection POSTs')

    other.locator('button.access').click()
    access=other.get_by_role('dialog',name='AI permissions')
    expect(access).to_contain_text(names[two])
    access.get_by_role('button',name='Custom').click()
    access.get_by_label('Add ideas',exact=True).check()
    access.get_by_role('button',name='Save permissions').click()
    expect(other.locator('button.access')).to_contain_text('Custom')
    assert mcp('add_idea',dict(projectId=two,text='Only in the second tab'))['status']=='approved'
    pending=mcp('add_idea',dict(projectId=three,text='Only in the third tab'))
    for tab in [page,other,third]:
        expect(tab.locator(f'[data-request="{pending["requestId"]}"] summary')).to_contain_text(names[three])
    decide(other,pending)
    for tab,pid in [(page,1),(other,two),(third,three)]:
        assert_view(tab,pid)
        expect(tab.locator('.pending')).to_have_count(0)
        expect(tab.locator('button.idea b')).to_have_text('0' if pid==1 else '1')
        expect(tab.locator('button.access')).to_contain_text('Custom' if pid==two else 'Ask each time')
    assert [idea['text'] for idea in mcp('list_ideas',dict(projectId=three))]==['Only in the third tab']
    expect(draft.locator('textarea')).to_have_value('Do not overwrite this draft')
    other.locator('button.idea').click()
    expect(other.locator('.idea-card h3')).to_have_text('Only in the second tab')
    other.locator('.idea-card').get_by_role('button',name='Delete',exact=True).click()
    other.get_by_role('button',name='Deleted (1)').click()
    other.get_by_role('button',name='Undo delete').click()
    other.get_by_role('button',name='Active (1)').click()
    expect(other.locator('.idea-card h3')).to_have_text('Only in the second tab')
    assert posts[-1].endswith(f'/undo?projectId={two}')
    other.get_by_role('button',name='All jobs').click()
    form=edit(other,two,'Revised second plan')
    form.get_by_role('button',name='Save plan').click()
    expect(form).to_have_count(0)
    other.get_by_role('button',name='History & undo').click()
    history=other.locator('.history')
    expect(history).to_contain_text('Revised second plan')
    expect(history).not_to_contain_text(names[1])
    expect(history).not_to_contain_text(names[three])
    history.locator('summary').first.click()
    history.get_by_role('button',name='Undo change').click()
    expect(card(other,two).locator('.job-card__detail-text')).to_have_text(f'Plan {two}')
    assert posts[-1].endswith(f'/undo?projectId={two}')
    assert [p['id'] for p in mcp('list_projects',{}) if p['viewing']]==[1]
    print('Per-project permissions, global approvals, cross-project decision receipt, history, activity, plan edit and two scoped undos passed')

    switch(third,1)
    peer=edit(third,1,'Saved from tab three')
    peer.get_by_role('button',name='Save plan').click()
    expect(peer).to_have_count(0)
    expect(draft).to_contain_text('The saved plan changed')
    expect(draft.get_by_role('button',name='Save plan')).to_be_disabled()
    expect(draft.locator('textarea')).to_have_value('Do not overwrite this draft')
    expect(page.locator('button.discovery')).to_have_attribute('aria-pressed','true')
    draft.get_by_role('button',name='Cancel').click()
    page.reload()
    assert_view(page,1)
    expect(card(page,1)).to_contain_text('Saved from tab three')
    assert_view(other,two)
    print('Same-project live save, disabled stale edit, preserved original draft and reload passed')

    switch(third,three)
    switch(other,three)
    menu(third).click()
    third.get_by_role('menuitem',name='Delete project',exact=True).click()
    third.get_by_role('dialog',name='Delete project').get_by_role('button',name='Delete project').click()
    assert_view(third,1)
    expect(other.locator('.project-row [role=alert]')).to_contain_text(f'Project #{three} is unavailable')
    assert_view(page,1)
    start=len(posts)
    for link,message in [(url(three),'unavailable'),(url('bad'),'Invalid project link'),(url(999999),'unavailable'),(url(1)+'&projectId=2','Invalid project link')]:
        other.goto(link)
        expect(other.locator('.project-row [role=alert]')).to_contain_text(message)
        expect(other).to_have_url(link)
        expect(other).to_have_title(generic)
        expect(picker(other)).to_have_value('')
        expect(picker(other).locator('option:not(:disabled)')).to_have_count(2)
        expect(other.locator('article,.activity,.columns,button.access,.project-more')).to_have_count(0)
    switch(other,two)
    assert len(posts)==start
    # Reproduce a direct link after a project was deleted. This is #4 on a
    # fresh test database; other tests can advance the project sequence.
    name='Bookmarked project'
    linked=decide(page,mcp('create_project',dict(name=name)))['createdProjectId']
    names[linked]=name
    jobs[linked]=decide(page,mcp('create_job',dict(projectId=linked,title='Work for '+name,plan='Bookmarked plan')))['jobId']
    start=len(posts)
    third.bring_to_front()
    third.goto(url(linked))
    assert_view(third,linked)
    third.reload()
    assert_view(third,linked)
    check_reconnect(third,linked)
    assert_view(page,1)
    assert_view(other,two)
    assert len(posts)==start and [p['id'] for p in mcp('list_projects',{}) if p['viewing']]==[1]
    print(f'Bookmark #{linked} with default #1 passed initial load, reload and reconnect; other tabs unchanged, no writes')
    other.close()
    third.close()
    page.bring_to_front()
    menu(page).press('ArrowDown')
    page.keyboard.press('ArrowDown')
    page.keyboard.press('ArrowDown')
    expect(opener(page)).to_be_focused()
    with context.expect_page() as opened:page.keyboard.press('Enter')
    assert_view(opened.value,1)
    opened.value.close()
    touch=context.browser.new_context(viewport={'width':320,'height':780},is_mobile=True,has_touch=True,reduced_motion='reduce')
    touch.route('**/*',intercept)
    touch.on('page',watch)
    touch.on('request',lambda r:posts.append(r.url) if r.method=='POST' else None)
    mobile=touch.new_page()
    mobile.goto(url(two))
    menu(mobile).tap()
    assert opener(mobile).evaluate('el=>{const r=el.getBoundingClientRect();return r.left>=0 && r.right<=innerWidth && r.height>=32}')
    with touch.expect_page() as opened:opener(mobile).tap()
    assert_view(opened.value,two)
    assert_view(mobile,two)
    mobile.bring_to_front()
    saved='Saved from the phone layout'
    form=edit(mobile,two,saved)
    before_zoom=len(posts)
    form.evaluate("e=>e.scrollIntoView({block:'center'})")
    pinch(mobile,.4)
    check_layout(mobile,40,2)
    pinch(mobile,3)
    check_layout(mobile,120,1)
    expect(form.locator('textarea')).to_have_value(saved)
    expect(mobile.locator('dialog[open]')).to_have_count(0)
    assert len(posts)==before_zoom
    form.get_by_role('button',name='Save plan').tap()
    expect(form).to_have_count(0)
    expect(card(opened.value,two)).to_contain_text(saved)
    mobile.reload()
    assert_view(mobile,two)
    check_layout(mobile,100,1)
    expect(card(mobile,two)).to_contain_text(saved)
    assert mcp('list_jobs',dict(projectId=two))[0]['plan']==saved
    assert mcp('list_jobs',dict(projectId=1))[0]['plan']=='Saved from tab three'
    proposal=mcp('add_job_note',dict(id=jobs[1],kind='discovery',text='Approved on a phone-sized screen'))
    decide(mobile,proposal)
    assert_view(mobile,two)
    assert_view(page,1)
    assert [p['id'] for p in mcp('list_projects',{}) if p['viewing']]==[1]
    print('Mobile touch save, second-tab update, reload and cross-project approval preserved project selection and unrelated plans')
    touch.close()
    assert not errors,errors
    print('Deleted, unknown, invalid and ambiguous project recovery, disabled writes and menu-only keyboard and touch opening passed')
