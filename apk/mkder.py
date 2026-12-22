from cryptography import x509
pem = open(r"D:\dsh-workspace\ql-ks\.mitm\mitmproxy-ca-cert.pem","rb").read()
c = x509.load_pem_x509_certificate(pem)
der = c.public_bytes(__import__("cryptography.hazmat.primitives.serialization", fromlist=["Encoding"]).Encoding.DER)
open(r"D:\dsh-workspace\ql-ks\.mitm\mitmproxy-ca.cer","wb").write(der)
print("der bytes:", len(der))
print("subject:", c.subject.rfc4514_string())
