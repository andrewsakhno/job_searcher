import http.client
import json
import time

def main():
    conn = http.client.HTTPConnection('127.0.0.1', 8080, timeout=120)

    # 1. Initialize MCP session
    conn.request('POST', '/mcp', json.dumps({
        'jsonrpc': '2.0', 'id': 1, 'method': 'initialize',
        'params': {'protocolVersion': '2024-11-05', 'capabilities': {}, 'clientInfo': {'name': 'linkedin_eu_remote_searcher', 'version': '1.0'}}
    }), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
    res = conn.getresponse()
    sid = res.getheader('Mcp-Session-Id')
    res.read()
    print(f"MCP session initialized: {sid}")

    # 2. Queries focused on EU Remote, Europe remote B2B, Java, Backend
    queries = [
        "Java Europe remote B2B hiring",
        "Senior Java EU remote",
        "Java backend remote European Union",
        "Senior Java remote EMEA B2B"
    ]

    total_saved = 0
    for idx, q in enumerate(queries, start=2):
        print(f"\n==========================================")
        print(f"[MCP Call] linkedin_search_posts: '{q}'")
        print(f"==========================================")
        conn.request('POST', '/mcp', json.dumps({
            'jsonrpc': '2.0',
            'id': idx * 10,
            'method': 'tools/call',
            'params': {
                'name': 'linkedin_search_posts',
                'arguments': {
                    'keywords': q,
                    'datePosted': 'month',
                    'sortBy': 'latest',
                    'limit': 15
                }
            }
        }), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream', 'Mcp-Session-Id': sid})
        res = conn.getresponse()
        raw = res.read().decode('utf-8')
        posts = []
        for line in raw.splitlines():
            if line.startswith('data:'):
                parsed = json.loads(line[5:].strip())
                text = parsed.get('result', {}).get('content', [{}])[0].get('text', '{}')
                try:
                    data = json.loads(text)
                    posts = data.get('posts', [])
                except Exception:
                    pass
                break
        print(f"-> Discovered {len(posts)} posts in search cache.")

        # Save all posts from cache via MCP
        print(f"[MCP Call] linkedin_save_posts (all=true)...")
        conn.request('POST', '/mcp', json.dumps({
            'jsonrpc': '2.0',
            'id': idx * 10 + 1,
            'method': 'tools/call',
            'params': {
                'name': 'linkedin_save_posts',
                'arguments': {
                    'all': True
                }
            }
        }), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream', 'Mcp-Session-Id': sid})
        res = conn.getresponse()
        raw_save = res.read().decode('utf-8')
        for line in raw_save.splitlines():
            if line.startswith('data:'):
                parsed_save = json.loads(line[5:].strip())
                save_text = parsed_save.get('result', {}).get('content', [{}])[0].get('text', '{}')
                try:
                    s_data = json.loads(save_text)
                    cnt = s_data.get('savedCount', 0)
                    total_saved += cnt
                    print(f"-> Successfully saved: {cnt} posts")
                except Exception:
                    print(f"-> Save output: {save_text[:300]}")
                break

        time.sleep(3)

    print(f"\nAll EU remote search and save operations completed. Total newly saved/updated: {total_saved}")

if __name__ == '__main__':
    main()
