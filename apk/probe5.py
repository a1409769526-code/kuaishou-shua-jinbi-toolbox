import zipfile, io
from androguard.core.axml import AXMLPrinter
p = r"D:\dsh-workspace\ql-ks\apk\ksjs-base.apk"
z = zipfile.ZipFile(p)
for n in ["r/b1/a1.xml", "r/b1/at.xml"]:
    print("="*30, n)
    b = z.read(n)
    try:
        print(AXMLPrinter(b).get_xml().decode('utf-8', 'ignore'))
    except Exception as e:
        print("parse err", e)
