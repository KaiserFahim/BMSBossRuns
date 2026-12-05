exec(open('G:/CodexWork/encounter-resource-packs-20261201-snapshot.py').read().split("for path in")[0].split("out=pathlib")[0])
w=pathlib.Path('G:/CodexWork/encounter-resource-packs-20261201')
for remote,name in [('/plugins/MythicDungeons-2.1.0-SNAPSHOT.jar','MythicDungeons.jar'),('/plugins/MythicMobsPremium-5.14.0-SNAPSHOT 6189.jar','MythicMobs.jar')]:
 (w/name).write_bytes(p.download(remote).content);print('saved',name,flush=True)
for d in ['/plugins/MythicMobs/packs','/plugins/ModelEngine/blueprints','/plugins/MythicDungeons/maps']:
 print(d,list(p.listing(d)))
for plugin in ['BMSBossRuns','BMSDungeonGates']:(w/(plugin+'-config.yml')).write_bytes(p.read('/plugins/'+plugin+'/config.yml'))
p.call('POST','/files/compress',json={'root':'/plugins/MythicMobs','files':['packs','Mobs','Skills']})
print('Mythic content archive',[(n,a['size']) for n,a in p.listing('/plugins/MythicMobs').items() if n.endswith('.tar.gz')],flush=True)
