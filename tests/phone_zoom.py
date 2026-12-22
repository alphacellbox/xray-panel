"""Real Chromium gestures on a local build. Intercept all traffic with disposable data."""
from pathlib import Path
import sys
from urllib.parse import urlsplit
from playwright.sync_api import expect, sync_playwright


def pinch(page, factor, y=340):
    width = page.viewport_size['width']
    cdp = page.context.new_cdp_session(page)
    def fingers(distance):
        return [dict(id=i, x=width/2 + sign*distance/2, y=y) for i, sign in enumerate((-1, 1), 1)]
    def send(kind, points):
        cdp.send('Input.dispatchTouchEvent', dict(type=kind, touchPoints=points))
    start = width * .8 / max(1, factor)
    try:
        send('touchStart', fingers(start))
        for step in range(1, 11):
            send('touchMove', fingers(start * (1 + (factor-1) * step / 10)))
        send('touchEnd', [])
    finally:
        cdp.detach()
    page.evaluate('() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))')


def check_layout(page, percent, columns):
    expect(page.locator('.board-zoom button').nth(1)).to_have_text(f'{percent}%')
    actual = page.evaluate('''() => {
      const root = document.documentElement
      const grid = getComputedStyle(document.querySelector('.columns'))
      return [visualViewport.scale, root.scrollWidth <= root.clientWidth + 1,
        grid.gridTemplateColumns.split(' ').length]
    }''')
    assert actual == [1, True, columns], (percent, actual)


def check_fit(page):
    bad = page.evaluate('''() => [...document.querySelectorAll(
      'header, .toolbar, .project-row, .project-menu, .filters, article, dialog[open], dialog[open] *, .job-move, button'
    )].filter(e => {
      if (!e.clientWidth || e.matches('textarea, select, option, input')) return false
      const r = e.getBoundingClientRect()
      return r.left < -1 || r.right > innerWidth + 1 || e.scrollWidth > e.clientWidth + 2 ||
        (e.matches('dialog,.job-move') && (r.top < -1 || r.bottom > innerHeight + 1))
    }).map(e => [e.className || e.tagName, e.clientWidth, e.scrollWidth]).slice(0,6)''')
    assert not bad, bad


def check_phone(page, width):
    reset = page.locator('.board-zoom button').nth(1)
    card = page.locator('.blocked article').nth(2)
    expect(card).to_be_attached()
    check_layout(page, 100, 1)
    original = card.locator('.job-card__zoom').bounding_box()['height']
    card.evaluate("e=>scrollBy(0, e.getBoundingClientRect().top - 285)")
    pinch(page, 2)
    check_layout(page, 200, 1)
    check_fit(page)
    assert card.locator('.job-card__zoom').bounding_box()['height'] >= original*1.9
    expect(card).to_be_in_viewport()
    # A one-finger swipe must still scroll the enlarged board.
    cdp = page.context.new_cdp_session(page)
    before = page.evaluate('''() => {
      window.swipeDone=false
      document.addEventListener('scrollend',()=>window.swipeDone=true,{once:true})
      return scrollY
    }''')
    for y in range(540, 300, -20):
        cdp.send('Input.dispatchTouchEvent', dict(type='touchStart' if y==540 else 'touchMove',
                 touchPoints=[dict(id=1,x=width//2,y=y)]))
    cdp.send('Input.dispatchTouchEvent', dict(type='touchEnd',touchPoints=[]))
    cdp.detach()
    # A touch during inertial scrolling only stops the fling on Chromium.
    page.wait_for_function('before => window.swipeDone && scrollY > before + 40', arg=before)
    pinch(page, .5)
    check_layout(page, 100, 1)
    # Put the pinch on a real write button. No action, dialog or drag may fire.
    action = page.locator('.planned .park-job').nth(2)
    action.evaluate('e=>scrollBy(0,e.getBoundingClientRect().top+e.offsetHeight/2-340)')
    pinch(page, .25)
    check_layout(page, 25, 5)
    check_fit(page)
    expect(page.locator('dialog[open]')).to_have_count(0)
    assert page.evaluate('window.drags') == 0
    reset.tap()
    check_layout(page, 100, 1)
    page.get_by_role('button', name='Zoom board in', exact=True).tap()
    check_layout(page, 110, 1)
    page.get_by_role('button', name='Zoom board out', exact=True).tap()
    check_layout(page, 100, 1)
    card.locator('.job-card__zoom').tap()
    dialog = page.locator('.job-zoom[open]')
    expect(dialog).to_be_visible()
    pinch(page, .3)
    check_layout(page, 30, 3 if width == 320 else 5)
    assert dialog.locator('.job-zoom__columns').evaluate("e=>getComputedStyle(e).gridTemplateColumns.split(' ').length") == 2
    check_fit(page)
    pinch(page, 4)
    pinch(page, 2)
    check_layout(page, 200, 1)
    check_fit(page)
    dialog.get_by_role('button', name='Move to project').tap()
    expect(page.locator('.job-move')).to_be_visible()
    check_fit(page)
    page.keyboard.press('Escape')
    dialog.get_by_role('button', name='Close', exact=True).tap()
    expect(card).to_be_in_viewport()
    page.get_by_role('button', name='Project actions', exact=True).tap()
    check_fit(page)
    page.keyboard.press('Escape')
    page.get_by_role('button', name='Alerts', exact=False).first.tap()
    check_fit(page)
    page.get_by_role('button', name='Close', exact=True).tap()
    reset.tap()
    check_layout(page, 100, 1)
    print(f'{width}px: 25–200%, pinch reset, tap reset, swipe, dialogs, menus and touch safety passed', flush=True)


def run(dist):
    origin = 'http://localhost:5173/'
    statuses = ['planned','paused','inprogress','blocked','done']
    jobs = [dict(id=i+1, projectId=1, title='Check the order ' + 'abcdefghij'*5, plan='Check totals. '*20,
                 notes=[], status=statuses[i%5]) for i in range(35)]
    board = dict(projectId=1,revision=1,projects=[dict(id=1,name='Demo'),dict(id=2,name='Target')],
                 jobs=jobs,archived=[],ideas=[],pending=[],approvedJobs=[],canMoveJobs=True,deletedProjects=[])
    errors = []
    def route_request(route):
        request = route.request
        path = urlsplit(request.url).path
        if request.method == 'GET' and request.url.startswith(origin):
            if path == '/api/board': return route.fulfill(json=board)
            if path == '/api/alerts': return route.fulfill(json=[])
            file = (dist / (path.lstrip('/') or 'index.html')).resolve()
            if file.is_relative_to(dist) and file.is_file(): return route.fulfill(path=file)
        errors.append((request.method, path))
        route.abort()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(headless=False,args=['--mute-audio','--window-position=16,16'])
        for width in (320,390,430,1440):
            mobile = width < 600
            page = browser.new_page(viewport=dict(width=width,height=800), has_touch=mobile,
                                    is_mobile=mobile, reduced_motion='reduce',service_workers='block')
            page.set_default_timeout(7000)
            page.route('**/*',route_request)
            page.on('pageerror',lambda error:errors.append(str(error)))
            page.add_init_script("window.drags=0; document.addEventListener('dragstart',()=>window.drags++,true)")
            page.goto(origin)
            if mobile:
                check_phone(page,width)
            else:
                expect(page.locator('.board-zoom')).to_be_hidden()
                for size, columns in [(1440,5),(1100,3),(720,2),(420,1)]:
                    page.set_viewport_size(dict(width=size,height=800))
                    check_layout(page,100,columns)
                print('Desktop 5/3/2/1 columns passed. Touch controls hidden.')
            assert not errors, errors
            page.close()
        browser.close()
        print('Zero writes, external requests or script errors.')


if __name__ == '__main__':
    run((Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).resolve().parents[1]/'frontend/dist').resolve())
