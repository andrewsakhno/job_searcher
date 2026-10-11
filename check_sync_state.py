import pg8000.native

con = pg8000.native.Connection('jobsearcher', host='127.0.0.1', port=5432, password='jobsearcher', database='jobsearcher')

trgs = con.run("SELECT trigger_name, event_manipulation, event_object_table FROM information_schema.triggers WHERE trigger_name LIKE '%sync%'")
print("Triggers:", trgs)

try:
    dirty = con.run("SELECT count(*), entity FROM sync_dirty GROUP BY entity")
    print("sync_dirty:", dirty)
except Exception as e:
    print("sync_dirty error:", e)

try:
    outbox = con.run("SELECT count(*), entity FROM sync_outbox GROUP BY entity")
    print("sync_outbox:", outbox)
except Exception as e:
    print("sync_outbox error:", e)

try:
    inbox = con.run("SELECT count(*), entity FROM sync_inbox GROUP BY entity")
    print("sync_inbox:", inbox)
except Exception as e:
    print("sync_inbox error:", e)
