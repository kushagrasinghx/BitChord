# Custom catalog addons: serve your own source

BitChord plays from sources, and a source can be yours: an ordinary HTTP
server speaking three endpoints. No SDK, no registration — addons are
described, not coded. Install one under Settings → Sources → + with the
base URL, Test it, Save it, and it joins the ranking: search pools it
with everything else, streams resolve through it, per-addon quality,
enable toggle and reorder included.

## 1. `GET /manifest.json` — who you are

```json
{
  "id": "mycatalog",
  "name": "My Catalog",
  "version": "1.0.0",
  "resources": ["search"],
  "settings": [
    {"key": "quality", "default": "high",
     "options": [{"value": "high", "label": "High"},
                 {"value": "lossless", "label": "Lossless"}]}
  ]
}
```

- `resources: ["search"]` is the one thing required (`search` is the
  only catalogue resource the app asks for). An addon that declares
  nothing is still given the benefit of the doubt and probed anyway.
- A `quality` select is special: its options become the tier picker for
  the addon, and the listener's pick travels as `?quality=` on every
  request. Other settings just send their declared defaults.
- `allowDownloads: 0` keeps the addon to playback only (a download
  skips it). Absent means allowed.
- `checkValidLossless: 1` limits the addon to outputs that can carry
  lossless audio. Absent means no such requirement.
- `bitchordAuth: 1` makes every request carry the app's auth proof.
  An addon that leaves it out but answers `401` with
  `WWW-Authenticate: BitChord` gets the same treatment, one round
  trip later.

## 2. `GET /search` — what you hold

Query parameters: `q` (always present), plus `title` and `artist` when
the app is matching a known track rather than a typed query, plus
`quality` (the tier being asked for) and any declared setting defaults.

```json
{ "tracks": [
  { "id": "trk_001", "title": "Late Night", "artist": "Some Artist",
    "album": "Small Hours", "duration": 224,
    "artworkURL": "https://…/cover.jpg",
    "format": "flac", "audioQuality": "lossless" }
] }
```

- Return only what you have. `duration` is seconds (`240.0` parses fine).
- `format` names the row (`mp3`, `flac`, `aac`, …); `audioQuality`
  states the tier. An immersive mix is told apart by `audioMode`
  (`STEREO`, `DOLBY_ATMOS`, `SONY_360RA`), `audioModes`, or `atmos`.
- Track ids are yours to choose — they travel back as an opaque path
  segment, so anything (including `/` or `?`) survives the round trip.

## 3. `GET /stream/{trackId}` — the playable URL

Same query parameters as search, plus `atmos` where relevant. Answer:

```json
{ "url": "https://…/audio/trk_001.flac", "format": "flac",
  "quality": "lossless", "codec": "flac", "container": "flac",
  "encrypted": false }
```

- `url` is the only field that matters; the rest describes it.
  `manifest` (`none`, `hls`, `dash`) says what the URL points at where
  the extension does not.
- `encrypted` must be `false` or absent. Anything else is refused.

## Minimal example

```python
from flask import Flask, jsonify, request

app = Flask(__name__)
CATALOG = {"trk_001": {"title": "Late Night", "artist": "Some Artist",
                       "file": "https://cdn.example.com/t/trk_001.flac"}}

@app.get("/manifest.json")
def manifest():
    return jsonify(id="mycatalog", name="My Catalog", version="1.0.0",
                   resources=["search"])

@app.get("/search")
def search():
    q = request.args.get("q", "").lower()
    return jsonify(tracks=[
        {"id": tid, **t} for tid, t in CATALOG.items()
        if q in (t["title"] + " " + t["artist"]).lower()])

@app.get("/stream/<track_id>")
def stream(track_id):
    return jsonify(url=CATALOG[track_id]["file"],
                   format="flac", encrypted=False)
```

Check it with curl before adding it:

```sh
curl "$BASE/manifest.json"
curl "$BASE/search?q=late"
curl "$BASE/stream/trk_001"
```

## Scope notes

- An addon is a *source* (search + streams). Catalogs below are how the
  same addon also gets browsed.
- Matching is the app's job: candidates from all enabled sources are
  pooled per entry and the closest recording wins, so an addon holding
  a track YouTube Music lacks still matches.

## Catalogs: browsable rows (Stremio-compatible)

Browsing lives in a separate file from streaming: serve a `catalog.json`
next to (or instead of) your manifest, and register that URL under
Settings → Sources → Catalogs. An addon's own `manifest.json` is never
read for shelves — catalogs and streams stay in different registries,
even when they live on the same host.

```json
{
  "id": "mycatalog",
  "name": "My Catalog",
  "version": "1.0.0",
  "catalogs": [{"type": "album", "id": "top", "name": "Top Albums"}]
}
```

Each entry becomes a shelf on Home, headed by its `name`. Serve it at
`GET /catalog/{type}/{id}.json`, with optional path extras for paging
(`/catalog/album/top/skip=20.json`) and filtering
(`/catalog/album/top/genre=Pop.json`):

```json
{ "metas": [
  { "id": "a1", "type": "album", "name": "Late Night",
    "poster": "https://…/cover.jpg", "artist": "Some Artist",
    "description": "…" }
] }
```

`artist` is BitChord's convention on top of Stremio's shape, which has
no artist slot: when it is missing, an `"Artist – Title"` name is split
instead. Details live at `GET /meta/{type}/{id}.json`
(`{"meta": {…}}`, same object).

Tapping a card resolves the entry to a stream through every enabled
source, exactly like a search hit — declaring a catalog never obliges
the addon to serve its streams, and serving streams never requires
declaring a catalog. The two halves stay independently useful.
