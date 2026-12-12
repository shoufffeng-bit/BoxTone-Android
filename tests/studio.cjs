const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  try {
    const page = await browser.newPage({ viewport: { width: 320, height: 680 }, colorScheme: 'dark' });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    page.setDefaultTimeout(5000);
    await page.route('https://studio.invalid/**', route => {
      const name = path.basename(new URL(route.request().url()).pathname);
      return route.fulfill({ path: path.join('app/src/main', name.endsWith('.wav') ? 'res/raw' : 'assets', name) });
    });
    await page.goto('https://studio.invalid/index.html');
    await page.waitForFunction(() => !!source && !decoding);
    assert.deepEqual(await page.evaluate(async () => {
      const pending = loadTone('drop');
      const locked = ['save','writeTone','export','original','processed'].every(id => $(id).disabled);
      await pending;
      const save = $('save').onclick();
      await $('save').onclick();
      await save;
      updateDevices({pairing:'test'});
      const pairing = $('writeTone').disabled && $('readCaseVolume').disabled;
      updateDevices({});
      return [locked, entries().length, pairing, $('writeTone').disabled];
    }), [true, 1, true, false]);
    assert.deepEqual(await page.evaluate(() => {
      const first = {name:'BTFT0020',address:'A',supported:true,model:'FreeBuds 6'};
      const second = {...first,name:'FreeClip 2',address:'B',model:'FreeClip 2'};
      updateDevices({paired:[first]});
      const single = $('targetDetail').textContent;
      updateDevices({paired:[first,second]});
      const multiple = $('writeTarget').textContent;
      updateDevices({paired:[first,second],selected:'B'});
      return [single,multiple,$('writeTarget').textContent];
    }), ['A · FreeBuds 6','请选择耳机','FreeClip 2']);
    await page.click('[data-page=profile]');
    await page.fill('#faqSearch','zip 微信');
    assert.equal(await page.locator('#faq details:visible').count(), 1);
    await page.fill('#faqSearch','no-match');
    assert.ok(await page.isVisible('#faqEmpty'));
    await page.click('[data-page=edit]');
    await page.evaluate(() => {
      beginToneOperation('write');
      updateTone(0,'写入失败',false);
    });
    await page.click('#toneHelp');
    assert.ok(await page.isVisible('#writeHelp p'));
    assert.ok(await page.evaluate(() => $('faq').scrollWidth <= $('faq').clientWidth));
    await page.click('#faqLog');
    assert.ok(await page.isVisible('#diagnosticStatus'));
    assert.deepEqual(errors, []);
    console.log('Studio regression checks passed');
  } finally {
    await browser.close();
  }
})();
