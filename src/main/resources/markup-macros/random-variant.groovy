// Markup macro: treat the Markup's text as a "|||"-separated list of interchangeable phrasings and
// resolve to one of them at random each time. Lets a candidate write several equivalent variants of
// the same snippet (e.g. "Happy to relocate. ||| Open to relocation if needed.") instead of always
// sending the exact same wording to every application. A single variant (no "|||") just resolves to
// itself.
def variants = text.split(/\|\|\|/)*.trim().findAll { it }
variants ? variants[random.nextInt(variants.size())] : text
