"""One Overview and a second board, both intercepted by the disposable panel fixture."""
import os
from pathlib import Path
from playwright.sync_api import expect
from urllib.parse import unquote


def tab_icon(tab):
    icon=tab.locator('link[rel="icon"]')
    expect(icon).to_have_count(1)
    return icon.evaluate('''async el=>{
        const img=new Image(); img.src=el.href; await img.decode();
        const canvas=document.createElement('canvas'); canvas.width=canvas.height=16;
        const ctx=canvas.getContext('2d'); ctx.drawImage(img,0,0,16,16);
        const pixels=new Uint32Array(ctx.getImageData(0,0,16,16).data.buffer);
        if(new Set(pixels).size<3 || pixels.filter(Boolean).length<180) throw Error('Empty tab icon');
        return el.getAttribute('href');
    }''')


def check_zoom(page,card,snapshot):
    dialog=page.locator('dialog.job-zoom')
    zoom=card.locator('.job-card__zoom')
    close=dialog.get_by_role('button',name='Close',exact=True)
    expect(page.locator('.overview-card input[type=checkbox], .overview-card [aria-checked], .selected-count')).to_have_count(0)
    expect(dialog).to_have_count(0)
    for width,height in ((360,720),(1440,900)):
        page.set_viewport_size(dict(width=width,height=height))
        assert page.evaluate('visualViewport.scale===1 && devicePixelRatio===1')
        for trigger in (zoom,card.locator('h3')):
            trigger.evaluate('e=>scrollBy(0,e.getBoundingClientRect().top-80)')
            origin=page.evaluate('[scrollX,scrollY]')
            assert origin[1]>0
            trigger.click()
            expect(close).to_be_focused()
            expect(page).to_have_title('Overview')
            expect(dialog.locator('.overview-project')).to_have_text('Mobile')
            expect(dialog.locator('.job-zoom__status')).to_have_text('inprogress',ignore_case=True)
            expect(dialog.locator('.work-plans')).to_contain_text('Original scope')
            expect(dialog.locator('.work-events')).to_contain_text('Source evidence 30')
            expect(dialog.locator('.job-card__detail-text')).to_contain_text('End of plan')
            expect(dialog.locator('.job-ideas li')).to_contain_text('Try a smaller layout')
            expect(dialog.locator('.job-progress [data-gap]')).to_have_count(2)
            for needle in ('Missing rows','archive.csv','Later review','4 of 5 rows','Estimate history'):
                expect(dialog.locator('.job-progress')).to_contain_text(needle)
            for needle in ('Source unavailable','Read cached rows','Source project evidence'):
                expect(dialog.get_by_role('region',name='Notes and blockers')).to_contain_text(needle)
            expect(dialog.get_by_role('button',name='Remove from Overview')).to_be_visible()
            expect(dialog.get_by_role('button',name='Mark Done')).to_be_enabled()
            size=dialog.bounding_box()
            assert size['width']>=width*.9 and size['height']>=height*.9,size
            assert dialog.evaluate('e=>e.scrollHeight>e.clientHeight && getComputedStyle(e).overflowY==="auto"')
            if trigger is zoom:snapshot(f'zoom-{width}',full=False)
            dialog.get_by_role('button',name='Older updates').click()
            expect(dialog.locator('.work-events')).to_contain_text('Source evidence 0')
            last=dialog.locator('.work-events > div').last
            last.evaluate('e=>e.scrollIntoView({block:"center"})')
            expect(last).to_be_in_viewport()
            expect(close).to_be_in_viewport(ratio=1)
            overflow=dialog.evaluate('''e=>[e,...e.querySelectorAll('*')].filter(x=>x.clientWidth>0 &&
              x.scrollWidth>x.clientWidth+1 && !x.matches('select,option,textarea')).map(x=>x.className)''')
            assert not overflow,overflow[:8]
            if trigger is zoom:
                close.click()
                expect(zoom).to_be_focused()
            else:
                page.keyboard.press('Escape')
                expect(card).to_be_focused()
            expect(dialog).to_have_count(0)
            assert page.evaluate('[scrollX,scrollY]')==origin
            expect(page.locator('.overview-picker > button')).to_contain_text('2 selected')
    text=card.locator('.job-card__detail-text')
    text.evaluate('e=>scrollBy(0,e.getBoundingClientRect().top-80)')
    box=text.bounding_box()
    page.mouse.move(box['x']+2,box['y']+8)
    page.mouse.down()
    page.mouse.move(box['x']+94,box['y']+8,steps=12)
    page.mouse.up()
    assert len(page.evaluate('getSelection().toString()'))>4
    expect(dialog).to_have_count(0)
    page.evaluate('getSelection().removeAllRanges()')
    card.locator('h3').drag_to(page.locator('.overview-view h2'))
    expect(dialog).to_have_count(0)
    page.evaluate('getSelection().removeAllRanges()')
    page.set_viewport_size(dict(width=1250,height=860))


def check_overview(page,mcp):
    expect.set_options(timeout=12000)
    ids={p['name']:p['id'] for p in mcp('list_projects',{})}
    second,third=ids['Mobile'],ids['Outside']
    def url(pid):return f'http://localhost:5173/?projectId={pid}'
    def jobs(pid):return {j['title']:j['id'] for j in mcp('list_jobs',{'projectId':pid})}
    first=jobs(1)
    a,b,later,blocked=first['Work'],jobs(second)['Work'],first['Fixture'],first['Check input']
    manual,excluded=jobs(third)['Fixture'],jobs(third)['Work']
    def button(item,name):return item.get_by_role('button',name=name,exact=True)
    def project(name):return page.get_by_role('checkbox',name=name,exact=True)
    def card(job):return page.locator(f'.overview-card[data-job="{job}"]')
    def source(job):return other.locator(f'article[data-job="{job}"]')
    def open_source(pid):
        other.bring_to_front()
        other.goto(url(pid))
    def move(job,column,target):
        other.bring_to_front()
        with other.expect_response(lambda res:res.url.endswith(f'/api/jobs/{job}/action') and res.request.method=='POST') as saved:
            source(job).locator('h3').drag_to(other.locator(f'.col.{column} {target}'))
        assert saved.value.status==200,(column,saved.value.status)
        expect(other.locator(f'.col.{column} article[data-job="{job}"]')).to_be_visible()
        page.bring_to_front()
    def select():
        button(page,'Overview').click()
        expect(page).to_have_title('Overview')
        assert tab_icon(page)=='/favicon.svg'
    picker=page.locator('.overview-picker > button')
    menu=page.get_by_role('group',name='Overview projects')
    def open_menu(count):
        expect(picker).to_have_attribute('aria-expanded','false')
        expect(picker).to_contain_text(f'{count} selected')
        expect(menu).to_have_count(0)
        expect(page.locator('.overview-view > .col-head')).not_to_contain_text('Default Project')
        picker.click()
        expect(menu.get_by_role('checkbox')).to_have_count(84)
        assert menu.evaluate('e=>e.scrollHeight>e.clientHeight && e.clientHeight<=innerHeight*.56 && e.scrollWidth<=e.clientWidth+1')
        project('LongName'*12).evaluate('e=>e.scrollIntoView({block:"nearest",behavior:"instant"})')
        assert menu.evaluate('e=>e.scrollTop>0')
        expect(project('LongName'*12)).to_be_in_viewport()
    def close_menu():
        page.keyboard.press('Escape')
        expect(picker).to_be_focused()
        expect(menu).to_have_count(0)
    def expect_cards(*wanted):
        expect(page.locator('.overview-view .idea-grid')).to_have_count(1)
        expect(page.locator('.overview-card')).to_have_count(len(wanted))
        for job in wanted:expect(card(job)).to_have_count(1)
        expect(card(excluded)).to_have_count(0)
        expect(page.locator('.columns')).to_have_count(0)
    def send(job):
        other.bring_to_front()
        item=source(job)
        item.locator('.job-card__expand[aria-expanded=false]').click()
        button(item,'Send to Overview').click()
        expect(button(item,'Sent to Overview')).to_be_disabled()
        page.bring_to_front()
    def snapshot(name,full=True):
        if os.environ.get('PANEL_TEST_EVIDENCE'):
            page.screenshot(path=Path(os.environ['PANEL_TEST_EVIDENCE'])/f'overview-{name}.png',animations='disabled',full_page=full)
    page.goto(url(1))
    expect(page).to_have_title('Default Project')
    default_icon=tab_icon(page)
    assert '>DP</text>' in unquote(default_icon)
    other=page.context.new_page()
    page.bring_to_front()
    errors=[]
    other.on('pageerror',lambda e:errors.append(str(e)))
    page.route('**/api/overview',lambda route:route.fulfill(status=503,body='Temporary outage'),times=1)
    select()
    expect(page.locator('.overview-view [role=alert]')).to_contain_text('Could not refresh Overview')
    expect(page.locator('.overview-card')).to_have_count(0)
    button(page,'Retry').click()
    open_menu(0)
    project('Extra project 80').click()
    expect(project('Extra project 80')).to_be_checked()
    expect(picker).to_contain_text('1 selected')
    project('Extra project 80').click()
    expect(project('Extra project 80')).not_to_be_checked()
    expect(project('Default Project')).not_to_be_checked()
    project('Default Project').click()
    expect(project('Default Project')).to_be_checked()
    expect_cards(a,blocked)
    project('Mobile').click()
    expect(project('Mobile')).to_be_checked()
    expect_cards(a,b,blocked)
    expect(project('Outside')).not_to_be_checked()
    expect(picker).to_contain_text('2 selected')
    snapshot('picker')
    close_menu()
    open_menu(2)
    picker.click()
    expect(menu).to_have_count(0)
    open_menu(2)
    page.locator('.overview-view h2').click()
    expect(menu).to_have_count(0)
    expect(page.locator('.filter.overview')).to_have_attribute('aria-pressed','true')
    select_board=page.locator('.filter.overview')
    select_board.click()
    expect(page).to_have_title('Default Project')
    assert tab_icon(page)==default_icon
    select()
    expect_cards(a,b,blocked)
    expect(card(b).locator('.job-card__index')).to_have_text(f'#{b}')
    expect(card(b).locator('.overview-project')).to_have_text('Mobile')
    expect(card(b).locator('.job-card__badge').first).to_have_text('Inprogress',ignore_case=True)
    expect(button(card(blocked),'Mark Done')).to_be_disabled()
    expect(card(blocked)).to_contain_text('workaround')
    open_source(second)
    expect(other).to_have_title('Mobile')
    mobile_icon=tab_icon(other)
    assert mobile_icon!=default_icon and '>M</text>' in unquote(mobile_icon)
    expect(page).to_have_title('Overview')
    assert tab_icon(page)=='/favicon.svg'
    # Compare the rendered job sections with the actual source card, including
    # the open and resolved gaps, before modifying any original fixture job.
    peer=card(b)
    for tab,item in ((other,source(b)),(page,peer)):
        tab.bring_to_front()
        item.locator('.job-card__expand').click()
        item.locator('.job-progress summary').click()
        item.locator('.work-plans summary').click()
        item.locator('.work-events summary').click()
        expect(item.locator('.work-events')).to_contain_text('Source evidence 30')
        expect(item.locator('.job-ideas li')).to_contain_text('Try a smaller layout')
        expect(item.get_by_text('Try a smaller layout',exact=True)).to_have_count(1)
        expect(item.locator('[data-gap]')).to_have_count(2)
    for selector in ('.job-card__heading','.work-summary','.job-progress','.job-card__meta','.job-card__details'):
        actual=peer.locator(selector).inner_text()
        expected=source(b).locator(selector).inner_text()
        assert actual==expected,(selector,actual[:200],expected[:200])
    assert set(source(b).locator('button').all_text_contents())<=set(peer.locator('button').all_text_contents())
    check_zoom(page,peer,snapshot)
    assert tab_icon(other)==mobile_icon
    dialog=page.locator('dialog.job-zoom')
    button(peer,'Edit plan').click()
    expect(peer.locator('.work-editor')).to_contain_text('Auto is on')
    peer.locator('.work-editor textarea').fill('Overview draft')
    button(peer,'Mark resolved').click()
    peer.get_by_label('Resolution').fill('Draft resolution')
    expect(dialog).to_have_count(0)
    peer.press('Enter')
    expect(dialog.locator('.work-editor textarea')).to_have_value('Overview draft')
    expect(dialog.get_by_label('Resolution')).to_have_value('Draft resolution')
    dialog.locator('.work-editor textarea').fill('Saved from Overview')
    dialog.get_by_label('Resolution').fill('Restored the source')
    page.keyboard.press('Escape')
    expect(peer.locator('.work-editor textarea')).to_have_value('Saved from Overview')
    expect(peer.get_by_label('Resolution')).to_have_value('Restored the source')
    peer.press('Space')
    button(dialog,'Move to project').click()
    expect(dialog.get_by_role('menu')).to_contain_text('Execution approval will end')
    expect(dialog.get_by_role('menuitem',name='Mobile',exact=True)).to_have_count(0)
    expect(dialog.get_by_role('menuitem',name='Default Project',exact=True)).to_have_count(1)
    page.keyboard.press('Escape')
    expect(dialog).to_be_visible()
    button(dialog,'Save plan').click()
    expect(dialog.locator('.job-card__detail-text')).to_have_text('Saved from Overview')
    # Read the original tab as a user would. Its existing card must update
    # through normal polling, with no reload or forced refresh.
    other.bring_to_front()
    expect(source(b).locator('.job-card__detail-text')).to_have_text('Saved from Overview')
    page.bring_to_front()
    assert mcp('check_execution',{'projectId':second,'jobId':b,'action':'edit'})['allowed']
    outcome=dialog.locator('.problem select')
    outcome.select_option('failed')
    expect(dialog.locator('.attempt.failed')).to_have_count(1)
    expect(button(dialog,'Mark Done')).to_be_disabled()
    outcome.select_option('successful')
    expect(dialog.locator('.attempt.successful')).to_have_count(1)
    expect(button(dialog,'Mark Done')).to_be_enabled()
    button(dialog,'Resolve').click()
    expect(dialog.locator('.resolution')).to_contain_text('Restored the source')
    other.bring_to_front()
    expect(source(b).locator('.resolution')).to_contain_text('Restored the source')
    page.bring_to_front()
    button(dialog,'Close').click()
    expect(peer.locator('.work-plans')).to_have_attribute('open','')
    peer.locator('.job-card__expand').click()
    peer.locator('.job-progress summary').click()
    expect(page).to_have_url(url(1))
    # Project choices advance the global revision. Start the other tab with the
    # saved choices, so the drag uses the latest revision even before its first poll.
    open_source(1)
    move(later,'inprogress','.col-head')
    expect_cards(a,b,blocked,later)
    button(card(b),'Mark Done').click()
    expect(card(b)).to_have_attribute('data-status','done')
    expect(page).to_have_url(url(1))
    open_source(second)
    expect(source(b)).to_contain_text('Done with 1 open gap')
    open_source(1)
    move(a,'done','.empty')
    expect(card(a)).to_have_attribute('data-status','done')
    expect(card(later)).to_have_attribute('data-status','inprogress')
    expect_cards(a,b,blocked,later)
    assert page.locator('.overview-card').evaluate_all('els => els.slice(0,3).every(el=>el.offsetTop===els[0].offsetTop)')
    snapshot('mixed')
    button(card(b),'Remove from Overview').click()
    expect_cards(a,blocked,later)
    page.reload()
    select()
    open_menu(2)
    expect(project('Mobile')).to_be_checked()
    close_menu()
    expect_cards(a,blocked,later)
    open_source(second)
    send(b)
    expect_cards(a,b,blocked,later)
    expect(card(b).locator('.job-card__badge').filter(has_text='Ideas · 1')).to_be_visible()
    for job,ideas in ((a,['Compare layouts','Review contrast']),(b,['Try a smaller layout'])):
        toggle=card(job).locator('.job-card__expand')
        toggle.click()
        expect(card(job).locator('.job-ideas li p')).to_have_text(ideas)
        toggle.click()
    open_source(third)
    send(manual)
    expect_cards(a,b,blocked,later,manual)
    expect(card(manual)).to_contain_text('Outside')
    expect(card(manual)).to_have_attribute('data-status','planned')
    page.set_viewport_size({'width':390,'height':844})
    expect(page.locator('.overview-view')).to_be_visible()
    open_menu(2)
    expect(project('Outside')).not_to_be_checked()
    project('Extra project 79').click()
    expect(picker).to_contain_text('3 selected')
    snapshot('picker-phone',full=False)
    project('Extra project 79').click()
    expect(picker).to_contain_text('2 selected')
    close_menu()
    assert page.evaluate('document.documentElement.scrollWidth <= innerWidth+1')
    assert page.locator('.overview-card').evaluate_all('els => els.every(el=>el.scrollWidth<=el.clientWidth+1)')
    snapshot('phone')
    button(card(manual),'Remove from Overview').click()
    expect_cards(a,b,blocked,later)
    other.bring_to_front()
    expect(button(source(manual),'Send to Overview')).to_be_enabled()
    button(source(manual),'Send to Overview').click()
    page.bring_to_front()
    expect_cards(a,b,blocked,later,manual)
    expect(source(manual)).to_be_visible()
    assert not errors,errors
    other.close()
    print('Overview: 84 projects, source parity, gaps, both Done paths, source edits and blockers, reload, visibility, tab identity, zoom and phone layout passed')
