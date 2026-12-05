package bms.bossruns;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.boss.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.util.Vector;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scheduler.BukkitRunnable;
import io.lumine.mythic.bukkit.MythicBukkit;
import io.lumine.mythic.bukkit.events.MythicMobDeathEvent;
import io.lumine.mythic.bukkit.events.MythicMobSpawnEvent;
import io.lumine.mythic.core.mobs.DespawnMode;
import net.playavalon.mythicdungeons.MythicDungeons;
import net.playavalon.mythicdungeons.api.events.dungeon.*;
import net.playavalon.mythicdungeons.api.parents.dungeons.AbstractDungeon;
import net.playavalon.mythicdungeons.api.parents.instances.*;
import net.playavalon.mythicdungeons.player.MythicPlayer;
import java.util.*;

/** Boss-specific glue. Party entry, key charging, lives and private worlds remain native MythicDungeons. */
public final class BMSBossRuns extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
  final Map<String,Run> runs=new HashMap<>();
  final Set<UUID> testEntrants=new HashSet<>();
  NamespacedKey keyTag; MythicDungeons md;
  boolean probing=false; BukkitTask clock;
  final Map<UUID,Run> respawning=new HashMap<>();
  Listener arenaRespawnListener;
  static final class Run {
    final InstancePlayable instance; final String id; final Set<UUID> bosses=new HashSet<>();
    final Set<Chunk> bossChunks=new HashSet<>(); UUID keyOwner; int missingBossSeconds; boolean bossStarted;
    boolean won=false, test=false, visuals=false; BukkitTask finish; RunState state; BossBar bar; UUID portal, chest; Location chestAt;
    Run(InstancePlayable i,String k){instance=i;id=k;}
  }
  public void onEnable(){
    saveDefaultConfig(); keyTag=new NamespacedKey(this,"boss_key");md=MythicDungeons.inst();
    getServer().getPluginManager().registerEvents(this,this);
    getCommand("bossrun").setExecutor(this);getCommand("bossrun").setTabCompleter(this);
    clock=Bukkit.getScheduler().runTaskTimer(this,this::tickRuns,20,20);
    // MythicDungeons loads its maps asynchronously after plugin enable.
    new BukkitRunnable(){int attempts=0;public void run(){
      if(bosses().getKeys(false).stream().allMatch(k->dungeon(k)!=null)){registerKeys();cancel();}
      else if(++attempts>=60){registerKeys();cancel();}
    }}.runTaskTimer(this,20,40);
  }
  ConfigurationSection bosses(){return getConfig().getConfigurationSection("bosses");}
  ConfigurationSection cfg(String id){return bosses().getConfigurationSection(id);}
  AbstractDungeon dungeon(String id){return md.getAllDungeons().stream().filter(d->d.getWorldName().equals("BMS_"+id)).findFirst().orElse(null);}
  ItemStack key(String id){
    ItemStack i=new ItemStack(Material.TRIPWIRE_HOOK);ItemMeta m=i.getItemMeta();
    m.setDisplayName(ChatColor.AQUA+cfg(id).getString("name")+" Key");
    m.setLore(List.of(ChatColor.GRAY+"One party entry • up to 4 players",ChatColor.GRAY+"Consumed from the leader after ready check."));
    m.getPersistentDataContainer().set(keyTag,PersistentDataType.STRING,id);i.setItemMeta(m);return i;
  }
  void registerKeys(){
    int ok=0;
    for(String id:bosses().getKeys(false)){
      AbstractDungeon d=dungeon(id);
      if(d==null){getLogger().severe("Missing dungeon BMS_"+id);continue;}
      // Replace only this new dungeon's own key list; never touch pre-existing dungeons.
      d.getConfig().set("General.PlayerLives",0);d.getConfig().set("General.TimeLimit",0);d.getConfig().set("General.CloseDungeonWhenAllSpectating",false);
      ItemStack k=key(id);d.getValidKeys().clear();d.addAccessKey(k,null);
      NamespacedKey recipeId=new NamespacedKey(this,"key_"+id);Bukkit.removeRecipe(recipeId);
      ShapedRecipe recipe=new ShapedRecipe(recipeId,k);recipe.shape(" E ","DCD"," H ");
      recipe.setIngredient('E',Material.ENDER_PEARL);recipe.setIngredient('D',Material.DIAMOND);
      recipe.setIngredient('C',Material.valueOf(cfg(id).getString("key_ingredient")));recipe.setIngredient('H',Material.TRIPWIRE_HOOK);
      Bukkit.addRecipe(recipe);ok++;
    }
    getLogger().info("Registered "+ok+" boss dungeons and crafting recipes.");
  }
  String id(AbstractInstance i){String name=i.getDungeon().getWorldName();return name.startsWith("BMS_")&&cfg(name.substring(4))!=null?name.substring(4):null;}
  Run run(World w){return runs.get(w.getName());}
  @EventHandler public void started(DungeonStartEvent e){
    String id=id(e.getInstance());if(id==null||!(e.getInstance() instanceof InstancePlayable ip))return;
    Run r=new Run(ip,id);r.state=new RunState(getConfig().getInt("team_lives",4),getConfig().getInt("time_limit_seconds",1200),getConfig().getInt("collection_seconds",300),getConfig().getInt("failure_exit_seconds",180));
    ip.getConfig().set("General.PlayerLives",0);ip.getConfig().set("General.TimeLimit",0);ip.getConfig().set("General.CloseDungeonWhenAllSpectating",false);
    r.bar=Bukkit.createBossBar("Boss challenge",BarColor.BLUE,BarStyle.SOLID);
    String world=ip.getInstanceWorld().getName();if(runs.putIfAbsent(world,r)!=null)return;
    for(Player p:e.getPlayers())if(testEntrants.remove(p.getUniqueId()))r.test=true;
    for(Player p:e.getPlayers()){
      var party=md.getMythicPlayer(p).getDungeonParty();
      if(party!=null&&party.getLeader()!=null){r.keyOwner=party.getLeader().getUniqueId();break;}
      if(r.keyOwner==null)r.keyOwner=p.getUniqueId();
    }
    World w=ip.getInstanceWorld();w.setDifficulty(Difficulty.HARD);
    setRule(w,"keep_inventory",true);setRule(w,"spawn_mobs",false);setRule(w,"mob_griefing",false);
    ip.messagePlayers("§bBoss challenge: §f"+cfg(id).getString("name")+"§7 | 20-minute timer | 4 shared team lives | /bossrun leave");
    // Register after the instance's own listeners, so its HIGHEST respawn callback
    // and normal server-spawn plugins cannot replace the boss arena destination.
    Bukkit.getScheduler().runTask(this,()->{
      if(!activeRun(r))return;
      for(MythicPlayer mp:r.instance.getPlayers())if(mp.getPlayer()!=null)setArenaRespawn(mp.getPlayer(),r);
      installArenaRespawnListener();
    });
    updateBar(r);
    if(r.test)ip.messagePlayers("§eADMIN TEST: completion rewards disabled.");
    Bukkit.getScheduler().runTaskLater(this,()->spawn(r),getConfig().getLong("spawn_delay_seconds",5)*20);
  }
  @SuppressWarnings({"unchecked","rawtypes"}) void setRule(World w,String id,Object value){
    GameRule rule=GameRule.getByName(id);if(rule!=null)w.setGameRule(rule,value);
  }
  Location location(Run r,String path){List<Double> xyz=cfg(r.id).getDoubleList(path);return new Location(r.instance.getInstanceWorld(),xyz.get(0),xyz.get(1),xyz.get(2));}
  void spawn(Run r){
    if(runs.get(r.instance.getInstanceWorld().getName())!=r||r.state.ended()||r.instance.getPlayers().isEmpty())return;
    try{
      Entity e=MythicBukkit.inst().getAPIHelper().spawnMythicMob(cfg(r.id).getString("mob"),location(r,"boss_spawn"),1);
      if(e==null)throw new IllegalStateException("Spawn returned null");r.bosses.add(e.getUniqueId());r.bossStarted=true;protectBoss(e);pinBossChunks(r);
      getLogger().info("Started "+r.id+" in "+r.instance.getInstanceWorld().getName()+" boss="+e.getUniqueId());
    }catch(Exception ex){getLogger().severe("Boss spawn failed: "+ex);r.instance.messagePlayers("§cBoss could not spawn. Key refunded; returning outside.");
      r.instance.getPlayers().stream().map(MythicPlayer::getPlayer).filter(Objects::nonNull).findFirst().ifPresent(p->give(p,key(r.id)));
      exit(r);
    }
  }
  @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void spawned(MythicMobSpawnEvent e){
    Run r=run(e.getEntity().getWorld());if(r==null)return;
    String type=e.getMobType().getInternalName();
    if(r.state.phase==RunState.Phase.FAIL&&!type.equals(getConfig().getString("exit_portal_mob"))){e.setCancelled(true);return;}
    if(r.state.ended()&&cfg(r.id).getStringList("boss_phases").contains(type)){e.setCancelled(true);return;}
    if(cfg(r.id).getStringList("boss_phases").contains(type)){
      r.bosses.add(e.getEntity().getUniqueId());
      // Only persistence changes: leave creator health, attacks, animations and phase transitions intact.
      Bukkit.getScheduler().runTask(this,()->{protectBoss(e.getEntity());pinBossChunks(r);});
    }
  }
  @EventHandler public void died(MythicMobDeathEvent e){
    Run r=run(e.getEntity().getWorld());if(r==null||r.state.ended()||!r.bosses.remove(e.getEntity().getUniqueId()))return;
    if(cfg(r.id).getStringList("final_phases").contains(e.getMobType().getInternalName()))win(r);
  }
  void win(Run r){
    if(!r.state.win())return;r.won=true;InstancePlayable i=r.instance;i.setDungeonFinished(true);
    for(MythicPlayer mp:new ArrayList<>(i.getPlayers())){
      Player p=mp.getPlayer();if(p==null)continue;
      i.getDungeon().setPlayerCompletedDungeon(p);Bukkit.getPluginManager().callEvent(new PlayerFinishDungeonEvent(i,mp));
    }
    i.messagePlayers("§aBoss defeated! §fOne shared reward chest has appeared. Loot for 5 minutes, or use the exit portal now.");
    closureVisuals(r);updateBar(r);
  }
  String time(int seconds){return String.format("%02d:%02d",Math.max(0,seconds)/60,Math.max(0,seconds)%60);}
  void updateBar(Run r){
    if(r.bar==null)return;
    String label=r.state.phase==RunState.Phase.FIGHT?"Fight":r.won?"Victory — loot / exit":"Defeat — exit";
    r.bar.setTitle(cfg(r.id).getString("name")+" | "+label+" "+time(r.state.seconds)+" | Team lives "+r.state.lives+"/"+r.state.totalLives);
    int total=r.state.phase==RunState.Phase.FIGHT?r.state.fightSeconds:r.won?r.state.winSeconds:r.state.failSeconds;
    r.bar.setProgress(Math.max(0,Math.min(1,r.state.seconds/(double)total)));r.bar.setColor(r.state.phase==RunState.Phase.FIGHT?BarColor.BLUE:r.won?BarColor.GREEN:BarColor.RED);
    Set<Player> present=new HashSet<>();for(MythicPlayer mp:r.instance.getPlayers()){Player p=mp.getPlayer();if(p!=null&&p.isOnline()&&p.getWorld().equals(r.instance.getInstanceWorld())){present.add(p);r.bar.addPlayer(p);}}
    for(Player p:new ArrayList<>(r.bar.getPlayers()))if(!present.contains(p))r.bar.removePlayer(p);
  }
  void tickRuns(){
    for(Run r:new ArrayList<>(runs.values())){
      if(r.instance.getPlayers().isEmpty()){cleanup(r);runs.remove(r.instance.getInstanceWorld().getName());continue;}
      pinBossChunks(r);
      if(!r.state.ended()&&r.bossStarted){
        boolean present=r.bosses.stream().map(Bukkit::getEntity).anyMatch(e->e instanceof LivingEntity l&&l.isValid()&&!l.isDead());
        if(present)r.missingBossSeconds=0;
        else if(++r.missingBossSeconds>=15){refundTechnicalFailure(r);fail(r,"Boss became unavailable — entry key refunded");}
      }
      RunState.Phase previous=r.state.phase;r.state.tick();
      if(previous==RunState.Phase.FIGHT&&r.state.phase==RunState.Phase.FAIL)failVisuals(r);
      if(r.state.phase==RunState.Phase.CLOSED){exit(r);continue;}
      updateBar(r);
    }
  }
  Location entry(Run r){Location l=r.instance.getDungeon().getStartSpawn().clone();l.setWorld(r.instance.getInstanceWorld());return l;}
  Location safeNear(Location desired){
    World w=desired.getWorld();for(int radius=0;radius<=5;radius++)for(int dx=-radius;dx<=radius;dx++)for(int dz=-radius;dz<=radius;dz++)for(int dy=2;dy>=-4;dy--){
      Location at=desired.clone().add(dx,dy,dz);at.setY(Math.floor(at.getY()));
      if(!at.clone().subtract(0,1,0).getBlock().isPassable()&&at.getBlock().isPassable()&&at.clone().add(0,1,0).getBlock().isPassable())return at;
    }return desired;
  }
  void removeMob(Entity entity){if(entity==null)return;var am=MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);if(am!=null)am.remove();else entity.remove();}
  void stopFight(Run r){
    for(Entity entity:new ArrayList<>(r.instance.getInstanceWorld().getEntities())){
      if(entity instanceof Player)continue;
      if(MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity)!=null||entity instanceof Projectile||entity instanceof AreaEffectCloud||entity instanceof FallingBlock)removeMob(entity);
    }r.bosses.clear();
  }
  void fail(Run r,String reason){if(r.state.fail(reason))failVisuals(r);}
  void failVisuals(Run r){
    stopFight(r);
    r.instance.messagePlayers("§c"+r.state.reason+". §fThe boss will not respawn. Dungeon closes in "+time(r.state.failSeconds)+". Use the exit portal or /bossrun leave.");
    for(MythicPlayer mp:new ArrayList<>(r.instance.getPlayers())){Player p=mp.getPlayer();if(p!=null&&!p.isDead()){p.teleport(entry(r));p.setNoDamageTicks(80);}}
    closureVisuals(r);updateBar(r);
  }
  void closureVisuals(Run r){
    if(r.visuals)return;r.visuals=true;
    try{Entity p=MythicBukkit.inst().getAPIHelper().spawnMythicMob(getConfig().getString("exit_portal_mob","BMS_BossRun_Exit"),safeNear(entry(r).add(4,0,0)),1);if(p!=null)r.portal=p.getUniqueId();}catch(Exception ex){getLogger().severe("Exit portal failed: "+ex);}
    if(r.won)try{r.chestAt=safeNear(location(r,"boss_spawn").add(3,0,0));Entity c=MythicBukkit.inst().getAPIHelper().spawnMythicMob(getConfig().getString("loot_chest_mob","BMS_BossRun_LootChest"),r.chestAt,1);if(c!=null)r.chest=c.getUniqueId();}catch(Exception ex){getLogger().severe("Shared reward chest failed: "+ex);r.instance.messagePlayers("§eUse /bossrun collect near the boss spawn to collect the shared reward.");}
  }
  void collect(Player p){
    Run r=run(p.getWorld());if(r==null||!r.instance.isPlayerInInstance(p)||r.chestAt==null||p.getLocation().distanceSquared(r.chestAt)>36){p.sendMessage("§cStand beside your dungeon's shared loot chest.");return;}
    if(!r.state.claim()){p.sendMessage("§7The shared reward chest is empty or unavailable.");return;}
    Entity chest=r.chest==null?null:Bukkit.getEntity(r.chest);if(chest!=null)MythicBukkit.inst().getAPIHelper().castSkill(chest,"BMS_BossRun_Chest_Open");
    Location drop=r.chestAt.clone().add(0,0.7,0);
    Bukkit.getScheduler().runTaskLater(this,()->{
      if(runs.get(drop.getWorld().getName())!=r)return;
      if(!r.test){for(String value:getConfig().getStringList("completion_rewards.items")){
        String[] parts=value.split(" ");Material material=Material.valueOf(parts[0]);int left=Integer.parseInt(parts[1]);
        while(left>0){int n=Math.min(left,material.getMaxStackSize());Item item=drop.getWorld().dropItem(drop,new ItemStack(material,n));item.setOwner(null);item.setPickupDelay(10);item.setVelocity(new Vector((Math.random()-.5)*.3,.25,(Math.random()-.5)*.3));left-=n;}
      }int xp=getConfig().getInt("completion_rewards.experience",100);if(xp>0)drop.getWorld().spawn(drop,ExperienceOrb.class,o->o.setExperience(xp));}
      r.instance.messagePlayers(r.test?"§eADMIN TEST: shared chest opened; reward items and XP disabled.":"§aShared rewards dropped! Anyone in the party can pick them up or share them.");
    },27);
  }
  void protectBoss(Entity entity){
    if(!(entity instanceof LivingEntity l)||!entity.isValid())return;
    l.setRemoveWhenFarAway(false);l.setPersistent(true);
    var am=MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);if(am!=null&&am.getDespawnMode()!=DespawnMode.NEVER)am.setDespawnMode(DespawnMode.NEVER);
  }
  void pinBossChunks(Run r){
    Set<Chunk> wanted=new HashSet<>();
    if(!r.state.ended())for(UUID uid:r.bosses){Entity e=Bukkit.getEntity(uid);if(e!=null&&e.isValid()){
      protectBoss(e);Chunk chunk=e.getLocation().getChunk();wanted.add(chunk);if(r.bossChunks.add(chunk))chunk.addPluginChunkTicket(this);
    }}
    for(Chunk chunk:new HashSet<>(r.bossChunks))if(!wanted.contains(chunk)){
      try{chunk.removePluginChunkTicket(this);}catch(IllegalArgumentException ignored){}r.bossChunks.remove(chunk);
    }
  }
  void refundTechnicalFailure(Run r){
    if(r.test||r.keyOwner==null)return;
    Player leader=Bukkit.getPlayer(r.keyOwner);
    if(leader!=null){give(leader,key(r.id));return;}
    String path="pending_key_refunds."+r.keyOwner+"."+r.id;getConfig().set(path,getConfig().getInt(path)+1);saveConfig();
  }
  @EventHandler(priority=EventPriority.MONITOR) public void reconnect(PlayerJoinEvent e){
    Bukkit.getScheduler().runTaskLater(this,()->{
      Player p=e.getPlayer();if(!p.isOnline())return;
      String path="pending_key_refunds."+p.getUniqueId();ConfigurationSection owed=getConfig().getConfigurationSection(path);
      if(owed!=null){for(String id:owed.getKeys(false))if(cfg(id)!=null)for(int n=0;n<owed.getInt(id);n++)give(p,key(id));getConfig().set(path,null);saveConfig();}
      Run r=run(p.getWorld());if(r!=null){pinBossChunks(r);updateBar(r);}
    },20);
  }
  @EventHandler(priority=EventPriority.MONITOR) public void disconnect(PlayerQuitEvent e){Run r=run(e.getPlayer().getWorld());if(r!=null)pinBossChunks(r);}
  void cleanup(Run r){
    if(r.finish!=null)r.finish.cancel();if(r.bar!=null)r.bar.removeAll();
    for(Chunk chunk:new HashSet<>(r.bossChunks))try{chunk.removePluginChunkTicket(this);}catch(IllegalArgumentException ignored){}
    r.bossChunks.clear();
  }
  @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void safeAfterEnd(EntityDamageEvent e){if(e.getEntity() instanceof Player p){Run r=run(p.getWorld());if(r!=null&&r.state.ended())e.setCancelled(true);}}
  boolean activeRun(Run r){return r!=null&&r.instance.getInstanceWorld()!=null&&runs.get(r.instance.getInstanceWorld().getName())==r&&r.state.phase!=RunState.Phase.CLOSED;}
  void setArenaRespawn(Player p,Run r){if(activeRun(r))md.getMythicPlayer(p).setDungeonRespawn(entry(r));}
  void installArenaRespawnListener(){
    if(arenaRespawnListener!=null)HandlerList.unregisterAll(arenaRespawnListener);
    arenaRespawnListener=new Listener(){
      @EventHandler(priority=EventPriority.HIGHEST) public void finalArenaRespawn(PlayerRespawnEvent e){
        Run r=respawning.get(e.getPlayer().getUniqueId());if(!activeRun(r))return;
        Location at=entry(r);e.setRespawnLocation(at);setArenaRespawn(e.getPlayer(),r);
      }
    };
    getServer().getPluginManager().registerEvents(arenaRespawnListener,this);
  }
  @EventHandler(priority=EventPriority.LOWEST,ignoreCancelled=true) public void prepareArenaDeath(PlayerDeathEvent e){
    Player p=e.getEntity();Run r=run(p.getWorld());if(!activeRun(r)||!r.instance.isPlayerInInstance(p))return;
    respawning.put(p.getUniqueId(),r);setArenaRespawn(p,r);
  }
  @EventHandler(priority=EventPriority.LOWEST) public void respawn(PlayerRespawnEvent e){
    Run r=respawning.get(e.getPlayer().getUniqueId());if(!activeRun(r))return;
    e.setRespawnLocation(entry(r));setArenaRespawn(e.getPlayer(),r);
  }
  @EventHandler(priority=EventPriority.MONITOR) public void observeArenaRespawn(PlayerRespawnEvent e){
    Player p=e.getPlayer();Run r=respawning.get(p.getUniqueId());if(!activeRun(r))return;
    if(e.getRespawnLocation().getWorld()!=r.instance.getInstanceWorld())getLogger().warning("Arena respawn overwritten for "+p.getName()+": "+e.getRespawnLocation());
    Bukkit.getScheduler().runTaskLater(this,()->{
      if(respawning.remove(p.getUniqueId(),r)&&p.isOnline()&&activeRun(r)&&r.instance.isPlayerInInstance(p)){
        if(p.getWorld()!=r.instance.getInstanceWorld())p.teleport(entry(r));
        p.setNoDamageTicks(80);
        getLogger().info("Shared-life respawn: "+p.getName()+" world="+p.getWorld().getName()+" teamLives="+r.state.lives+"/"+r.state.totalLives+" phase="+r.state.phase);
      }
    },1);
  }
  @EventHandler(ignoreCancelled=true) public void interact(PlayerInteractEntityEvent e){Run r=run(e.getPlayer().getWorld());if(r!=null&&r.chest!=null&&r.chest.equals(e.getRightClicked().getUniqueId())){e.setCancelled(true);collect(e.getPlayer());}}
  void give(Player p,ItemStack item){p.getInventory().addItem(item).values().forEach(left->p.getWorld().dropItemNaturally(p.getLocation(),left));}
  void exit(Run r){String world=r.instance.getInstanceWorld().getName();r.state.phase=RunState.Phase.CLOSED;cleanup(r);for(MythicPlayer mp:new ArrayList<>(r.instance.getPlayers()))r.instance.removePlayer(mp);runs.remove(world,r);}
  @EventHandler public void disposed(DungeonDisposeEvent e){
    if(e.getInstance()==null||e.getInstance().getInstanceWorld()==null)return;
    Run r=runs.remove(e.getInstance().getInstanceWorld().getName());if(r!=null)cleanup(r);
  }
  @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void death(PlayerDeathEvent e){
    Run r=run(e.getEntity().getWorld());if(r==null||!r.instance.isPlayerInInstance(e.getEntity()))return;
    e.setKeepInventory(true);e.getDrops().clear();e.setKeepLevel(true);e.setDroppedExp(0);
    respawning.put(e.getEntity().getUniqueId(),r);
    if(!r.state.ended()){r.state.death();r.instance.messagePlayers("§e"+e.getEntity().getName()+" died. Team lives: "+r.state.lives+"/"+r.state.totalLives);
      if(r.state.phase==RunState.Phase.FAIL)failVisuals(r);else updateBar(r);}

  }
  @EventHandler(priority=EventPriority.LOWEST) public void commandGuard(PlayerCommandPreprocessEvent e){
    String[] args=e.getMessage().substring(1).split("\\s+");String label=args[0].toLowerCase();
    if(label.equals("bossrun")||label.equals("bossruns"))return;
    // Native dungeon permissions apply to /md play too; there is no public key-free route.
  }
  void menu(Player p){
    Inventory inv=Bukkit.createInventory(null,18,"BMS Boss Challenges");int slot=0;
    for(String id:bosses().getKeys(false)){
      ItemStack k=key(id);ItemMeta m=k.getItemMeta();m.setLore(List.of("§7Click: start ready check","§7Recipe: 2 diamonds, ender pearl, hook","§7+ "+cfg(id).getString("key_ingredient"),"§7Up to 4 players • 4 shared lives • Hard"));k.setItemMeta(m);inv.setItem(slot++,k);
    }
    ItemStack leave=new ItemStack(Material.RED_BED);ItemMeta m=leave.getItemMeta();m.setDisplayName("§cLeave current challenge");leave.setItemMeta(m);inv.setItem(17,leave);p.openInventory(inv);
  }
  @EventHandler public void click(InventoryClickEvent e){
    if(!e.getView().getTitle().equals("BMS Boss Challenges"))return;e.setCancelled(true);
    if(!(e.getWhoClicked() instanceof Player p)||e.getRawSlot()<0||e.getRawSlot()>=18)return;
    if(e.getRawSlot()==17){p.closeInventory();p.performCommand("md leave");return;}
    ItemStack k=e.getCurrentItem();if(k==null||!k.hasItemMeta())return;
    String id=k.getItemMeta().getPersistentDataContainer().get(keyTag,PersistentDataType.STRING);
    if(id!=null){p.closeInventory();join(p,id);}
  }
  @EventHandler public void drag(InventoryDragEvent e){if(e.getView().getTitle().equals("BMS Boss Challenges"))e.setCancelled(true);}
  void join(Player p,String id){
    AbstractDungeon d=dungeon(id);if(d==null){p.sendMessage("§cDungeon is unavailable.");return;}
    if(d.getValidKeys().isEmpty()){p.sendMessage("§eBoss keys are still loading. Please try again shortly.");return;}
    if(md.isPlayerInDungeon(p)){p.sendMessage("§cLeave the current dungeon first.");return;}
    md.sendToDungeon(p,d.getWorldName());
  }
  public boolean onCommand(CommandSender s,Command c,String label,String[] a){
    if(a.length==0){if(s instanceof Player p)menu(p);else s.sendMessage("bossrun audit | test <id> <player> | testwin <player> | testtimeout <player>");return true;}
    String sub=a[0].toLowerCase();
    if(Set.of("leave","ready","notready").contains(sub)&&s instanceof Player p){p.performCommand("md "+sub);return true;}
    if(sub.equals("collect")&&s instanceof Player p){collect(p);return true;}
    if(sub.equals("join")&&a.length>1&&s instanceof Player p&&cfg(a[1])!=null){join(p,a[1]);return true;}
    if(sub.equals("recipe")&&a.length>1&&cfg(a[1])!=null){s.sendMessage("§b"+cfg(a[1]).getString("name")+" Key: [empty, ender pearl, empty] / [diamond, "+cfg(a[1]).getString("key_ingredient")+", diamond] / [empty, tripwire hook, empty]");return true;}
    if(!s.hasPermission("bmsbossruns.admin")){s.sendMessage("§cNo permission.");return true;}
    if(sub.equals("audit")){
      for(String id:bosses().getKeys(false)){
        AbstractDungeon d=dungeon(id);boolean mob=MythicBukkit.inst().getMobManager().getMythicMob(cfg(id).getString("mob")).isPresent();
        s.sendMessage(id+": dungeon="+(d!=null)+" mob="+mob+" keys="+(d==null?0:d.getValidKeys().size())+" sharedLives="+getConfig().getInt("team_lives",4)+" visibleTimer="+getConfig().getInt("time_limit_seconds",1200)+" maxParty="+(d==null?0:d.getConfig().getInt("Requirements.MaxPartySize"))+" ready="+(d!=null&&d.isReadyCheckOnCommand()));
      }return true;
    }
    if(sub.equals("probe")&&a.length>1&&cfg(a[1])!=null){
      if(probing){s.sendMessage("A probe is already running.");return true;}
      AbstractDungeon d=dungeon(a[1]);if(d==null)return true;probing=true;
      int previousPause=Bukkit.getServer().getPauseWhenEmptyTime();Bukkit.getServer().setPauseWhenEmptyTime(-1);
      s.sendMessage("Loading one empty private instance for a short verification; no player or key is used.");
      Bukkit.getScheduler().runTaskAsynchronously(this,()->{
        InstancePlayable instance=null;
        try{
          var latch=new java.util.concurrent.CountDownLatch(1);instance=d.createPlaySession(latch);
          if(instance!=null)instance.setPooled(true);
          if(instance==null||!latch.await(45,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("Instance load timed out");
          InstancePlayable i=instance;
          Bukkit.getScheduler().runTask(this,()->{
            boolean[] deferred={false};
            try{
              if(a.length>2&&a[2].equalsIgnoreCase("persistence")){
                Run check=new Run(i,a[1]);check.state=new RunState(4,1200,300,180);
                Entity entity=MythicBukkit.inst().getAPIHelper().spawnMythicMob(cfg(a[1]).getString("mob"),location(check,"boss_spawn"),1);
                if(!(entity instanceof LivingEntity living))throw new IllegalStateException("Boss not living");
                check.bosses.add(entity.getUniqueId());protectBoss(entity);pinBossChunks(check);double health=living.getHealth();UUID uid=entity.getUniqueId();
                Bukkit.getScheduler().runTaskLater(this,()->{
                  try{
                    Entity current=Bukkit.getEntity(uid);var active=MythicBukkit.inst().getAPIHelper().getMythicMobInstance(current);
                    boolean kept=current instanceof LivingEntity l&&l.isValid()&&l.getHealth()==health;
                    boolean pinned=!check.bossChunks.isEmpty()&&check.bossChunks.stream().allMatch(chunk->chunk.getPluginChunkTickets().contains(this));
                    getLogger().info("PERSISTENCE PROBE "+a[1]+": noPlayers="+i.getPlayers().isEmpty()+" sameBossAndHealth="+kept+" noDespawn="+(active!=null&&active.getDespawnMode()==DespawnMode.NEVER)+" chunkPinned="+pinned);
                    if(current!=null)removeMob(current);
                  }finally{cleanup(check);i.dispose();probing=false;Bukkit.getServer().setPauseWhenEmptyTime(previousPause);}
                },400);
                deferred[0]=true;s.sendMessage("Checking one boss in an empty private instance for 20 seconds; no player, key or reward is used.");return;
              }
              Location at=d.getStartSpawn().clone();World w=i.getInstanceWorld();at.setWorld(w);
              boolean floor=!at.clone().subtract(0,1,0).getBlock().isPassable();
              boolean room=at.getBlock().isPassable()&&at.clone().add(0,1,0).getBlock().isPassable();
              ItemStack ordinary=new ItemStack(Material.TRIPWIRE_HOOK);
              boolean accepts=d.isValidKey(key(a[1]),null)!=null,rejects=d.isValidKey(ordinary,null)==null;
              getLogger().info("PROBE "+a[1]+": privateWorld="+w.getName()+" hard="+(w.getDifficulty()==Difficulty.HARD)+" floor="+floor+" room="+room+" authenticKey="+accepts+" rejectsVanillaHook="+rejects+" keepInventory="+w.getGameRuleValue(GameRule.getByName("keep_inventory")));
              Run r=new Run(i,a[1]);r.state=new RunState(4,1200,300,180);r.state.win();r.won=true;closureVisuals(r);
              getLogger().info("FLOW PROBE: sharedLives="+r.state.lives+" winSeconds="+r.state.seconds+" portal="+(r.portal!=null)+" sharedChest="+(r.chest!=null));
              s.sendMessage("Probe completed; check console for results.");
            }catch(Exception ex){getLogger().severe("Probe failed: "+ex);}
            finally{if(!deferred[0])try{i.dispose();}finally{probing=false;Bukkit.getServer().setPauseWhenEmptyTime(previousPause);}}
          });
        }catch(Exception ex){
          getLogger().severe("Probe failed: "+ex);InstancePlayable i=instance;
          Bukkit.getScheduler().runTask(this,()->{try{if(i!=null){i.setCancelled(true);if(i.getInstanceWorld()!=null)i.dispose();}}finally{probing=false;Bukkit.getServer().setPauseWhenEmptyTime(previousPause);}});
        }
      });return true;
    }
    if(sub.equals("reload")){reloadConfig();registerKeys();s.sendMessage("Boss configuration reloaded.");return true;}
    if((sub.equals("key")||sub.equals("test"))&&a.length>=2&&cfg(a[1])!=null){
      Player target=a.length>2?Bukkit.getPlayerExact(a[2]):s instanceof Player p?p:null;
      if(target==null){s.sendMessage("Player must be online.");return true;}give(target,key(a[1]));
      if(sub.equals("test")){testEntrants.add(target.getUniqueId());join(target,a[1]);}return true;
    }
    if(Set.of("testwin","testtimeout","testlife","testclose").contains(sub)&&a.length>1){
      Player p=Bukkit.getPlayerExact(a[1]);Run r=p==null?null:run(p.getWorld());
      if(r==null||!r.test){s.sendMessage("Only an ADMIN TEST run can use this command.");return true;}
      if(sub.equals("testwin")){
        for(UUID uid:new HashSet<>(r.bosses)){Entity entity=Bukkit.getEntity(uid);if(entity!=null){var am=MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);if(am!=null)am.remove();else entity.remove();}}
        win(r);
      }else if(sub.equals("testlife")){if(!r.state.ended()){r.state.death();if(r.state.phase==RunState.Phase.FAIL)failVisuals(r);else updateBar(r);}}else if(sub.equals("testclose")){if(r.state.ended())r.state.seconds=1;}else{fail(r,"Admin test: time expired");}return true;
    }
    s.sendMessage("/bossrun [join <boss>|recipe <boss>|ready|leave] — admins: key/test <boss> [player], testwin/testtimeout <player>, audit");return true;
  }
  public List<String> onTabComplete(CommandSender s,Command c,String l,String[] a){
    Collection<String> list=a.length==1?List.of("join","recipe","ready","notready","leave","key","test","testwin","testtimeout","testlife","testclose","audit"):a.length==2?bosses().getKeys(false):Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
    return list.stream().filter(x->x.startsWith(a[a.length-1])).toList();
  }
  public void onDisable(){
    if(clock!=null)clock.cancel();for(Run r:new ArrayList<>(runs.values()))exit(r);runs.clear();respawning.clear();
  }
}
