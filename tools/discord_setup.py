import os,sys,json,time,urllib.request,urllib.error
T=os.environ["DISCORD_BOT_TOKEN"];API="https://discord.com/api/v10"
def call(m,p,b=None):
    for _ in range(6):
        r=urllib.request.Request(API+p,method=m,data=json.dumps(b).encode() if b is not None else None,headers={"Authorization":"Bot "+T,"Content-Type":"application/json","User-Agent":"DiscordBot (https://github.com/flamex111/wavr, 1.0)"})
        try:
            with urllib.request.urlopen(r) as x:
                d=x.read();time.sleep(0.6);return json.loads(d) if d else {}
        except urllib.error.HTTPError as e:
            body=e.read().decode()
            if e.code==429:
                time.sleep(float(json.loads(body).get("retry_after",2))+0.3);continue
            print("ERR",m,p,e.code,body[:300]);return None
guilds=call("GET","/users/@me/guilds");print("guilds",[(g["id"],g["name"]) for g in guilds])
g=[x for x in guilds if x["name"].lower()=="wavr"] or guilds
G=g[0]["id"];print("using",G)
gd=call("GET",f"/guilds/{G}");everyone=G
PERM=lambda *n:str(sum(1<<i for i in n))
VIEW,SEND,HIST,REACT,CONNECT,SPEAK=10,11,16,6,20,21
CHAMP=0xd6c39a
roles={}
ex={r["name"]:r for r in call("GET",f"/guilds/{G}/roles")}
def role(n,color=0,perms="0",hoist=False,ment=False):
    if n in ex: roles[n]=ex[n]["id"];return
    r=call("POST",f"/guilds/{G}/roles",{"name":n,"color":color,"permissions":perms,"hoist":hoist,"mentionable":ment});roles[n]=r["id"]
role("Founder",CHAMP,str(1<<3),True)
role("Mods",0xb8b0a0,PERM(1,2,13,22,28,40),True,True)   # kick,ban,manage msgs,mention.. 
role("Contributors",0x8f8a80,"0",True)
role("Beta Testers",0x6f6b63,"0",False,True)
role("Member",0x4a4741,"0")
def ov(i,t,allow=0,deny=0):return {"id":i,"type":t,"allow":str(allow),"deny":str(deny)}
V=1<<VIEW;S=1<<SEND
ro=lambda:[ov(everyone,0,V|1<<HIST,S|1<<34|1<<35),ov(roles["Mods"],0,S)]  # read-only
staff=[ov(everyone,0,0,V),ov(roles["Mods"],0,V|S|1<<HIST),ov(roles["Founder"],0,V|S|1<<HIST)]
gate=[ov(everyone,0,0,V)]  # for member-only categories
mem=lambda:[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST|S|1<<6),ov(roles["Mods"],0,V|S)]
chans={}
exch=call("GET",f"/guilds/{G}/channels")
def chan(name,type_=0,parent=None,topic=None,ow=None,extra=None):
    for c in exch:
        if c["name"]==name and c["type"] in (type_,5 if name=="announcements" else type_) and c.get("parent_id")==parent:
            chans[name]=c["id"];return c["id"]
    b={"name":name,"type":type_}
    if parent:b["parent_id"]=parent
    if topic:b["topic"]=topic
    if ow is not None:b["permission_overwrites"]=ow
    if extra:b.update(extra)
    c=call("POST",f"/guilds/{G}/channels",b);chans[name]=c["id"];return c["id"]
start=chan("START HERE",4,ow=[ov(everyone,0,V|1<<HIST,S)])
chan("rules",0,start,"Read and accept to get in.",ro())
chan("welcome",0,start,"Start here: what wavr is and where to get it.",ro())
chan("announcements",0,start,"Releases and news.",ro())
chan("roles-info",0,start,"Who's who in the server.",ro())
app=chan("APP",4,ow=mem())
chan("releases",0,app,"New builds. Download links live here.",[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST,S),ov(roles["Mods"],0,S)])
chan("changelog",0,app,"What changed in each version.",[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST,S),ov(roles["Mods"],0,S)])
chan("roadmap",0,app,"What's next.",[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST,S),ov(roles["Mods"],0,S)])
chan("download",0,app,"Latest APK and install help.",[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST,S),ov(roles["Mods"],0,S)])
com=chan("COMMUNITY",4,ow=mem())
for n,t in[("general","Chat about anything."),("music-talk","What are you listening to?"),("playlists-share","Share playlists."),("memes","Keep it fun."),("off-topic","Everything else.")]:chan(n,0,com,t)
sup=chan("SUPPORT",4,ow=mem())
for n,t in[("help","Ask for help using wavr."),("bug-reports","Include device, Android version and steps."),("feature-requests","Suggest features, one per post."),("spotify-import-help","Spotify login and playlist import help.")]:chan(n,0,sup,t)
des=chan("DESIGN",4,ow=mem())
chan("themes-and-icons",0,des,"Obsidian, Bone, icons, ideas.");chan("screenshots",0,des,"Show your setup.")
dev=chan("DEV",4,ow=mem())
chan("contributing",0,dev,"Want to help build wavr? Start here.");chan("github-feed",0,dev,"Commits and releases.",[ov(everyone,0,0,V),ov(roles["Member"],0,V|1<<HIST,0)]);chan("pull-requests",0,dev,"Discuss PRs.")
vo=chan("VOICE",4,ow=mem())
for n in("Lounge","Listening Party","Dev Talk"):chan(n,2,vo)
st=chan("STAFF",4,ow=staff);chan("mod-chat",0,st);chan("mod-log",0,st)
# remove default empty channels
for c in exch:
    if c["name"] in("general","Text Channels","Voice Channels","General") and c["id"] not in chans.values() and c.get("parent_id") is None or (c["name"] in("general","General") and c["id"] not in chans.values()):
        call("DELETE",f"/channels/{c['id']}")
def post(ch,txt,pin=False):
    m=call("POST",f"/channels/{chans[ch]}/messages",{"content":txt})
    if m and pin:call("PUT",f"/channels/{chans[ch]}/pins/{m['id']}")
SITE="https://flamex111.github.io/wavr/";GH="https://github.com/flamex111/wavr"
post("rules","**wavr rules**\n1. Be respectful. No hate, harassment or slurs.\n2. No spam, ads or self-promo without asking a mod.\n3. No piracy links or cracked-app sharing.\n4. Keep things in the right channel.\n5. English or Hinglish is fine.\n6. Report bugs in #bug-reports with device and Android version.\n7. wavr is free, open source (GPL-3.0) and built on BitChord by kushagrasinghx. Credit where it is due.\n\nBy staying you accept these. Mods have the final say.",True)
post("welcome",f"# wavr\n*a free, open-source music player for Android.*\n\nSpotify login and playlist import, playback from YouTube, Obsidian and Bone themes, clean and quiet by design.\n\nDownload: {GH}/releases/latest\nWebsite: {SITE}\nSource: {GH}\n\nBuilt on BitChord (GPL-3.0).",True)
post("roles-info","**Founder**: made wavr.\n**Mods**: keep the place tidy.\n**Contributors**: shipped code or design.\n**Beta Testers**: try builds early.\n**Member**: everyone who accepts the rules.")
post("spotify-import-help","**FAQ**\nQ: Does wavr play Spotify audio?\nA: No. Spotify does not allow it. wavr logs in to Spotify and imports your playlists, then plays the tracks from YouTube.\nQ: Is it free?\nA: Yes, free and open source.",True)
post("download",f"Latest APK: {GH}/releases/latest",True)
post("contributing",f"Code: {GH}\nRead CONTRIBUTING.md, open an issue first for big changes.",True)
# community settings
patch={"verification_level":2,"default_message_notifications":1,"explicit_content_filter":2}
call("PATCH",f"/guilds/{G}",patch)
cm=call("PATCH",f"/guilds/{G}",{"features":sorted(set(gd.get("features",[])+["COMMUNITY"])),"rules_channel_id":chans["rules"],"public_updates_channel_id":chans["announcements"],"preferred_locale":"en-US"})
call("PATCH",f"/channels/{chans['announcements']}",{"type":5})
print("community:",bool(cm) and "COMMUNITY" in cm.get("features",[]))
# default role for new members + verification gate
call("PATCH",f"/guilds/{G}/roles/{everyone}",{"permissions":str((1<<VIEW)|(1<<HIST)|(1<<REACT)|(1<<CONNECT)|(1<<SPEAK)|(1<<38)|(1<<26)|(1<<15)|(1<<14))})
call("PUT",f"/guilds/{G}/member-verification",{"enabled":True,"description":"Welcome to wavr","form_fields":[{"field_type":"TERMS","label":"Read and agree to the server rules","values":["Be respectful","No spam or self-promo","No piracy links","Credit BitChord and keep it GPL"],"required":True}]})
# AutoMod
for b in({"name":"Block spam","event_type":1,"trigger_type":3,"actions":[{"type":1}],"enabled":True},{"name":"Block mention spam","event_type":1,"trigger_type":5,"trigger_metadata":{"mention_total_limit":6},"actions":[{"type":1}],"enabled":True},{"name":"Block profanity and slurs","event_type":1,"trigger_type":4,"trigger_metadata":{"presets":[1,2,3]},"actions":[{"type":1}],"enabled":True}):
    call("POST",f"/guilds/{G}/auto-moderation/rules",b)
inv=call("POST",f"/channels/{chans['welcome']}/invites",{"max_age":0,"max_uses":0,"unique":True})
print("INVITE","https://discord.gg/"+inv["code"] if inv else None)
print("done",G)
