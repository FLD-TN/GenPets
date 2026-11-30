package com.dex.genpets;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Heads;
import com.dex.gencore.util.Text;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pet Boxes ({@code pets.yml boxes}): right click = {@code rolls} random pets by weight (Pika Random Pet Box, Pet
 * Class: 5 boxes). The pets go to the inventory, a full inventory drops them at the feet.
 */
public final class PetBoxes implements Listener {

    private final GenPetsPlugin plugin;
    private final NamespacedKey boxKey;

    public PetBoxes(GenPetsPlugin plugin) {
        this.plugin = plugin;
        this.boxKey = new NamespacedKey(plugin, "box");
    }

    private Cfg box(String id) {
        return id == null ? null : plugin.cfg().section("boxes." + id);
    }

    public List<String> ids() {
        return plugin.cfg().keys("boxes");
    }

    public ItemStack item(String id, int amount) {
        Cfg b = box(id);
        if (b == null) return null;
        Material m = Material.matchMaterial(b.str("material", "PINK_SHULKER_BOX"));
        ItemStack item = Heads.head(b.str("texture", ""), m == null ? Material.PINK_SHULKER_BOX : m);
        item.setAmount(Math.max(1, Math.min(64, amount)));
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.color(b.str("name", id)));
        meta.lore(Text.color(b.list("lore")));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        meta.getPersistentDataContainer().set(boxKey, PersistentDataType.STRING, id);
        // owner 30/11/2026: boxes stack (a shulker box alone does not), so x5 can sit in one crate reward
        meta.setMaxStackSize(64);
        item.setItemMeta(meta);
        item.setAmount(Math.max(1, Math.min(64, amount)));
        return item;
    }

    private String id(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(boxKey, PersistentDataType.STRING);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (id(event.getItemInHand()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        String id = id(event.getItem());
        if (id == null) return;
        event.setCancelled(true);
        Action a = event.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK) return;
        Cfg b = box(id);
        if (b == null) return;
        Player p = event.getPlayer();
        ItemStack hand = p.getInventory().getItemInMainHand();
        hand.setAmount(hand.getAmount() - 1);
        int rolls = Math.max(1, b.integer("rolls", 1));
        for (int i = 0; i < rolls; i++) {
            String pet = roll(b);
            if (pet == null) continue;
            ItemStack it = plugin.pets().item(pet);
            if (it == null) continue;
            for (ItemStack left : p.getInventory().addItem(it).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
            plugin.send(p, "box-opened", "box", b.str("name", id), "name", plugin.pets().name(pet));
        }
        p.playSound(p.getLocation(), Sound.BLOCK_SHULKER_BOX_OPEN, 1f, 1.2f);
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.6f);
    }

    /** A pet id by weight ({@code pets: {id: weight}}); every pet with weight 1 when the list is empty. */
    private String roll(Cfg b) {
        List<String> keys = b.keys("pets");
        if (keys.isEmpty()) {
            List<String> all = plugin.pets().ids();
            return all.isEmpty() ? null : all.get(ThreadLocalRandom.current().nextInt(all.size()));
        }
        double total = 0;
        for (String k : keys) total += Math.max(0, b.num("pets." + k, 0));
        if (total <= 0) return null;
        double r = ThreadLocalRandom.current().nextDouble(total);
        for (String k : keys) {
            r -= Math.max(0, b.num("pets." + k, 0));
            if (r < 0) return k;
        }
        return keys.get(keys.size() - 1);
    }
}
