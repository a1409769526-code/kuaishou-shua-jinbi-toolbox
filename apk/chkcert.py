from cryptography import x509
p = r"D:\dsh-workspace\ql-ks\.mitm\mitmproxy-ca-cert.pem"
c = x509.load_pem_x509_certificate(open(p,"rb").read())
print("subject:", c.subject.rfc4514_string())
print("issuer :", c.issuer.rfc4514_string())
print("valid  :", c.not_valid_before_utc, "->", c.not_valid_after_utc)
for e in c.extensions:
    print("EXT:", e.oid._name, "critical=", e.critical, "->", e.value)
