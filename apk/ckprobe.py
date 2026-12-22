import sqlite3
uri = "file:C:/Users/51676/AppData/Local/Google/Chrome/User%20Data/Default/Network/Cookies?mode=ro&immutable=1"
try:
    con = sqlite3.connect(uri, uri=True)
    rows = con.execute("select host_key,name from cookies where host_key like '%kuaishou%' or host_key like '%gifshow%' or host_key like '%yxcorp%'").fetchall()
    print("kuaishou rows:", len(rows))
    for r in rows[:40]: print(r)
    print("total:", con.execute("select count(*) from cookies").fetchone()[0])
    con.close()
except Exception as e:
    print("ERR", e)
