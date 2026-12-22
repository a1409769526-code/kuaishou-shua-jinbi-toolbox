import zipfile, collections
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
names = z.namelist()
pref = collections.Counter(n.split('/')[0] if '/' in n else n for n in names)
print(pref.most_common(20))
xmls = [n for n in names if n.endswith('.xml')]
print("total xml:", len(xmls))
for n in xmls[:30]: print(n)
