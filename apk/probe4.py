import zipfile, re
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
names = [n for n in z.namelist() if n.startswith('r/') and n.endswith('.xml')]
needles_u16 = [b'\x00t\x00r\x00u\x00s\x00t\x00-\x00a\x00n\x00c\x00h\x00o\x00r\x00s',
               b'\x00n\x00e\x00t\x00w\x00o\x00r\x00k\x00-\x00s\x00e\x00c\x00u\x00r\x00i\x00t\x00y\x00-\x00c\x00o\x00n\x00f\x00i\x00g']
needles_u8 = [b'trust-anchors', b'network-security-config', b'certificates', b'debug-overrides']
hits = {}
for n in names:
    try:
        b = z.read(n)
    except Exception:
        continue
    for nd in needles_u16 + needles_u8:
        if nd in b:
            hits.setdefault(n, []).append(nd.decode('utf-16-le', 'ignore').replace('\x00','') if b'\x00' in nd else nd.decode())
print("candidates:", len(hits))
for n, k in list(hits.items())[:20]:
    print(n, k, len(z.read(n)))
