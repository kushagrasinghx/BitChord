# Custom lyrics providers: the manifest format

BitChord can ask the listener's own servers for lyrics, alongside the
built-in databases. A server participates with two pieces: a manifest
file describing it, and one query endpoint. No registration, no key.

## The manifest file

Host a JSON file anywhere over HTTP(S), e.g.
`https://example.com/lyrics-manifest.json`:

```json
{
  "name": "Home server",
  "version": 1,
  "query": "/lyrics",
  "wordTimings": true
}
```

- `name` — what the file calls itself. Suggested as the provider's label
  when adding; the listener's own label wins.
- `version` — must be `1`, the only version the app speaks. Anything else
  is refused rather than guessed at.
- `query` — the lyrics endpoint, absolute or relative to the manifest URL.
- `wordTimings` — advisory only: whether the endpoint sends per-word runs.
  Ranking uses the lines that actually arrive, not the claim.

## The query endpoint

Asked as `GET {query}?title=&artist=&album=&durationMs=`, all
percent-encoded. Answer either the JSON below or plain LRC — the client
tells them apart by the first non-blank character, so serve whichever is
easier:

```json
{
  "lines": [
    { "t": 12000, "x": "hello world", "w": [[12000, "hello"], [12500, "world"]] },
    { "t": 18000, "x": "second line" }
  ]
}
```

- `t` — line start in milliseconds, required, non-negative.
- `x` — the line's text, required. A blank text is an instrumental break.
- `w` — optional `[startMs, word]` runs. Missing `w` is a line-synced
  answer, same as LRC without word stamps.
- Malformed lines drop out individually; a body with no usable lines is a
  miss, never empty lyrics.
- Keep answers under 2000 lines.

## Minimal example server

```python
from flask import Flask, jsonify, request

app = Flask(__name__)

@app.get("/lyrics-manifest.json")
def manifest():
    return jsonify(
        name="Home server",
        version=1,
        query="/lyrics",
        wordTimings=True,
    )

@app.get("/lyrics")
def lyrics():
    title = request.args.get("title", "")
    # ... look the track up, return [] when unknown ...
    return jsonify(lines=[
        {"t": 12000, "x": "first line", "w": [[12000, "first"], [12600, "line"]]},
        {"t": 18000, "x": "second line"},
    ])
```

## Behavior notes

- Custom providers race after the built-ins on every automatic lookup;
  each lane is capped at ten seconds, so a sleeping server delays nothing.
- A win is credited to the provider's label on the lyric panel.
- The manifest is read when the provider is added. Moving the endpoint
  later means re-adding: the saved provider points at the resolved query
  URL, not the manifest.
