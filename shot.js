// shot.js <out.png> [serial] —— 正确保存二进制截图（PowerShell 的 > 会写成 UTF-16 弄坏 png）
const {execFileSync}=require('child_process');const fs=require('fs');
const ADB=process.env.ADB_PATH||'C:\\Android\\platform-tools\\adb.exe';
const out=process.argv[2]||'data/shots/cur.png';const ser=process.argv[3]||'b49e8e20';
fs.writeFileSync(out,execFileSync(ADB,['-s',ser,'exec-out','screencap','-p'],{maxBuffer:32*1024*1024}));
console.log(out);
