// Minimal offline renderer for .dc.html (holes, sc-if, sc-for) to eyeball layouts.
const fs=require('fs'),path=require('path');
globalThis.DCLogic=class{constructor(p){this.props=p||{};this.state={}}setState(){}};
const get=(o,p)=>p.split('.').reduce((a,k)=>a==null?a:a[k],o);
function render(tpl,scope){
  tpl=tpl.replace(/<sc-for list="\{\{\s*([\w.]+)\s*\}\}" as="(\w+)"[^>]*>([\s\S]*?)<\/sc-for>/g,(_,l,as,inner)=>(get(scope,l)||[]).map((it,i)=>render(inner,Object.assign({},scope,{[as]:it,$index:i}))).join(''));
  let prev;do{prev=tpl;tpl=tpl.replace(/<sc-if value="\{\{\s*([\w.]+)\s*\}\}"[^>]*>((?:(?!<sc-if)[\s\S])*?)<\/sc-if>/g,(_,v,inner)=>get(scope,v)?inner:'')}while(tpl!==prev);
  tpl=tpl.replace(/\s(on[A-Z]\w*)="\{\{[^}]*\}\}"/g,'');
  return tpl.replace(/\{\{\s*([\w.$]+)\s*\}\}/g,(_,p)=>{const v=get(scope,p);return typeof v==='function'||v==null?'':String(v)});
}
const [src,out,...names]=process.argv.slice(2);
for(const n of names){
  const html=fs.readFileSync(path.join(src,n+'.dc.html'),'utf8');
  const helmet=html.match(/<helmet>([\s\S]*?)<\/helmet>/)[1];
  const body=html.match(/<x-dc>([\s\S]*?)<\/x-dc>/)[1].replace(/<helmet>[\s\S]*?<\/helmet>/,'');
  const script=html.match(/<script type="text\/x-dc"[^>]*>([\s\S]*?)<\/script>/)[1];
  const dp=JSON.parse(html.match(/data-props='([^']*)'/)[1]);const props={};for(const k in dp)if(dp[k]&&'default' in dp[k])props[k]=dp[k].default;
  const C=new Function(script+'\nreturn Component;')();const vals=new C(props).renderVals();
  fs.writeFileSync(path.join(out,n+'.html'),'<!doctype html><html><head><meta charset="utf-8">'+helmet+'</head><body style="margin:0">'+render(body,vals)+'</body></html>');
}
