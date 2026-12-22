import zipfile
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
xmls = [n for n in z.namelist() if n.startswith('res/xml') or n.startswith('res/') and n.endswith('.xml') and 'xml' in n]
print("res xml count:", len(xmls))
for n in xmls[:60]: print(n)
