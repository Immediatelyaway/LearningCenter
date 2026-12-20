"""Decode the text-compatible tool protocol without treating prose as a command."""
import json
import re

from .model import Choice

TOOL_FIELD = re.compile(r"""["']tool["']\s*:""", re.IGNORECASE)
FENCE = re.compile(r"\x60{3}(?:json)?\s*(.*?)\s*\x60{3}", re.IGNORECASE | re.DOTALL)
# Only interpret a prose-prefixed request for a non-mutating tool. An ambiguous
# write must be reissued as a clean, single action and pass Spring authorization.
READS = frozenset({
    "SCENE", "PREFERENCES", "LOOKUP_WORD", "LIST_WORDS", "SEARCH_LESSONS",
    "RECENT_VIDEOS", "SEARCH_VIDEOS", "LIST_FOLDERS", "VIDEO_DETAILS",
    "VIDEO_VOCABULARY", "READ_SUBTITLES", "REVIEW_CUES", "FIND_SUBTITLES",
    "LIST_TASKS", "LAST_RECOGNITION", "SEARCH_NOTES", "LIST_PLANS",
})


def decode(text: str) -> Choice | None:
    """Return None for a normal answer. Never render a broken tool envelope."""
    body = text.strip().lstrip("\ufeff").strip()
    fence = FENCE.fullmatch(body)
    if fence:
        body = fence[1].strip()
    if not TOOL_FIELD.search(body):
        if body.startswith("{") and (body == "{}" or re.search(r'"(?:args|plan|finish)"\s*:', body)):
            raise ValueError("incomplete tool envelope")
        return None
    if len(TOOL_FIELD.findall(body)) != 1:
        raise ValueError("multiple actions")
    start = body.find("{")
    if start < 0:
        raise ValueError("missing object")
    prefix = body[:start].strip()
    if prefix.endswith("\x60\x60\x60json") or prefix.endswith("\x60\x60\x60"):
        prefix = prefix.rsplit("\x60\x60\x60", 1)[0].strip()
        if not body.endswith("\x60\x60\x60"):
            raise ValueError("incomplete code fence")
        body = body[:-3]
    raw = json.loads(body[start:])
    choice = Choice.model_validate(raw)
    if prefix and (choice.tool not in READS or any(c in prefix for c in "[]{}")):
        raise ValueError("ambiguous command")
    return choice
