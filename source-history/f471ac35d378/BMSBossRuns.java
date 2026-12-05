package bms.bossruns;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scheduler.BukkitRunnable;
import io.lumine.mythic.bukkit.MythicBukkit;
import io.lumine.mythic.bukkit.events.MythicMobDeathEvent;
import io.lumine.mythic.bukkit.events.MythicMobSpawnEvent;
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
  boolean probing=false;
  static final class Run {
    final InstancePlayable instance; final String id; final Set<UUID> bosses=new HashSet<>();
    boolean won=false, test=false; BukkitTask finish;
    Run(InstancePlayable i,String k){instance=i;id=k;}
  }
  public void onEnable(){
    saveDefaultConfig(); keyTag=new NamespacedKey(this,"boss_key");md=MythicDungeons.inst();
    getServer().getPluginManager().registerEvents(this,this);
    getCommand("bossrun").setExecutor(this);getCommand("bossrun").setTabCompleter(this);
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
    Run r=new Run(ip,id);String world=ip.getInstanceWorld().getName();if(runs.putIfAbsent(world,r)!=null)return;
    for(Player p:e.getPlayers())if(testEntrants.remove(p.getUniqueId()))r.test=true;
    World w=ip.getInstanceWorld();w.setDifficulty(Difficulty.HARD);
    setRule(w,"keep_inventory",true);setRule(w,"spawn_mobs",false);setRule(w,"mob_griefing",false);
    ip.messagePlayers("§bBoss challenge: §f"+cfg(id).getString("name")+"§7 | 20 minutes | 2 lives each | /bossrun leave");
    if(r.test)ip.messagePlayers("§eADMIN TEST: completion rewards disabled.");
    Bukkit.getScheduler().runTaskLater(this,()->spawn(r),getConfig().getLong("spawn_delay_seconds",5)*20);
  }
  @SuppressWarnings({"unchecked","rawtypes"}) void setRule(World w,String id,Object value){
    GameRule rule=GameRule.getByName(id);if(rule!=null)w.setGameRule(rule,value);
  }
  Location location(Run r,String path){List<Double> xyz=cfg(r.id).getDoubleList(path);return new Location(r.instance.getInstanceWorld(),xyz.get(0),xyz.get(1),xyz.get(2));}
  void spawn(Run r){
    if(runs.get(r.instance.getInstanceWorld().getName())!=r||r.instance.getPlayers().isEmpty())return;
    try{
      Entity e=MythicBukkit.inst().getAPIHelper().spawnMythicMob(cfg(r.id).getString("mob"),location(r,"boss_spawn"),1);
      if(e==null)throw new IllegalStateException("Spawn returned null");r.bosses.add(e.getUniqueId());
      getLogger().info("Started "+r.id+" in "+r.instance.getInstanceWorld().getName()+" boss="+e.getUniqueId());
    }catch(Exception ex){getLogger().severe("Boss spawn failed: "+ex);r.instance.messagePlayers("§cBoss could not spawn. Key refunded; returning outside.");
      r.instance.getPlayers().stream().map(MythicPlayer::getPlayer).filter(Objects::nonNull).findFirst().ifPresent(p->give(p,key(r.id)));
      exit(r);
    }
  }
  @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void spawned(MythicMobSpawnEvent e){
    Run r=run(e.getEntity().getWorld());if(r==null||r.won)return;
    String type=e.getMobType().getInternalName();
    if(cfg(r.id).getStringList("boss_phases").contains(type)){
      r.bosses.add(e.getEntity().getUniqueId());
      // Only persistence changes: leave creator health, attacks, animations and phase transitions intact.
      Bukkit.getScheduler().runTask(this,()->{if(e.getEntity() instanceof LivingEntity l){l.setRemoveWhenFarAway(false);l.setPersistent(true);}});
    }
  }
  @EventHandler public void died(MythicMobDeathEvent e){
    Run r=run(e.getEntity().getWorld());if(r==null||r.won||!r.bosses.remove(e.getEntity().getUniqueId()))return;
    if(cfg(r.id).getStringList("final_phases").contains(e.getMobType().getInternalName()))win(r);
  }
  void win(Run r){
    if(r.won)return;r.won=true;InstancePlayable i=r.instance;i.setDungeonFinished(true);
    int seconds=getConfig().getInt("collection_seconds",45);i.modifyTimeLeft(seconds+10-i.getTimeLeft(),true);
    for(MythicPlayer mp:new ArrayList<>(i.getPlayers())){
      Player p=mp.getPlayer();if(p==null)continue;
      i.getDungeon().setPlayerCompletedDungeon(p);Bukkit.getPluginManager().callEvent(new PlayerFinishDungeonEvent(i,mp));
      if(!r.test){
        for(String value:getConfig().getStringList("completion_rewards.items")){
          String[] parts=value.split(" ");give(p,new ItemStack(Material.valueOf(parts[0]),Integer.parseInt(parts[1])));
        }
        p.giveExp(getConfig().getInt("completion_rewards.experience",100));
      }
    }
    i.messagePlayers("§aBoss defeated! §fCollect the drops. Returning outside in "+seconds+" seconds.");
    r.finish=Bukkit.getScheduler().runTaskLater(this,()->exit(r),seconds*20L);
  }
  void give(Player p,ItemStack item){p.getInventory().addItem(item).values().forEach(left->p.getWorld().dropItemNaturally(p.getLocation(),left));}
  void exit(Run r){for(MythicPlayer mp:new ArrayList<>(r.instance.getPlayers()))r.instance.removePlayer(mp);}
  @EventHandler public void disposed(DungeonDisposeEvent e){
    if(e.getInstance()==null||e.getInstance().getInstanceWorld()==null)return;
    Run r=runs.remove(e.getInstance().getInstanceWorld().getName());if(r!=null&&r.finish!=null)r.finish.cancel();
  }
  @EventHandler(priority=EventPriority.HIGHEST) public void death(PlayerDeathEvent e){
    if(run(e.getEntity().getWorld())==null)return;e.setKeepInventory(true);e.getDrops().clear();e.setKeepLevel(true);e.setDroppedExp(0);
  }
  @EventHandler(priority=EventPriority.LOWEST) public void commandGuard(PlayerCommandPreprocessEvent e){
    String[] args=e.getMessage().substring(1).split("\\s+");String label=args[0].toLowerCase();
    if(label.equals("bossrun")||label.equals("bossruns"))return;
    // Native dungeon permissions apply to /md play too; there is no public key-free route.
  }
  void menu(Player p){
    Inventory inv=Bukkit.createInventory(null,18,"BMS Boss Challenges");int slot=0;
    for(String id:bosses().getKeys(false)){
      ItemStack k=key(id);ItemMeta m=k.getItemMeta();m.setLore(List.of("§7Click: start ready check","§7Recipe: 2 diamonds, ender pearl, hook","§7+ "+cfg(id).getString("key_ingredient"),"§7Up to 4 players • 2 lives • Hard"));k.setItemMeta(m);inv.setItem(slot++,k);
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
    if(sub.equals("join")&&a.length>1&&s instanceof Player p&&cfg(a[1])!=null){join(p,a[1]);return true;}
    if(sub.equals("recipe")&&a.length>1&&cfg(a[1])!=null){s.sendMessage("§b"+cfg(a[1]).getString("name")+" Key: [empty, ender pearl, empty] / [diamond, "+cfg(a[1]).getString("key_ingredient")+", diamond] / [empty, tripwire hook, empty]");return true;}
    if(!s.hasPermission("bmsbossruns.admin")){s.sendMessage("§cNo permission.");return true;}
    if(sub.equals("audit")){
      for(String id:bosses().getKeys(false)){
        AbstractDungeon d=dungeon(id);boolean mob=MythicBukkit.inst().getMobManager().getMythicMob(cfg(id).getString("mob")).isPresent();
        s.sendMessage(id+": dungeon="+(d!=null)+" mob="+mob+" keys="+(d==null?0:d.getValidKeys().size())+" lives="+(d==null?0:d.getConfig().getInt("General.PlayerLives"))+" maxParty="+(d==null?0:d.getConfig().getInt("Requirements.MaxPartySize"))+" ready="+(d!=null&&d.isReadyCheckOnCommand()));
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
            try{
              Location at=d.getStartSpawn().clone();World w=i.getInstanceWorld();at.setWorld(w);
              boolean floor=!at.clone().subtract(0,1,0).getBlock().isPassable();
              boolean room=at.getBlock().isPassable()&&at.clone().add(0,1,0).getBlock().isPassable();
              ItemStack ordinary=new ItemStack(Material.TRIPWIRE_HOOK);
              boolean accepts=d.isValidKey(key(a[1]),null)!=null,rejects=d.isValidKey(ordinary,null)==null;
              getLogger().info("PROBE "+a[1]+": privateWorld="+w.getName()+" hard="+(w.getDifficulty()==Difficulty.HARD)+" floor="+floor+" room="+room+" authenticKey="+accepts+" rejectsVanillaHook="+rejects+" keepInventory="+w.getGameRuleValue(GameRule.getByName("keep_inventory")));
              s.sendMessage("Probe completed; check console for results.");
            }catch(Exception ex){getLogger().severe("Probe failed: "+ex);}
            finally{try{i.dispose();}finally{probing=false;Bukkit.getServer().setPauseWhenEmptyTime(previousPause);}}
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
    if((sub.equals("testwin")||sub.equals("testtimeout"))&&a.length>1){
      Player p=Bukkit.getPlayerExact(a[1]);Run r=p==null?null:run(p.getWorld());
      if(r==null||!r.test){s.sendMessage("Only an ADMIN TEST run can use this command.");return true;}
      if(sub.equals("testwin")){
        for(UUID uid:new HashSet<>(r.bosses)){Entity entity=Bukkit.getEntity(uid);if(entity!=null){var am=MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);if(am!=null)am.remove();else entity.remove();}}
        win(r);
      }else{r.instance.messagePlayers("§eAdmin test: time expired.");exit(r);}return true;
    }
    s.sendMessage("/bossrun [join <boss>|recipe <boss>|ready|leave] — admins: key/test <boss> [player], testwin/testtimeout <player>, audit");return true;
  }
  public List<String> onTabComplete(CommandSender s,Command c,String l,String[] a){
    Collection<String> list=a.length==1?List.of("join","recipe","ready","notready","leave","key","test","testwin","testtimeout","audit"):a.length==2?bosses().getKeys(false):Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
    return list.stream().filter(x->x.startsWith(a[a.length-1])).toList();
  }
  public void onDisable(){
    for(Run r:new ArrayList<>(runs.values())){if(r.finish!=null)r.finish.cancel();exit(r);}runs.clear();
  }
}
