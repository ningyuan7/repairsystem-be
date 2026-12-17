/* Public preview browser checks with explicit API fixtures; no production server or credentials. */
const http = require('node:http'), fs = require('node:fs'), path = require('node:path'), assert = require('node:assert/strict');
const { chromium } = require(process.env.REPAIR_PLAYWRIGHT_MODULE || 'playwright');
const root = require('./browser-dist.cjs');
const out = path.resolve(__dirname, '../target/repair-guest-browser');
fs.mkdirSync(out, { recursive: true });
const requests = [], errors = [];
let signedIn = false, loginAttempts = 0, refreshUnavailable = false;
const token = { accessToken: 'browser-fixture-only', accessTokenExpiresAt: '2099-01-01T00:00:00Z', refreshTokenExpiresAt: '2099-01-02T00:00:00Z' };
const session = { id: 'test-member', displayName: '测试总部管理员', email: 'hq@repair.example', role: 'HQ_ADMIN', memberVersion: 0, contactPhone: '', repairProfileComplete: true, allowedStores: [], permissions: [] };
const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  if (url.pathname.startsWith('/api/')) {
    let body = ''; for await (const part of req) body += part;
    requests.push({ pathname: url.pathname, method: req.method });
    let status = 401, result = { code: 'UNAUTHORIZED', message: '请先登录' };
    if (url.pathname.endsWith('/auth/token/refresh') && refreshUnavailable) { status = 503; result = { message: '登录服务暂不可用' }; }
    else if (url.pathname.endsWith('/auth/token/refresh') && signedIn) { status = 200; result = token; }
    if (url.pathname.endsWith('/auth/login')) {
      loginAttempts++;
      if (loginAttempts === 1) { status = 401; result = { code: 'BAD_CREDENTIALS', message: '邮箱或密码不正确' }; }
      else { signedIn = true; status = 200; result = { token, user: { id: session.id, email: session.email, displayName: session.displayName } }; }
    }
    if (url.pathname.endsWith('/auth/logout')) { signedIn = false; status = 204; result = null; }
    if (signedIn && url.pathname.endsWith('/repair/session')) { status = 200; result = session; }
    if (signedIn && url.pathname.endsWith('/repair/dashboard')) { status = 200; result = { statuses: [], tasks: [], overdueCount: 0, unreadCount: 0, generatedAt: '2026-11-05T02:00:00Z' }; }
    if (signedIn && url.pathname.includes('/repair/') && !url.pathname.endsWith('/repair/session') && !url.pathname.endsWith('/repair/dashboard')) { status = 200; result = { items: [], total: 0, page: 1, size: 20, unreadCount: 0 }; }
    res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(status === 204 ? '' : JSON.stringify(result)); return;
  }
  const file = url.pathname.startsWith('/assets/') ? path.join(root, url.pathname) : path.join(root, 'index.html');
  if (!file.startsWith(root) || !fs.existsSync(file)) { res.writeHead(404); res.end(); return; }
  res.setHeader('Content-Type', file.endsWith('.js') ? 'application/javascript' : file.endsWith('.css') ? 'text/css' : 'text/html'); res.end(fs.readFileSync(file));
});
(async () => {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  let browser;
  try {
    browser = await chromium.launch({ headless: true });
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    page.on('pageerror', error => errors.push(error.message));
    const login = () => page.getByRole('dialog', { name: '登录工作台', exact: true });
    const closeLogin = async () => { await login().getByRole('button', { name: 'Close', exact: true }).click(); await login().waitFor({ state: 'hidden' }); };
    const nav = async name => { await page.locator('.repair-sidebar').getByText(name, { exact: true }).click(); };
    const action = async name => { await page.getByRole('button', { name, exact: true }).first().click(); await login().waitFor(); await closeLogin(); };
    await page.goto(base);
    await page.getByRole('heading', { name: '门店维修工作台' }).waitFor();
    assert.equal(await page.getByRole('dialog').count(), 0);
    await page.getByRole('button', { name: '登录', exact: true }).focus();
    await page.keyboard.press('Enter'); await login().waitFor();
    await login().getByLabel('工作邮箱', { exact: true }).focus();
    await page.keyboard.press('Tab');
    assert.equal(await login().getByLabel('密码', { exact: true }).evaluate(input => document.activeElement === input), true);
    await page.keyboard.press('Escape'); await login().waitFor({ state: 'hidden' });
    const footer = page.getByRole('link', { name: '湘ICP备2026052149号', exact: true });
    assert.equal(await footer.getAttribute('href'), 'https://beian.miit.gov.cn/');
    await page.screenshot({ path: path.join(out, 'guest-desktop.png'), fullPage: true, animations: 'disabled' });
    await action('提交报修');
    await page.getByRole('button', { name: /待审核.*查看示例工单/ }).click();
    assert.equal(await page.locator('tbody tr.ant-table-row').count(), 1);
    await page.getByRole('button', { name: '重置', exact: true }).click();
    await page.getByLabel('搜索示例工单', { exact: true }).fill('不存在的故障');
    await page.getByText('没有符合条件的示例工单', { exact: true }).waitFor();
    await page.getByRole('button', { name: '重置', exact: true }).click();
    assert.equal(await page.locator('tbody tr.ant-table-row').count(), 6);
    await page.getByRole('button', { name: '收银区插座接触不良', exact: true }).click();
    const detail = page.getByRole('dialog', { name: '示例工单详情', exact: true });
    await detail.waitFor();
    await action('审核工单'); await action('上传照片'); await action('编辑工单');
    await detail.locator('.ant-drawer-close').click(); await detail.waitFor({ state: 'hidden' });
    await nav('门店管理'); await action('新增门店'); await action('编辑');
    await page.getByRole('button', { name: '示例·湖畔店', exact: true }).click();
    await page.getByRole('dialog', { name: '示例门店详情', exact: true }).getByRole('button', { name: '收银区插座接触不良' }).click();
    await detail.waitFor(); await detail.locator('.ant-drawer-close').click(); await detail.waitFor({ state: 'hidden' });
    await nav('设施管理'); await action('登记设施'); await action('编辑');
    await page.getByRole('button', { name: '营业区空调 01', exact: true }).click();
    const asset = page.getByRole('dialog', { name: '示例设施档案', exact: true }); await asset.waitFor();
    await action('编辑设施'); await asset.locator('.ant-drawer-close').click(); await asset.waitFor({ state: 'hidden' });
    await nav('成员与权限'); await action('添加成员工作邮箱'); await action('调整权限'); await action('停用'); await action('启用');
    await nav('数据汇总'); await action('导出报表'); assert.equal(await page.locator('.metric').last().locator('strong').innerText(), '351');
    assert.deepEqual(requests.filter(request => request.pathname.includes('/repair/')), [], 'Public examples must not read/write business endpoints');
    assert(requests.every(request => request.pathname.endsWith('/auth/token/refresh')), 'Only initial auth restoration is allowed before explicit login');
    await nav('工作台'); await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForFunction(() => document.querySelector('.repair-sidebar').getBoundingClientRect().width < 1);
    await page.screenshot({ path: path.join(out, 'guest-mobile.png'), fullPage: true, animations: 'disabled' });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false, 'Mobile page overflow');
    await page.getByRole('navigation', { name: '示例页面导航' }).getByRole('button', { name: '工单工作台', exact: true }).click();
    await page.getByRole('button', { name: '收银区插座接触不良', exact: true }).click(); await detail.waitFor();
    await page.getByRole('button', { name: '上传照片', exact: true }).click(); await login().waitFor();
    await login().getByLabel('工作邮箱', {exact:true}).click();
    await page.waitForFunction(() => document.getAnimations().every(animation => animation.playState !== 'running'));
    assert.equal(await login().evaluate(dialog => { const box=dialog.getBoundingClientRect(); return dialog.contains(document.elementFromPoint(box.x+box.width/2, box.y+box.height/2)); }), true, 'Login is above the detail drawer');
    await page.screenshot({ path: path.join(out, 'guest-login-mobile.png'), fullPage: false });
    const bounds = await login().boundingBox(); assert(bounds.x >= 0 && bounds.x + bounds.width <= 391, 'Login modal fits 390px');
    await closeLogin(); await detail.locator('.ant-drawer-close').click(); await detail.waitFor({ state: 'hidden' });
    await page.setViewportSize({ width: 1440, height: 1000 });
    await nav('工作台');
    await page.getByRole('button', { name: '登录', exact: true }).click(); await login().waitFor();
    await login().getByRole('button', { name: '登录', exact: true }).click(); await page.getByText('请输入有效的邮箱地址', { exact: true }).waitFor();
    assert.equal(loginAttempts, 0);
    await login().getByLabel('工作邮箱', { exact: true }).fill('hq@repair.example');
    await login().getByLabel('密码', { exact: true }).fill('FixturePassword123');
    await login().getByRole('button', { name: '登录', exact: true }).click(); await page.getByText('邮箱或密码不正确', { exact: true }).waitFor();
    assert.equal(await login().getByLabel('工作邮箱', { exact: true }).inputValue(), 'hq@repair.example');
    await page.screenshot({ path: path.join(out, 'guest-login-desktop.png'), fullPage: true, animations: 'disabled' });
    await login().getByRole('button', { name: '登录', exact: true }).click();
    await page.getByRole('heading', { name: '欢迎，测试总部管理员', exact: true }).waitFor();
    assert.equal(await page.getByText('当前为示例预览，可自由浏览；登录后可处理真实业务。', { exact: true }).count(), 0);
    await footer.waitFor();
    await page.getByRole('button', { name: '退出登录', exact: true }).click();
    await page.getByRole('heading', { name: '门店维修工作台' }).waitFor();
    await page.goto(base + '/register'); await page.getByRole('dialog', { name: '注册工作账号', exact: true }).waitFor();
    await page.getByRole('button', { name: '已有账号，返回登录', exact: true }).click(); await login().waitFor(); await closeLogin();
    await page.goto(base + '/password/reset'); await page.getByRole('dialog', { name: '找回登录密码', exact: true }).waitFor();
    await page.getByRole('dialog', { name: '找回登录密码', exact: true }).getByRole('button', { name: 'Close', exact: true }).click(); await closeLogin();
    await page.goto(base + '/tickets/new'); await login().waitFor(); await closeLogin();
    assert(new URL(page.url()).pathname === '/tickets');
    refreshUnavailable = true;
    await page.goto(base); await page.getByRole('heading', { name: '门店维修工作台' }).waitFor();
    assert.equal(errors.length, 0, errors.join('\n'));
    fs.writeFileSync(path.join(out, 'guest-ui-results.json'), JSON.stringify({ passed: true, mockBackend: true, loginAttempts, requests, errors }, null, 2));
    console.log('PASS: public examples/no business requests, six sections, filters/empty state/details, write/upload/export login gates, 390px layout, footer, login validation/failure/success/logout, direct registration/reset/new-ticket links, public browsing during auth outage. Uses API fixtures, not the real server.');
  } catch (error) {
    if (browser) for (const context of browser.contexts()) for (const page of context.pages()) {
      fs.writeFileSync(path.join(out, 'guest-failure.txt'), await page.locator('body').innerText());
      await page.screenshot({path:path.join(out, 'guest-failure.png'),fullPage:true,animations:'disabled'});
    }
    fs.writeFileSync(path.join(out, 'guest-failure-requests.json'), JSON.stringify({requests,errors,loginAttempts},null,2));
    throw error;
  } finally { if (browser) await browser.close(); server.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });




