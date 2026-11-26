package com.dex.genpets;

import com.dex.gencore.config.Cfg;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code pets} tab (/pets, Loadout group): the pets in the player's inventory with "Ready" or the cooldown left.
 * Only shows: pets are used from the inventory.
 */
public final class PetsTab implements MenuTab {

    private final GenPetsPlugin plugin;

    public PetsTab(GenPetsPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    @Override
    public String id() {
        return "pets";
    }

    @Override
    public ItemStack icon(Player viewer) {
        Material m = Material.matchMaterial(cfg().str("menu.icon.material", "EGG"));
        ItemStack it = new ItemStack(m == null ? Material.EGG : m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Text.color(cfg().str("menu.icon.name", "&#FFD166Bùa")));
        meta.lore(Text.color(cfg().list("menu.icon.lore")));
        it.setItemMeta(meta);
        return it;
    }

    @Override
    public String title(Player viewer) {
        return cfg().str("menu.title", "Bùa của bạn");
    }

    private List<ItemStack> owned(Player viewer) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack it : viewer.getInventory().getContents()) {
            String id = plugin.pets().id(it);
            if (id == null) continue;
            ItemStack shown = it.clone();
            ItemMeta meta = shown.getItemMeta();
            List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
            long left = plugin.pets().cooldownLeft(viewer, id);
            long lock = plugin.pets().lockLeft(viewer);
            lore.add(Component.empty());
            if (left > 0) {
                lore.add(Text.color(Text.fill(cfg().str("menu.cooling", "&cĐang hồi: &f%time%"), "time",
                        PetService.time(left))));
            } else if (lock > 0) {
                lore.add(Text.color(Text.fill(cfg().str("menu.locked", "&6Pet khác đang hoạt động: &f%time%"), "time",
                        PetService.time(lock), "name", plugin.pets().name(plugin.pets().lockPet(viewer)))));
            } else {
                lore.add(Text.color(cfg().str("menu.ready", "&aSẵn sàng")));
            }
            meta.lore(lore);
            shown.setItemMeta(meta);
            out.add(shown);
        }
        return out;
    }

    @Override
    public int pages(Player viewer) {
        int per = Math.max(1, com.dex.gencore.gui.Layout.tab(cfg(), "menu").count('O'));
        return Math.max(1, (owned(viewer).size() + per - 1) / per);
    }

    @Override
    public void render(Player viewer, int page, Pane pane) {
        List<ItemStack> all = owned(viewer);
        if (all.isEmpty()) {
            Material m = Material.matchMaterial(cfg().str("menu.empty.material", "BARRIER"));
            ItemStack it = new ItemStack(m == null ? Material.BARRIER : m);
            ItemMeta meta = it.getItemMeta();
            meta.displayName(Text.color(cfg().str("menu.empty.name", "&cChưa có bùa")));
            meta.lore(Text.color(cfg().list("menu.empty.lore")));
            it.setItemMeta(meta);
            pane.content(com.dex.gencore.gui.Layout.tab(cfg(), "menu").middle('O'), it, null);
            return;
        }
        int[] cells = com.dex.gencore.gui.Layout.tab(cfg(), "menu").all('O');
        for (int i = 0; i < cells.length; i++) {
            int index = page * cells.length + i;
            if (index >= all.size()) break;
            pane.content(cells[i], all.get(index), null);
        }
    }
}
