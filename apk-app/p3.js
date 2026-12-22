const fs=require('fs');
const x=fs.readFileSync('D:/dsh-workspace/ql-ks/apk-app/u5.xml','utf8');
const re=/text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/g;
let m;
while(m=re.exec(x)){
  if(!m[1]) continue;
  console.log(m[1],'|',Math.round((+m[2]+ +m[4])/2),Math.round((+m[3]+ +m[5])/2));
}