package com.dex.genpets;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.CubePos;
import com.dex.gencore.util.Heads;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The pets ({@code pets.yml pets}): items, abilities, cooldowns, uses and levels. Level, XP and uses live on the
 * item; cooldowns per player and pet id (relogging does not reset them, a restart does).
 */
public final class PetService implements Listener {

    /** What a pet does. */
    public enum Ability {
        /** x{@code multiplier} generator drops in the own cube the player stands in (Bankrat). */
        DROP_BOOST,
        /** Pushes enemies away (Blasttail). */
        KNOCKBACK,
        /** Sets enemies on fire (Blazehound). */
        IGNITE,
        /** Launches the player up, slow falling down (Cloudling). */
        LAUNCH,
        /** Enemies cannot move or jump (Frostwyrm). */
        FREEZE,
        /** Potion effects on the team around (Ironback Turtle). */
        TEAM_EFFECT,
        /** Potion effects on the player (Phantom Lynx). */
        SELF_EFFECT,
        /** Lightning on enemies: damage + fire (Thunderfox). */
        LIGHTNING,
        /** Potion effects on enemies (Toxifly). */
        ENEMY_EFFECT,
        /** A cage of blocks around the nearest enemy (Trapjaw). */
        JAIL,
        /** Cobwebs on enemies (Trap Spider). */
        WEB
    }

    private final GenPetsPlugin plugin;
    private final NamespacedKey idKey;
    private final NamespacedKey levelKey;
    private final NamespacedKey xpKey;
    private final NamespacedKey usesKey;
    /** player:pet -> cooldown end (ms). */
    private final Map<String, Long> cooldowns = new HashMap<>();
    /** cube -> [multiplier, until ms] of a Bankrat. */
    private final Map<CubePos, double[]> boosts = new HashMap<>();

    public PetService(GenPetsPlugin plugin) {
        this.plugin = plugin;
        this.idKey = new NamespacedKey(plugin, "pet");
        this.levelKey = new NamespacedKey(plugin, "level");
        this.xpKey = new NamespacedKey(plugin, "xp");
        this.usesKey = new NamespacedKey(plugin, "uses");
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    Cfg pet(String id) {
        return id == null ? null : cfg().section("pets." + id);
    }

    public List<String> ids() {
        return cfg().keys("pets");
    }

    public String name(String id) {
        Cfg p = pet(id);
        return p == null ? id : p.str("name", id);
    }

    // ------------------------------------------------------------------ levels / uses

    /** XP needed for the next level (levels.xp); max level = entries + 1. */
    private List<Integer> xpTable() {
        List<Integer> out = new ArrayList<>();
        for (String s : cfg().list("levels.xp")) {
            try {
                out.add(Integer.parseInt(s.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public int maxLevel() {
        return xpTable().size() + 1;
    }

    private int intOf(ItemStack item, NamespacedKey key, int fallback) {
        if (item == null || !item.hasItemMeta()) return fallback;
        Integer v = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.INTEGER);
        return v == null ? fallback : v;
    }

    int level(ItemStack item) {
        return Math.max(1, Math.min(maxLevel(), intOf(item, levelKey, 1)));
    }

    /** Uses of a fresh pet (0 = unlimited). */
    int maxUses(Cfg pet) {
        return Math.max(0, pet.integer("uses", cfg().integer("item.default-uses", 0)));
    }

    /** base + per-level * (level - 1). */
    static double value(Cfg pet, String key, double fallback, int level) {
        return pet.num(key, fallback) + pet.num(key + "-per-level", 0) * (level - 1);
    }

    static String time(long seconds) {
        long m = seconds / 60;
        long s = seconds % 60;
        if (m == 0) return s + "s";
        return s == 0 ? m + "m" : m + "m " + s + "s";
    }

    // ------------------------------------------------------------------ items

    public String id(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
    }

    public boolean isPet(ItemStack item) {
        return id(item) != null;
    }

    /** A fresh pet (full uses). */
    public ItemStack item(String id, int level) {
        Cfg pet = pet(id);
        return pet == null ? null : item(id, level, 0, maxUses(pet));
    }

    /** The pet item, null when the id is not in pets.yml. */
    public ItemStack item(String id, int level, int xp, int uses) {
        Cfg pet = pet(id);
        if (pet == null) return null;
        int max = maxLevel();
        level = Math.max(1, Math.min(max, level));
        List<Integer> table = xpTable();
        int need = level >= max ? 0 : table.get(level - 1);
        int maxUses = maxUses(pet);
        Object[] ph = {"level", level, "max", max, "xp", xp, "need", need,
                "uses", uses, "max_uses", maxUses,
                "cooldown", time((long) value(pet, "cooldown", 60, level)),
                "radius", Numbers.format(value(pet, "radius", 6, level)),
                "seconds", Numbers.format(value(pet, "seconds", 5, level)),
                "multiplier", Numbers.format(value(pet, "multiplier", 1, level)),
                "damage", Numbers.format(value(pet, "damage", 0, level) / 2.0),
                "size", (int) value(pet, "size", 1, level)};
        List<String> lore = new ArrayList<>(Text.fill(cfg().list("item.lore-top"), ph));
        lore.addAll(Text.fill(pet.list("lore"), ph));
        lore.add("");
        lore.addAll(Text.fill(cfg().list(level >= max ? "item.lore-level-max" : "item.lore-level"), ph));
        if (maxUses > 0) lore.addAll(Text.fill(cfg().list("item.lore-uses"), ph));
        lore.addAll(Text.fill(cfg().list("item.lore-bottom"), ph));
        Material m = Material.matchMaterial(pet.str("material", "EGG"));
        ItemStack item = Heads.head(pet.str("texture", ""), m == null ? Material.EGG : m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.color(Text.fill(cfg().str("item.name", "%name% &7[Lv. %level%]"),
                "name", pet.str("name", id), "level", level)));
        meta.lore(Text.color(lore));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(idKey, PersistentDataType.STRING, id);
        pdc.set(levelKey, PersistentDataType.INTEGER, level);
        pdc.set(xpKey, PersistentDataType.INTEGER, xp);
        pdc.set(usesKey, PersistentDataType.INTEGER, uses);
        // one pet per slot: every pet keeps its own level and uses
        meta.setMaxStackSize(1);
        item.setItemMeta(meta);
        return item;
    }

    /** Every pet at level 1 (Item Library). */
    public List<ItemStack> libraryItems() {
        List<ItemStack> out = new ArrayList<>();
        for (String id : ids()) {
            ItemStack it = item(id, 1);
            if (it != null) out.add(it);
        }
        return out;
    }

    /** Seconds until the player can use this pet again (0 = ready). */
    public long cooldownLeft(Player p, String id) {
        Long until = cooldowns.get(p.getUniqueId() + ":" + id);
        long now = System.currentTimeMillis();
        return until == null || until <= now ? 0 : (until - now + 999) / 1000;
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        ItemStack item = event.getItem();
        if (!isPet(item)) return;
        // spawn eggs / heads never do their vanilla thing
        event.setCancelled(true);
        Action a = event.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        use(event.getPlayer(), item);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntity(PlayerInteractEntityEvent event) {
        if (isPet(event.getPlayer().getInventory().getItem(event.getHand()))) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (isPet(event.getItemInHand())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (isPet(event.getItem())) event.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        long now = System.currentTimeMillis();
        cooldowns.values().removeIf(until -> until <= now);
        boosts.values().removeIf(b -> b[1] <= now);
    }

    private void error(Player p) {
        p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
    }

    private void use(Player p, ItemStack item) {
        String id = id(item);
        Cfg pet = pet(id);
        if (pet == null) return;
        Ability ability;
        try {
            ability = Ability.valueOf(pet.str("ability", "").toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("[pets.yml] " + id + ": unknown ability " + pet.str("ability", ""));
            return;
        }
        long left = cooldownLeft(p, id);
        if (left > 0) {
            plugin.send(p, "cooldown", "seconds", left);
            error(p);
            return;
        }
        if (ability != Ability.SELF_EFFECT && ability != Ability.LAUNCH && GenMenuApi.inSpawn(p.getLocation())) {
            plugin.send(p, "spawn");
            error(p);
            return;
        }
        int level = level(item);
        if (!run(p, pet, ability, level)) return;
        cooldowns.put(p.getUniqueId() + ":" + id, System.currentTimeMillis()
                + (long) (value(pet, "cooldown", 60, level) * 1000));
        GenMenuApi.addStat(p.getUniqueId(), "pet-used", 1);
        plugin.send(p, "used", "name", pet.str("name", id));
        afterUse(p, item, id, pet, level);
    }

    /** -1 use (0 left = the pet is gone), +XP (a full bar = next level); the item in hand is replaced. */
    private void afterUse(Player p, ItemStack item, String id, Cfg pet, int level) {
        int maxUses = maxUses(pet);
        int uses = intOf(item, usesKey, maxUses);
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean inHand = id.equals(id(hand));
        if (maxUses > 0) {
            uses--;
            if (uses <= 0) {
                if (inHand) p.getInventory().setItemInMainHand(null);
                plugin.send(p, "worn-out", "name", pet.str("name", id));
                p.playSound(p.getLocation(), Sound.ENTITY_ITEM_BREAK, 1f, 1f);
                return;
            }
        }
        int max = maxLevel();
        int xp = intOf(item, xpKey, 0);
        if (level < max) {
            xp += Math.max(1, cfg().integer("levels.xp-per-use", 1));
            if (xp >= xpTable().get(level - 1)) {
                level++;
                xp = 0;
                plugin.send(p, "level-up", "name", pet.str("name", id), "level", level);
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1.4f);
            }
        }
        ItemStack fresh = item(id, level, xp, uses);
        if (fresh != null && inHand) p.getInventory().setItemInMainHand(fresh);
    }

    // ------------------------------------------------------------------ targets

    /** Players around that are not of the team (alive, survival, not in spawn). */
    private List<Player> enemies(Player p, double radius) {
        List<Player> out = new ArrayList<>();
        UUID clan = GenMenuApi.clanOf(p.getUniqueId());
        double r2 = radius * radius;
        for (Player o : p.getWorld().getPlayers()) {
            if (o.equals(p) || o.isDead() || o.getGameMode() == GameMode.CREATIVE
                    || o.getGameMode() == GameMode.SPECTATOR) continue;
            if (o.getLocation().distanceSquared(p.getLocation()) > r2) continue;
            if (GenMenuApi.friendly(clan, GenMenuApi.clanOf(o.getUniqueId()))) continue;
            if (GenMenuApi.inSpawn(o.getLocation())) continue;
            out.add(o);
        }
        return out;
    }

    private List<Player> team(Player p, double radius) {
        List<Player> out = new ArrayList<>();
        out.add(p);
        UUID clan = GenMenuApi.clanOf(p.getUniqueId());
        if (clan == null) return out;
        double r2 = radius * radius;
        for (Player o : p.getWorld().getPlayers()) {
            if (o.equals(p) || o.getLocation().distanceSquared(p.getLocation()) > r2) continue;
            if (GenMenuApi.friendly(clan, GenMenuApi.clanOf(o.getUniqueId()))) out.add(o);
        }
        return out;
    }

    private static PotionEffectType effect(String key) {
        NamespacedKey k = NamespacedKey.fromString(key.toLowerCase(Locale.ROOT));
        return k == null ? null : Registry.EFFECT.get(k);
    }

    /** "name level seconds" lines; seconds grow with seconds-per-level. */
    private static void effects(Cfg pet, int level, List<Player> to) {
        double extra = pet.num("seconds-per-level", 0) * (level - 1);
        for (String line : pet.list("effects")) {
            String[] s = line.trim().split("\\s+");
            PotionEffectType type = effect(s[0]);
            if (type == null) continue;
            try {
                int amp = s.length > 1 ? Math.max(0, Integer.parseInt(s[1]) - 1) : 0;
                int ticks = (int) (((s.length > 2 ? Double.parseDouble(s[2]) : 5) + extra) * 20);
                for (Player o : to) o.addPotionEffect(new PotionEffect(type, ticks, amp));
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private boolean noTarget(Player p, double radius) {
        plugin.send(p, "no-target", "radius", Numbers.format(radius));
        error(p);
        return false;
    }

    // ------------------------------------------------------------------ abilities

    /** Runs the ability; false = nothing happened (no cooldown, no use, no XP). */
    private boolean run(Player p, Cfg pet, Ability ability, int level) {
        double radius = value(pet, "radius", 6, level);
        double seconds = value(pet, "seconds", 5, level);
        Location at = p.getLocation();
        switch (ability) {
            case DROP_BOOST -> {
                UUID clan = GenMenuApi.clanOf(p.getUniqueId());
                if (clan == null || !clan.equals(GenMenuApi.cubeOwner(at))) {
                    plugin.send(p, "own-cube");
                    error(p);
                    return false;
                }
                boosts.put(GenMenuApi.cubeOf(at), new double[]{value(pet, "multiplier", 10, level),
                        System.currentTimeMillis() + (long) (seconds * 1000)});
                p.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, at.clone().add(0, 1, 0), 40, 1.5, 1, 1.5, 0);
                p.getWorld().playSound(at, Sound.ENTITY_PLAYER_LEVELUP, 1f, 2f);
            }
            case KNOCKBACK -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                double power = value(pet, "power", 1.6, level);
                for (Player o : list) {
                    Vector v = o.getLocation().toVector().subtract(at.toVector()).setY(0);
                    if (v.lengthSquared() < 0.01) v = new Vector(0, 0, 1);
                    o.setVelocity(v.normalize().multiply(power).setY(0.6));
                }
                p.getWorld().spawnParticle(Particle.EXPLOSION, at, 3, 1, 0.5, 1, 0);
                p.getWorld().playSound(at, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 0.8f);
            }
            case IGNITE -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                for (Player o : list) {
                    o.setFireTicks(Math.max(o.getFireTicks(), (int) (seconds * 20)));
                    o.getWorld().spawnParticle(Particle.FLAME, o.getLocation().add(0, 1, 0), 20, 0.3, 0.6, 0.3, 0.02);
                }
                p.getWorld().playSound(at, Sound.ENTITY_BLAZE_SHOOT, 1f, 1f);
            }
            case LAUNCH -> {
                p.setVelocity(p.getVelocity().setY(value(pet, "power", 1.8, level)));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, (int) (seconds * 20), 0));
                p.getWorld().spawnParticle(Particle.CLOUD, at, 30, 0.5, 0.2, 0.5, 0.05);
                p.getWorld().playSound(at, Sound.ENTITY_BREEZE_JUMP, 1f, 1f);
            }
            case FREEZE -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                int ticks = (int) (seconds * 20);
                for (Player o : list) {
                    o.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks, 6));
                    // jump boost 250 (negative) = no jumping
                    o.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, ticks, 250));
                    o.setFreezeTicks(Math.max(o.getFreezeTicks(), o.getMaxFreezeTicks() + ticks));
                    o.getWorld().spawnParticle(Particle.SNOWFLAKE, o.getLocation().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0.01);
                }
                p.getWorld().playSound(at, Sound.BLOCK_GLASS_BREAK, 1f, 0.6f);
            }
            case TEAM_EFFECT -> {
                List<Player> list = team(p, radius);
                effects(pet, level, list);
                for (Player o : list) {
                    o.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, o.getLocation().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.1);
                }
                p.getWorld().playSound(at, Sound.ITEM_ARMOR_EQUIP_NETHERITE, 1f, 0.8f);
            }
            case SELF_EFFECT -> {
                effects(pet, level, List.of(p));
                p.getWorld().spawnParticle(Particle.WITCH, at.clone().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0);
                p.getWorld().playSound(at, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1f);
            }
            case LIGHTNING -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                double damage = value(pet, "damage", 4, level);
                for (Player o : list) {
                    // the bolt is only a show: damage and fire are given here (no block fires, no chain hits)
                    o.getWorld().strikeLightningEffect(o.getLocation());
                    if (damage > 0) o.damage(damage, p);
                    o.setFireTicks(Math.max(o.getFireTicks(), (int) (seconds * 20)));
                }
            }
            case ENEMY_EFFECT -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                effects(pet, level, list);
                for (Player o : list) {
                    o.getWorld().spawnParticle(Particle.ITEM_SLIME, o.getLocation().add(0, 1, 0), 20, 0.3, 0.6, 0.3, 0);
                }
                p.getWorld().playSound(at, Sound.ENTITY_BEE_STING, 1f, 0.8f);
            }
            case JAIL -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                Player target = list.get(0);
                for (Player o : list) {
                    if (o.getLocation().distanceSquared(at) < target.getLocation().distanceSquared(at)) target = o;
                }
                Material m = Material.matchMaterial(pet.str("block", "IRON_BARS"));
                int half = Math.max(1, (int) value(pet, "size", 1, level));
                Block c = target.getLocation().getBlock();
                List<Block> blocks = new ArrayList<>();
                for (int dx = -half - 1; dx <= half + 1; dx++) {
                    for (int dz = -half - 1; dz <= half + 1; dz++) {
                        boolean wall = Math.abs(dx) == half + 1 || Math.abs(dz) == half + 1;
                        for (int y = -1; y <= 3; y++) {
                            if (wall || y == -1 || y == 3) blocks.add(c.getRelative(dx, y, dz));
                        }
                    }
                }
                Location centre = c.getLocation().add(0.5, 0, 0.5);
                centre.setYaw(target.getLocation().getYaw());
                centre.setPitch(target.getLocation().getPitch());
                target.teleport(centre);
                GenMenuApi.placeTemporary(p, blocks, m == null ? Material.IRON_BARS : m, (int) seconds);
                target.getWorld().playSound(centre, Sound.BLOCK_IRON_DOOR_CLOSE, 1f, 0.6f);
            }
            case WEB -> {
                List<Player> list = enemies(p, radius);
                if (list.isEmpty()) return noTarget(p, radius);
                List<Block> blocks = new ArrayList<>();
                for (Player o : list) {
                    Block feet = o.getLocation().getBlock();
                    blocks.add(feet);
                    blocks.add(feet.getRelative(0, 1, 0));
                }
                GenMenuApi.placeTemporary(p, blocks, Material.COBWEB, (int) seconds);
                p.getWorld().playSound(at, Sound.ENTITY_SPIDER_AMBIENT, 1f, 0.8f);
            }
        }
        return true;
    }

    /** Bankrat: drops multiplier of every cube that has one (GenCore asks once per drop round). */
    public Map<CubePos, Double> dropBoosts() {
        if (boosts.isEmpty()) return Map.of();
        long now = System.currentTimeMillis();
        boosts.values().removeIf(b -> b[1] <= now);
        Map<CubePos, Double> out = new HashMap<>();
        for (Map.Entry<CubePos, double[]> e : boosts.entrySet()) out.put(e.getKey(), e.getValue()[0]);
        return out;
    }
}
