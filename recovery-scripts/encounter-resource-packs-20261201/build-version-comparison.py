from pathlib import Path
import zipfile,json,hashlib,collections
W=Path(__file__).parent;O=W/'version-comparison';O.mkdir(exist_ok=True)
VERSIONS={'26.1':(84,0),'26.2':(88,0),'26.3':(97,1)}
BANDS={'26.1':(84,87),'26.2':(88,96),'26.3':([97,1],99)}
SCENARIOS={'26_1-26_2-26_3':['26.1','26.2','26.3'],'26_2-26_3':['26.2','26.3'],'26_2-only':['26.2']}
A=json.loads((W/'final-sandbox/report.json').read_text());B=json.loads((W/'final-world-sandbox/report.json').read_text())
sources={'full':W/'audit-full-combined.zip',**{k:W/'final-sandbox'/v['file'] for k,v in A['profiles'].items() if v['entries']>1},'base_with_world_split':W/'final-world-sandbox/base/base.zip','nether_exploration':W/'final-world-sandbox/bosses/nether_exploration.zip','end_exploration':W/'final-world-sandbox/bosses/end_exploration.zip'}
# Path layout is read from its manifest rather than assumed.
for k in ['nether_exploration','end_exploration']:sources[k]=W/'final-world-sandbox'/B['profiles'][k]['file']
def lower(v):return tuple(v) if isinstance(v,list) else (v,0)
def upper(v):return tuple(v) if isinstance(v,list) else (v,2147483647)
def bounds(e):
 if 'min_format' in e and 'max_format' in e:return lower(e['min_format']),upper(e['max_format'])
 f=e.get('formats',0)
 if isinstance(f,dict):return lower(f['min_inclusive']),upper(f['max_inclusive'])
 if isinstance(f,list):return lower(f[0]),upper(f[-1])
 return lower(f),upper(f)
def active(e,v):lo,hi=bounds(e);return lo<=v<=hi
def read(path):
 with zipfile.ZipFile(path) as z:data={i.filename:z.read(i.filename) for i in z.infolist()}
 return data,json.loads(data['pack.mcmeta'])
def effective(data,meta,v):
 entries=meta.get('overlays',{}).get('entries',[]);dirs={e['directory'] for e in entries}
 result={n:b for n,b in data.items() if n!='pack.mcmeta' and n.split('/',1)[0] not in dirs and not n.endswith('/')}
 for e in entries:
  if not active(e,v):continue
  prefix=e['directory']+'/'
  for n,b in data.items():
   if n.startswith(prefix):
    logical=n[len(prefix):]
    if logical and logical not in ['pack.mcmeta','pack.png'] and not logical.endswith('/'):result[logical]=b
 return result
allreport={'target_release_formats':{k:list(v) for k,v in VERSIONS.items()},'scenario_versions':SCENARIOS,'source_full_bytes':sources['full'].stat().st_size,'original_generated_full_bytes':(W/'audit-full-current.zip').stat().st_size,'previous_base_bytes':sources['base'].stat().st_size,'scenarios':{},'checks':{'all_archives_crc_valid':True,'effective_resource_paths_identical_to_original':True,'effective_resource_bytes_identical_to_original':True,'texture_resolution_unchanged':True,'no_live_changes':True},'scope':'Each output ZIP supports the versions in its combination. Later overlays have priority, matching the official Minecraft overlay rules. This preserves existing resource views; it does not establish that original pack rendering is bug-free on every client.'}
for key,path in sources.items():
 data,meta=read(path);views={name:effective(data,meta,fmt) for name,fmt in VERSIONS.items()}
 for scenario,selected in SCENARIOS.items():
  common=set.intersection(*(set(views[v]) for v in selected));base={n:views[selected[0]][n] for n in common};outdata=dict(base);overlays=[];deltas={}
  for v in selected:
   delta={n:b for n,b in views[v].items() if n not in base or base[n]!=b};deltas[v]=len(delta)
   if delta:
    directory='bms_compat_'+v.replace('.','_');lo,hi=BANDS[v];overlays.append({'directory':directory,'min_format':lo,'max_format':hi,'formats':[lower(lo)[0],upper(hi)[0]]})
    outdata.update({directory+'/'+n:b for n,b in delta.items()})
  low=VERSIONS[selected[0]];hi=BANDS[selected[-1]][1];pmeta={k:v for k,v in meta.items() if k not in ['pack','overlays']}
  pmeta['pack']={**meta['pack'],'description':'BMS sandbox — '+key+' — Java '+', '.join(selected),'pack_format':low[0],'supported_formats':[low[0],upper(hi)[0]],'min_format':list(low) if low[1] else low[0],'max_format':hi}
  if overlays:pmeta['overlays']={'entries':overlays}
  outdata['pack.mcmeta']=json.dumps(pmeta,separators=(',',':'),ensure_ascii=False).encode()
  folder=O/scenario;folder.mkdir(exist_ok=True);out=folder/(key+'.zip')
  with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED,compresslevel=9) as z:
   for n in sorted(outdata):z.writestr(n,outdata[n])
  rebuilt,rmeta=read(out)
  with zipfile.ZipFile(out) as z:
   assert z.testzip() is None
   infos=z.infolist();payload=sum(i.compress_size for i in infos);types=collections.Counter()
   for i in infos:types[Path(i.filename).suffix]+=i.compress_size
  for v in selected:
   actual=effective(rebuilt,rmeta,VERSIONS[v]);expected=views[v]
   assert actual.keys()==expected.keys(),(key,scenario,v,'paths differ',set(actual)^set(expected))
   for n,b in expected.items():assert actual[n]==b,(key,scenario,v,n)
  record={'file':out.relative_to(O).as_posix(),'bytes':out.stat().st_size,'mib':out.stat().st_size/1048576,'decimal_mb':out.stat().st_size/1000000,'sha1':hashlib.sha1(out.read_bytes()).hexdigest(),'entries':len(outdata),'zip_header_bytes':out.stat().st_size-payload,'compressed_payload_by_extension':dict(types),'effective_resource_counts':{v:len(views[v]) for v in selected},'overlay_delta_file_counts':deltas,'existing_resource_views_preserved':True}
  allreport['scenarios'].setdefault(scenario,{})[key]=record
 print('Built and byte-validated all combinations for',key,flush=True)
for scenario,rows in allreport['scenarios'].items():
 rows['_totals']={'base_plus_all_encounters_bytes':sum(v['bytes'] for k,v in rows.items() if k not in ['full','base_with_world_split','nether_exploration','end_exploration']),'largest_single_encounter_with_base_bytes':rows['base']['bytes']+max(v['bytes'] for k,v in rows.items() if k in ['soul_knight','mega_warden','herobrine','toro_wither','fallen_devastator','celestial_thunderlord','hellz'])}
(O/'measurements.json').write_text(json.dumps(allreport,indent=2))
print('MEASUREMENTS')
for scenario,rows in allreport['scenarios'].items():print(scenario,[(k,round(v['mib'],3)) for k,v in rows.items() if k!='_totals'])
