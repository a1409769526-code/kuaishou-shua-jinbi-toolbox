const fs=require('fs');
const x=fs.readFileSync('D:/dsh-workspace/ql-ks/apk-app/u7.xml','utf8');
const re=/<node([^>]*)>/g; let m;
while(m=re.exec(x)){
  const a=m[1];
  const t=(/text="([^"]*)"/.exec(a)||[,''])[1];
  const d=(/content-desc="([^"]*)"/.exec(a)||[,''])[1];
  const b=(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(a));
  const c=(/class="([^"]*)"/.exec(a)||[,''])[1];
  if(!t && !d) continue;
  const cx=b?Math.round((+b[1]+ +b[3])/2):0, cy=b?Math.round((+b[2]+ +b[4])/2):0;
  console.log(JSON.stringify({t,d,c,cx,cy}));
}