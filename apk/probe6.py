import zipfile, collections
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
libs = [n for n in z.namelist() if n.startswith('lib/')]
arch = collections.Counter(n.split('/')[1] for n in libs)
print(arch)
for n in libs[:15]: print(n)
