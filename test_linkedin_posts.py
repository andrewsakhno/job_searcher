import pg8000.native
import json
import time

con = pg8000.native.Connection('jobsearcher', host='127.0.0.1', port=5432, password='jobsearcher', database='jobsearcher')

# 1. Reload extension
print("Requesting RELOAD_EXTENSION...")
res = con.run("INSERT INTO chat_control_commands (type, thread_id, payload_json, status, created_at) VALUES ('RELOAD_EXTENSION', 'GLOBAL', '{}', 'PENDING', NOW()) RETURNING id")
cmd_id = res[0][0]
print(f"RELOAD_EXTENSION cmd_id: {cmd_id}")

for _ in range(30):
    time.sleep(1)
    row = con.run("SELECT status FROM chat_control_commands WHERE id = :id", id=cmd_id)
    if row and row[0][0] in ('DONE', 'ERROR'):
        print(f"Reload status: {row[0][0]}")
        break

time.sleep(3)

# 2. Trigger SEARCH_LINKEDIN_POSTS
payload = json.dumps({
    'keywords': 'Senior Java hiring Poland',
    'datePosted': 'week',
    'sortBy': 'latest',
    'maxResults': 10
})

print("Dispatching SEARCH_LINKEDIN_POSTS...")
res = con.run("INSERT INTO chat_control_commands (type, thread_id, payload_json, status, created_at) VALUES ('SEARCH_LINKEDIN_POSTS', 'GLOBAL', :p, 'PENDING', NOW()) RETURNING id", p=payload)
search_id = res[0][0]
print(f"SEARCH_LINKEDIN_POSTS cmd_id: {search_id}")

for _ in range(60):
    time.sleep(2)
    row = con.run("SELECT status, result_json FROM chat_control_commands WHERE id = :id", id=search_id)
    status = row[0][0]
    if status in ('DONE', 'ERROR'):
        print(f"Search status: {status}")
        if row[0][1]:
            try:
                res_obj = json.loads(row[0][1])
                posts = res_obj.get('posts', [])
                print(f"Found posts count: {len(posts)}")
                for i, p in enumerate(posts[:5]):
                    print(f"\n--- Post {i+1} ---")
                    print(f"Author: {p.get('author')}")
                    print(f"Headline: {p.get('authorHeadline')}")
                    print(f"URL: {p.get('postUrl')}")
                    print(f"URN: {p.get('urn')}")
                    print(f"Reactions: {p.get('reactionsCount')}, Comments: {p.get('commentsCount')}")
                    text = p.get('text', '') or ''
                    print(f"Text snippet: {text[:200]}...")
            except Exception as e:
                print(f"Error parsing json: {e}")
                print("Raw result:", row[0][1][:300])
        break
    else:
        print(f"Waiting for completion... current status: {status}")
