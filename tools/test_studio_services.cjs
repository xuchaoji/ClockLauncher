// Run with Node.js 20+ and jsdom: node --test tools/test_studio_services.cjs
const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { JSDOM } = require('jsdom');
const read = name => readFileSync(join(__dirname, '..', name), 'utf8');
const template = JSON.parse(read('templates/official/service-monitor.json'));

function open(t, config) {
  const dom = new JSDOM(read('studio/index.html'), {
    runScripts: 'outside-only', url: 'file:///android_asset/studio/index.html#local'
  });
  const w = dom.window;
  let published;
  t.after(() => w.close());
  w.TextEncoder = TextEncoder;
  w.Phone = {load: () => config && JSON.stringify(config), publish: s => { published = JSON.parse(s); }};
  w.HTMLElement.prototype.setPointerCapture = () => {};
  w.eval(read('studio/app.js'));
  const $ = selector => w.document.querySelector(selector);
  const state = () => { $('#publish').click(); return published; };
  const confirm = async () => {
    $('#buttons .primary').click();
    await new Promise(resolve => setImmediate(resolve));
  };
  return {$, state, confirm};
}

test('template preview, phone binding hint and resizing', t => {
  const {$,state} = open(t,template);
  assert.equal($('.service-rows').childElementCount,3);
  assert.match($('#fields').textContent,/只读 Exporter/);
  assert.doesNotMatch($('#fields').textContent,/绑定指标|最大值|单位/);
  assert.deepEqual(state(),template);
  const tile = $('.serviceList');
  $('#board').getBoundingClientRect = () => ({width:1200, height:1200});
  tile.onpointerdown({pointerId:1, isPrimary:true, target:$('.serviceList em'), button:0, clientX:1100, clientY:1100});
  tile.onpointermove({pointerId:1, clientX:50, clientY:50});
  tile.onpointerup({pointerId:1, type:'pointerup'});
  assert.deepEqual(state().pages[0].widgets[0].position, {x:0,y:0,w:6,h:6});
  $('#undo').click();
  assert.deepEqual(state(),template);
});

test('add on busy or partially empty page, no endpoint in JSON', async t => {
  const {$,state,confirm} = open(t);
  $('#types [data-type=serviceList]').click();
  await confirm();
  assert.equal(state().pages[1].widgets[0].type,'serviceList');
  $('#addPage').click();
  $('#types [data-type=serviceList]').click();
  assert.deepEqual(state().pages[2].widgets[1], {
    type:'serviceList', title:'服务列表', position:{x:0,y:4,w:12,h:8}
  });
  assert.equal(state().sources,undefined);
});

test('reject unexpected fields and undersized lists on import', async t => {
  const {$,state,confirm} = open(t,template);
  for (const change of [{metric:'ram'}, {value:'x'}, {unit:'%'}, {max:5}, {url:'external'},
    {position:{x:0,y:0,w:5,h:12}}, {position:{x:0,y:0,w:12,h:5}}]) {
    const bad = structuredClone(template);
    Object.assign(bad.pages[0].widgets[0],change);
    $('#json').click();
    $('textarea').value = JSON.stringify(bad);
    await confirm();
    assert.ok($('#error').textContent);
    $('#close').click();
    assert.deepEqual(state(),template);
  }
});
