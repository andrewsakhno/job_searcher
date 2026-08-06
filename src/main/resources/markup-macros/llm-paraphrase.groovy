// Markup macro: ask the currently active LLM engine to lightly reword the Markup's text, keeping
// meaning/tone/length intact — so the same snippet doesn't read as byte-for-byte identical on every
// application it gets filled into. Blocks on the LLM call (see MarkupMacroService); on any failure
// (engine unavailable, rate-limited, ...) the caller falls back to the raw stored text automatically.
def prompt = """Rewrite the following short text with slightly different wording, keeping the same \
meaning, tone, and approximate length. Reply with ONLY the rewritten text, no quotes, no commentary.

Text:
${text}"""
llm(prompt).trim()
