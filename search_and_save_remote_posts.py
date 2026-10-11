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
    
    # 1. Initialize MCP session
    init_payload = json.dumps({
        'jsonrpc': '2.0', 'id': 1, 'method': 'initialize',
        'params': {'protocolVersion': '2024-11-05', 'capabilities': {}, 'clientInfo': {'name': 'linkedin_searcher', 'version': '1.0'}}
    })
    conn.request('POST', '/mcp', init_payload, {
        'Content-Type': 'application/json',
        'Accept': 'application/json, text/event-stream'
    })
    res = conn.getresponse()
    session_id = res.getheader('Mcp-Session-Id')
    res.read()
    print(f"MCP Session initialized: {session_id}")
    
    # 2. Search posts
    keywords = "Java remote B2B hiring"
    print(f"Executing linkedin_search_posts with query: '{keywords}' limit=25...")
    search_res = mcp_call(conn, session_id, 2, 'linkedin_search_posts', {
        'keywords': keywords,
        'datePosted': 'week',
        'sortBy': 'latest',
        'limit': 25
    })
    
    text_content = search_res.get('result', {}).get('content', [{}])[0].get('text', '{}')
    try:
        parsed_search = json.loads(text_content)
    except Exception as e:
        print("Raw text:", text_content[:400])
        return

    posts = parsed_search.get('posts', [])
    print(f"Discovered posts: {len(posts)}")
    
    if not posts:
        print("No posts found. Trying alternative query...")
        keywords = "Java part-time freelance remote"
        search_res = mcp_call(conn, session_id, 3, 'linkedin_search_posts', {
            'keywords': keywords,
            'datePosted': 'any',
            'sortBy': 'latest',
            'limit': 25
        })
        text_content = search_res.get('result', {}).get('content', [{}])[0].get('text', '{}')
        parsed_search = json.loads(text_content)
        posts = parsed_search.get('posts', [])
        print(f"Discovered posts (retry): {len(posts)}")

    urns_to_save = [p['urn'] for p in posts[:20] if p.get('urn')]
    print(f"URNs to persist ({len(urns_to_save)}): {urns_to_save}")
    
    if urns_to_save:
        save_res = mcp_call(conn, session_id, 4, 'linkedin_save_posts', {
            'urns': urns_to_save
        })
        save_text = save_res.get('result', {}).get('content', [{}])[0].get('text', '{}')
        print("Save result:", save_text)
    else:
        print("No valid URNs to save.")

if __name__ == '__main__':
    main()
