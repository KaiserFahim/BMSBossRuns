from pathlib import Path
import zipfile,json,re,yaml,collections,hashlib,io,shutil,datetime,sys
W=Path(__file__).parent;WORLD_SPLIT='--worlds' in sys.argv;O=W/('final-world-sandbox' if WORLD_SPLIT else 'final-sandbox');O.mkdir(exist_ok=True);R=W/'audit-source';P=R/'plugins/MythicMobs';SOURCE=W/'audit-full-combined.zip'
PROFILES={'base':'Daily-use pack','soul_knight':'Soul Knight','mega_warden':'Mega Warden','herobrine':'Herobrine','toro_wither':'Toro Wither','fallen_devastator':'Fallen Devastator','celestial_thunderlord':'Celestial Thunderlord','hellz':'Hellz dungeon','shaldornkeep':'Shaldorn Keep dungeon','snowcloak':'Snowcloak dungeon'}
if WORLD_SPLIT:PROFILES.update({'nether_exploration':'Nether exploration','end_exploration':'End exploration'})
pack_profile={'bms_more_soul_knight':'soul_knight','bms_megawarden':'mega_warden','bms_oac_herobrine':'herobrine','bms_toro_wither':'toro_wither','bms_fallen_devastator':'fallen_devastator','bms_samus_dragon':'celestial_thunderlord'}
dungeon_files={'HellDungeonMobs.yml':'hellz','ShaldornKeepMobs.yml':'shaldornkeep','SnowcloakMobs.yml':'snowcloak'}
# Read Mythic definitions; retain all duplicate IDs as conservative alternatives.
nodes={};by_id=collections.defaultdict(set);nodefiles={};errors=[]
for f in P.rglob('*.yml'):
 rel=f.relative_to(P).as_posix();kind=next((k for k in ['mobs','skills','items','randomspawns','spawners'] if '/'+k+'/' in '/'+rel.lower()),None)
 if not kind:continue
 try:j=yaml.safe_load(f.read_bytes())
 except Exception as e:errors.append({'file':rel,'error':str(e)});continue
 if not isinstance(j,dict):continue
 for name,value in j.items():
  if not isinstance(value,(dict,list)):continue
  key=kind+':'+str(name).lower()+':'+rel;nodes[key]=(kind,str(name),value,rel);by_id[str(name).lower()].add(key)
print('Parsed',len(nodes),'Mythic definitions',flush=True)
def strings(o):
 if isinstance(o,str):yield o
 elif isinstance(o,dict):
  for v in o.values():yield from strings(v)
 elif isinstance(o,list):
  for v in o:yield from strings(v)
def tokens(o):
 return set(x.lower() for s in strings(o) for x in re.findall(r'[A-Za-z_][A-Za-z0-9_.:-]*',s))
def modelids(o):
 out=set()
 for text in strings(o):
  for b in re.findall(r'(?i)(?:model|meg|addmodel|removemodel|mountmodel|modelpart|state|partvis|submodel)\{([^}\n]+)',text):
   kv={k.lower():v.strip().lower() for k,v in re.findall(r'(\w+)\s*=\s*([^;]+)',b)};v=kv.get('mid',kv.get('model',kv.get('m','')))
   if re.fullmatch(r'[\w-]+',v or ''):out.add(v)
 return out
texts={k:list(strings(v[2])) for k,v in nodes.items()}
by_kind=collections.defaultdict(lambda:collections.defaultdict(set))
for k,(kind,name,value,rel) in nodes.items():by_kind[kind][name.lower()].add(k)
def references(kind,value):
 result=set()
 def add(raw,kinds):
  for token in re.findall(r'[A-Za-z_][A-Za-z0-9_.:-]*',str(raw)):
   for targetkind in kinds:result.update(by_kind[targetkind].get(token.lower(),set()))
 def walk(o,key=''):
  if isinstance(o,dict):
   for k,v in o.items():
    kl=str(k).lower()
    if kl in ['template','templates']:add(v,['mobs'])
    if kind in ['randomspawns','spawners'] and kl in ['types','type','mobtype','mobname','mob']:add(v,['mobs'])
    if kl=='equipment':add(v,['items'])
    walk(v,kl)
  elif isinstance(o,list):
   for v in o:walk(v,key)
  elif isinstance(o,str):
   for mechanic,body in re.findall(r'([A-Za-z_][A-Za-z0-9_:]*)\{([^}\n]+)',o):
    mechanic=mechanic.lower().split(':')[-1];kv={k.lower():v.strip() for k,v in re.findall(r'(\w+)\s*=\s*([^;]+)',body)}
    if mechanic in ['skill','metaskill','randomskill','sudoskill']:
     for k in ['s','skill','skills','skillname']:add(kv.get(k,''),['skills'])
    if mechanic in ['summon','spawn','summonareaeffectcloud','summonentity','summonmount','mount']:
     for k in ['type','t','mob','mobtype','mount','m']:add(kv.get(k,''),['mobs'])
    for k,v in kv.items():
     if k.startswith('on') or k in ['ot','oh','oe','os','ob','aura','skill','skills','then','else','fail','success']:add(v,['skills'])
    if mechanic in ['equip','giveitem','takeitem','dropitem','shoot','projectile']:
     for k in ['i','item','material','bulletitem']:add(kv.get(k,''),['items'])
   # Metaskills can also be invoked directly without skill{s=...}.
   line=o.strip().lstrip('-').strip();first=re.match(r'([A-Za-z_][A-Za-z0-9_.:-]*)',line)
   if key in ['skills','skillsync'] and first:add(first[1],['skills'])
 walk(value)
 return result
refs={k:references(kind,value) for k,(kind,name,value,rel) in nodes.items()}
natural_uses=collections.defaultdict(set);nq=collections.deque()
world_tags={'world_nether':'nether_exploration','world_the_end':'end_exploration'}
for k,(kind,name,value,rel) in nodes.items():
 if kind=='randomspawns':
  ws=value.get('Worlds',[]) if isinstance(value,dict) else []
  ws=re.split(r'[, ]+',ws) if isinstance(ws,str) else ws
  tag=world_tags.get(ws[0]) if len(ws)==1 else None
  natural_uses[k].add(tag or 'base');nq.append(k)
while nq:
 k=nq.popleft()
 for child in refs[k]:
  diff=natural_uses[k]-natural_uses[child]
  if diff:natural_uses[child].update(diff);nq.append(child)
uses=collections.defaultdict(set);q=collections.deque();rootreasons=collections.defaultdict(list)
def root(k,profile,reason):
 if profile not in uses[k]:uses[k].add(profile);q.append(k)
 rootreasons[k].append(reason)
# Explicit boss entry points and every phase.
boss=yaml.safe_load((W/'BMSBossRuns-config.yml').read_bytes())['bosses']
for prof,b in boss.items():
 if prof not in PROFILES:continue
 for name in {b['mob'],*b.get('boss_phases',[]),*b.get('final_phases',[])}:
  for k in by_id[name.lower()]:root(k,prof,'configured boss/phase')
# Dungeon-file roots; retain independent profiles for the other two dungeons too.
for k,(kind,name,value,rel) in nodes.items():
 if kind=='mobs' and Path(rel).name in dungeon_files:root(k,dungeon_files[Path(rel).name],'dungeon mob definition')
 elif kind in ['items','randomspawns','spawners']:
  ps=natural_uses[k] if WORLD_SPLIT and kind=='randomspawns' else {'base'}
  for p in ps:root(k,p,'normal item / world-scoped natural spawn / persistent spawner')
 elif kind=='mobs':
  pack=next((p for p in pack_profile if '/'+p+'/' in '/'+rel),None)
  # Boss-pack helper mobs get their owning encounter; pet paths reach them independently.
  if pack and pack!='bms_samus_dragon':root(k,pack_profile[pack],'encounter pack mob/helper')
  elif pack=='bms_samus_dragon':
   if 'pet' not in name.lower() and 'celestial_thunderlord' in name.lower():root(k,'celestial_thunderlord','Thunderlord boss/helper')
   elif 'pet' not in name.lower():root(k,'base','other dragon remains available outside the selected six encounters')
  elif Path(rel).name=='rms_howling_nether_mobs.yml':
   ps=natural_uses[k] if WORLD_SPLIT and natural_uses[k] and 'base' not in natural_uses[k] else {'base'}
   for p in ps:root(k,p,'Nether natural mob')
  else:
   ps=natural_uses[k] if WORLD_SPLIT and natural_uses[k] and 'base' not in natural_uses[k] else {'base'}
   for p in ps:root(k,p,'world-scoped natural mob' if p!='base' else 'other mob availability preserved')
petroots=[]
for f in (R/'plugins/MCPets/Pets').rglob('*.yml'):
 j=yaml.safe_load(f.read_bytes()) or {};name=j.get('MythicMob');petroots.append({'id':j.get('Id'),'mob':name,'file':f.relative_to(R).as_posix()})
 for k in by_kind['mobs'].get(str(name).lower(),[]):root(k,'base','MCPets: '+str(j.get('Id')))
 for field in ['DespawnSkill','SpawnSkill']:
  for k in by_kind['skills'].get(str(j.get(field,'')).lower(),[]):root(k,'base','MCPets lifecycle: '+str(j.get('Id')))
while q:
 k=q.popleft()
 for child in refs[k]:
  new=uses[k]-uses[child]
  if new:uses[child].update(new);q.append(child)
print('Mythic dependency graph traversed; pet roots',len(petroots),flush=True)
with zipfile.ZipFile(SOURCE) as z:data={i.filename:z.read(i.filename) for i in z.infolist()};original_compressed={i.filename:i.compress_size for i in z.infolist()}
# Logical resource paths resolve to each present overlay alternative.
logical=collections.defaultdict(set)
for n in data:
 if '/assets/' in '/'+n:logical['assets/'+n.split('assets/',1)[1]].add(n)
parsed={}
for n,b in data.items():
 if n.endswith('.json'):
  try:parsed[n]=json.loads(b)
  except (ValueError,UnicodeDecodeError):pass
# Atlas aliases convert IA's renamed sprite IDs back to the physical textures.
alias={}
for n,j in parsed.items():
 if '/atlases/' in n:
  for s in j.get('sources',[]):
   if 'sprite' in s and 'resource' in s:alias[s['sprite']]=s['resource']
resource_namespaces={x.split('/')[1] for x in logical}
def resolve(ref,kind,ns='minecraft'):
 if not isinstance(ref,str) or ref.startswith('#') or not ref:return set()
 if kind=='textures':ref=alias.get(ref,ref)
 if ':' in ref:ns,path=ref.split(':',1)
 else:path=ref
 if ns.startswith('_') and ns[1:] in resource_namespaces:ns=ns[1:]
 suffix='.png' if kind=='textures' else '.json' if kind in ['models','items','particles'] else '.ogg'
 if not path.endswith(suffix):path+=suffix
 return logical.get('assets/'+ns+'/'+kind+'/'+path,set())
print('Indexed resource JSON and atlas aliases',flush=True)
# Shared registry files are partitioned by individual entries rather than making every model daily-use.
registry={};atlas={};sounddefs={};events={};eventfiles=collections.defaultdict(set)
for n,j in parsed.items():
 if n.endswith('/sounds.json') and isinstance(j,dict):
  ns=n.split('assets/',1)[1].split('/')[0];sounddefs[n]=j
  for key,v in j.items():events['sound:'+ns+':'+key]=v;eventfiles['sound:'+ns+':'+key].add(n)
 if '/atlases/' in n:atlas[n]=j
 if isinstance(j,dict) and ('overrides' in j or isinstance(j.get('model'),dict) and 'entries' in j['model']):registry[n]=j
assetdeps=collections.defaultdict(set);modelgroups=collections.defaultdict(set)
for n in data:
 m=re.search(r'(?:^|/)assets/modelengine/(models|items)/([^/]+)/',n)
 if m:modelgroups[m[2]].add(n)
for n,j in parsed.items():
 if n in registry or n in sounddefs or n in atlas:continue
 ns=n.split('assets/',1)[1].split('/')[0] if 'assets/' in n else 'minecraft'
 def walk(o):
  if isinstance(o,dict):
   for k,v in o.items():
    if k=='textures' and isinstance(v,dict):
     for value in v.values():assetdeps[n].update(resolve(value,'textures',ns))
    elif k=='textures' and isinstance(v,list):
     for value in v:assetdeps[n].update(resolve(value,'textures',ns))
    elif k in ['parent','model'] and isinstance(v,str):assetdeps[n].update(resolve(v,'models',ns))
    elif k=='texture' and isinstance(v,str):assetdeps[n].update(resolve(v,'textures',ns))
    else:walk(v)
  elif isinstance(o,list):
   for x in o:walk(x)
 walk(j)
print('Built model dependencies',flush=True)
# Texture animation/emissive companions travel with the main texture.
for n in data:
 if n.endswith('.png'):
  for other in [n+'.mcmeta',n[:-4]+'_e.png',n[:-4]+'_s.png',n[:-4]+'_n.png']:
   if other in data:assetdeps[n].add(other)
# Audio event -> nested audio event or physical OGG.
for event,j in events.items():
 ns=event.split(':')[1]
 for entry in j.get('sounds',[]) if isinstance(j,dict) else []:
  name=entry.get('name') if isinstance(entry,dict) else entry
  if isinstance(entry,dict) and entry.get('type')=='event':
   target='sound:'+(name if ':' in name else ns+':'+name)
   if target in events:assetdeps[event].add(target)
  else:assetdeps[event].update(resolve(name,'sounds',ns))
au=collections.defaultdict(set);reasons=collections.defaultdict(set);queue=collections.deque()
def seed(n,us,why):
 new=set(us)-au[n]
 if new:au[n].update(new);queue.append(n)
 reasons[n].add(why)
missing_custom_sounds=collections.defaultdict(set)
known_events={k.removeprefix('sound:'):k for k in events};raw_models=collections.defaultdict(set)
for k,(kind,name,value,rel) in nodes.items():
 purpose=uses[k]
 if not purpose:continue
 for mid in modelids(value):
  raw_models[mid].update(purpose)
  for n in modelgroups.get(mid,[]):seed(n,purpose,'Mythic model '+mid)
 for text in texts[k]:
  for word in re.findall(r'[A-Za-z_][A-Za-z0-9_.:/-]*',text):
   target=known_events.get(word) or known_events.get('minecraft:'+word)
   if target:seed(target,purpose,'Mythic audio '+kind+':'+name)
  for body in re.findall(r'(?i)(?:sound|playsound|effect:sound)\{([^}\n]+)',text):
   fields={a.lower():b.strip() for a,b in re.findall(r'(\w+)\s*=\s*([^;]+)',body)};sound=fields.get('s',fields.get('sound',''))
   if ':' in sound and not sound.startswith('minecraft:') and sound not in known_events and '<' not in sound:missing_custom_sounds[sound].add(kind+':'+name)
# All non-ModelEngine inventory definitions are available in ordinary gameplay.
# Models without item definitions are rooted conservatively unless inside a known generated mob group.
for n,j in parsed.items():
 if n in registry or n in atlas or n in sounddefs:continue
 if '/items/' in n and '/assets/modelengine/' not in '/'+n:seed(n,{'base'},'inventory item definition')
 elif '/models/' in n and '/assets/modelengine/' not in '/'+n:seed(n,{'base'},'normal item/block model availability')
# Special model groups that have no direct mob-model mechanic references stay daily-use.
for mid,files in modelgroups.items():
 if mid not in raw_models:
  for n in files:seed(n,{'base'},'unmapped model retained conservatively')
print('Seeded runtime and ordinary item dependencies',flush=True)
# Keep the intended pet roar too: its current config references an undefined old event name.
# This does not repair or rename the live event; it conservatively retains the actual roar asset.
if 'sound:littleroom_warden:littleroom.warden.vox_roar' in events:
 seed('sound:littleroom_warden:littleroom.warden.vox_roar',{'base'},'reserved for MegaWarden pet roar; legacy pet event name requires separate repair')
# Namespace audio affinity moves unused sounds from clearly identified boss libraries too.
affinity={'emaginationfallenreaper':'fallen_devastator','emaginationfallenheroes':'fallen_devastator','emaginationfallenravager':'fallen_devastator','littleroom_warden':'mega_warden','littleroom_herobrine':'herobrine','torotoro':'soul_knight'}
# Keep torotoro sounds used by unrelated natural creatures if their configs reach them.
for event in events:
 if not au[event]:
  ns=event.split(':')[1];target=affinity.get(ns,'base');seed(event,{target},'unreferenced audio library affinity' if ns in affinity else 'other audio retained')
while queue:
 n=queue.popleft()
 for child in assetdeps[n]:seed(child,au[n],'dependency of '+n)
print('Resolved asset dependency closure',flush=True)
# Pick one canonical storage owner. A shared encounter-only asset is copied to each necessary addon.
owners={};orphan_affinity=[]
for n in data:
 if n in sounddefs or n in atlas or n in registry or n=='pack.mcmeta':continue
 us=au[n]
 if us:
  owners[n]=['base'] if 'base' in us else sorted(us)
 else:
  # Preserve unregistered boss-library OGGs with their encounter rather than leaving them in base.
  match=re.search(r'(?:^|/)assets/([^/]+)/sounds/',n)
  if n.endswith('.ogg') and match and match[1] in affinity:
   owners[n]=[affinity[match[1]]];orphan_affinity.append(n);continue
  # Unreferenced textures belonging to a known encounter geometry are archived with that encounter.
  logicaln=n.split('assets/',1)[-1];m=re.match(r'modelengine/textures/entity/models/([^/.]+)',logicaln)
  hint=raw_models.get(m[1],set()) if m else set()
  if hint and 'base' not in hint:owners[n]=sorted(hint);orphan_affinity.append(n)
  else:owners[n]=['base']
# Separate sound event definition keys, preserving shared events in base.
def event_owners(e):return ['base'] if 'base' in au[e] or not au[e] else sorted(au[e])
soundparts=collections.defaultdict(dict)
for n,j in sounddefs.items():
 ns=n.split('assets/',1)[1].split('/')[0]
 for key,v in j.items():
  for prof in event_owners('sound:'+ns+':'+key):soundparts[(prof,n)][key]=v
# Atlas sources merge in Minecraft across packs. Move registrations alongside their images.
atlasparts=collections.defaultdict(dict)
for n,j in atlas.items():
 for src in j.get('sources',[]):
  targets=resolve(src.get('resource',''),'textures') if src.get('type','').split(':')[-1]=='single' else set()
  ps=set()
  for t in targets:ps.update(owners.get(t,['base']))
  if not ps:ps={'base'}
  for prof in ps:atlasparts.setdefault((prof,n),{**j,'sources':[]})['sources'].append(src)
# Determine which model owners each registry entry requires.
def entry_owners(o):
 found=set()
 def visit(v):
  if isinstance(v,dict):
   for k,a in v.items():
    if k=='model' and isinstance(a,str):
     for t in resolve(a,'models'):found.update(owners.get(t,['base']))
    else:visit(a)
  elif isinstance(v,list):
   for x in v:visit(x)
 visit(o);return found or {'base'}
# Registries in an addon include original base entries plus that addon's entries because files override.
registryparts={}
for n,j in registry.items():
 key='overrides' if 'overrides' in j else 'entries';rows=j[key] if key=='overrides' else j['model'][key];rowowners=[entry_owners(v) for v in rows]
 for prof in PROFILES:
  selected=[row for row,os in zip(rows,rowowners) if 'base' in os or prof in os]
  if prof!='base' and not any(prof in os and 'base' not in os for os in rowowners):continue
  copy=json.loads(json.dumps(j))
  if key=='overrides':copy[key]=selected
  else:copy['model'][key]=selected
  registryparts[(prof,n)]=copy
print('Partitioned registries and atlases',flush=True)
# Build each output; retain the complete original as a byte-identical full output.
profiles={};packmeta=json.loads(data['pack.mcmeta'])
for prof,title in PROFILES.items():
 entries={n:b for n,b in data.items() if prof in owners.get(n,[])}
 for (p,n),j in soundparts.items():
  if p==prof:entries[n]=json.dumps(j,separators=(',',':'),ensure_ascii=False).encode()
 for (p,n),j in atlasparts.items():
  if p==prof:entries[n]=json.dumps(j,separators=(',',':')).encode()
 for (p,n),j in registryparts.items():
  if p==prof:entries[n]=json.dumps(j,separators=(',',':')).encode()
 pm=json.loads(json.dumps(packmeta));pm['pack']['description']='BMS Sandbox — '+title;entries['pack.mcmeta']=json.dumps(pm,separators=(',',':'),ensure_ascii=False).encode()
 folder=O/('base' if prof=='base' else 'dungeons' if prof in ['hellz','shaldornkeep','snowcloak'] else 'bosses');folder.mkdir(exist_ok=True);out=folder/(prof+'.zip')
 with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED,compresslevel=9) as z:
  for n in sorted(entries):z.writestr(n,entries[n])
 with zipfile.ZipFile(out) as z:
  assert z.testzip() is None
  compressed={i.filename:i.compress_size for i in z.infolist()};payload=sum(compressed.values())
 namespaces=collections.Counter();types=collections.Counter()
 for n,size in compressed.items():
  types[Path(n).suffix]+=size
  if 'assets/' in n:namespaces[n.split('assets/',1)[1].split('/')[0]]+=size
 profiles[prof]={'title':title,'file':out.relative_to(O).as_posix(),'bytes':out.stat().st_size,'sha1':hashlib.sha1(out.read_bytes()).hexdigest(),'entries':len(entries),'payload_bytes':payload,'zip_metadata_bytes':out.stat().st_size-payload,'by_extension':dict(types),'top_namespaces':dict(namespaces.most_common(20))}
 print(prof,round(out.stat().st_size/1048576,3),'MiB',len(entries),'entries',flush=True)
full=O/'full';full.mkdir(exist_ok=True);shutil.copyfile(SOURCE,full/'full.zip')
# Core correctness: every original binary asset survives unchanged in at least one output.
checks={'zip_integrity':True,'all_original_nonpartition_assets_preserved':True,'sound_keys_preserved':True,'atlas_sources_preserved':True,'pet_assets_in_base':True,'ordinary_item_dependencies_in_base':True,'config_parse_errors':errors}
zipreaders={p:zipfile.ZipFile(O/v['file']) for p,v in profiles.items()}
zipnames={p:set(z.namelist()) for p,z in zipreaders.items()}
for n,b in data.items():
 if n in sounddefs or n in atlas or n in registry or n=='pack.mcmeta':continue
 assert any(n in zipnames[p] and zipreaders[p].read(n)==b for p in owners[n]),n
for n,j in sounddefs.items():
 merged={}
 for z in zipreaders.values():
  if n in z.NameToInfo:merged.update(json.loads(z.read(n)))
 assert merged==j,('audio definitions',n)
for n,j in atlas.items():
 original={json.dumps(v,sort_keys=True) for v in j.get('sources',[])};merged=set()
 for z in zipreaders.values():
  if n in z.NameToInfo:merged.update(json.dumps(v,sort_keys=True) for v in json.loads(z.read(n)).get('sources',[]))
 assert original==merged,('atlas',n)
# All dependencies of daily-use roots stay base; no selective module is required for a pet.
for n,purposes in au.items():
 if 'base' not in purposes or n.startswith('sound:') or n not in owners:continue
 assert owners[n]==['base'],n
# Every addon reference that resolved in the original must resolve in base+that addon.
for prof,z in zipreaders.items():
 available=zipnames['base']|zipnames[prof]
 for n in z.namelist():
  if n in owners:
   for d in assetdeps[n]:
    if d in data:assert d in available,('dependency',prof,n,d)
runtime_reference_checks=0;registry_reference_checks=0
for prof,z in zipreaders.items():
 available=zipnames['base']|zipnames[prof]
 for resource,purposes in au.items():
  if prof not in purposes:continue
  if resource.startswith('sound:'):
   for dep in assetdeps[resource]:
    if dep in data:assert dep in available,('runtime audio dependency',prof,resource,dep)
   runtime_reference_checks+=1
  elif resource in data:
   assert resource in available,('runtime model dependency',prof,resource)
   runtime_reference_checks+=1
 for n in registry:
  current=z if n in zipnames[prof] else zipreaders['base']
  if n not in current.NameToInfo:continue
  def validate_registry(v):
   global registry_reference_checks
   if isinstance(v,dict):
    for key,value in v.items():
     if key=='model' and isinstance(value,str):
      targets=resolve(value,'models')
      for target in targets:assert target in available,('registry dependency',prof,n,target)
      registry_reference_checks+=len(targets)
     else:validate_registry(value)
   elif isinstance(v,list):
    for x in v:validate_registry(x)
  validate_registry(json.loads(current.read(n)))
checks['runtime_references_checked']=runtime_reference_checks
checks['registry_references_checked']=registry_reference_checks
checks['all_runtime_and_registry_dependencies_resolve_as_in_original']=True
for z in zipreaders.values():z.close()
nodecounts=collections.Counter();modelsbyprofile=collections.defaultdict(list)
for k,us in uses.items():
 for p in us:nodecounts[p]+=1
for mid,us in raw_models.items():
 for p in us:modelsbyprofile[p].append(mid)
shared_audio=[]
for e in events:
 if 'base' in au[e] and len(au[e])>1:shared_audio.append({'event':e[6:],'used_by':sorted(au[e]),'reasons':sorted(reasons[e])})
missing_sound_files={}
for event,definition in events.items():
 ns=event.split(':')[1]
 for entry in definition.get('sounds',[]) if isinstance(definition,dict) else []:
  if isinstance(entry,dict) and entry.get('type')=='event':continue
  ref=entry.get('name') if isinstance(entry,dict) else entry
  if not ref or not isinstance(ref,str):continue
  target_ns,leaf=ref.split(':',1) if ':' in ref else (ns,ref)
  target='assets/'+target_ns+'/sounds/'+leaf+('.ogg' if not leaf.endswith('.ogg') else '')
  if target_ns!='minecraft' and target not in logical:missing_sound_files.setdefault(target,[]).append(event.removeprefix('sound:'))
report={'source':{'file':str(SOURCE),'bytes':SOURCE.stat().st_size,'sha1':hashlib.sha1(SOURCE.read_bytes()).hexdigest()},'built_at_utc':datetime.datetime.now(datetime.timezone.utc).isoformat(),'profiles':profiles,'checks':checks,'config_files':len(list(R.rglob('*.yml'))),'mythic_definitions':len(nodes),'pet_definitions':len(petroots),'runtime_definition_counts':dict(nodecounts),'shared_audio':shared_audio,'duplicate_definition_ids':{k:len(v) for k,v in by_id.items() if len(v)>1},'limitations':['Static sandbox audit; no live client loading or encounter play-test has been performed.','Unmapped and unproven world-specific content is retained in base.','Dungeon-file definitions are treated as potential dungeon content; some may be dormant in the actual map.','Dynamic or admin-driven use cannot be fully established from configuration references alone.','Non-Mythic plugin consumers may use custom audio strings; only installed Mythic runtime and MCPets definitions plus ordinary item/model assets are traced in this audit.'],'world_split_scenario':WORLD_SPLIT,'preexisting_missing_custom_sounds':{k:sorted(v) for k,v in missing_custom_sounds.items()},'preexisting_missing_sound_files':missing_sound_files,'orphan_boss_audio_moved':orphan_affinity,'no_live_changes':True}
(O/'report.json').write_text(json.dumps(report,indent=2));(O/'asset-ownership.json').write_text(json.dumps({n:{'stored_in':ps,'runtime_uses':sorted(au[n]),'reasons':sorted(reasons[n])} for n,ps in owners.items()},indent=2));(O/'sound-event-ownership.json').write_text(json.dumps({e[6:]:{'stored_in':event_owners(e),'uses':sorted(au[e]),'evidence':sorted(reasons[e])} for e in events},indent=2));(O/'definition-usage.json').write_text(json.dumps({k:{'used_by':sorted(uses[k]),'roots':rootreasons[k],'references':sorted(refs[k])} for k in nodes},indent=2));(O/'runtime-model-usage.json').write_text(json.dumps({m:sorted(p) for m,p in raw_models.items()},indent=2));(O/'pet-roots.json').write_text(json.dumps(petroots,indent=2));print('Validation complete; report saved',flush=True)
