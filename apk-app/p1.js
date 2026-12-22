const fs=require('fs');
const s=fs.readFileSync('ui2.xml','utf8');
const re=/<node[^>]*text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/g;
let m,out=[];
while((m=re.exec(s))){
  const t=m[1]; if(!t) continue;
  out.push({t,x1:+m[2],y1:+m[3],x2:+m[4],y2:+m[5]});
}
// 只打印左侧标题(x<200)和右侧按钮(x>900)
for(const n of out){ if(n.x1<200||n.x1>880) console.log(`${n.x1},${n.y1}-${n.x2},${n.y2}  ${n.t}`); }
console.log('total',out.length);
