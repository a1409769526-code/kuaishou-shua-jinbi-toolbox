import zipfile, re, sys
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
names = z.namelist()
print("entries:", len(names))
# 找 network_security_config 相关 xml
cands = [n for n in names if n.lower().startswith('res/xml') or 'network' in n.lower()]
for n in cands[:40]:
    print("XML:", n)
# 直接扫 manifest 二进制里的字符串
man = z.read('AndroidManifest.xml')
print("manifest size:", len(man))
# 提取 manifest 中的可见 UTF-16 字符串
txt = man.decode('utf-16-le', errors='ignore')
hits = re.findall(r'[ -~]{4,}', txt)
key = [h for h in hits if 'network' in h.lower() or 'security' in h.lower() or 'cert' in h.lower()]
print("manifest strings matching:", key[:20])
