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
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The pets ({@code pets.yml pets}): ability, cooldown and uses (Pika: "limited uses, special abilities, and
 * cooldowns"). Uses live on the item. Rules against bursts:
 * <ul>
 *     <li>own cooldown per pet and player;</li>
 *     <li>shared lock: while a pet's effect lasts ({@code lock}, at least {@code rules.min-lock-seconds}) no other
 *     pet can be used;</li>
 *     <li>hard crowd control (freeze, jail, web): the target is immune to it for {@code rules.cc-immunity-seconds}
 *     after it ends, so a team cannot chain it on one player;</li>
 *     <li>abilities on enemies follow GenCore's PvP rules (not in spawn, not in Peace in the base world).</li>
 * </ul>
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
        WEB;

        boolean hardCc() {
            return this == FREEZE || this == JAIL || this == WEB;
        }

        boolean onEnemies() {
            return this == KNOCKBACK || this == IGNITE || this == FREEZE || this == LIGHTNING || this == ENEMY_EFFECT
                    || this == JAIL || this == WEB;
        }
    }

    private final GenPetsPlugin plugin;
    private final NamespacedKey idKey;
    private final NamespacedKey usesKey;
    /** player:pet -> cooldown end (ms). */
    private final Map<String, Long> cooldowns = new HashMap<>();
    /** player -> [lock end ms] and the pet holding it. */
    private final Map<UUID, Long> lockUntil = new HashMap<>();
    private final Map<UUID, String> lockPet = new HashMap<>();
    /** player -> end of their immunity to hard crowd control (ms). */
    private final Map<UUID, Long> ccImmune = new HashMap<>();
    /** cube -> [multiplier, until ms] of a Bankrat. */
    private final Map<CubePos, double[]> boosts = new HashMap<>();
    /** player -> end of a Bùa Băng freeze (ms). */
    private final Map<UUID, Long> frozenUntil = new HashMap<>();
    /** Bùa Băng: speed / jump attribute modifier (transient, never saved in player data). */
    private final NamespacedKey freezeKey;

    public PetService(GenPetsPlugin plugin) {
        this.plugin = plugin;
        this.idKey = new NamespacedKey(plugin, "pet");
        this.usesKey = new NamespacedKey(plugin, "uses");
        this.freezeKey = new NamespacedKey(plugin, "freeze");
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

    /** Uses of a fresh pet (0 = unlimited). */
    int maxUses(Cfg pet) {
        return Math.max(0, pet.integer("uses", cfg().integer("item.default-uses", 0)));
    }

    static String time(long seconds) {
        long m = seconds / 60;
        long s = seconds % 60;
        if (m == 0) return s + "s";
        return s == 0 ? m + "m" : m + "m " + s + "s";
    }

    /** How long the effect of a pet lasts: {@code seconds}, or the longest of its {@code effects}. */
    private static double effectSeconds(Cfg pet) {
        double s = pet.num("seconds", 0);
        for (String line : pet.list("effects")) {
            String[] p = line.trim().split("\\s+");
            if (p.length > 2) {
                try {
                    s = Math.max(s, Double.parseDouble(p[2]));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return s;
    }

    /** Seconds no other pet can be used after this one: {@code lock}, else max(effect, rules.min-lock-seconds). */
    double lockSeconds(Cfg pet) {
        double min = cfg().num("rules.min-lock-seconds", 5);
        return pet.has("lock") ? pet.num("lock", min) : Math.max(min, effectSeconds(pet));
    }

    // ------------------------------------------------------------------ items

    public String id(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
    }

    public boolean isPet(ItemStack item) {
        return id(item) != null;
    }

    private int uses(ItemStack item, int fallback) {
        if (item == null || !item.hasItemMeta()) return fallback;
        Integer v = item.getItemMeta().getPersistentDataContainer().get(usesKey, PersistentDataType.INTEGER);
        return v == null ? fallback : v;
    }

    /** A fresh pet (full uses). */
    public ItemStack item(String id) {
        Cfg pet = pet(id);
        return pet == null ? null : item(id, maxUses(pet));
    }

    /** The pet item, null when the id is not in pets.yml. */
    public ItemStack item(String id, int uses) {
        Cfg pet = pet(id);
        if (pet == null) return null;
        int maxUses = maxUses(pet);
        Object[] ph = {"uses", uses, "max_uses", maxUses,
                "cooldown", time((long) pet.num("cooldown", 60)),
                "lock", time((long) Math.ceil(lockSeconds(pet))),
                "radius", Numbers.format(pet.num("radius", 6)),
                "seconds", Numbers.format(pet.num("seconds", 5)),
                "multiplier", Numbers.format(pet.num("multiplier", 1)),
                "damage", Numbers.format(pet.num("damage", 0) / 2.0)};
        List<String> lore = new ArrayList<>(Text.fill(cfg().list("item.lore-top"), ph));
        lore.addAll(Text.fill(pet.list("lore"), ph));
        lore.add("");
        if (maxUses > 0) lore.addAll(Text.fill(cfg().list("item.lore-uses"), ph));
        lore.addAll(Text.fill(cfg().list("item.lore-bottom"), ph));
        Material m = Material.matchMaterial(pet.str("material", "EGG"));
        ItemStack item = Heads.head(pet.str("texture", ""), m == null ? Material.EGG : m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.color(Text.fill(cfg().str("item.name", "%name%"), "name", pet.str("name", id))));
        meta.lore(Text.color(lore));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(idKey, PersistentDataType.STRING, id);
        pdc.set(usesKey, PersistentDataType.INTEGER, uses);
        // one pet per slot: every pet keeps its own uses
        meta.setMaxStackSize(1);
        item.setItemMeta(meta);
        return item;
    }

    /** Every pet (Item Library). */
    public List<ItemStack> libraryItems() {
        List<ItemStack> out = new ArrayList<>();
        for (String id : ids()) {
            ItemStack it = item(id);
            if (it != null) out.add(it);
        }
        return out;
    }

    /** Seconds until the player can use this pet again (0 = ready). */
    public long cooldownLeft(Player p, String id) {
        return left(cooldowns.get(p.getUniqueId() + ":" + id));
    }

    /** Seconds the shared lock still holds (0 = free). */
    public long lockLeft(Player p) {
        return left(lockUntil.get(p.getUniqueId()));
    }

    public String lockPet(Player p) {
        return lockPet.get(p.getUniqueId());
    }

    private static long left(Long until) {
        long now = System.currentTimeMillis();
        return until == null || until <= now ? 0 : (until - now + 999) / 1000;
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        ItemStack item = event.getItem();
        if (!isPet(item)) return;
        // spawn eggs / heads never do their vanilla thing, in the off hand too (spawned mobs, spawner type change)
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;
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
        unfreeze(event.getPlayer());
        long now = System.currentTimeMillis();
        cooldowns.values().removeIf(until -> until <= now);
        lockUntil.values().removeIf(until -> until <= now);
        lockPet.keySet().removeIf(u -> !lockUntil.containsKey(u));
        ccImmune.values().removeIf(until -> until <= now);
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
        long lock = lockLeft(p);
        if (lock > 0) {
            plugin.send(p, "locked", "name", name(lockPet(p)), "seconds", lock);
            error(p);
            return;
        }
        if (ability.onEnemies() && GenMenuApi.inSpawn(p.getLocation())) {
            plugin.send(p, "spawn");
            error(p);
            return;
        }
        if (pet.bool("deny-in-enemy-cube", false) && inEnemyCube(p)) {
            UUID cubeClan = GenMenuApi.cubeOwner(p.getLocation());
            plugin.send(p, "enemy-cube", "clan", cubeClan == null ? "?" : GenMenuApi.clanName(cubeClan));
            error(p);
            return;
        }
        if (!run(p, pet, ability)) return;
        long now = System.currentTimeMillis();
        cooldowns.put(p.getUniqueId() + ":" + id, now + (long) (pet.num("cooldown", 60) * 1000));
        lockUntil.put(p.getUniqueId(), now + (long) (lockSeconds(pet) * 1000));
        lockPet.put(p.getUniqueId(), id);
        showCooldowns(p);
        GenMenuApi.addStat(p.getUniqueId(), "pet-used", 1);
        plugin.send(p, "used", "name", pet.str("name", id));
        spendUse(p, item, id, pet);
    }

    /**
     * Vanilla cooldown bar on every bùa item (owner 26/11/2026, no /pets menu): its own cooldown, or the lock after
     * another bùa was used, whichever is longer. Each bùa has its own material, so the bar is per bùa.
     */
    public void showCooldowns(Player p) {
        long lock = lockLeft(p);
        for (String id : ids()) {
            Cfg pet = pet(id);
            Material m = pet == null ? null : Material.matchMaterial(pet.str("material", "EGG"));
            if (m == null) continue;
            long left = Math.max(cooldownLeft(p, id), lock);
            if (left > 0 || p.getCooldown(m) > 0) p.setCooldown(m, (int) Math.min(Integer.MAX_VALUE, left * 20));
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        unfreeze(event.getPlayer());
    }

    /** Coming back during a cooldown: the bars again (cooldowns are kept while the server runs). */
    @EventHandler
    public void onJoinShow(org.bukkit.event.player.PlayerJoinEvent event) {
        Player p = event.getPlayer();
        // never keep a freeze from before (crash / old jar)
        unfreeze(p);
        org.bukkit.Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) showCooldowns(p);
        }, 20L);
    }

    /** -1 use; 0 left = the pet is gone. The item in hand is replaced. */
    private void spendUse(Player p, ItemStack item, String id, Cfg pet) {
        int maxUses = maxUses(pet);
        if (maxUses <= 0) return;
        int uses = uses(item, maxUses) - 1;
        ItemStack hand = p.getInventory().getItemInMainHand();
        boolean inHand = id.equals(id(hand));
        if (uses <= 0) {
            if (inHand) p.getInventory().setItemInMainHand(null);
            plugin.send(p, "worn-out", "name", pet.str("name", id));
            p.playSound(p.getLocation(), Sound.ENTITY_ITEM_BREAK, 1f, 1f);
            return;
        }
        ItemStack fresh = item(id, uses);
        if (fresh != null && inHand) p.getInventory().setItemInMainHand(fresh);
    }

    // ------------------------------------------------------------------ targets

    /** In the cube of a team that is neither the player's nor an ally. */
    private static boolean inEnemyCube(Player p) {
        UUID owner = GenMenuApi.cubeOwner(p.getLocation());
        if (owner == null) return false;
        UUID mine = GenMenuApi.clanOf(p.getUniqueId());
        return !owner.equals(mine) && !GenMenuApi.friendly(owner, mine);
    }

    /** Players around that are not of the team and can be fought now (GenCore PvP rules). */
    private List<Player> enemies(Player p, double radius) {
        List<Player> out = new ArrayList<>();
        UUID clan = GenMenuApi.clanOf(p.getUniqueId());
        double r2 = radius * radius;
        boolean los = cfg().bool("rules.line-of-sight", true);
        for (Player o : p.getWorld().getPlayers()) {
            if (o.equals(p) || o.isDead() || o.getGameMode() == GameMode.CREATIVE
                    || o.getGameMode() == GameMode.SPECTATOR) continue;
            if (o.getLocation().distanceSquared(p.getLocation()) > r2) continue;
            if (!p.canSee(o)) continue;
            // no hits through walls / floors into a base (rules.line-of-sight)
            if (los && !p.hasLineOfSight(o)) continue;
            if (GenMenuApi.friendly(clan, GenMenuApi.clanOf(o.getUniqueId()))) continue;
            if (!GenMenuApi.pvpAllowed(p, o)) continue;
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

    /** Hard crowd control: drops the immune targets; the others become immune until it ends + the immunity. */
    private List<Player> ccTargets(List<Player> list, double seconds) {
        long now = System.currentTimeMillis();
        List<Player> out = new ArrayList<>();
        for (Player o : list) {
            Long until = ccImmune.get(o.getUniqueId());
            if (until != null && until > now) continue;
            out.add(o);
        }
        long immuneUntil = now + (long) ((seconds + cfg().num("rules.cc-immunity-seconds", 8)) * 1000);
        for (Player o : out) ccImmune.put(o.getUniqueId(), immuneUntil);
        return out;
    }

    private static PotionEffectType effect(String key) {
        NamespacedKey k = NamespacedKey.fromString(key.toLowerCase(Locale.ROOT));
        return k == null ? null : Registry.EFFECT.get(k);
    }

    /** "name level seconds" lines. */
    private static void effects(Cfg pet, List<Player> to) {
        for (String line : pet.list("effects")) {
            String[] s = line.trim().split("\\s+");
            PotionEffectType type = effect(s[0]);
            if (type == null) continue;
            try {
                int amp = s.length > 1 ? Math.max(0, Integer.parseInt(s[1]) - 1) : 0;
                int ticks = (int) ((s.length > 2 ? Double.parseDouble(s[2]) : 5) * 20);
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

    private boolean allImmune(Player p) {
        plugin.send(p, "cc-immune");
        error(p);
        return false;
    }

    // ------------------------------------------------------------------ abilities

    /** Runs the ability; false = nothing happened (no cooldown, no lock, no use spent). */
    private boolean run(Player p, Cfg pet, Ability ability) {
        double radius = pet.num("radius", 6);
        double seconds = pet.num("seconds", 5);
        Location at = p.getLocation();
        List<Player> list = ability.onEnemies() ? enemies(p, radius) : List.of();
        if (ability.onEnemies() && list.isEmpty()) return noTarget(p, radius);
        if (ability.hardCc() && ability != Ability.JAIL) {
            list = ccTargets(list, seconds);
            if (list.isEmpty()) return allImmune(p);
        }
        // players the ability lands on go into combat with the user (GenCombat / GenCore)
        List<Player> hit = new ArrayList<>(list);
        switch (ability) {
            case DROP_BOOST -> {
                UUID clan = GenMenuApi.clanOf(p.getUniqueId());
                if (clan == null || !clan.equals(GenMenuApi.cubeOwner(at))) {
                    plugin.send(p, clan == null ? "need-clan" : "own-cube");
                    error(p);
                    return false;
                }
                boosts.put(GenMenuApi.cubeOf(at), new double[]{pet.num("multiplier", 5),
                        System.currentTimeMillis() + (long) (seconds * 1000)});
                p.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, at.clone().add(0, 1, 0), 40, 1.5, 1, 1.5, 0);
                p.getWorld().playSound(at, Sound.ENTITY_PLAYER_LEVELUP, 1f, 2f);
            }
            case KNOCKBACK -> {
                double power = pet.num("power", 1.6);
                for (Player o : list) {
                    Vector v = o.getLocation().toVector().subtract(at.toVector()).setY(0);
                    if (v.lengthSquared() < 0.01) v = new Vector(0, 0, 1);
                    o.setVelocity(v.normalize().multiply(power).setY(0.6));
                }
                p.getWorld().spawnParticle(Particle.EXPLOSION, at, 3, 1, 0.5, 1, 0);
                p.getWorld().playSound(at, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 0.8f);
            }
            case IGNITE -> {
                for (Player o : list) {
                    o.setFireTicks(Math.max(o.getFireTicks(), (int) (seconds * 20)));
                    o.getWorld().spawnParticle(Particle.FLAME, o.getLocation().add(0, 1, 0), 20, 0.3, 0.6, 0.3, 0.02);
                }
                p.getWorld().playSound(at, Sound.ENTITY_BLAZE_SHOOT, 1f, 1f);
            }
            case LAUNCH -> {
                p.setVelocity(p.getVelocity().setY(pet.num("power", 1.8)));
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, (int) (seconds * 20), 0));
                p.getWorld().spawnParticle(Particle.CLOUD, at, 30, 0.5, 0.2, 0.5, 0.05);
                p.getWorld().playSound(at, Sound.ENTITY_BREEZE_JUMP, 1f, 1f);
            }
            case FREEZE -> {
                int ticks = (int) (seconds * 20);
                for (Player o : list) {
                    // speed + jump attributes x0 (old: Jump Boost 250 = jump x25 since 1.20.5, players flew up)
                    freeze(o, ticks);
                    o.setFreezeTicks(Math.max(o.getFreezeTicks(), o.getMaxFreezeTicks() + ticks));
                    o.getWorld().spawnParticle(Particle.SNOWFLAKE, o.getLocation().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0.01);
                }
                p.getWorld().playSound(at, Sound.BLOCK_GLASS_BREAK, 1f, 0.6f);
            }
            case TEAM_EFFECT -> {
                List<Player> mates = team(p, radius);
                effects(pet, mates);
                for (Player o : mates) {
                    o.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, o.getLocation().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.1);
                }
                p.getWorld().playSound(at, Sound.ITEM_ARMOR_EQUIP_NETHERITE, 1f, 0.8f);
            }
            case SELF_EFFECT -> {
                effects(pet, List.of(p));
                p.getWorld().spawnParticle(Particle.WITCH, at.clone().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0);
                p.getWorld().playSound(at, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1f);
            }
            case LIGHTNING -> {
                double damage = pet.num("damage", 4);
                for (Player o : list) {
                    // the bolt is only a show: damage and fire are given here (no block fires, no chain hits)
                    o.getWorld().strikeLightningEffect(o.getLocation());
                    if (damage > 0) o.damage(damage, p);
                    o.setFireTicks(Math.max(o.getFireTicks(), (int) (seconds * 20)));
                }
            }
            case ENEMY_EFFECT -> {
                effects(pet, list);
                for (Player o : list) {
                    o.getWorld().spawnParticle(Particle.ITEM_SLIME, o.getLocation().add(0, 1, 0), 20, 0.3, 0.6, 0.3, 0);
                }
                p.getWorld().playSound(at, Sound.ENTITY_BEE_STING, 1f, 0.8f);
            }
            case JAIL -> {
                // the nearest enemy that is not immune
                Player target = null;
                long now = System.currentTimeMillis();
                for (Player o : list) {
                    Long until = ccImmune.get(o.getUniqueId());
                    if (until != null && until > now) continue;
                    if (target == null || o.getLocation().distanceSquared(at) < target.getLocation().distanceSquared(at)) {
                        target = o;
                    }
                }
                if (target == null) return allImmune(p);
                // owner 11/12/2026: the user AND the target go into one cage (a short 1v1), size x size inside
                Material m = Material.matchMaterial(pet.str("block", "IRON_BARS"));
                Material cage = m == null ? Material.IRON_BARS : m;
                int n = Math.max(2, pet.integer("size", 4));
                Location tl = target.getLocation();
                int x0 = (int) Math.round((at.getX() + tl.getX()) / 2.0 - n / 2.0);
                int z0 = (int) Math.round((at.getZ() + tl.getZ()) / 2.0 - n / 2.0);
                int y0 = tl.getBlockY();
                org.bukkit.World w = tl.getWorld();
                List<Block> blocks = new ArrayList<>();
                for (int dx = -1; dx <= n; dx++) {
                    for (int dz = -1; dz <= n; dz++) {
                        boolean wall = dx == -1 || dx == n || dz == -1 || dz == n;
                        for (int y = -1; y <= 3; y++) {
                            if (wall || y == -1 || y == 3) blocks.add(w.getBlockAt(x0 + dx, y0 + y, z0 + dz));
                        }
                    }
                }
                // a cage with a hole is no cage: where part of it cannot be built (spawn, roads, a cube that
                // cannot be raided now) the bùa is not used (no cooldown, no use spent)
                for (Block b : blocks) {
                    boolean needed = b.getType().isAir() || b.isReplaceable();
                    if (needed && !GenMenuApi.temporaryAllowed(p, b)) {
                        plugin.send(p, "jail-blocked");
                        error(p);
                        return false;
                    }
                }
                Location targetSpot = cageSpot(w, x0, y0, z0, n, tl, null);
                Location userSpot = cageSpot(w, x0, y0, z0, n, at, targetSpot);
                if (targetSpot == null || userSpot == null) {
                    plugin.send(p, "jail-no-room");
                    error(p);
                    return false;
                }
                ccTargets(List.of(target), seconds);
                hit.clear();
                hit.add(target);
                target.teleport(targetSpot);
                p.teleport(userSpot);
                // anyone else standing in the wall is moved just outside so the cage is closed; grass / flowers /
                // snow / water are replaced and put back; the bars cannot be broken; a spot still taken by someone
                // is filled as soon as they leave it
                java.util.Set<Player> inside = java.util.Set.of(p, target);
                pushOutOfCage(inside, x0 + n / 2.0, z0 + n / 2.0, n / 2.0 + 1, blocks);
                long ticks = Math.max(1L, Math.round(seconds * 20));
                List<Block> wanted = new ArrayList<>(blocks);
                blocks.removeIf(b -> occupied(b, inside));
                List<Block> placed = GenMenuApi.placeTemporary(p, blocks, cage, ticks, true, true);
                // placed without physics: bars / panes would stand alone (thin posts, gaps to slip through)
                for (Block b : placed) connect(b);
                List<Block> missing = new ArrayList<>(wanted);
                missing.removeAll(placed);
                missing.removeIf(b -> !b.getType().isAir() && !b.isReplaceable());
                if (!missing.isEmpty()) fillLater(p, inside, missing, cage, ticks);
                w.playSound(targetSpot, Sound.BLOCK_IRON_DOOR_CLOSE, 1f, 0.6f);
            }
            case WEB -> {
                List<Block> blocks = new ArrayList<>();
                for (Player o : list) {
                    // 2x2, 2 high: the 4 columns nearest the player's position (owner 11/12/2026, was 1x1)
                    Location l = o.getLocation();
                    Block feet = l.getBlock();
                    int sx = l.getX() - Math.floor(l.getX()) < 0.5 ? -1 : 1;
                    int sz = l.getZ() - Math.floor(l.getZ()) < 0.5 ? -1 : 1;
                    for (int[] d : new int[][]{{0, 0}, {sx, 0}, {0, sz}, {sx, sz}}) {
                        Block b = feet.getRelative(d[0], 0, d[1]);
                        blocks.add(b);
                        blocks.add(b.getRelative(0, 1, 0));
                    }
                }
                GenMenuApi.placeTemporary(p, blocks, Material.COBWEB, (int) Math.ceil(seconds));
                p.getWorld().playSound(at, Sound.ENTITY_SPIDER_AMBIENT, 1f, 0.8f);
            }
        }
        for (Player o : hit) GenMenuApi.combatHit(p, o);
        return true;
    }

    private static final org.bukkit.block.BlockFace[] SIDES = {org.bukkit.block.BlockFace.NORTH,
            org.bukkit.block.BlockFace.EAST, org.bukkit.block.BlockFace.SOUTH, org.bukkit.block.BlockFace.WEST};

    /** Joins an iron bar / pane to the bars, panes and solid blocks beside it, like a placed one. */
    private static void connect(Block b) {
        if (!(b.getBlockData() instanceof org.bukkit.block.data.MultipleFacing mf)) return;
        for (org.bukkit.block.BlockFace f : SIDES) {
            if (!mf.getAllowedFaces().contains(f)) continue;
            Block n = b.getRelative(f);
            boolean join = n.getBlockData() instanceof org.bukkit.block.data.MultipleFacing
                    || n.getType().isOccluding();
            mf.setFace(f, join);
        }
        b.setBlockData(mf, false);
    }

    /**
     * Where a player goes inside the cage: their own place pulled inside (0.3 from the bars), else the free inner
     * cell nearest to it; never the same cell as {@code other}. Null = no room (blocks fill the inside).
     */
    private static Location cageSpot(org.bukkit.World w, int x0, int y0, int z0, int n, Location from, Location other) {
        double x = Math.max(x0 + 0.3, Math.min(x0 + n - 0.3, from.getX()));
        double z = Math.max(z0 + 0.3, Math.min(z0 + n - 0.3, from.getZ()));
        Location want = new Location(w, x, y0, z, from.getYaw(), from.getPitch());
        if (standable(want.getBlock()) && (other == null || !sameCell(want, other))) return want;
        Location best = null;
        for (int dx = 0; dx < n; dx++) {
            for (int dz = 0; dz < n; dz++) {
                Block b = w.getBlockAt(x0 + dx, y0, z0 + dz);
                if (!standable(b)) continue;
                Location l = b.getLocation().add(0.5, 0, 0.5);
                l.setYaw(from.getYaw());
                l.setPitch(from.getPitch());
                if (other != null && sameCell(l, other)) continue;
                if (best == null || l.distanceSquared(want) < best.distanceSquared(want)) best = l;
            }
        }
        return best;
    }

    private static boolean standable(Block feet) {
        return feet.isPassable() && feet.getRelative(0, 1, 0).isPassable();
    }

    private static boolean sameCell(Location a, Location b) {
        return a.getBlockX() == b.getBlockX() && a.getBlockZ() == b.getBlockZ();
    }

    /**
     * Cage spots still taken by a player (no free place to move them to): checked every 5 ticks and filled once
     * free, until the cage ends.
     */
    private void fillLater(Player owner, java.util.Set<Player> inside, List<Block> missing, Material cage, long ticks) {
        long end = System.currentTimeMillis() + ticks * 50L;
        org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            long left = (end - System.currentTimeMillis()) / 50L;
            if (left <= 2 || missing.isEmpty() || !owner.isOnline()) {
                task.cancel();
                return;
            }
            List<Block> free = new ArrayList<>();
            for (Block b : missing) if (!occupied(b, inside)) free.add(b);
            if (free.isEmpty()) return;
            List<Block> placed = GenMenuApi.placeTemporary(owner, free, cage, left, true, true);
            missing.removeAll(free);
            for (Block b : placed) {
                connect(b);
                for (org.bukkit.block.BlockFace f : SIDES) {
                    Block nb = b.getRelative(f);
                    if (nb.getType() == cage) connect(nb);
                }
            }
        }, 5L, 5L);
    }

    /**
     * Players not in {@code inside} standing where the cage is built go just outside it, the same side they stood
     * on ({@code edge} = centre to the outer side of the bars); when there is no free place there they stay and
     * their spot is filled once they leave ({@link #fillLater}).
     */
    private static void pushOutOfCage(java.util.Set<Player> inside, double cx, double cz, double edge,
                                      List<Block> blocks) {
        if (blocks.isEmpty()) return;
        Block any = blocks.get(0);
        int y0 = any.getY() + 1;
        Location mid = new Location(any.getWorld(), cx, y0, cz);
        for (Player o : any.getWorld().getNearbyPlayers(mid, edge + 5)) {
            if (inside.contains(o) || o.isDead() || o.getGameMode() == GameMode.SPECTATOR) continue;
            BoundingBox ob = o.getBoundingBox();
            boolean inWall = false;
            for (Block b : blocks) {
                if ((b.getType().isAir() || b.isReplaceable()) && BoundingBox.of(b).overlaps(ob)) {
                    inWall = true;
                    break;
                }
            }
            if (!inWall) continue;
            Location at = o.getLocation();
            double dx = at.getX() - cx;
            double dz = at.getZ() - cz;
            double far = Math.max(Math.abs(dx), Math.abs(dz));
            if (far < 0.05) {
                dx = 1;
                dz = 0;
                far = 1;
            }
            // square distance past the bars = outside the wall ring on both axes
            double k = (edge + 0.5) / far;
            double y = at.getY() >= y0 + 3 ? y0 + 4 : at.getY();
            Location dest = new Location(any.getWorld(), cx + dx * k, y, cz + dz * k, at.getYaw(), at.getPitch());
            for (int up = 0; up <= 3; up++) {
                Location tryAt = dest.clone().add(0, up, 0);
                if (standable(tryAt.getBlock()) && clearPath(at, tryAt)) {
                    o.teleport(tryAt);
                    break;
                }
            }
        }
    }

    /** No block between the two places (chest height): never push anyone through a wall. */
    private static boolean clearPath(Location from, Location to) {
        Location a = from.clone().add(0, 1, 0);
        Vector d = to.clone().add(0, 1, 0).toVector().subtract(a.toVector());
        double len = d.length();
        if (len < 0.01) return true;
        return a.getWorld().rayTraceBlocks(a, d.normalize(), len, org.bukkit.FluidCollisionMode.NEVER, true) == null;
    }

    /** A player not in {@code inside} stands in this block. */
    private static boolean occupied(Block b, java.util.Set<Player> inside) {
        BoundingBox box = BoundingBox.of(b);
        for (Player o : b.getWorld().getNearbyPlayers(b.getLocation().add(0.5, 0.5, 0.5), 3)) {
            if (!inside.contains(o) && o.getBoundingBox().overlaps(box)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ freeze

    /** Seconds the player stays frozen by a Bùa Băng (0 = free). */
    public long frozenLeft(Player p) {
        return left(frozenUntil.get(p.getUniqueId()));
    }

    /** No walking, no jumping for {@code ticks}: speed and jump strength x0, gliding stops. Milk cannot clear it. */
    private void freeze(Player o, int ticks) {
        UUID id = o.getUniqueId();
        frozenUntil.merge(id, System.currentTimeMillis() + ticks * 50L, Math::max);
        modifier(o, Attribute.MOVEMENT_SPEED, true);
        modifier(o, Attribute.JUMP_STRENGTH, true);
        if (o.isGliding()) o.setGliding(false);
        org.bukkit.Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Long until = frozenUntil.get(id);
            if (until != null && until > System.currentTimeMillis()) return;
            Player now = org.bukkit.Bukkit.getPlayer(id);
            if (now != null) unfreeze(now);
            else frozenUntil.remove(id);
        }, ticks + 1L);
    }

    void unfreeze(Player o) {
        frozenUntil.remove(o.getUniqueId());
        modifier(o, Attribute.MOVEMENT_SPEED, false);
        modifier(o, Attribute.JUMP_STRENGTH, false);
    }

    /** Plugin disable: nobody stays frozen. */
    public void unfreezeAll() {
        for (Player o : org.bukkit.Bukkit.getOnlinePlayers()) unfreeze(o);
    }

    private void modifier(Player o, Attribute attribute, boolean on) {
        AttributeInstance ai = o.getAttribute(attribute);
        if (ai == null) return;
        if (ai.getModifier(freezeKey) != null) ai.removeModifier(freezeKey);
        if (on) {
            ai.addTransientModifier(new AttributeModifier(freezeKey, -1,
                    AttributeModifier.Operation.MULTIPLY_SCALAR_1, EquipmentSlotGroup.ANY));
        }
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
