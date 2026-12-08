# wavr desktop: Discord presence fixes applied after handoff3.
# 1) track change shows the new song right away (no clear while the next track buffers),
# 2) pause clears only after 4 s, 3) re-send once the duration is known,
# 4) status line shows the song (status_display_type 2), "Visit wavr" button,
# 5) default Discord application is wavr's own.
import sys, os
root = sys.argv[1] if len(sys.argv) > 1 else "."
p = os.path.join(root, "desktop/src/main/kotlin/com/music/wavr/desktop/services/Connections.kt")
s = open(p, encoding="utf-8").read()
n = 0
a = 'const val DEFAULT_APP_ID = "1521756469433991299"'
if a in s:
    s = s.replace(a, 'const val DEFAULT_APP_ID = "1579825880635670591"'); n += 1
else:
    print("desktop-discord appid anchor MISS")
a = '                put("type", 2)\n'
if a in s and "status_display_type" not in s:
    s = s.replace(a, a + '                put("status_display_type", 2)\n', 1); n += 1
else:
    print("desktop-discord type anchor MISS")
a = '                s.thumbnailUrl?.takeIf'
b = '''                putJsonArray("buttons") { add(buildJsonObject { put("label", "Visit wavr"); put("url", "https://github.com/flamex111/wavr") }) }
'''
if a in s and '"Visit wavr"' not in s:
    s = s.replace(a, b + a, 1); n += 1
else:
    print("desktop-discord button anchor MISS")
old = s[s.index("        if (x.discordEnabled) {"):s.index("        } else if (lastDiscordKey.isNotEmpty())")]
new = '''        if (x.discordEnabled) {
            val nowMs = System.currentTimeMillis()
            if (s?.videoId != lastPresenceTrack) { lastPresenceTrack = s?.videoId; lastPlayingAt = nowMs }
            if (st.isPlaying || st.isBuffering) lastPlayingAt = nowMs
            val live = s != null && nowMs - lastPlayingAt < 4000
            val k2 = "${s?.videoId}|$live|${st.durationMs > 0}"
            if (k2 != lastDiscordKey) { lastDiscordKey = k2; discord.update(x.discordAppId.ifBlank { DiscordPresence.DEFAULT_APP_ID }, st.copy(isPlaying = live)) }
'''
if "lastPresenceTrack" not in s:
    s = s.replace(old, new, 1)
    s = s.replace("    private var lastDiscordKey = \"\"\n", "    private var lastDiscordKey = \"\"\n    private var lastPresenceTrack: String? = null\n    private var lastPlayingAt = 0L\n", 1)
    n += 1
open(p, "w", encoding="utf-8").write(s)
print("desktop-discord edits", n)
