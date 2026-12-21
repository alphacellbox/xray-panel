"""Real browser interactions against the disposable PanelTest server only."""
from uuid import uuid4
from playwright.sync_api import expect


def check_zoom(page, mcp):
    expect.set_options(timeout=10000)
    url='http://localhost:5173/'
    writes=[]
    retired=[]
    def observe(request):
        if '/api/selection' in request.url:
            retired.append(request.url)
        if request.method!='GET':
            writes.append(request.url)
    page.on('request',observe)
    page.goto(url)
    page.locator('button.access').click()
    permissions=page.get_by_role('dialog',name='AI permissions')
    permissions.get_by_role('button',name='Custom',exact=True).click()
    expect(permissions.get_by_label('Add ideas',exact=True)).to_be_visible()
    expect(permissions).not_to_contain_text('Clear selection')
    permissions.get_by_role('button',name='Full',exact=True).click()
    permissions.get_by_role('button',name='Save permissions').click()
    expect(page.locator('button.access')).to_contain_text('Full')

    def approved(operation,**args):
        result=mcp(operation,args)
        assert result['status']=='approved',(operation,result)
        return result

    dest=approved('create_project',name='Destination')['createdProjectId']
    title='Check invoice totals '+('ABC123'*12)
    word='abcdefghij'*32
    plan='Review all invoice rows.\n'+('Compare the value with the subtotal.\n'*18)+word+'\nEnd of saved plan.'
    job=approved('create_job',title=title,plan='Initial invoice check')['jobId']
    def activity():
        return mcp('get_job_activity',dict(id=job))
    def allowed():
        return mcp('check_execution',dict(jobId=job,action='edit'))['allowed']
    approved('edit_job',id=job,plan=plan,planRevision=activity()['planRevision'])
    pending=mcp('update_job_status',dict(id=job,status='inprogress'))
    assert pending['status']=='pending'
    page.locator('.pending summary').click()
    page.get_by_role('button',name='Approve',exact=True).click()
    expect(page.locator('.pending')).to_have_count(0)
    assert allowed()
    blocker=approved('add_blocker',id=job,text='Invoice missing '+word)['requestId']
    approved('add_workaround',id=job,blockerId=str(blocker),text='Run import again '+word,outcome='partial')
    approved('add_job_note',id=job,kind='discovery',text='Reference '+word+' found')
    approved('add_gap',id=job,text='Missing date '+word,importance='low',reason='other',evidence='rows.csv',measured='9/10 rows')
    approved('set_job_progress',id=job,percent=90,reason='One record pending',counted='Nine rows verified')
    revision=activity()['revision']
    for index in range(31):
        revision=approved('report_job_activity',id=job,revision=revision,eventId=str(uuid4()),kind='step',
                          step=f'Batch {index} checked',next='Compare invoices')['activityRevision']
    evidence='Reconciled '+word[:250]
    approved('report_job_activity',id=job,revision=revision,eventId=str(uuid4()),kind='milestone',
             step='Totals checked',completed='Reconciled invoice totals',evidence=evidence,next='Request the missing invoice')
    page.reload()
    card=page.locator(f'.job-card[data-job="{job}"]')
    button=card.get_by_role('button',name=f'Zoom in on job #{job}',exact=True)
    dialog=page.locator('dialog.job-zoom')
    close=dialog.get_by_role('button',name='Close',exact=True)

    def check_card_width(target):
        original=page.viewport_size
        try:
            # The 300px card needs 346px of page content including both gutters.
            # Desktop scrollbars reserve space; mobile overlay scrollbars do not.
            page.set_viewport_size(dict(width=346,height=720))
            expect(target.locator('.job-card__heading p')).to_be_visible()
            scrollbar=page.evaluate('innerWidth-document.documentElement.clientWidth')
            if scrollbar:
                page.set_viewport_size(dict(width=346+scrollbar,height=720))
            assert page.evaluate('document.documentElement.clientWidth')==346
            layout=target.evaluate('''card=>{
                const rect=selector=>card.querySelector(selector).getBoundingClientRect();
                const title=rect('h3'), preview=rect('.job-card__heading p'), zoom=rect('.job-card__zoom');
                const h=card.querySelector('h3');
                return {width:card.getBoundingClientRect().width, text:title.width,
                    aligned:title.x===preview.x && title.width===preview.width && title.x===rect('.job-card__meta').x,
                    below:title.top>=Math.max(zoom.bottom,rect('.job-card__index').bottom),
                    fits:h.scrollHeight<=h.clientHeight+1 && card.scrollWidth<=card.clientWidth+1,
                    font:getComputedStyle(h).fontSize};
            }''')
            assert layout['width']==300 and layout['text']>=270 and layout['font']=='14px',layout
            assert layout['aligned'] and layout['below'] and layout['fits'],layout
            print(f"Card: {layout['width']}px, text: {layout['text']}px, scrollbar: {scrollbar}px")
        finally:
            page.set_viewport_size(original)

    expect(card.locator('.work-summary')).to_contain_text('Totals checked')
    check_card_width(card)
    for name in ('blocker','workaround'):
        page.locator('button.'+name).click()
    expect(page.locator('.match-summary')).to_contain_text('1 of 1')
    expect(page.locator('.columns input[type=checkbox], .columns [aria-checked], .selected-count')).to_have_count(0)
    expect(page.locator('.columns,.filters').get_by_role('button',name='Select',exact=False)).to_have_count(0)
    # Keep even a tall desktop viewport scrollable and verify the expanded card survives closing.
    card.locator('.job-card__expand').click()
    expect(card.locator('.job-card__detail-text')).to_have_text(plan)
    expect(dialog).to_have_count(0)
    writes.clear()

    def board_position():
        return page.evaluate('[scrollX,scrollY]')

    def check_width():
        overflow=dialog.evaluate('''view => [view, ...view.querySelectorAll('*')].filter(e =>
            e.clientWidth>0 && e.scrollWidth>e.clientWidth+1 && !e.matches('select,option,textarea') &&
            e.getClientRects().length).map(e=>[e.tagName,e.className,e.clientWidth,e.scrollWidth])''')
        assert not overflow,overflow[:8]
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')

    for width,height in ((360,720),(1280,720),(1680,960)):
        page.set_viewport_size(dict(width=width,height=height))
        assert page.evaluate('visualViewport.scale===1 && devicePixelRatio===1')
        for trigger in (button,card.locator('h3')):
            trigger.evaluate('e=>scrollBy(0,e.getBoundingClientRect().top-80)')
            original=board_position()
            assert original[1]>0
            trigger.click()
            expect(dialog).to_be_visible()
            expect(dialog).to_have_accessible_name(title)
            expect(close).to_be_focused()
            expect(dialog.locator('.job-zoom__status')).to_contain_text('Inprogress',ignore_case=True)
            expect(dialog.locator('.work-plans')).to_contain_text('Initial invoice check')
            expect(dialog.locator('.work-events')).to_contain_text(evidence)
            expect(dialog.locator('.work-events')).to_contain_text('Reconciled invoice totals')
            expect(dialog.locator('.work-summary')).to_contain_text('Request the missing invoice')
            assert dialog.locator('.job-card__detail-text').text_content()==plan
            for text in ('Missing date '+word,'90%','Nine rows verified','rows.csv','Estimate history','One record pending'):
                expect(dialog.locator('.job-progress')).to_contain_text(text)
            for text in ('Invoice missing '+word,'Run import again '+word,'Reference '+word+' found'):
                expect(dialog.get_by_role('region',name='Notes and blockers')).to_contain_text(text)
            for field in ('.job-card__detail-text','.problem','.work-events p','.job-progress .entry'):
                assert dialog.locator(field).first.evaluate('e=>parseFloat(getComputedStyle(e).fontSize)>=16'),field
            dimensions=dialog.bounding_box()
            assert dimensions['width']>=width*.90 and dimensions['height']>=height*.90,dimensions
            assert dialog.evaluate('e=>e.scrollHeight>e.clientHeight && getComputedStyle(e).overflowY==="auto"')
            columns=dialog.locator('.job-zoom__columns').evaluate('e=>getComputedStyle(e).gridTemplateColumns.split(" ").length')
            assert columns==(1 if width<900 else 2)
            check_width()
            dialog.get_by_role('button',name='Older updates').click()
            expect(dialog.locator('.work-events')).to_contain_text('Batch 0 checked')
            for field in ('.job-card__notes p','.job-progress .entry','.work-events > div'):
                last=dialog.locator(field).last
                last.evaluate('e=>e.scrollIntoView({block:"center"})')
                expect(last).to_be_in_viewport()
                expect(close).to_be_in_viewport(ratio=1)
            dialog.evaluate('e=>e.scrollTop=e.scrollHeight')
            assert dialog.evaluate('e=>Math.abs(e.scrollHeight-e.scrollTop-e.clientHeight)<=1')
            check_width()
            if trigger is button:
                close.click()
                expect(button).to_be_focused()
            else:
                page.keyboard.press('Escape')
                expect(card).to_be_focused()
            expect(dialog).to_have_count(0)
            assert board_position()==original,(original,board_position())
            expect(page.locator('.match-summary')).to_contain_text('1 of 1')
        print(f'{width}x{height} at 100%: button and card, all sections, older activity, wrapping, focus and scroll passed')

    card.locator('.job-progress summary').click()
    card.locator('.work-plans summary').click()
    expect(dialog).to_have_count(0)
    # A real mouse selection across plan text must leave the text selected and the job in place.
    text=card.locator('.job-card__detail-text')
    text.evaluate('e=>scrollBy(0,e.getBoundingClientRect().top-80)')
    box=text.bounding_box()
    page.mouse.move(box['x']+3,box['y']+9)
    page.mouse.down()
    page.mouse.move(box['x']+90,box['y']+9,steps=12)
    page.mouse.up()
    assert len(page.evaluate('getSelection().toString()'))>4
    expect(dialog).to_have_count(0)
    page.evaluate('getSelection().removeAllRanges()')
    card.get_by_role('button',name='Edit plan').click()
    card.locator('.work-editor textarea').fill('Board plan draft')
    card.get_by_role('button',name='Mark resolved').click()
    card.get_by_label('Resolution').fill('Board resolution draft')
    expect(dialog).to_have_count(0)
    card.press('Enter')
    expect(close).to_be_focused()
    expect(dialog.locator('.work-editor textarea')).to_have_value('Board plan draft')
    expect(dialog.get_by_label('Resolution')).to_have_value('Board resolution draft')
    dialog.locator('.work-editor textarea').fill('Changed in large view')
    dialog.get_by_label('Resolution').fill('Found missing invoice')
    page.keyboard.press('Escape')
    expect(card).to_be_focused()
    expect(card.locator('.work-editor textarea')).to_have_value('Changed in large view')
    expect(card.get_by_label('Resolution')).to_have_value('Found missing invoice')
    expect(card.locator('.work-plans')).to_have_attribute('open','')
    card.press('Space')
    move=dialog.get_by_role('button',name='Move to project')
    move.click()
    expect(dialog.get_by_role('menuitem',name='Destination')).to_be_focused()
    page.keyboard.press('Escape')
    expect(move).to_be_focused()
    expect(dialog).to_be_visible()
    close.click()
    expect(card).to_be_focused()
    assert allowed() and not writes and not retired,(writes,retired)
    print('Text selection, controls, keyboard, filters, plan and blocker drafts, move menu and zero writes passed')

    button.click()
    dialog.locator('.attempt select').select_option('successful')
    expect(dialog.locator('.outcome-trail')).to_contain_text('partial')
    dialog.get_by_role('button',name='Resolve',exact=True).click()
    expect(dialog.locator('.resolution')).to_contain_text('Found missing invoice')
    dialog.get_by_role('button',name='Save plan').click()
    expect(dialog.locator('.job-card__detail-text')).to_have_text('Changed in large view')
    assert not allowed()
    dialog.get_by_role('button',name='Archive',exact=True).click()
    expect(dialog).to_have_count(0)
    page.locator('button.archived').click()
    button.click()
    expect(dialog.locator('.job-zoom__status')).to_contain_text('Archived')
    expect(dialog.locator('.work-events')).to_contain_text(evidence)
    expect(dialog.locator('.resolution')).to_contain_text('Found missing invoice')
    expect(dialog.locator('.attempt select,textarea')).to_have_count(0)
    expect(dialog.get_by_role('button',name='Edit plan')).to_have_count(0)
    dialog.get_by_role('button',name='Restore to',exact=False).click()
    expect(dialog).to_have_count(0)
    expect(page.locator('.inprogress .job-card')).to_be_visible()
    assert not allowed()
    parked=approved('create_job',title='Parked job',plan='Check the archive',status='backlog')['jobId']
    page.locator('button.backlog').click()
    check_card_width(page.locator(f'[data-job="{parked}"]'))
    page.locator(f'[data-job="{parked}"] h3').click()
    dialog.get_by_role('button',name='Move to Planned').click()
    expect(dialog).to_have_count(0)
    planned=page.locator(f'.planned [data-job="{parked}"]')
    planned.locator('.job-card__zoom').click()
    dialog.get_by_role('button',name='Move to Backlog').click()
    expect(dialog).to_have_count(0)
    page.locator(f'[data-job="{parked}"] .park-job').click()
    expect(planned).to_be_visible()
    expect(dialog).to_have_count(0)
    planned.locator('h3').drag_to(page.locator('.paused .empty'))
    paused=page.locator(f'.paused [data-job="{parked}"]')
    expect(paused).to_be_visible()
    expect(dialog).to_have_count(0)
    paused.locator('.job-card__zoom').click()
    dialog.get_by_role('button',name='Move to project').click()
    dialog.get_by_role('menuitem',name='Destination').click()
    expect(dialog).to_have_count(0)
    assert mcp('list_jobs',dict(projectId=dest))[0]['id']==parked
    assert not retired
    print('Outcome, resolution, plan save, approval revocation, archive, restore, Backlog, Planned, drag and project move passed')
