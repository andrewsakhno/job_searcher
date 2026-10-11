import http.client
import json
import time

def mcp_call(conn, session_id, req_id, tool_name, arguments):
    payload = json.dumps({
        'jsonrpc': '2.0',
        'id': req_id,
        'method': 'tools/call',
        'params': {
            'name': tool_name,
            'arguments': arguments
        }
    })
    conn.request('POST', '/mcp', payload, {
        'Content-Type': 'application/json',
        'Accept': 'application/json, text/event-stream',
        'Mcp-Session-Id': session_id
    })
    res = conn.getresponse()
    raw = res.read().decode('utf-8')
    for line in raw.splitlines():
        if line.startswith('data:'):
            return json.loads(line[5:].strip())
    if raw.strip().startswith('{'):
        return json.loads(raw)
    return {'error': raw}

def main():
    conn = http.client.HTTPConnection('127.0.0.1', 8080, timeout=120)
    
    # 1. Init MCP session
    conn.request('POST', '/mcp', json.dumps({
        'jsonrpc': '2.0', 'id': 1, 'method': 'initialize',
        'params': {'protocolVersion': '2024-11-05', 'capabilities': {}, 'clientInfo': {'name': 'linkedin_collector', 'version': '1.0'}}
    }), {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
    res = conn.getresponse()
    session_id = res.getheader('Mcp-Session-Id')
    res.read()
    print(f"Connected, Session: {session_id}")

    # Queries designed to surface freelance, part-time, contract, and remote Java work
    queries = [
        {"keywords": "Java contractor B2B remote", "datePosted": "month"},
        {"keywords": "Java freelance remote", "datePosted": "month"},
        {"keywords": "Java part-time remote", "datePosted": "month"},
        {"keywords": "Java Spring Boot remote hiring", "datePosted": "week"}
    ]
    
    total_saved_urns = set([
        'urn:li:activity:92196974302', 'urn:li:activity:92207541458',
        'urn:li:activity:91734631465', 'urn:li:activity:91283381606',
        'urn:li:activity:92260141412', 'urn:li:activity:90011811857',
        'urn:li:activity:94215866390', 'urn:li:activity:90817499619',
        'urn:li:activity:93765817101'
    ])
    
    req_counter = 10
    for q in queries:
        if len(total_saved_urns) >= 20:
            break
        print(f"\n--- Searching with query: {q['keywords']} ---")
        req_counter += 1
        search_res = mcp_call(conn, session_id, req_counter, 'linkedin_search_posts', {
            'keywords': q['keywords'],
            'datePosted': q['datePosted'],
            'sortBy': 'latest',
            'limit': 15
        })
        text_content = search_res.get('result', {}).get('content', [{}])[0].get('text', '{}')
        try:
            parsed = json.loads(text_content)
        except Exception:
            print("Failed to parse response:", text_content[:200])
            continue
            
        posts = parsed.get('posts', [])
        print(f"Received {len(posts)} posts")
        new_urns = []
        for p in posts:
            u = p.get('urn')
            if u and u not in total_saved_urns:
                new_urns.append(u)
                
        print(f"New URNs from this query: {len(new_urns)}")
        if new_urns:
            req_counter += 1
            save_res = mcp_call(conn, session_id, req_counter, 'linkedin_save_posts', {
                'urns': new_urns
            })
            save_text = save_res.get('result', {}).get('content', [{}])[0].get('text', '{}')
            try:
                save_data = json.loads(save_text)
                print(f"Saved {save_data.get('savedCount', 0)} posts. Total in DB: {len(total_saved_urns) + save_data.get('savedCount', 0)}")
                for u in new_urns:
                    total_saved_urns.add(u)
            except Exception:
                print("Save response raw:", save_text)
                
        # Small delay between query batches
        time.sleep(3)

    print(f"\nFinished collection. Total distinct posts in application: {len(total_saved_urns)}")

if __name__ == '__main__':
    main()
