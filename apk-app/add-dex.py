import sys, zipfile, os, shutil

apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + '.tmp'
shutil.move(apk, tmp)
with zipfile.ZipFile(tmp, 'r') as zin:
    items = [(i, zin.read(i.filename)) for i in zin.infolist()]
with zipfile.ZipFile(apk, 'w', zipfile.ZIP_DEFLATED) as zout:
    for info, data in items:
        zout.writestr(info, data)
    zout.write(dex, 'classes.dex')
os.remove(tmp)
print('dex added:', os.path.getsize(apk), 'bytes')