'use strict';
const el = id => document.getElementById(id);
const instance = el('instance');
let token = '', revision = 0;
function add(parent, tag, text) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  parent.append(node);
  return node;
}
function reset() {
  revision++;
  token = '';
  el('token').value = '';
  instance.replaceChildren();
  el('results').replaceChildren();
  for (const node of [instance, el('reload'), el('exit')]) node.disabled = true;
  el('status').textContent = '未连接';
}
async function api(path) {
  const response = await fetch('/api/' + path, {headers:{Authorization:'Bearer ' + token},cache:'no-store',redirect:'error'});
  if (!response.ok) throw Error(String(response.status));
  return response.json();
}
const num = n => Number.isFinite(n) ? n.toLocaleString('zh-CN',{maximumFractionDigits:4}) : '—';
const delta = (a,b) => Number.isFinite(a) && Number.isFinite(b) ? num(a-b) : '—';
function draw(row) {
  const card = add(el('results'),'article');
  add(card,'h2','#'+num(row.rank)+'  '+row.checksum);
  add(card,'b',row.status + (row.winner?' · '+row.winner:'') + (row.reasonCode !== row.status && row.reasonCode !== 'UNKNOWN'?' / '+row.reasonCode:''));
  add(card,'p',num(row.calls)+' 次调用 · 累计 '+num(row.totalSeconds)+' 秒 · 平均 '+num(row.meanMs)+' ms');
  const table = add(card,'table');
  const header = add(add(table,'thead'),'tr');
  for(const label of ['方案','结果一致','检查行数','行数变化','耗时 ms','耗时变化 ms']) add(header,'th',label);
  const body=add(table,'tbody');
  for(const side of [row.baseline,...row.candidates]){
    const tr=add(body,'tr');
    const values=[side.id||'原文',side.equalResults===undefined?'—':side.equalResults?'是':'否',
      num(side.rowsExaminedMedian),side.id?delta(side.rowsExaminedMedian,row.baseline.rowsExaminedMedian):'—',
      num(side.serverMsMedian),side.id?delta(side.serverMsMedian,row.baseline.serverMsMedian):'—'];
    for(const value of values)add(tr,'td',value);
  }
  const details=add(card,'details');
  add(details,'summary','诊断与证据位置 ('+row.findings.length+')');
  const list=add(details,'ul');
  for(const f of row.findings)add(list,'li',f.code+'  '+f.locations.map(p=>p.path||(p.start!==undefined?'SQL ['+p.start+', '+p.end+')':'—')).join(' · '));
}
async function load(connect) {
  if(connect){const input=el('token').value; reset();token=input;}
  const current=++revision;
  el('results').replaceChildren();
  el('status').textContent='读取中…';
  try {
    if(connect){
      const ids=await api('instances');
      if(revision!==current)return;
      for(const id of ids)instance.add(new Option(id,id));
      for (const node of [instance, el('reload'), el('exit')]) node.disabled=false;
    }
    const data=await api(instance.value+'/report');
    if(revision!==current)return;
    for(const row of data.items)draw(row);
    el('status').textContent=instance.value+' · '+data.items.length+' 个模板';
  }catch(e){
    if(revision!==current)return;
    if(e.message==='401') reset();
    el('status').textContent=({'401':'访问令牌无效','403':'未获授权','409':'实例已有任务','429':'请求过多，请稍后重试'})[e.message]||'无法读取报告，请核对实例和文件。';
  }
}
el('connect').onclick=()=>load(true);
el('token').onkeydown=e=>{if(e.key==='Enter')load(true);};
el('reload').onclick=instance.onchange=()=>load(false);
el('exit').onclick=reset;
window.addEventListener('pagehide',reset);
