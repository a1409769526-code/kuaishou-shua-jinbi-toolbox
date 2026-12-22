const fs=require('fs');
const x=fs.readFileSync('D:/dsh-workspace/ql-ks/apk-app/ui4.xml','utf8');
const re=/<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*?>/g;
let m,out=[];
while(m=re.exec(x)){ const t=m[1]; if(!t) continue; const a=+m[2],b=+m[3],c=+m[4],d=+m[5];
  out.push({t,cx:Math.round((a+c)/2),cy:Math.round((b+d)/2),x1:a,y1:b,x2:c,y2:d}); }
console.log('total',out.length);
out.filter(o=>/领取|去|宝箱|金币|任务/.test(o.t)).slice(0,60).forEach(o=>console.log(o.t,'|',o.cx,o.cy));