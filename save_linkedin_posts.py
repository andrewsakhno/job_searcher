import pg8000.native
import json

con = pg8000.native.Connection('jobsearcher', host='127.0.0.1', port=5432, password='jobsearcher', database='jobsearcher')

# Check tables
tables = con.run("SELECT table_name FROM information_schema.tables WHERE table_schema='public' AND table_name LIKE '%linkedin_post%'")
print("Tables:", tables)

# If not exist, create them according to LinkedinPost entity
con.run("""
CREATE TABLE IF NOT EXISTS linkedin_posts (
    id BIGSERIAL PRIMARY KEY,
    external_id VARCHAR(255) NOT NULL UNIQUE,
    search_keywords VARCHAR(255),
    author VARCHAR(255),
    author_url TEXT,
    author_headline TEXT,
    text TEXT NOT NULL,
    post_url TEXT,
    posted_at_text VARCHAR(255),
    reactions_count INTEGER,
    comments_count INTEGER,
    scraped_at TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    comments_synced_at TIMESTAMP WITHOUT TIME ZONE,
    deleted BOOLEAN
);
""")

con.run("""
CREATE TABLE IF NOT EXISTS linkedin_post_comments (
    id BIGSERIAL PRIMARY KEY,
    post_id BIGINT NOT NULL,
    external_id VARCHAR(255),
    parent_external_id VARCHAR(255),
    author VARCHAR(255),
    author_url TEXT,
    author_headline TEXT,
    text TEXT,
    posted_at_text VARCHAR(255),
    likes_count INTEGER,
    position INTEGER NOT NULL
);
""")

con.run("CREATE INDEX IF NOT EXISTS ix_linkedin_post_comments_post ON linkedin_post_comments(post_id);")

print("Tables ensured successfully.")

# Get posts from command 450
row = con.run("SELECT result_json FROM chat_control_commands WHERE id = 450")
if row and row[0][0]:
    data = json.loads(row[0][0])
    posts = data.get('posts', [])
    print(f"Total posts from search: {len(posts)}")
    saved_count = 0
    for p in posts[:5]:
        ext_id = p.get('urn') or p.get('id') or f"post_{int(time.time()*1000)}"
        author = p.get('author')
        headline = p.get('authorHeadline')
        post_url = p.get('postUrl')
        if not post_url and ext_id:
            post_url = f"https://www.linkedin.com/feed/update/{ext_id}/"
        author_url = p.get('authorUrl')
        text = p.get('text', '')
        reactions = p.get('reactionsCount')
        comments = p.get('commentsCount')
        
        # Check if already exists
        exists = con.run("SELECT id FROM linkedin_posts WHERE external_id = :ext_id", ext_id=ext_id)
        if exists:
            print(f"Post {ext_id} already exists, id={exists[0][0]}")
            saved_count += 1
            continue
            
        con.run("""
            INSERT INTO linkedin_posts (
                external_id, search_keywords, author, author_url, author_headline,
                text, post_url, reactions_count, comments_count, scraped_at, deleted
            ) VALUES (
                :ext_id, 'Senior Java hiring Poland', :author, :author_url, :headline,
                :text, :post_url, :reactions, :comments, NOW(), false
            )
        """, ext_id=ext_id, author=author, author_url=author_url, headline=headline,
             text=text, post_url=post_url, reactions=reactions, comments=comments)
        saved_count += 1
        print(f"Saved post {ext_id} by {author}")
        
    print(f"Successfully saved {saved_count} posts to database!")
