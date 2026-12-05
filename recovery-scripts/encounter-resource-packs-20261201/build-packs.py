from pathlib import Path
import zipfile,json,re,hashlib,shutil,argparse,collections
W=Path(__file__).parent
parser=argparse.ArgumentParser();parser.add_argument('--input',type=Path,default=W/'full-backend-before.zip');parser.add_argument('--output',type=Path,default=W/'outputs');parser.add_argument('--profile',default='all');args=parser.parse_args()
rules=json.loads((W/'split-rules.json').read_text());profiles=rules['profiles'];O=args.output;O.mkdir(parents=True,exist_ok=True)
with zipfile.ZipFile(args.input) as z:
 data={n:z.read(n) for n in z.namelist()};meta=json.loads(data['pack.mcmeta'])
 groups={g:k for k,gs in profiles.items() for g in gs}
 def group(n):
  m=re.search(r'(?:^|/)assets/modelengine/(?:models|items)/([^/]+)/',n);return groups.get(m[1]) if m else None
 owner={n:group(n) for n in data if group(n)}
 # Texture dependencies, including IA atlas aliases, emissive companions, and PNG animation metadata.
 texture_users=collections.defaultdict(set)
 for n,b in data.items():
  if '/models/' not in n or not n.endswith('.json'):continue
  try:j=json.loads(b)
  except Exception:continue
  for value in j.get('textures',{}).values():
   if not isinstance(value,str) or ':' not in value:continue
   ns,path=value.split(':',1);ns=ns.lstrip('_');target='assets/'+ns+'/textures/'+path+'.png';texture_users[target].add(owner.get(n,'base'))
 for texture,users in texture_users.items():
  if 'base' in users or len(users)!=1:continue
  who=next(iter(users))
  for suffix in ['', '.mcmeta']:
   if texture+suffix in data:owner[texture+suffix]=who
  for ext in ['_e.png','_s.png','_n.png']:
   target=texture[:-4]+ext
   if target in data and 'base' not in texture_users.get(target,set()):owner[target]=who
 # Include images referenced by item definitions only when exclusive. Unknown assets remain base.
 atlas_changes={};addon_atlases=collections.defaultdict(dict)
 for n,b in data.items():
  if '/atlases/' not in n or not n.endswith('.json'):continue
  try:j=json.loads(b)
  except Exception:continue
  kept=[];parts=collections.defaultdict(list)
  for src in j.get('sources',[]):
   ref=src.get('resource','');tex=None
   if ':' in ref:
    ns,path=ref.split(':',1);tex='assets/'+ns+'/textures/'+path+'.png'
   if tex in owner:parts[owner[tex]].append(src)
   else:kept.append(src)
  if parts:
   atlas_changes[n]=json.dumps({**j,'sources':kept},separators=(',',':')).encode()
   for k,v in parts.items():addon_atlases[k][n]=json.dumps({'sources':v},separators=(',',':')).encode()
 # Legacy registries are retained for full compatibility. Encounter geometry is supplied by add-ons.
 report={'source_sha1':hashlib.sha1(args.input.read_bytes()).hexdigest(),'profiles':{},'owners':owner,'shared_texture_count':sum('base' in v or len(v)>1 for v in texture_users.values())}
 requested=list(profiles)+['base','full'] if args.profile=='all' else [args.profile]
 for k in requested:
  if k!='base' and k!='full' and k not in profiles:raise ValueError(k)
  folder=O/('bosses' if k not in ['base','full','hellz'] else 'dungeons' if k=='hellz' else k);folder.mkdir(exist_ok=True)
  out=folder/(k+'.zip')
  if k=='full':shutil.copyfile(args.input,out);entries=data
  else:
   entries={n:b for n,b in data.items() if n not in owner} if k=='base' else {n:b for n,b in data.items() if owner.get(n)==k}
   if k=='base':entries.update(atlas_changes)
   else:
    entries.update(addon_atlases[k]);pm=json.loads(data['pack.mcmeta']);pm['pack']['description']='BMS encounter: '+k;entries['pack.mcmeta']=json.dumps(pm).encode()
   with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED,compresslevel=9) as result:
    for n,b in entries.items():result.writestr(n,b)
  with zipfile.ZipFile(out) as result:assert result.testzip() is None
  report['profiles'][k]={'file':str(out.relative_to(O)),'sha1':hashlib.sha1(out.read_bytes()).hexdigest(),'bytes':out.stat().st_size,'entries':len(entries),'model_groups':profiles.get(k,[])}
  print(k,round(out.stat().st_size/1048576,3),'MiB',len(entries),'entries',flush=True)
 # A full build must reconstruct every original binary asset from base + encounter packs.
 if args.profile=='all':
  assert len(owner)>0
  for k in profiles:assert any(v==k for v in owner.values()),k
  for n,b in data.items():
   if n in atlas_changes:continue
   k=owner.get(n,'base');f=O/report['profiles'][k]['file']
   with zipfile.ZipFile(f) as zz:assert zz.read(n)==b,n
  report['original_binary_assets_preserved']=True
 (O/'manifest.json').write_text(json.dumps(report,indent=2))
