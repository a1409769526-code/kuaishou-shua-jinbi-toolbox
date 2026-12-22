"""mitmproxy addon: 从手机快手极速版流量里捞 Cookie。

用法:
  mitmdump -s mitm_addon.py --listen-port 8888

输出:
  D:\\dsh-workspace\\ql-ks\\data\\captured-cookies.log   (每行 JSON: time, host, path, cookie)
  D:\\dsh-workspace\\ql-ks\\data\\cookie-realtime.txt     (最近一次含 kwpsec 的完整 cookie 原文)
"""
import json
import os
import re
import time

BASE = r"D:\dsh-workspace\ql-ks\data"
os.makedirs(BASE, exist_ok=True)
LOG = os.path.join(BASE, "captured-cookies.log")
RT = os.path.join(BASE, "cookie-realtime.txt")

NEEDLE = ("kuaishou", "nebula", "gifshow", "kwaixiaodian", "yximgs")
KEYWORDS = ("kwpsec", "kuaishou.web.cp.api", "userId=", "token=")


def is_kuaishou(host: str) -> bool:
    h = (host or "").lower()
    return any(n in h for n in NEEDLE)


def extract(headers) -> str:
    for k, v in headers.items():
        if k.lower() == "cookie":
            return v
    return ""


def dump(flow, cookie: str, note: str = ""):
    rec = {
        "time": time.strftime("%Y-%m-%d %H:%M:%S"),
        "host": flow.request.pretty_host,
        "path": flow.request.path[:300],
        "note": note,
        "cookie": cookie,
    }
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")
    if any(k in cookie for k in KEYWORDS):
        with open(RT, "w", encoding="utf-8") as f:
            f.write(cookie)
        print("\n[COOKIE HIT] " + flow.request.pretty_host + " -> " + cookie[:200] + "\n", flush=True)


class Grab:
    def request(self, flow):
        try:
            if not is_kuaishou(flow.request.pretty_host):
                return
            c = extract(flow.request.headers)
            if c:
                dump(flow, c, note="request")
        except Exception as e:
            print("[addon error]", e, flush=True)

    def response(self, flow):
        try:
            if not is_kuaishou(flow.request.pretty_host):
                return
            sc = flow.response.headers.get_all("set-cookie")
            c = extract(flow.request.headers)
            if sc or c:
                merged = c
                for item in sc or []:
                    pair = item.split(";")[0]
                    merged = (merged + "; " if merged else "") + pair
                dump(flow, merged, note="response")
        except Exception as e:
            print("[addon error]", e, flush=True)

    def error(self, flow):
        try:
            print("[TLS/conn error] %s %s" % (flow.request.pretty_host, flow.error), flush=True)
        except Exception:
            pass


addons = [Grab()]
