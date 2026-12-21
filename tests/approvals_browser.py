"""Exercise actual pending proposals on the disposable Spring server only."""
from base64 import b64encode
import json
import os
from pathlib import Path
from playwright.sync_api import expect


def capture(inbox,style=''):
    # Chromium hides the scrollbar while taking a screenshot. Keep the page's
    # measured content width so wrapping stays identical to the live DOM.
    width=inbox.evaluate('()=>document.documentElement.clientWidth')
    return inbox.screenshot(animations='disabled',scale='css',
                            style=f'html {{width:{width}px!important}}\n'+style)


def contrast(inbox,output,case):
    # Preserve the actual gradient, badge fills and project colors. Hide just the
    # foreground to sample the background beneath each line of text and icon.
    background=capture(inbox,style='''
        .activity * {-webkit-text-fill-color:transparent!important}
        .activity svg {opacity:0!important}''')
    if output:(output/f'background-{case}.png').write_bytes(background)
    readings=inbox.evaluate('''async (inbox,png)=>{
      const image=new Image()
      image.src='data:image/png;base64,'+png
      await image.decode()
      const canvas=document.createElement('canvas')
      canvas.width=image.width;canvas.height=image.height
      const ctx=canvas.getContext('2d',{willReadFrequently:true})
      ctx.drawImage(image,0,0)
      const pixels=ctx.getImageData(0,0,image.width,image.height).data
      const origin=inbox.getBoundingClientRect()
      if(Math.abs(image.width-origin.width)>1 || Math.abs(image.height-origin.height)>1)
        throw Error('Inbox geometry changed during the contrast capture')
      const lum=rgb=>rgb.map(v=>v/255).map(v=>v<=.04045?v/12.92:((v+.055)/1.055)**2.4)
        .reduce((n,v,i)=>n+v*[.2126,.7152,.0722][i],0)
      const results=[]
      const measure=(el,rects,kind)=>{
        const fg=lum(getComputedStyle(el).color.match(/[0-9.]+/g).slice(0,3).map(Number))
        let low=Infinity,point
        for(const r of rects){
          if(!r.width || !r.height)continue
          const top=r.y-origin.y,left=r.x-origin.x
          for(let x=left+1;x<left+r.width;x+=4){
            const y=Math.floor(top+r.height/2),i=4*(y*image.width+Math.floor(x))
            if(x<0 || x>=image.width || y<0 || y>=image.height)
              throw Error(`Sample outside image for ${kind} at ${x}, ${y}`)
            const pixel=Array.from(pixels.slice(i,i+3))
            const bg=lum(pixel)
            const ratio=(Math.max(fg,bg)+.05)/(Math.min(fg,bg)+.05)
            if(ratio<low){low=ratio;point=[Math.floor(x),y,pixel]}
          }
        }
        if(isFinite(low))results.push([kind,low,point])
      }
      for (const request of inbox.querySelectorAll('.pending')){
        // A collapsed <details> can still expose off-screen SVG rectangles for
        // its hidden body. Sample those only when that body is expanded.
        const root=request.open ? request : request.querySelector('summary')
        const walker=document.createTreeWalker(root,NodeFilter.SHOW_TEXT)
        while(walker.nextNode()){
          const node=walker.currentNode, el=node.parentElement
          if(!node.textContent.trim())continue
          const range=new Range();range.selectNodeContents(node)
          measure(el,range.getClientRects(),el.dataset.type||el.className||el.tagName)
        }
        for(const svg of root.querySelectorAll('svg'))measure(svg,svg.getClientRects(),'icon:'+svg.parentElement.dataset.type)
      }
      return results
    }''',b64encode(background).decode())
    assert readings
    expected=inbox.locator('.pending > summary svg, .pending[open] .approval-body svg').count()
    assert sum(label.startswith('icon:') for label,_,_ in readings)==expected>0
    minimum={}
    for label,value,point in readings:
        assert value>=(3 if label.startswith('icon:') else 4.5),(case,label,value,point)
        minimum[label]=min(minimum.get(label,value),value)
    return minimum


def check_approvals(page,mcp,intercept):
    expect.set_options(timeout=11000)
    home='http://localhost:5173/?projectId=1'
    output=Path(os.environ['PANEL_TEST_EVIDENCE']) if 'PANEL_TEST_EVIDENCE' in os.environ else None
    decisions=[]
    def track(r):
        if r.method=='POST' and '/api/requests/' in r.url:decisions.append(r.url)
    page.on('request',track)
    def entry(tab,p):return tab.locator(f'.pending[data-request="{p["requestId"]}"]')
    def decide(tab,p,answer='Approve',touch=False):
        item=entry(tab,p)
        rid=p['requestId']
        expect(item).to_be_visible()
        if not item.evaluate('el=>el.open'):
            if touch:item.locator('summary').tap()
            else:item.locator('summary').press('Enter')
        controls=item.get_by_role('group',name=f"Request #{rid} for {p['projectName']} (#{p['projectId']})",exact=True)
        button=controls.get_by_role('button',name=answer,exact=True)
        before=len(decisions)
        if touch:button.tap()
        else:button.press('Enter')
        expect(item).to_have_count(0)
        assert len(decisions)==before+1 and decisions[-1].endswith(f"/requests/{rid}/{answer.lower()}?projectId={p['projectId']}")
        receipt=mcp('get_request',dict(id=rid))
        assert receipt['state']==('approved' if answer=='Approve' else 'rejected')
        assert receipt['projectId']==p['projectId']
        expect(tab.locator('.decision')).to_contain_text(f"request #{rid} · {p['projectName']} (#{p['projectId']})")
        return receipt
    def propose(op,project,**args):
        p=mcp(op,dict(projectId=project,**args))
        assert p['status']=='pending' and p['projectId']==project,p
        return p
    def allowed(project,job):return mcp('check_execution',dict(projectId=project,jobId=job,action='edit'))['allowed']
    def jobs(project):return {j['id']:j for j in mcp('list_jobs',dict(projectId=project))}
    def picture(el,name):
        if output:(output/f'approvals-{name}.png').write_bytes(capture(el))

    name='X-Ray '+('Research'*14)
    project=propose('create_project',1,name=name)
    page.goto(home)
    expect(entry(page,project).locator('summary')).to_contain_text('Create project')
    other=decide(page,project)['createdProjectId']
    expect(page).to_have_title('Default Project')
    prefix='Compare the first section. '*85
    original=prefix+'Before scope. '+('x'*500)
    revised=prefix+'After scope. '+('x'*500)
    title='Long title '+('Identifier'*18)
    seeds=[(other,title,original,'planned'),(1,'Run review','Check three items','planned'),
           (other,'Publish totals','Count ten items','inprogress'),(1,'Old task','Check before deleting','planned'),
           (other,'New permission','First version','inprogress')]
    created=[propose('create_job',pid,title=t,plan=plan,status=s) for pid,t,plan,s in seeds]
    edit,start,update,delete,renew=[decide(page,p)['jobId'] for p in created]
    assert allowed(other,renew) and allowed(other,update) and not allowed(1,start)
    revoke=propose('edit_job',other,id=renew,plan='Revised version')
    prior=propose('set_job_progress',other,id=update,percent=20,reason='Checked two',counted='Two of ten')
    expect(entry(page,revoke).locator('summary')).to_contain_text('Revokes approval')
    decide(page,revoke)
    decide(page,prior)
    assert not allowed(other,renew) and allowed(other,update)
    assert jobs(other)[renew]['status']=='inprogress'
    create_plan='Supporting detail only. '+('Plan details. '*100)
    pending={
        'Create':propose('create_job',1,title='New checklist',plan=create_plan),
        'Edit':propose('edit_job',other,id=edit,title='Revised title',plan=revised),
        'Start':propose('update_job_status',1,id=start,status='inprogress'),
        'Update':propose('set_job_progress',other,id=update,percent=70,reason='Counted seven',counted='Seven of ten'),
        'Delete':propose('delete_job',1,id=delete),
        'Permissions':propose('update_job_status',other,id=renew,status='inprogress')}
    descriptions={
        'Create':['Create job — New checklist','Planned','without granting work permission'],
        'Edit':[f'Edit job #{edit}',title+' → Revised title','Before scope.','After scope.','separate approval'],
        'Start':[f'Start job #{start} — Run review','Planned → In progress','Allows work to begin'],
        'Update':[f'Publish progress for job #{update} — Publish totals','20% → 70%','Seven of ten','Work permissions stay the same'],
        'Delete':[f'Delete job #{delete} — Old task','Removes the job','undo'],
        'Permissions':[f'Authorize work on job #{renew} — New permission','Off → On','Allows work to continue']}
    inbox=page.locator('aside.activity')
    expect(page.locator('.pending')).to_have_count(6)
    # A fixed notification floats above the inbox and can cover the very pixels
    # being sampled as the screenshot scrolls. Dismiss it using the real control.
    notice=page.get_by_role('button',name='Dismiss notification')
    if notice.is_visible():notice.click()
    expect(page.locator('.ocean-notice')).to_have_count(0)
    paths={}
    colors={}
    for label,p in pending.items():
        item=entry(page,p)
        summary=item.locator('summary')
        expect(summary).to_be_visible()
        assert not item.evaluate('el=>el.open')
        expect(summary.locator('.project-badge')).to_have_text(f"{p['projectName']} (#{p['projectId']})")
        for part in descriptions[label]:expect(summary).to_contain_text(part)
        icon=summary.locator('.approval-type').first
        expect(icon).to_have_text(label)
        expect(icon.locator('svg')).to_be_visible()
        expect(icon.locator('svg')).to_have_attribute('aria-hidden','true')
        paths[label]=icon.locator('path').get_attribute('d')
        colors[label]=icon.evaluate('el=>getComputedStyle(el).color')
        expect(item.locator('.approval-body')).to_be_hidden()
        expect(summary).not_to_contain_text('Compare the first section')
        expect(summary).not_to_contain_text('Supporting detail only')
    assert len(set(paths.values()))==len(set(colors.values()))==6
    print('All six collapsed actions, distinct visible labels, paths, actual project, job, before/after values and effects passed')
    measures={}
    for width in (1440,320):
        page.set_viewport_size(dict(width=width,height=900))
        page.mouse.move(1,1)
        assert inbox.evaluate('''el=>document.documentElement.scrollWidth<=innerWidth &&
          [...el.querySelectorAll('summary,summary *')].every(n=>n.scrollWidth<=n.clientWidth+1 && n.getBoundingClientRect().right<=innerWidth)''')
        picture(inbox,str(width))
        measures[str(width)]=contrast(inbox,output,str(width))
        assert all(key in measures[str(width)] and 'icon:'+key in measures[str(width)] for key in pending)
        for label,p in pending.items():
            item=entry(page,p)
            summary=item.locator('summary')
            summary.press('Space')
            expect(summary).to_be_focused()
            body=item.locator('.approval-body')
            expect(body).to_be_visible()
            expect(body.locator('.approval-type').first).to_have_text(label)
            assert body.locator('path').first.get_attribute('d')==paths[label]
            assert body.locator('.approval-type').first.evaluate('el=>getComputedStyle(el).color')==colors[label]
            for action in ('Approve','Reject'):
                expect(body.get_by_role('button',name=action,exact=True)).to_be_enabled()
            assert body.evaluate('el=>el.scrollWidth<=el.clientWidth+1 && document.documentElement.scrollWidth<=innerWidth')
            if label=='Edit':
                expect(body).to_contain_text(original)
                expect(body).to_contain_text(revised)
            if label=='Create':expect(body).to_contain_text(create_plan)
            summary.press('Enter')
            expect(body).to_be_hidden()
    page.set_viewport_size(dict(width=1440,height=980))
    gray=page.add_style_tag(content='.activity {filter:grayscale(1)}')
    for label,p in pending.items():
        mark=entry(page,p).locator('summary .approval-type').first
        expect(mark).to_have_text(label)
        expect(mark.locator('path')).to_be_visible()
    picture(inbox,'grayscale')
    gray.evaluate('el=>el.remove()')
    for p in pending.values():entry(page,p).locator('summary').press('Enter')
    page.mouse.move(1,1)
    measures['expanded']=contrast(inbox,output,'expanded')
    picture(inbox,'details')
    if output:(output/'contrast.json').write_text(json.dumps(dict(colors=colors,minimum=measures),indent=2))
    print('Desktop, 320px, long plans, keyboard, grayscale and contrast passed. Minimum sampled ratios:',
          {key:round(min(values.values()),2) for key,values in measures.items()})
    for p in pending.values():entry(page,p).locator('summary').press('Space')
    before=jobs(1)
    touch=page.context.browser.new_page(viewport={'width':320,'height':760},is_mobile=True,has_touch=True,reduced_motion='reduce')
    errors=[]
    touch.on('pageerror',lambda e:errors.append(str(e)))
    touch.on('request',track)
    touch.on('dialog',lambda d:d.accept())
    touch.route('**/*',intercept)
    touch.goto(f'http://localhost:5173/?projectId={other}')
    decide(touch,pending['Create'],'Reject',touch=True)
    touch.close()
    assert not errors and jobs(1)==before
    page.bring_to_front()
    expect(entry(page,pending['Create'])).to_have_count(0)
    decide(page,pending['Update'])
    assert jobs(other)[update]['progress']['percent']==70 and allowed(other,update)
    assert not allowed(1,start) and not allowed(other,renew)
    decide(page,pending['Edit'])
    saved=jobs(other)[edit]
    assert (saved['title'],saved['plan'])==('Revised title',revised) and not allowed(other,edit)
    assert jobs(1)==before
    decide(page,pending['Start'])
    assert allowed(1,start) and not allowed(other,renew)
    decide(page,pending['Permissions'])
    assert allowed(other,renew) and allowed(1,start)
    decide(page,pending['Delete'])
    assert set(jobs(1))=={start} and set(jobs(other))=={edit,update,renew}
    expect(page.locator('.pending')).to_have_count(0)
    expect(page).to_have_url(home)
    expect(page).to_have_title('Default Project')
    print('Touch rejection and keyboard decisions matched request IDs, projects, saved values, grants, revocation and deletion')
