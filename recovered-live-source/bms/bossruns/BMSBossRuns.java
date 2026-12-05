/*
 * Decompiled with CFR 0.152.
 */
package bms.bossruns;

import bms.bossruns.RunState;
import io.lumine.mythic.bukkit.MythicBukkit;
import io.lumine.mythic.bukkit.events.MythicMobDeathEvent;
import io.lumine.mythic.bukkit.events.MythicMobSpawnEvent;
import io.lumine.mythic.core.mobs.ActiveMob;
import io.lumine.mythic.core.mobs.DespawnMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.playavalon.mythicdungeons.MythicDungeons;
import net.playavalon.mythicdungeons.api.events.dungeon.DungeonDisposeEvent;
import net.playavalon.mythicdungeons.api.events.dungeon.DungeonStartEvent;
import net.playavalon.mythicdungeons.api.events.dungeon.PlayerFinishDungeonEvent;
import net.playavalon.mythicdungeons.api.parents.dungeons.AbstractDungeon;
import net.playavalon.mythicdungeons.api.parents.instances.AbstractInstance;
import net.playavalon.mythicdungeons.api.parents.instances.InstancePlayable;
import net.playavalon.mythicdungeons.api.party.IDungeonParty;
import net.playavalon.mythicdungeons.player.MythicPlayer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

public final class BMSBossRuns
extends JavaPlugin
implements Listener,
CommandExecutor,
TabCompleter {
    final Map<String, Run> runs = new HashMap<String, Run>();
    final Set<UUID> testEntrants = new HashSet<UUID>();
    NamespacedKey keyTag;
    MythicDungeons md;
    boolean probing = false;
    BukkitTask clock;
    final Map<UUID, Run> respawning = new HashMap<UUID, Run>();
    Listener arenaRespawnListener;

    public void onEnable() {
        this.saveDefaultConfig();
        this.keyTag = new NamespacedKey((Plugin)this, "boss_key");
        this.md = MythicDungeons.inst();
        this.getServer().getPluginManager().registerEvents((Listener)this, (Plugin)this);
        this.getCommand("bossrun").setExecutor((CommandExecutor)this);
        this.getCommand("bossrun").setTabCompleter((TabCompleter)this);
        this.clock = Bukkit.getScheduler().runTaskTimer((Plugin)this, this::tickRuns, 20L, 20L);
        new BukkitRunnable(this){
            int attempts;
            final /* synthetic */ BMSBossRuns this$0;
            {
                BMSBossRuns bMSBossRuns2 = bMSBossRuns;
                Objects.requireNonNull(bMSBossRuns2);
                this.this$0 = bMSBossRuns2;
                this.attempts = 0;
            }

            public void run() {
                if (this.this$0.bosses().getKeys(false).stream().allMatch(string -> this.this$0.dungeon((String)string) != null)) {
                    this.this$0.registerKeys();
                    this.cancel();
                } else if (++this.attempts >= 60) {
                    this.this$0.registerKeys();
                    this.cancel();
                }
            }
        }.runTaskTimer((Plugin)this, 20L, 40L);
    }

    ConfigurationSection bosses() {
        return this.getConfig().getConfigurationSection("bosses");
    }

    ConfigurationSection cfg(String string) {
        return this.bosses().getConfigurationSection(string);
    }

    AbstractDungeon dungeon(String string) {
        return this.md.getAllDungeons().stream().filter(abstractDungeon -> abstractDungeon.getWorldName().equals("BMS_" + string)).findFirst().orElse(null);
    }

    ItemStack key(String string) {
        ItemStack itemStack = new ItemStack(Material.TRIPWIRE_HOOK);
        ItemMeta itemMeta = itemStack.getItemMeta();
        itemMeta.setDisplayName(String.valueOf(ChatColor.AQUA) + this.cfg(string).getString("name") + " Key");
        itemMeta.setLore(List.of(String.valueOf(ChatColor.GRAY) + "One party entry \u2022 up to 4 players", String.valueOf(ChatColor.GRAY) + "Consumed from the leader after ready check."));
        itemMeta.getPersistentDataContainer().set(this.keyTag, PersistentDataType.STRING, (Object)string);
        itemStack.setItemMeta(itemMeta);
        return itemStack;
    }

    void registerKeys() {
        int n = 0;
        for (String string : this.bosses().getKeys(false)) {
            AbstractDungeon abstractDungeon = this.dungeon(string);
            if (abstractDungeon == null) {
                this.getLogger().severe("Missing dungeon BMS_" + string);
                continue;
            }
            abstractDungeon.getConfig().set("BMS.OneUseKey", (Object)true);
            abstractDungeon.getConfig().set("AccessKeys.Consume", (Object)true);
            abstractDungeon.getConfig().set("General.PlayerLives", (Object)0);
            abstractDungeon.getConfig().set("General.TimeLimit", (Object)0);
            abstractDungeon.getConfig().set("General.CloseDungeonWhenAllSpectating", (Object)false);
            ItemStack itemStack = this.key(string);
            abstractDungeon.getValidKeys().clear();
            abstractDungeon.addAccessKey(itemStack, null);
            NamespacedKey namespacedKey = new NamespacedKey((Plugin)this, "key_" + string);
            Bukkit.removeRecipe((NamespacedKey)namespacedKey);
            ShapedRecipe shapedRecipe = new ShapedRecipe(namespacedKey, itemStack);
            shapedRecipe.shape(new String[]{" E ", "DCD", " H "});
            shapedRecipe.setIngredient('E', Material.ENDER_PEARL);
            shapedRecipe.setIngredient('D', Material.DIAMOND);
            shapedRecipe.setIngredient('C', Material.valueOf((String)this.cfg(string).getString("key_ingredient")));
            shapedRecipe.setIngredient('H', Material.TRIPWIRE_HOOK);
            Bukkit.addRecipe((Recipe)shapedRecipe);
            ++n;
        }
        this.getLogger().info("Registered " + n + " boss dungeons and crafting recipes.");
    }

    String id(AbstractInstance abstractInstance) {
        String string = abstractInstance.getDungeon().getWorldName();
        return string.startsWith("BMS_") && this.cfg(string.substring(4)) != null ? string.substring(4) : null;
    }

    Run run(World world) {
        return this.runs.get(world.getName());
    }

    @EventHandler
    public void started(DungeonStartEvent dungeonStartEvent) {
        Object object;
        String string = this.id(dungeonStartEvent.getInstance());
        if (string == null || !((object = dungeonStartEvent.getInstance()) instanceof InstancePlayable)) {
            return;
        }
        InstancePlayable instancePlayable = (InstancePlayable)object;
        object = new Run(instancePlayable, string);
        object.state = new RunState(this.getConfig().getInt("team_lives", 4), this.getConfig().getInt("time_limit_seconds", 1200), this.getConfig().getInt("collection_seconds", 300), this.getConfig().getInt("failure_exit_seconds", 180));
        instancePlayable.getConfig().set("General.PlayerLives", (Object)0);
        instancePlayable.getConfig().set("General.TimeLimit", (Object)0);
        instancePlayable.getConfig().set("General.CloseDungeonWhenAllSpectating", (Object)false);
        object.bar = Bukkit.createBossBar((String)"Boss challenge", (BarColor)BarColor.BLUE, (BarStyle)BarStyle.SOLID, (BarFlag[])new BarFlag[0]);
        String string2 = instancePlayable.getInstanceWorld().getName();
        if (this.runs.putIfAbsent(string2, (Run)object) != null) {
            return;
        }
        for (Player player : dungeonStartEvent.getPlayers()) {
            if (!this.testEntrants.remove(player.getUniqueId())) continue;
            object.test = true;
        }
        for (Player player : dungeonStartEvent.getPlayers()) {
            IDungeonParty iDungeonParty = this.md.getMythicPlayer(player).getDungeonParty();
            if (iDungeonParty != null && iDungeonParty.getLeader() != null) {
                object.keyOwner = iDungeonParty.getLeader().getUniqueId();
                break;
            }
            if (object.keyOwner != null) continue;
            object.keyOwner = player.getUniqueId();
        }
        World world = instancePlayable.getInstanceWorld();
        world.setDifficulty(Difficulty.HARD);
        this.setRule(world, "keep_inventory", true);
        this.setRule(world, "spawn_mobs", false);
        this.setRule(world, "mob_griefing", false);
        instancePlayable.messagePlayers("\u00a7bBoss challenge: \u00a7f" + this.cfg(string).getString("name") + "\u00a77 | 20-minute timer | 4 shared team lives | Leave anytime: /dungeon leave");
        Bukkit.getScheduler().runTask((Plugin)this, () -> this.lambda$started$0((Run)object));
        this.updateBar((Run)object);
        if (object.test) {
            instancePlayable.messagePlayers("\u00a7eADMIN TEST: completion rewards disabled.");
        }
        Bukkit.getScheduler().runTaskLater((Plugin)this, () -> this.lambda$started$1((Run)object), this.getConfig().getLong("spawn_delay_seconds", 5L) * 20L);
    }

    void setRule(World world, String string, Object object) {
        GameRule gameRule = GameRule.getByName((String)string);
        if (gameRule != null) {
            world.setGameRule(gameRule, object);
        }
    }

    Location location(Run run, String string) {
        List list = this.cfg(run.id).getDoubleList(string);
        return new Location(run.instance.getInstanceWorld(), ((Double)list.get(0)).doubleValue(), ((Double)list.get(1)).doubleValue(), ((Double)list.get(2)).doubleValue());
    }

    void spawn(Run run) {
        if (this.runs.get(run.instance.getInstanceWorld().getName()) != run || run.state.ended() || run.instance.getPlayers().isEmpty()) {
            return;
        }
        try {
            Entity entity = MythicBukkit.inst().getAPIHelper().spawnMythicMob(this.cfg(run.id).getString("mob"), this.location(run, "boss_spawn"), 1);
            if (entity == null) {
                throw new IllegalStateException("Spawn returned null");
            }
            run.bosses.add(entity.getUniqueId());
            run.bossStarted = true;
            this.protectBoss(entity);
            this.pinBossChunks(run);
            this.getLogger().info("Started " + run.id + " in " + run.instance.getInstanceWorld().getName() + " boss=" + String.valueOf(entity.getUniqueId()));
        }
        catch (Exception exception) {
            this.getLogger().severe("Boss spawn failed: " + String.valueOf(exception));
            run.instance.messagePlayers("\u00a7cBoss could not spawn. Returning outside. Your entry key has been used.");
            this.exit(run);
        }
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void spawned(MythicMobSpawnEvent mythicMobSpawnEvent) {
        Run run = this.run(mythicMobSpawnEvent.getEntity().getWorld());
        if (run == null) {
            return;
        }
        String string = mythicMobSpawnEvent.getMobType().getInternalName();
        if (run.state.phase == RunState.Phase.FAIL && !string.equals(this.getConfig().getString("exit_portal_mob"))) {
            mythicMobSpawnEvent.setCancelled(true);
            return;
        }
        if (run.state.ended() && this.cfg(run.id).getStringList("boss_phases").contains(string)) {
            mythicMobSpawnEvent.setCancelled(true);
            return;
        }
        if (this.cfg(run.id).getStringList("boss_phases").contains(string)) {
            run.bosses.add(mythicMobSpawnEvent.getEntity().getUniqueId());
            Bukkit.getScheduler().runTask((Plugin)this, () -> {
                this.protectBoss(mythicMobSpawnEvent.getEntity());
                this.pinBossChunks(run);
            });
        }
    }

    @EventHandler
    public void died(MythicMobDeathEvent mythicMobDeathEvent) {
        Run run = this.run(mythicMobDeathEvent.getEntity().getWorld());
        if (run == null || run.state.ended() || !run.bosses.remove(mythicMobDeathEvent.getEntity().getUniqueId())) {
            return;
        }
        if (this.cfg(run.id).getStringList("final_phases").contains(mythicMobDeathEvent.getMobType().getInternalName())) {
            this.win(run);
        }
    }

    void win(Run run) {
        if (!run.state.win()) {
            return;
        }
        run.won = true;
        InstancePlayable instancePlayable = run.instance;
        instancePlayable.setDungeonFinished(true);
        for (MythicPlayer mythicPlayer : new ArrayList(instancePlayable.getPlayers())) {
            Player player = mythicPlayer.getPlayer();
            if (player == null) continue;
            instancePlayable.getDungeon().setPlayerCompletedDungeon(player);
            Bukkit.getPluginManager().callEvent((Event)new PlayerFinishDungeonEvent(instancePlayable, mythicPlayer));
        }
        instancePlayable.messagePlayers("\u00a7aBoss defeated! \u00a7fOne shared reward chest has appeared. Loot for 5 minutes, or use the exit portal now.");
        this.closureVisuals(run);
        this.updateBar(run);
    }

    String time(int n) {
        return String.format("%02d:%02d", Math.max(0, n) / 60, Math.max(0, n) % 60);
    }

    void updateBar(Run run) {
        if (run.bar == null) {
            return;
        }
        String string = run.state.phase == RunState.Phase.FIGHT ? "Fight" : (run.won ? "Victory \u2014 loot / exit" : "Defeat \u2014 exit");
        run.bar.setTitle(this.cfg(run.id).getString("name") + " | " + string + " " + this.time(run.state.seconds) + " | Team lives " + run.state.lives + "/" + run.state.totalLives);
        int n = run.state.phase == RunState.Phase.FIGHT ? run.state.fightSeconds : (run.won ? run.state.winSeconds : run.state.failSeconds);
        run.bar.setProgress(Math.max(0.0, Math.min(1.0, (double)run.state.seconds / (double)n)));
        run.bar.setColor(run.state.phase == RunState.Phase.FIGHT ? BarColor.BLUE : (run.won ? BarColor.GREEN : BarColor.RED));
        HashSet<Player> hashSet = new HashSet<Player>();
        for (MythicPlayer mythicPlayer : run.instance.getPlayers()) {
            Player player = mythicPlayer.getPlayer();
            if (player == null || !player.isOnline() || !player.getWorld().equals((Object)run.instance.getInstanceWorld())) continue;
            hashSet.add(player);
            run.bar.addPlayer(player);
        }
        for (MythicPlayer mythicPlayer : new ArrayList(run.bar.getPlayers())) {
            if (hashSet.contains(mythicPlayer)) continue;
            run.bar.removePlayer((Player)mythicPlayer);
        }
    }

    void tickRuns() {
        for (Run run : new ArrayList<Run>(this.runs.values())) {
            if (run.instance.getPlayers().isEmpty()) {
                this.cleanup(run);
                this.runs.remove(run.instance.getInstanceWorld().getName());
                continue;
            }
            this.pinBossChunks(run);
            if (!run.state.ended() && run.bossStarted) {
                boolean bl = run.bosses.stream().map(Bukkit::getEntity).anyMatch(entity -> {
                    LivingEntity livingEntity;
                    return entity instanceof LivingEntity && (livingEntity = (LivingEntity)entity).isValid() && !livingEntity.isDead();
                });
                if (bl) {
                    run.missingBossSeconds = 0;
                } else if (++run.missingBossSeconds >= 15) {
                    this.fail(run, "Boss became unavailable \u2014 entry key has been used");
                }
            }
            RunState.Phase phase = run.state.phase;
            run.state.tick();
            if (phase == RunState.Phase.FIGHT && run.state.phase == RunState.Phase.FAIL) {
                this.failVisuals(run);
            }
            if (run.state.phase == RunState.Phase.CLOSED) {
                this.exit(run);
                continue;
            }
            this.updateBar(run);
        }
    }

    Location entry(Run run) {
        Location location = run.instance.getDungeon().getStartSpawn().clone();
        location.setWorld(run.instance.getInstanceWorld());
        return location;
    }

    Location safeNear(Location location) {
        World world = location.getWorld();
        for (int i = 0; i <= 5; ++i) {
            for (int j = -i; j <= i; ++j) {
                for (int k = -i; k <= i; ++k) {
                    for (int i2 = 2; i2 >= -4; --i2) {
                        Location location2 = location.clone().add((double)j, (double)i2, (double)k);
                        location2.setY(Math.floor(location2.getY()));
                        if (location2.clone().subtract(0.0, 1.0, 0.0).getBlock().isPassable() || !location2.getBlock().isPassable() || !location2.clone().add(0.0, 1.0, 0.0).getBlock().isPassable()) continue;
                        return location2;
                    }
                }
            }
        }
        return location;
    }

    void removeMob(Entity entity) {
        if (entity == null) {
            return;
        }
        ActiveMob activeMob = MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);
        if (activeMob != null) {
            activeMob.remove();
        } else {
            entity.remove();
        }
    }

    void stopFight(Run run) {
        for (Entity entity : new ArrayList(run.instance.getInstanceWorld().getEntities())) {
            if (entity instanceof Player || MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity) == null && !(entity instanceof Projectile) && !(entity instanceof AreaEffectCloud) && !(entity instanceof FallingBlock)) continue;
            this.removeMob(entity);
        }
        run.bosses.clear();
    }

    void fail(Run run, String string) {
        if (run.state.fail(string)) {
            this.failVisuals(run);
        }
    }

    void failVisuals(Run run) {
        this.stopFight(run);
        run.instance.messagePlayers("\u00a7c" + run.state.reason + ". \u00a7fThe boss will not respawn. Dungeon closes in " + this.time(run.state.failSeconds) + ". Use the exit portal or /bossrun leave.");
        for (MythicPlayer mythicPlayer : new ArrayList(run.instance.getPlayers())) {
            Player player = mythicPlayer.getPlayer();
            if (player == null || player.isDead()) continue;
            player.teleport(this.entry(run));
            player.setNoDamageTicks(80);
        }
        this.closureVisuals(run);
        this.updateBar(run);
    }

    void closureVisuals(Run run) {
        Entity entity;
        if (run.visuals) {
            return;
        }
        run.visuals = true;
        try {
            entity = MythicBukkit.inst().getAPIHelper().spawnMythicMob(this.getConfig().getString("exit_portal_mob", "BMS_BossRun_Exit"), this.safeNear(this.entry(run).add(4.0, 0.0, 0.0)), 1);
            if (entity != null) {
                run.portal = entity.getUniqueId();
            }
        }
        catch (Exception exception) {
            this.getLogger().severe("Exit portal failed: " + String.valueOf(exception));
        }
        if (run.won) {
            try {
                run.chestAt = this.safeNear(this.location(run, "boss_spawn").add(3.0, 0.0, 0.0));
                entity = MythicBukkit.inst().getAPIHelper().spawnMythicMob(this.getConfig().getString("loot_chest_mob", "BMS_BossRun_LootChest"), run.chestAt, 1);
                if (entity != null) {
                    run.chest = entity.getUniqueId();
                }
            }
            catch (Exception exception) {
                this.getLogger().severe("Shared reward chest failed: " + String.valueOf(exception));
                run.instance.messagePlayers("\u00a7eUse /bossrun collect near the boss spawn to collect the shared reward.");
            }
        }
    }

    void collect(Player player) {
        Entity entity;
        Run run = this.run(player.getWorld());
        if (run == null || !run.instance.isPlayerInInstance(player) || run.chestAt == null || player.getLocation().distanceSquared(run.chestAt) > 36.0) {
            player.sendMessage("\u00a7cStand beside your dungeon's shared loot chest.");
            return;
        }
        if (!run.state.claim()) {
            player.sendMessage("\u00a77The shared reward chest is empty or unavailable.");
            return;
        }
        Entity entity2 = entity = run.chest == null ? null : Bukkit.getEntity((UUID)run.chest);
        if (entity != null) {
            MythicBukkit.inst().getAPIHelper().castSkill(entity, "BMS_BossRun_Chest_Open");
        }
        Location location = run.chestAt.clone().add(0.0, 0.7, 0.0);
        Bukkit.getScheduler().runTaskLater((Plugin)this, () -> {
            if (this.runs.get(location.getWorld().getName()) != run) {
                return;
            }
            if (!run.test) {
                for (String string : this.getConfig().getStringList("completion_rewards.items")) {
                    int n;
                    String[] stringArray = string.split(" ");
                    Material material = Material.valueOf((String)stringArray[0]);
                    for (int i = Integer.parseInt(stringArray[1]); i > 0; i -= n) {
                        n = Math.min(i, material.getMaxStackSize());
                        Item item = location.getWorld().dropItem(location, new ItemStack(material, n));
                        item.setOwner(null);
                        item.setPickupDelay(10);
                        item.setVelocity(new Vector((Math.random() - 0.5) * 0.3, 0.25, (Math.random() - 0.5) * 0.3));
                    }
                }
                int n = this.getConfig().getInt("completion_rewards.experience", 100);
                if (n > 0) {
                    location.getWorld().spawn(location, ExperienceOrb.class, experienceOrb -> experienceOrb.setExperience(n));
                }
            }
            run.instance.messagePlayers(run.test ? "\u00a7eADMIN TEST: shared chest opened; reward items and XP disabled." : "\u00a7aShared rewards dropped! Anyone in the party can pick them up or share them.");
        }, 27L);
    }

    void protectBoss(Entity entity) {
        LivingEntity livingEntity;
        block5: {
            block4: {
                if (!(entity instanceof LivingEntity)) break block4;
                livingEntity = (LivingEntity)entity;
                if (entity.isValid()) break block5;
            }
            return;
        }
        livingEntity.setRemoveWhenFarAway(false);
        livingEntity.setPersistent(true);
        ActiveMob activeMob = MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);
        if (activeMob != null && activeMob.getDespawnMode() != DespawnMode.NEVER) {
            activeMob.setDespawnMode(DespawnMode.NEVER);
        }
    }

    void pinBossChunks(Run run) {
        HashSet<Chunk> hashSet = new HashSet<Chunk>();
        if (!run.state.ended()) {
            for (UUID uUID : run.bosses) {
                Entity entity = Bukkit.getEntity((UUID)uUID);
                if (entity == null || !entity.isValid()) continue;
                this.protectBoss(entity);
                Chunk chunk = entity.getLocation().getChunk();
                hashSet.add(chunk);
                if (!run.bossChunks.add(chunk)) continue;
                chunk.addPluginChunkTicket((Plugin)this);
            }
        }
        for (Chunk chunk : new HashSet<Chunk>(run.bossChunks)) {
            if (hashSet.contains(chunk)) continue;
            try {
                chunk.removePluginChunkTicket((Plugin)this);
            }
            catch (IllegalArgumentException illegalArgumentException) {
                // empty catch block
            }
            run.bossChunks.remove(chunk);
        }
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void reconnect(PlayerJoinEvent playerJoinEvent) {
        Bukkit.getScheduler().runTaskLater((Plugin)this, () -> {
            Player player = playerJoinEvent.getPlayer();
            if (!player.isOnline()) {
                return;
            }
            Run run = this.run(player.getWorld());
            if (run != null) {
                this.pinBossChunks(run);
                this.updateBar(run);
            }
        }, 20L);
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void disconnect(PlayerQuitEvent playerQuitEvent) {
        Run run = this.run(playerQuitEvent.getPlayer().getWorld());
        if (run != null) {
            this.pinBossChunks(run);
        }
    }

    void cleanup(Run run) {
        if (run.finish != null) {
            run.finish.cancel();
        }
        if (run.bar != null) {
            run.bar.removeAll();
        }
        for (Chunk chunk : new HashSet<Chunk>(run.bossChunks)) {
            try {
                chunk.removePluginChunkTicket((Plugin)this);
            }
            catch (IllegalArgumentException illegalArgumentException) {}
        }
        run.bossChunks.clear();
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void safeAfterEnd(EntityDamageEvent entityDamageEvent) {
        Player player;
        Object object = entityDamageEvent.getEntity();
        if (object instanceof Player && (object = this.run((player = (Player)object).getWorld())) != null && object.state.ended()) {
            entityDamageEvent.setCancelled(true);
        }
    }

    boolean activeRun(Run run) {
        return run != null && run.instance.getInstanceWorld() != null && this.runs.get(run.instance.getInstanceWorld().getName()) == run && run.state.phase != RunState.Phase.CLOSED;
    }

    void setArenaRespawn(Player player, Run run) {
        if (this.activeRun(run)) {
            this.md.getMythicPlayer(player).setDungeonRespawn(this.entry(run));
        }
    }

    void installArenaRespawnListener() {
        if (this.arenaRespawnListener != null) {
            HandlerList.unregisterAll((Listener)this.arenaRespawnListener);
        }
        this.arenaRespawnListener = new Listener(this){
            final /* synthetic */ BMSBossRuns this$0;
            {
                BMSBossRuns bMSBossRuns2 = bMSBossRuns;
                Objects.requireNonNull(bMSBossRuns2);
                this.this$0 = bMSBossRuns2;
            }

            @EventHandler(priority=EventPriority.HIGHEST)
            public void finalArenaRespawn(PlayerRespawnEvent playerRespawnEvent) {
                Run run = this.this$0.respawning.get(playerRespawnEvent.getPlayer().getUniqueId());
                if (!this.this$0.activeRun(run)) {
                    return;
                }
                Location location = this.this$0.entry(run);
                playerRespawnEvent.setRespawnLocation(location);
                this.this$0.setArenaRespawn(playerRespawnEvent.getPlayer(), run);
            }
        };
        this.getServer().getPluginManager().registerEvents(this.arenaRespawnListener, (Plugin)this);
    }

    @EventHandler(priority=EventPriority.LOWEST, ignoreCancelled=true)
    public void prepareArenaDeath(PlayerDeathEvent playerDeathEvent) {
        Player player = playerDeathEvent.getEntity();
        Run run = this.run(player.getWorld());
        if (!this.activeRun(run) || !run.instance.isPlayerInInstance(player)) {
            return;
        }
        this.respawning.put(player.getUniqueId(), run);
        this.setArenaRespawn(player, run);
    }

    @EventHandler(priority=EventPriority.LOWEST)
    public void respawn(PlayerRespawnEvent playerRespawnEvent) {
        Run run = this.respawning.get(playerRespawnEvent.getPlayer().getUniqueId());
        if (!this.activeRun(run)) {
            return;
        }
        playerRespawnEvent.setRespawnLocation(this.entry(run));
        this.setArenaRespawn(playerRespawnEvent.getPlayer(), run);
    }

    @EventHandler(priority=EventPriority.MONITOR)
    public void observeArenaRespawn(PlayerRespawnEvent playerRespawnEvent) {
        Player player = playerRespawnEvent.getPlayer();
        Run run = this.respawning.get(player.getUniqueId());
        if (!this.activeRun(run)) {
            return;
        }
        if (playerRespawnEvent.getRespawnLocation().getWorld() != run.instance.getInstanceWorld()) {
            this.getLogger().warning("Arena respawn overwritten for " + player.getName() + ": " + String.valueOf(playerRespawnEvent.getRespawnLocation()));
        }
        Bukkit.getScheduler().runTaskLater((Plugin)this, () -> {
            if (this.respawning.remove(player.getUniqueId(), run) && player.isOnline() && this.activeRun(run) && run.instance.isPlayerInInstance(player)) {
                if (player.getWorld() != run.instance.getInstanceWorld()) {
                    player.teleport(this.entry(run));
                }
                player.setNoDamageTicks(80);
                this.getLogger().info("Shared-life respawn: " + player.getName() + " world=" + player.getWorld().getName() + " teamLives=" + run.state.lives + "/" + run.state.totalLives + " phase=" + String.valueOf((Object)run.state.phase));
            }
        }, 1L);
    }

    @EventHandler(ignoreCancelled=true)
    public void interact(PlayerInteractEntityEvent playerInteractEntityEvent) {
        Run run = this.run(playerInteractEntityEvent.getPlayer().getWorld());
        if (run != null && run.chest != null && run.chest.equals(playerInteractEntityEvent.getRightClicked().getUniqueId())) {
            playerInteractEntityEvent.setCancelled(true);
            this.collect(playerInteractEntityEvent.getPlayer());
        }
    }

    void give(Player player, ItemStack itemStack2) {
        player.getInventory().addItem(new ItemStack[]{itemStack2}).values().forEach(itemStack -> player.getWorld().dropItemNaturally(player.getLocation(), itemStack));
    }

    void exit(Run run) {
        String string = run.instance.getInstanceWorld().getName();
        run.state.phase = RunState.Phase.CLOSED;
        this.cleanup(run);
        for (MythicPlayer mythicPlayer : new ArrayList(run.instance.getPlayers())) {
            run.instance.removePlayer(mythicPlayer);
        }
        this.runs.remove(string, run);
    }

    @EventHandler
    public void disposed(DungeonDisposeEvent dungeonDisposeEvent) {
        if (dungeonDisposeEvent.getInstance() == null || dungeonDisposeEvent.getInstance().getInstanceWorld() == null) {
            return;
        }
        Run run = this.runs.remove(dungeonDisposeEvent.getInstance().getInstanceWorld().getName());
        if (run != null) {
            this.cleanup(run);
        }
    }

    @EventHandler(priority=EventPriority.HIGHEST, ignoreCancelled=true)
    public void death(PlayerDeathEvent playerDeathEvent) {
        Run run = this.run(playerDeathEvent.getEntity().getWorld());
        if (run == null || !run.instance.isPlayerInInstance(playerDeathEvent.getEntity())) {
            return;
        }
        playerDeathEvent.setKeepInventory(true);
        playerDeathEvent.getDrops().clear();
        playerDeathEvent.setKeepLevel(true);
        playerDeathEvent.setDroppedExp(0);
        this.respawning.put(playerDeathEvent.getEntity().getUniqueId(), run);
        if (!run.state.ended()) {
            run.state.death();
            run.instance.messagePlayers("\u00a7e" + playerDeathEvent.getEntity().getName() + " died. Team lives: " + run.state.lives + "/" + run.state.totalLives);
            if (run.state.phase == RunState.Phase.FAIL) {
                this.failVisuals(run);
            } else {
                this.updateBar(run);
            }
        }
    }

    @EventHandler(priority=EventPriority.LOWEST)
    public void commandGuard(PlayerCommandPreprocessEvent playerCommandPreprocessEvent) {
        String[] stringArray = playerCommandPreprocessEvent.getMessage().substring(1).split("\\s+");
        String string = stringArray[0].toLowerCase();
        if (string.equals("bossrun") || string.equals("bossruns")) {
            return;
        }
    }

    void menu(Player player) {
        String string2;
        Inventory inventory = Bukkit.createInventory(null, (int)18, (String)"BMS Boss Challenges");
        int n = 0;
        for (String string2 : this.bosses().getKeys(false)) {
            ItemStack itemStack = this.key(string2);
            ItemMeta itemMeta = itemStack.getItemMeta();
            itemMeta.setLore(List.of("\u00a77Click: start ready check", "\u00a77Recipe: 2 diamonds, ender pearl, hook", "\u00a77+ " + this.cfg(string2).getString("key_ingredient"), "\u00a77Up to 4 players \u2022 4 shared lives \u2022 Hard"));
            itemStack.setItemMeta(itemMeta);
            inventory.setItem(n++, itemStack);
        }
        ItemStack itemStack = new ItemStack(Material.RED_BED);
        string2 = itemStack.getItemMeta();
        string2.setDisplayName("\u00a7cLeave current challenge");
        itemStack.setItemMeta((ItemMeta)string2);
        inventory.setItem(17, itemStack);
        player.openInventory(inventory);
    }

    @EventHandler
    public void click(InventoryClickEvent inventoryClickEvent) {
        Player player;
        HumanEntity humanEntity;
        block8: {
            block7: {
                if (!inventoryClickEvent.getView().getTitle().equals("BMS Boss Challenges")) {
                    return;
                }
                inventoryClickEvent.setCancelled(true);
                humanEntity = inventoryClickEvent.getWhoClicked();
                if (!(humanEntity instanceof Player)) break block7;
                player = (Player)humanEntity;
                if (inventoryClickEvent.getRawSlot() >= 0 && inventoryClickEvent.getRawSlot() < 18) break block8;
            }
            return;
        }
        if (inventoryClickEvent.getRawSlot() == 17) {
            player.closeInventory();
            player.performCommand("md leave");
            return;
        }
        humanEntity = inventoryClickEvent.getCurrentItem();
        if (humanEntity == null || !humanEntity.hasItemMeta()) {
            return;
        }
        String string = (String)humanEntity.getItemMeta().getPersistentDataContainer().get(this.keyTag, PersistentDataType.STRING);
        if (string != null) {
            player.closeInventory();
            this.join(player, string);
        }
    }

    @EventHandler
    public void drag(InventoryDragEvent inventoryDragEvent) {
        if (inventoryDragEvent.getView().getTitle().equals("BMS Boss Challenges")) {
            inventoryDragEvent.setCancelled(true);
        }
    }

    void join(Player player, String string) {
        AbstractDungeon abstractDungeon = this.dungeon(string);
        if (abstractDungeon == null) {
            player.sendMessage("\u00a7cDungeon is unavailable.");
            return;
        }
        if (abstractDungeon.getValidKeys().isEmpty()) {
            player.sendMessage("\u00a7eBoss keys are still loading. Please try again shortly.");
            return;
        }
        if (this.md.isPlayerInDungeon(player)) {
            player.sendMessage("\u00a7cLeave the current dungeon first.");
            return;
        }
        if (!abstractDungeon.checkKeys(player, null)) {
            return;
        }
        this.md.sendToDungeon(player, abstractDungeon.getWorldName());
    }

    public boolean onCommand(CommandSender commandSender, Command command, String string, String[] stringArray) {
        Object object;
        if (stringArray.length == 0) {
            if (commandSender instanceof Player) {
                Player player = (Player)commandSender;
                this.menu(player);
            } else {
                commandSender.sendMessage("bossrun audit | test <id> <player> | testwin <player> | testtimeout <player>");
            }
            return true;
        }
        String string2 = stringArray[0].toLowerCase();
        if (Set.of("leave", "ready", "notready").contains(string2) && commandSender instanceof Player) {
            Player player = (Player)commandSender;
            player.performCommand("md " + string2);
            return true;
        }
        if (string2.equals("collect") && commandSender instanceof Player) {
            Player player = (Player)commandSender;
            this.collect(player);
            return true;
        }
        if (string2.equals("join") && stringArray.length > 1 && commandSender instanceof Player) {
            object = (Player)commandSender;
            if (this.cfg(stringArray[1]) != null) {
                this.join((Player)object, stringArray[1]);
                return true;
            }
        }
        if (string2.equals("recipe") && stringArray.length > 1 && this.cfg(stringArray[1]) != null) {
            commandSender.sendMessage("\u00a7b" + this.cfg(stringArray[1]).getString("name") + " Key: [empty, ender pearl, empty] / [diamond, " + this.cfg(stringArray[1]).getString("key_ingredient") + ", diamond] / [empty, tripwire hook, empty]");
            return true;
        }
        if (!commandSender.hasPermission("bmsbossruns.admin")) {
            commandSender.sendMessage("\u00a7cNo permission.");
            return true;
        }
        if (string2.equals("audit")) {
            for (String string3 : this.bosses().getKeys(false)) {
                AbstractDungeon abstractDungeon = this.dungeon(string3);
                boolean bl = MythicBukkit.inst().getMobManager().getMythicMob(this.cfg(string3).getString("mob")).isPresent();
                commandSender.sendMessage(string3 + ": dungeon=" + (abstractDungeon != null) + " mob=" + bl + " keys=" + (abstractDungeon == null ? 0 : abstractDungeon.getValidKeys().size()) + " sharedLives=" + this.getConfig().getInt("team_lives", 4) + " visibleTimer=" + this.getConfig().getInt("time_limit_seconds", 1200) + " maxParty=" + (abstractDungeon == null ? 0 : abstractDungeon.getConfig().getInt("Requirements.MaxPartySize")) + " ready=" + (abstractDungeon != null && abstractDungeon.isReadyCheckOnCommand()));
            }
            return true;
        }
        if (string2.equals("probe") && stringArray.length > 1 && this.cfg(stringArray[1]) != null) {
            if (this.probing) {
                commandSender.sendMessage("A probe is already running.");
                return true;
            }
            object = this.dungeon(stringArray[1]);
            if (object == null) {
                return true;
            }
            this.probing = true;
            int n = Bukkit.getServer().getPauseWhenEmptyTime();
            Bukkit.getServer().setPauseWhenEmptyTime(-1);
            commandSender.sendMessage("Loading one empty private instance for a short verification; no player or key is used.");
            Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, () -> this.lambda$onCommand$0((AbstractDungeon)object, stringArray, n, commandSender));
            return true;
        }
        if (string2.equals("reload")) {
            this.reloadConfig();
            this.registerKeys();
            commandSender.sendMessage("Boss configuration reloaded.");
            return true;
        }
        if ((string2.equals("key") || string2.equals("test")) && stringArray.length >= 2 && this.cfg(stringArray[1]) != null) {
            Player player;
            Object object2 = stringArray.length > 2 ? Bukkit.getPlayerExact((String)stringArray[2]) : (object = commandSender instanceof Player ? (player = (Player)commandSender) : null);
            if (object == null) {
                commandSender.sendMessage("Player must be online.");
                return true;
            }
            if (string2.equals("key")) {
                this.give((Player)object, this.key(stringArray[1]));
                return true;
            }
            if (this.md.isPlayerInDungeon((Player)object)) {
                commandSender.sendMessage("Leave the current dungeon first.");
                return true;
            }
            player = this.dungeon(stringArray[1]);
            if (player == null || !player.checkKeys((Player)object, null)) {
                return true;
            }
            this.testEntrants.add(object.getUniqueId());
            this.join((Player)object, stringArray[1]);
            Bukkit.getScheduler().runTaskLater((Plugin)this, () -> this.lambda$onCommand$5((Player)object), 3600L);
            return true;
        }
        if (Set.of("testwin", "testtimeout", "testlife", "testclose").contains(string2) && stringArray.length > 1) {
            Run run;
            object = Bukkit.getPlayerExact((String)stringArray[1]);
            Run run2 = run = object == null ? null : this.run(object.getWorld());
            if (run == null || !run.test) {
                commandSender.sendMessage("Only an ADMIN TEST run can use this command.");
                return true;
            }
            if (string2.equals("testwin")) {
                for (UUID uUID : new HashSet<UUID>(run.bosses)) {
                    Entity entity = Bukkit.getEntity((UUID)uUID);
                    if (entity == null) continue;
                    ActiveMob activeMob = MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);
                    if (activeMob != null) {
                        activeMob.remove();
                        continue;
                    }
                    entity.remove();
                }
                this.win(run);
            } else if (string2.equals("testlife")) {
                if (!run.state.ended()) {
                    run.state.death();
                    if (run.state.phase == RunState.Phase.FAIL) {
                        this.failVisuals(run);
                    } else {
                        this.updateBar(run);
                    }
                }
            } else if (string2.equals("testclose")) {
                if (run.state.ended()) {
                    run.state.seconds = 1;
                }
            } else {
                this.fail(run, "Admin test: time expired");
            }
            return true;
        }
        commandSender.sendMessage("/bossrun [join <boss>|recipe <boss>|ready|leave] \u2014 admins: key/test <boss> [player], testwin/testtimeout <player>, audit");
        return true;
    }

    public List<String> onTabComplete(CommandSender commandSender, Command command, String string2, String[] stringArray) {
        Collection<Object> collection = stringArray.length == 1 ? List.of("join", "recipe", "ready", "notready", "leave", "key", "test", "testwin", "testtimeout", "testlife", "testclose", "audit") : (stringArray.length == 2 ? this.bosses().getKeys(false) : Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        return collection.stream().filter(string -> string.startsWith(stringArray[stringArray.length - 1])).toList();
    }

    public void onDisable() {
        if (this.clock != null) {
            this.clock.cancel();
        }
        for (Run run : new ArrayList<Run>(this.runs.values())) {
            this.exit(run);
        }
        this.runs.clear();
        this.respawning.clear();
    }

    private /* synthetic */ void lambda$onCommand$5(Player player) {
        this.testEntrants.remove(player.getUniqueId());
    }

    private /* synthetic */ void lambda$onCommand$0(AbstractDungeon abstractDungeon, String[] stringArray, int n, CommandSender commandSender) {
        InstancePlayable instancePlayable = null;
        try {
            CountDownLatch countDownLatch = new CountDownLatch(1);
            instancePlayable = abstractDungeon.createPlaySession(countDownLatch);
            if (instancePlayable != null) {
                instancePlayable.setPooled(true);
            }
            if (instancePlayable == null || !countDownLatch.await(45L, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Instance load timed out");
            }
            InstancePlayable instancePlayable2 = instancePlayable;
            Bukkit.getScheduler().runTask((Plugin)this, () -> {
                boolean[] blArray = new boolean[]{false};
                try {
                    if (stringArray.length > 2 && stringArray[2].equalsIgnoreCase("persistence")) {
                        Run run = new Run(instancePlayable2, stringArray[1]);
                        run.state = new RunState(4, 1200, 300, 180);
                        Entity entity = MythicBukkit.inst().getAPIHelper().spawnMythicMob(this.cfg(stringArray[1]).getString("mob"), this.location(run, "boss_spawn"), 1);
                        if (!(entity instanceof LivingEntity)) {
                            throw new IllegalStateException("Boss not living");
                        }
                        LivingEntity livingEntity = (LivingEntity)entity;
                        run.bosses.add(entity.getUniqueId());
                        this.protectBoss(entity);
                        this.pinBossChunks(run);
                        double d = livingEntity.getHealth();
                        UUID uUID = entity.getUniqueId();
                        Bukkit.getScheduler().runTaskLater((Plugin)this, () -> {
                            try {
                                LivingEntity livingEntity;
                                Entity entity = Bukkit.getEntity((UUID)uUID);
                                ActiveMob activeMob = MythicBukkit.inst().getAPIHelper().getMythicMobInstance(entity);
                                boolean bl = entity instanceof LivingEntity && (livingEntity = (LivingEntity)entity).isValid() && livingEntity.getHealth() == d;
                                boolean bl2 = !run.bossChunks.isEmpty() && run.bossChunks.stream().allMatch(chunk -> chunk.getPluginChunkTickets().contains((Object)this));
                                this.getLogger().info("PERSISTENCE PROBE " + stringArray[1] + ": noPlayers=" + instancePlayable2.getPlayers().isEmpty() + " sameBossAndHealth=" + bl + " noDespawn=" + (activeMob != null && activeMob.getDespawnMode() == DespawnMode.NEVER) + " chunkPinned=" + bl2);
                                if (entity != null) {
                                    this.removeMob(entity);
                                }
                            }
                            finally {
                                this.cleanup(run);
                                instancePlayable2.dispose();
                                this.probing = false;
                                Bukkit.getServer().setPauseWhenEmptyTime(n);
                            }
                        }, 400L);
                        blArray[0] = true;
                        commandSender.sendMessage("Checking one boss in an empty private instance for 20 seconds; no player, key or reward is used.");
                        return;
                    }
                    Location location = abstractDungeon.getStartSpawn().clone();
                    World world = instancePlayable2.getInstanceWorld();
                    location.setWorld(world);
                    boolean bl = !location.clone().subtract(0.0, 1.0, 0.0).getBlock().isPassable();
                    boolean bl2 = location.getBlock().isPassable() && location.clone().add(0.0, 1.0, 0.0).getBlock().isPassable();
                    ItemStack itemStack = new ItemStack(Material.TRIPWIRE_HOOK);
                    boolean bl3 = abstractDungeon.isValidKey(this.key(stringArray[1]), null) != null;
                    boolean bl4 = abstractDungeon.isValidKey(itemStack, null) == null;
                    this.getLogger().info("PROBE " + stringArray[1] + ": privateWorld=" + world.getName() + " hard=" + (world.getDifficulty() == Difficulty.HARD) + " floor=" + bl + " room=" + bl2 + " authenticKey=" + bl3 + " rejectsVanillaHook=" + bl4 + " keepInventory=" + String.valueOf(world.getGameRuleValue(GameRule.getByName((String)"keep_inventory"))));
                    Run run = new Run(instancePlayable2, stringArray[1]);
                    run.state = new RunState(4, 1200, 300, 180);
                    run.state.win();
                    run.won = true;
                    this.closureVisuals(run);
                    this.getLogger().info("FLOW PROBE: sharedLives=" + run.state.lives + " winSeconds=" + run.state.seconds + " portal=" + (run.portal != null) + " sharedChest=" + (run.chest != null));
                    commandSender.sendMessage("Probe completed; check console for results.");
                }
                catch (Exception exception) {
                    this.getLogger().severe("Probe failed: " + String.valueOf(exception));
                }
                finally {
                    if (!blArray[0]) {
                        try {
                            instancePlayable2.dispose();
                        }
                        finally {
                            this.probing = false;
                            Bukkit.getServer().setPauseWhenEmptyTime(n);
                        }
                    }
                }
            });
        }
        catch (Exception exception) {
            this.getLogger().severe("Probe failed: " + String.valueOf(exception));
            InstancePlayable instancePlayable3 = instancePlayable;
            Bukkit.getScheduler().runTask((Plugin)this, () -> {
                try {
                    if (instancePlayable3 != null) {
                        instancePlayable3.setCancelled(true);
                        if (instancePlayable3.getInstanceWorld() != null) {
                            instancePlayable3.dispose();
                        }
                    }
                }
                finally {
                    this.probing = false;
                    Bukkit.getServer().setPauseWhenEmptyTime(n);
                }
            });
        }
    }

    private /* synthetic */ void lambda$started$1(Run run) {
        this.spawn(run);
    }

    private /* synthetic */ void lambda$started$0(Run run) {
        if (!this.activeRun(run)) {
            return;
        }
        for (MythicPlayer mythicPlayer : run.instance.getPlayers()) {
            if (mythicPlayer.getPlayer() == null) continue;
            this.setArenaRespawn(mythicPlayer.getPlayer(), run);
        }
        this.installArenaRespawnListener();
    }

    static final class Run {
        final InstancePlayable instance;
        final String id;
        final Set<UUID> bosses = new HashSet<UUID>();
        final Set<Chunk> bossChunks = new HashSet<Chunk>();
        UUID keyOwner;
        int missingBossSeconds;
        boolean bossStarted;
        boolean won = false;
        boolean test = false;
        boolean visuals = false;
        BukkitTask finish;
        RunState state;
        BossBar bar;
        UUID portal;
        UUID chest;
        Location chestAt;

        Run(InstancePlayable instancePlayable, String string) {
            this.instance = instancePlayable;
            this.id = string;
        }
    }
}

