import pg8000.native
import json
import time

con = pg8000.native.Connection('jobsearcher', host='127.0.0.1', port=5432, password='jobsearcher', database='jobsearcher')

cols = con.run("SELECT column_name FROM information_schema.columns WHERE table_name = 'chat_control_commands'")
print("Columns in chat_control_commands:", [c[0] for c in cols])

# Check recent commands
recent = con.run("SELECT id, type, status, created_at, executed_at, left(result_json, 100), left(error, 100) FROM chat_control_commands ORDER BY id DESC LIMIT 5")
for r in recent:
    print(r)
