'use strict';
(() => {
  const types = {clock:['时钟','◷'], text:['文本','T'], metric:['数值','№'], progress:['进度','▰'], lineChart:['曲线','∿'], status:['状态','◉'], serviceList:['服务列表','☷']};
  const minimum = type => type==='serviceList' ? 6 : 2;
  const usesMetric = type => !['clock','text','serviceList'].includes(type);
  const builtins = {battery:['电量',82,'%'], ram:['内存',61,'%'], cpuTemp:['温度',39,'°C'], storage:['存储',42,'%'], download:['下载',128,' KiB/s'], upload:['上传',64,' KiB/s'], uptime:['运行时间',3600,'s']};
  const actions = {'':'不操作', refresh:'刷新', clock:'返回时钟', next:'下一页'};
  const keys = obj => Object.keys(obj);
  const size = obj => new TextEncoder().encode(JSON.stringify(obj)).length;
  const clone = obj => JSON.parse(JSON.stringify(obj));
  const check = (condition, message) => { if (!condition) throw new Error(message); };
  const integer = (x,min,max) => Number.isInteger(x) && x >= min && x <= max;
  const string = (s,n) => typeof s === 'string' && s.trim().length && Array.from(s).length <= n && !/[\x00-\x08\x0b\x0c\x0e-\x1f]/.test(s);
  function record(obj, names, label) {
    check(obj && typeof obj === 'object' && !Array.isArray(obj), label+' 必须是对象');
    for (const k of keys(obj)) check(names.includes(k), label+' 有不支持的字段：'+k.slice(0,40));
  }
  function validUrl(raw) {
    if (!string(raw,512) || raw.length>512 || !raw.startsWith('https://') || !/^https:\/\/[a-z0-9.-]+(?::443)?(?:\/[^?#]*)?$/i.test(raw) || /[\s\\<>"{}|^`\[\]]|%(?![a-f0-9]{2})/i.test(raw)) return false;
    try {
      const host = new URL(raw).hostname;
      return host.length <= 253 && host.includes('.') && !/(^|\.)(localhost|local|internal|lan|home|invalid|test)$/i.test(host)
        && /\.[a-z]{2,63}$/i.test(host) && host.split('.').every(x => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i.test(x));
    } catch { return false; }
  }
  function fits(p, widgets, type, skip) {
    const min=minimum(type);
    return integer(p.x,0,12-min) && integer(p.y,0,12-min) && integer(p.w,min,12-p.x) && integer(p.h,min,12-p.y)
      && widgets.every(({position:q},i) => i===skip || p.x+p.w<=q.x || p.y+p.h<=q.y || q.x+q.w<=p.x || q.y+q.h<=p.y);
  }
  function validate(c) {
    record(c,['schemaVersion','name','pages','sources','metrics'],'看板');
    check(c.schemaVersion===1,'仅支持 schemaVersion: 1');
    check(string(c.name,40),'看板名称需为 1–40 个字符');
    check(Array.isArray(c.pages) && integer(c.pages.length,1,5),'看板需包含 1–5 页');
    for (const k of ['sources','metrics']) check(c[k]===undefined || (Array.isArray(c[k]) && c[k].length<=8), k+' 必须是最多 8 项的数组');
    const ids = new Set(), sources = new Set(), metrics = new Set(keys(builtins));
    function id(s) {
      check(typeof s==='string' && /^[a-zA-Z][a-zA-Z0-9_-]{0,31}$/.test(s),'ID 应以英文字母开头，仅含字母、数字、_ 或 -，最多 32 字符');
      check(!ids.has(s),'重复 ID：'+s); ids.add(s);
    }
    for (const src of c.sources || []) {
      record(src,['id','url','interval'],'数据源'); id(src.id); sources.add(src.id);
      check(validUrl(src.url),src.id+' 需使用公开 HTTPS 域名，不含账号、查询串、片段或非 443 端口');
      check(integer(src.interval,15,3600),src.id+' 刷新间隔为 15–3600 整秒');
    }
    for (const m of c.metrics || []) {
      record(m,['id','source','path'],'字段'); id(m.id);
      check(!metrics.has(m.id),'不能覆盖内置指标：'+m.id); metrics.add(m.id);
      check(sources.has(m.source),m.id+' 关联的数据源不存在');
      check(string(m.path,256) && /^\$(?:\.[A-Za-z0-9_]+){1,6}$/.test(m.path),m.id+' 路径格式应为 $.a.b，最多 6 段、256 个字符');
    }
    c.pages.forEach((page,i) => {
      record(page,['id','title','widgets'],'页面'); id(page.id);
      check(string(page.title,40),'第 '+(i+1)+' 页标题需为 1–40 个字符');
      check(Array.isArray(page.widgets) && integer(page.widgets.length,1,24),page.title+' 应包含 1–24 个组件');
      const placed = [];
      page.widgets.forEach((w,j) => {
        const tag = page.title+' / 组件 '+(j+1)+'：';
        record(w,['type','title','position','value','metric','unit','max','color','action'],tag);
        check(keys(types).includes(w.type),tag+'未知类型'); check(string(w.title,40),tag+'标题需为 1–40 个字符');
        if (w.type==='serviceList') record(w,['type','title','position','color','action'],tag+'服务列表');
        record(w.position,['x','y','w','h'],tag+'位置');
        const min=minimum(w.type);
        check(fits(w.position,placed,w.type),tag+`请检查边界、重叠和尺寸（至少 ${min} × ${min}）`); placed.push(w);
        if (w.value!==undefined || w.type==='text') check(string(w.value,120),tag+'文本需为 1–120 个字符');
        if (w.metric!==undefined || usesMetric(w.type)) check(metrics.has(w.metric),tag+'请选择可用指标');
        if (w.unit!==undefined) check(typeof w.unit==='string' && Array.from(w.unit).length<=12,tag+'单位最多 12 个字符');
        if (w.max!==undefined) check(Number.isFinite(w.max) && w.max>0 && w.max<=1e12,tag+'最大值必须大于零且不超过 10¹²');
        if (w.color!==undefined) check(typeof w.color==='string' && /^#[a-fA-F0-9]{6}$/.test(w.color),tag+'颜色格式为 #RRGGBB');
        if (w.action!==undefined) check(['refresh','clock','next'].includes(w.action),tag+'未知动作');
      });
    });
    check(size(c)<=65536,'配置不能超过 64 KiB'); return c;
  }
  function widget(type,title,x,y,w,h,extra={}) { return {type,title,position:{x,y,w,h},...extra}; }
  const seed = {schemaVersion:1,name:'薄荷夜色',pages:[{id:'home',title:'待机时钟',widgets:[
    widget('clock','本地时间',0,0,8,7,{color:'#edf9f6'}), widget('metric','处理器温度',8,0,4,4,{metric:'cpuTemp',unit:'°C'}),
    widget('progress','电量',8,4,4,3,{metric:'battery',unit:'%'}), widget('lineChart','运行内存',0,7,6,5,{metric:'ram',unit:'%'}),
    widget('lineChart','网络下行',6,7,6,5,{metric:'download',unit:' KiB/s',max:1024,color:'#94bfea'})
  ]}]};
  const $ = id => document.getElementById(id);
  function node(tag,text,style) {
    const el = document.createElement(tag);
    if (text!==undefined) el.textContent = text;
    if (style) el.className = style;
    return el;
  }
  function button(text,fn,style) {
    const b = node('button',text,style); b.onclick = fn; return b;
  }
  function field(title,value,options={}) {
    const label = node('label',title), input = node(options.list?'select':'input');
    if (options.list) for (const [k,name] of Object.entries(options.list)) input.add(new Option(name,k));
    else input.type = options.type || 'text';
    for (const key of ['min','max','maxLength','step','placeholder']) if (options[key]!==undefined) input[key]=options[key];
    input.value = value; label.append(input); return {label,input};
  }
  const local = location.protocol==='file:' && location.pathname==='/android_asset/studio/index.html' && location.hash==='#local' && Boolean(window.Phone);
  const remote = location.protocol==='https:' && location.pathname==='/' && location.hash==='#pair';
  let config = clone(seed), pageIndex = 0, selected = 0, token = '', toastTimer, drag, modalId = 0;
  const undo = [], redo = [], page = () => config.pages[pageIndex], widgets = () => page().widgets;
  const current = () => widgets()[selected];
  function notify(msg) {
    clearTimeout(toastTimer); $('toast').textContent=msg; $('toast').hidden=false;
    toastTimer=setTimeout(() => { $('toast').hidden=true; },3800);
  }
  function snapshot() { return {config:clone(config),pageIndex,selected}; }
  function restore(state) { ({config,pageIndex,selected}=state); render(); }
  function edit(fn) {
    const before = snapshot();
    try { fn(); validate(config); }
    catch(e) { restore(before); notify(e.message); return false; }
    undo.push(before); if (undo.length>30) undo.shift(); redo.length=0; render(); return true;
  }
  function history(from,to) { if (from.length) { to.push(snapshot()); restore(from.pop()); } }
  $('undo').onclick = () => history(undo,redo); $('redo').onclick = () => history(redo,undo);
  function newId() {
    const used = [...config.pages,...config.sources||[],...config.metrics||[]].map(o => o.id);
    let n=1; while (used.includes('page'+n)) n++; return 'page'+n;
  }
  function closeModal() { modalId++; $('overlay').hidden=true; $('content').replaceChildren(); $('buttons').replaceChildren(); }
  function modal(title,children,ok,handler,extra=[]) {
    const id=++modalId; $('caption').textContent=title; $('content').replaceChildren(...children); $('error').textContent='';
    const confirm = button(ok,async () => {
      confirm.disabled=true;
      try { await handler(id); if (modalId===id) closeModal(); }
      catch(e) { if (modalId===id) $('error').textContent=e.message; }
      finally { confirm.disabled=false; }
    },'primary');
    $('buttons').replaceChildren(...extra,confirm); $('overlay').hidden=false; $('close').focus();
  }
  $('close').onclick=closeModal;
  document.addEventListener('keydown',e => { if(e.key==='Escape') closeModal(); });
  $('boardName').onchange=e => edit(() => { config.name=e.target.value.trim(); });
  $('addPage').onclick=() => edit(() => {
    const id=newId(); config.pages.push({id,title:'页面 '+(config.pages.length+1),widgets:[widget('clock','时间',0,0,6,4)]});
    pageIndex=config.pages.length-1; selected=0;
  });
  $('pageOptions').onclick=() => {
    const title=field('名称',page().title,{maxLength:40}), id=field('页面 ID',page().id,{maxLength:32});
    const move=field('顺序',pageIndex,{list:Object.fromEntries(config.pages.map((p,i)=>[i,'第 '+(i+1)+' 页']))});
    const del=button('删除此页',()=>{ closeModal(); edit(()=>{config.pages.splice(pageIndex,1); pageIndex=Math.max(0,pageIndex-1); selected=0;}); },'danger');
    del.disabled=config.pages.length<=1;
    modal('页面设置',[title.label,id.label,move.label],'保存',()=>{
      const next=clone(config); const [p]=next.pages.splice(pageIndex,1);
      p.title=title.input.value.trim(); p.id=id.input.value.trim(); const index=Number(move.input.value); next.pages.splice(index,0,p);
      validate(next); edit(()=>{config=next; pageIndex=index;});
    },[del]);
  };
  for (const [type,[name,symbol]] of Object.entries(types)) {
    const b=button('',()=>addWidget(type)); b.dataset.type=type; b.append(node('b',symbol),node('span',name)); $('types').append(b);
  }
  function addWidget(type) {
    if(widgets().length>=24) return notify('单页最多 24 个组件');
    const sizes = type==='serviceList' ? [[12,8],[6,8],[6,6]] : [[4,4],[4,3],[3,3],[2,2]];
    for(const [w,h] of sizes) for(let y=0;y<=12-h;y++) for(let x=0;x<=12-w;x++) {
      if (!fits({x,y,w,h},widgets(),type)) continue;
      const extra = usesMetric(type)?{metric:'battery',unit:'%'}:type==='text'?{value:'今天也要好好生活'}:{};
      edit(()=>{ widgets().push(widget(type,types[type][0],x,y,w,h,extra)); selected=widgets().length-1; }); return;
    }
    if(type==='serviceList' && config.pages.length<5) {
      return modal('新建服务监控页？',[node('p','当前页没有连续的 6 × 6 空间。可新建整页服务列表，应用后需在手机上单独绑定只读 Exporter。')],'新建页面',()=>edit(()=>{
        config.pages.push({id:newId(),title:'服务监控',widgets:[widget(type,'服务状态',0,0,12,12)]});
        pageIndex=config.pages.length-1; selected=0;
      }));
    }
    const min=minimum(type);
    notify(`没有连续的 ${min} × ${min} 空间，请缩小现有组件或添加页面`);
  }
  $('remove').onclick=()=>edit(()=>{widgets().splice(selected,1); selected=Math.max(0,selected-1);});
  function inspector() {
    const w=current(), fields=$('fields'); fields.replaceChildren(); $('selection').textContent=types[w.type][0]+' · 属性';
    $('remove').disabled=widgets().length===1;
    function add(title,key,options={},target=fields) {
      const pos = target!==fields, obj = pos?w.position:w;
      const {input,label} = field(title,obj[key]??options.fallback??'',options);
      if(options.full) label.className='full-width';
      input.onchange=()=>edit(()=>{
        const str=key==='unit'?input.value:input.value.trim();
        if (!str && !pos && !['title','value'].includes(key)) delete obj[key];
        else obj[key]=options.type==='number'?(str?Number(str):NaN):str;
        if(key==='metric') {
          if(keys(builtins).includes(str) && builtins[str][2]) w.unit=builtins[str][2]; else delete w.unit;
        }
      });
      target.append(label);
    }
    add('标题','title',{maxLength:40,full:true});
    if(w.type==='text') add('正文','value',{maxLength:120,full:true});
    if(w.type==='serviceList') fields.append(node('p','此处仅使用模拟数据。请在手机上单独绑定只读 Exporter；所有服务列表共用这一个数据提供器。连接地址与凭据不随模板导出。','quiet full-width'));
    if(usesMetric(w.type)) {
      const list=Object.fromEntries([...Object.entries(builtins).map(([k,[title]])=>[k,title]),...(config.metrics||[]).map(m=>[m.id,m.id])]);
      add('绑定指标','metric',{list,full:true}); add('单位','unit',{maxLength:12});
      add('最大值','max',{type:'number',step:'any',max:1e12,placeholder:'100'});
    }
    add('强调色','color',{type:'color',fallback:'#7be1c3'}); add('轻触动作','action',{list:actions});
    const grid=node('div',undefined,'grid'); fields.append(grid);
    for(const [k,title] of Object.entries({x:'列 X',y:'行 Y',w:'宽 W',h:'高 H'})) {
      const dim=k==='w'||k==='h';
      add(title,k,{type:'number',min:dim?minimum(w.type):0,max:dim?12:12-minimum(w.type)},grid);
    }
  }
  function position(b,p) {
    const gap=Math.min(4,$('board').clientWidth/110);
    for (const [k,prop] of Object.entries({x:'left',y:'top',w:'width',h:'height'})) {
      b.style[prop]=`calc(${p[k]*100/12}% ${k==='x'||k==='y'?'+ '+gap:'- '+2*gap}px)`;
    }
    const clock=b.classList.contains('clock');
    const font=Math.min($('board').clientWidth*p.w/12/(clock?13:8),$('board').clientHeight*p.h/12/5,24);
    b.style.fontSize=Math.max(6,font)+'px';
  }
  function drawWidget(w,i) {
    const b=button('',()=>{ if(i!==selected){selected=i; render();} },'tile '+w.type);
    b.setAttribute('aria-pressed',i===selected); b.title=w.title; b.style.setProperty('--accent',w.color||'#7be1c3');
    const v=keys(builtins).includes(w.metric)?builtins[w.metric][1]:42;
    const text=w.type==='clock'?'09:41:28':w.type==='text'?w.value:(w.type==='status'?'●  ':'')+v+(w.unit||'');
    b.append(node('span',w.title));
    if(w.type==='serviceList') {
      const list=node('div',undefined,'service-rows');
      for (const [name,state] of [['Web 服务','正常'],['数据库','正常'],['后台任务','异常']]) {
        const row=node('div');
        row.append(node('span',name),node('b',state,state==='正常'?'ok':'warn'));
        list.append(row);
      }
      b.append(list);
    } else b.append(node('strong',text));
    if(w.type==='progress') {
      const bar=node('i'), fill=node('b'); fill.style.width=Math.min(100,100*v/(w.max||100))+'%'; bar.append(fill); b.append(bar);
    }
    if(w.type==='lineChart') {
      const ns='http://www.w3.org/2000/svg', svg=document.createElementNS(ns,'svg'), path=document.createElementNS(ns,'polyline');
      svg.setAttribute('viewBox','0 0 180 32'); svg.setAttribute('preserveAspectRatio','none');
      path.setAttribute('points',Array.from({length:37},(_,j)=>`${j*5},${16+7*Math.sin(j*.63+i)+5*Math.cos(j*1.8)}`).join(' '));
      path.setAttribute('fill','none'); path.setAttribute('stroke','currentColor'); path.setAttribute('stroke-width','2'); path.setAttribute('vector-effect','non-scaling-stroke'); svg.append(path); b.append(svg);
    }
    if(i===selected) b.append(node('em'));
    position(b,w.position);
    b.onpointerdown=e=>{
      if(!e.isPrimary || e.button!==0 || drag) return;
      selected=i; inspector();
      b.setPointerCapture(e.pointerId);
      drag={id:e.pointerId,x:e.clientX,y:e.clientY,resize:e.target.tagName==='EM',rect:$('board').getBoundingClientRect(),p:{...w.position}};
      b.style.zIndex=1; b.style.cursor='grabbing';
    };
    b.onpointermove=e=>{
      if(!drag || drag.id!==e.pointerId) return;
      const p={...w.position}, dx=Math.round(12*(e.clientX-drag.x)/drag.rect.width),dy=Math.round(12*(e.clientY-drag.y)/drag.rect.height);
      if(drag.resize){ const min=minimum(w.type); p.w=Math.max(min,Math.min(12-p.x,p.w+dx)); p.h=Math.max(min,Math.min(12-p.y,p.h+dy)); }
      else {p.x=Math.max(0,Math.min(12-p.w,p.x+dx));p.y=Math.max(0,Math.min(12-p.h,p.y+dy));}
      drag.p=p; b.classList.toggle('bad',!fits(p,widgets(),w.type,i)); position(b,p);
    };
    b.onpointerup=b.onpointercancel=b.onlostpointercapture=e=>{
      if(!drag || drag.id!==e.pointerId) return;
      const {p}=drag; drag=null;
      if(e.type==='pointerup' && keys(p).some(k=>p[k]!==w.position[k])) edit(()=>{w.position=p;}); else render();
    };
    return b;
  }
  function render() {
    drag=null; $('boardName').value=config.name;
    $('tabs').replaceChildren(...config.pages.map((p,i)=>{
      const b=button(p.title,()=>{pageIndex=i;selected=0;render();}); b.setAttribute('aria-pressed',pageIndex===i); return b;
    }));
    const tab=$('tabs').children[pageIndex]; $('tabs').scrollLeft=tab.offsetLeft-$('tabs').offsetLeft;
    $('addPage').disabled=config.pages.length>=5;
    $('board').replaceChildren(...widgets().map(drawWidget));
    $('validation').textContent=`校验通过 · ${widgets().length} 个组件`;
    $('undo').disabled=!undo.length; $('redo').disabled=!redo.length; inspector();
  }
  function orient(tall) {
    $('board').classList.toggle('portrait',tall); $('wide').setAttribute('aria-pressed',!tall); $('tall').setAttribute('aria-pressed',tall); render();
  }
  $('wide').onclick=()=>orient(false); $('tall').onclick=()=>orient(true);
  window.addEventListener('resize',()=>{
    if(!drag) Array.from($('board').children).forEach((b,i)=>position(b,widgets()[i].position));
  });
  function parse(text) {
    check(new TextEncoder().encode(text).length<=65536,'输入上限为 64 KiB');
    let data;
    try { data=JSON.parse(text); } catch { throw new Error('JSON 格式有误，请检查引号、逗号与括号'); }
    // Native JSON.parse silently discards earlier duplicates. Check validated JSON tokens
    // before handing the object to the editor, matching Android's strict reader.
    const stack=[];
    for(const [token] of text.matchAll(/"(?:[^"\\]|\\.)*"\s*:?|[{}\[\]]/g)) {
      if(token==='{' || token==='[') { stack.push(new Set()); check(stack.length<=16,'配置嵌套过深'); }
      else if(token==='}' || token===']') stack.pop();
      else if(token.endsWith(':')) {
        const key=JSON.parse(token.slice(0,-1)), seen=stack[stack.length-1];
        check(!seen.has(key),'JSON 重复字段：'+key.slice(0,40)); seen.add(key);
      }
    }
    return data;
  }
  function editor(dataOnly,text) {
    const area=node('textarea'); area.spellcheck=false; area.setAttribute('aria-label','JSON 配置'); area.value=text;
    const hint=node('p',dataOnly?'编辑 sources 和 metrics 数组。仅支持公开 HTTPS 域名，每 15–3600 秒刷新。保存后可在组件属性中绑定字段。':'粘贴或编辑配置。应用时会校验字段与布局，预览不会请求外部地址。','quiet');
    const extra=dataOnly?[button('填入示例',()=>{area.value=JSON.stringify({sources:[{id:'server',url:'https://example.com/status',interval:30}],metrics:[{id:'temperature',source:'server',path:'$.system.temperature'}]},null,2);})]:[];
    modal(dataOnly?'数据源与字段':'看板 JSON',[hint,area],'校验并应用',()=>{
      const data=parse(area.value);
      if(dataOnly) record(data,['sources','metrics'],'数据源');
      const next=validate(dataOnly?{...config,...data}:data);
      edit(()=>{ config=next; if(!dataOnly) pageIndex=selected=0; });
    },extra);
  }
  function pretty(obj) { const s=JSON.stringify(obj,null,2); return new TextEncoder().encode(s).length>65536?JSON.stringify(obj):s; }
  $('json').onclick=()=>editor(false,pretty(config));
  $('sources').onclick=()=>editor(true,pretty({sources:config.sources||[],metrics:config.metrics||[]}));
  $('import').onclick=()=>$('file').click();
  $('file').onchange=async e=>{
    const f=e.target.files[0]; e.target.value=''; if(!f) return;
    try { check(f.size<=65536,'文件不能超过 64 KiB'); editor(false,await f.text()); } catch(err){notify(err.message);}
  };
  $('export').onclick=()=>{
    if(local) {editor(false,pretty(config)); return;}
    const link=node('a'); link.href=URL.createObjectURL(new Blob([pretty(validate(config))],{type:'application/json'}));
    link.download='clocklauncher.json'; document.body.append(link); link.click(); link.remove(); setTimeout(()=>URL.revokeObjectURL(link.href),3000);
  };
  async function post(path,body,headers) {
    const control=new AbortController(), timeout=setTimeout(()=>control.abort(),12000);
    try {
      const res=await fetch(path,{method:'POST',headers,body,signal:control.signal,credentials:'omit',redirect:'error',cache:'no-store',referrerPolicy:'no-referrer'});
      if(!res.ok) {
        if(path==='/publish' && [401,403].includes(res.status)) { token=''; $('publish').hidden=true; $('mode').textContent='配对已失效'; }
        throw new Error('请求未通过（'+res.status+'），请检查配对码或重新配对');
      }
      if(path==='/pair') return await res.json();
    } finally { clearTimeout(timeout); }
  }
  function pair() {
    const code=field('手机配对码','',{type:'password',maxLength:64}); code.input.autocomplete='off';
    modal('连接手机',[node('p','请核对手机显示的地址和证书。配对成功后会载入手机看板，替换当前草稿。','quiet'),code.label],'配对',async id=>{
      const value=code.input.value.trim(); check(value,'请输入配对码');
      const res=await post('/pair',value,{'Content-Type':'text/plain'}); if(id!==modalId) return;
      check(res && typeof res.token==='string' && res.token.length>0,'配对返回数据异常');
      config=validate(res.config); token=res.token; pageIndex=selected=0; undo.length=redo.length=0;
      $('mode').textContent='手机已配对'; $('publish').hidden=false; render();
    });
  }
  $('publish').onclick=async()=>{
    $('publish').disabled=true;
    try {
      const body=JSON.stringify(validate(config));
      if(local) window.Phone.publish(body);
      else if(remote && token) await post('/publish',body,{'Content-Type':'application/json',Authorization:'Bearer '+token});
      else throw new Error('请先配对');
      notify('已发送，请在手机上确认应用');
    } catch(e){notify(e.message);} finally { $('publish').disabled=false; }
  };
  if(local) {
    $('mode').textContent='本机编辑'; $('publish').hidden=false; $('publish').textContent='应用至桌面';
    $('export').hidden=true; $('import').onclick=()=>editor(false,'');
    try { const text=window.Phone.load(); if(text) config=validate(parse(text)); }
    catch(e){notify('未能载入配置，当前为示例：'+e.message);}
  }
  orient(false);
  if(remote) {
    $('mode').textContent='未配对'; $('pair').hidden=false; $('pair').onclick=pair; pair();
    window.addEventListener('pagehide',()=>{ token=''; $('publish').hidden=true; $('mode').textContent='未配对'; });
  }
})();
