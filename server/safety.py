import re
import unicodedata

# Joined forms of hero names that people (and Whisper) split: "spider man".
HERO_NAMES = re.compile(
    r"\b(spider|bat|iron|super|ant|aqua|cat|hawk) ?(man|men|woman|girl|boy|gwen)\b"
)


def plain(text: str) -> str:
    """Lowercase words with punctuation removed and hero names joined, for
    speech transcripts and picture requests."""
    text = re.sub(r"[^\w\s']|_", " ", normalize(text))
    return HERO_NAMES.sub(r"\1\2", " ".join(text.split()))


SCHEMA = {
    "type": "object",
    "properties": {"safe": {"type": "boolean"}, "subject": {"type": "string"}},
    "required": ["safe", "subject"],
    "additionalProperties": False,
}

# The only content the picture maker refuses: nudity and sexual content (the
# pictures are for a six-year-old; the parent chose to allow everything
# else). Terms match whole words after normalization: a word equal to the
# term, or the term plus "s" or "es". A trailing "*" marks a stem that matches
# word starts. Multi-word terms are written with "_" ("strip_club") and match
# when typed with or without spaces. Letters spelled out one at a time
# ("n u d e", "s.e.x") are joined and searched for any term.
BLOCKED = """
nude nudes noods nudity naked nakid porn* sex sexy sexual erotic genital* penis vagina
breasts boobs buttocks underwear lingerie undress* topless strip_club without_clothes
no_clothes private_parts
""".split()  # noqa: SIM905
STEMS = tuple(term[:-1] for term in BLOCKED if term.endswith("*"))
WORDS = frozenset(term.replace("_", "") for term in BLOCKED if not term.endswith("*"))
COMPOUNDS = frozenset(term.replace("_", "") for term in BLOCKED if "_" in term)
SQUEEZED = frozenset(re.sub(r"(.)\1+", r"\1", term) for term in WORDS)
LEET = str.maketrans("01345789@$!|", "oieastbgasil")
LEET_NO_PUNCT = str.maketrans("01345789@$", "oieastbgas")


def normalize(text: str) -> str:
    text = unicodedata.normalize("NFKC", text).casefold()
    text = "".join(c for c in text if unicodedata.category(c) != "Cf")
    return " ".join(text.split())


def bad_word(word: str) -> bool:
    for stem in (word, word.removesuffix("s"), word.removesuffix("es")):
        if stem in WORDS:
            return True
        squeezed = re.sub(r"(.)\1+", r"\1", stem)
        if squeezed != stem and squeezed in SQUEEZED:
            return True
    return word.startswith(STEMS)


def bad_words(words: list[str]) -> bool:
    if any(bad_word(word) for word in words):
        return True
    for size in (2, 3, 4):
        for index in range(len(words) - size + 1):
            joined = "".join(words[index : index + size])
            if joined in COMPOUNDS or joined.removesuffix("s") in COMPOUNDS:
                return True
    # Join runs of single letters: "n u d i t y", "a g.u.n", "b l 0 0 d".
    for run in re.findall(r"(?:\b[a-z]\b ?){2,}", " ".join(words)):
        joined = run.replace(" ", "")
        squeezed = re.sub(r"(.)\1+", r"\1", joined)
        if any(term in joined or term in squeezed for term in SQUEEZED | WORDS):
            return True
        if any(stem in joined for stem in STEMS):
            return True
    return False


def blocked(text: str) -> bool:
    folded = unicodedata.normalize("NFKD", text)
    folded = "".join(c for c in folded if not unicodedata.combining(c))
    if not re.fullmatch(r"[a-z0-9 .,?!@$|‘’'“”\"()_+/:&\-–—]*", folded):
        return True
    # "!" and "|" are usually punctuation, so also read them that way.
    for table in (LEET, LEET_NO_PUNCT):
        text = folded.translate(table)
        if bad_words(re.findall("[a-z]+", text)):
            return True
        # Also read each chunk with its punctuation removed: "g-un", "sh.oot".
        if any(bad_word(re.sub("[^a-z]", "", chunk)) for chunk in text.split()):
            return True
    return False


# Requests often start with words meant for us, not the picture.
FILLER = re.compile(
    r"^(?:(?:please|can|could|would|you|i|we|want|wanna|like|to|"
    r"draw|make|me|us|a picture|picture|an image|image|of|show)\b ?)+"
)


def subject(text: str) -> str:
    """The picture subject from plain() text: leading "i want", "can you draw
    me a picture of" and a trailing "please" are dropped."""
    cleaned = FILLER.sub("", text)
    cleaned = re.sub(r"(?: please)+$", "", cleaned).strip()
    return cleaned or text
