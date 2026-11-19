package com.dex.genpets;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * GenPets: Pika inventory pets. Right click a pet = its ability, then a cooldown; every pet has limited uses
 * (Pika Random Pet Box: "each pet includes limited uses, special abilities, and cooldowns"). While one pet's effect
 * lasts no other pet can be used.
 * Pets come from Pet Boxes (Pet Class, Gold Shop, crates). Everything in pets.yml.
 */
public final class GenPetsPlugin extends JavaPlugin {

    private volatile Cfg cfg;
    private PetService pets;
    private PetBoxes boxes;

    @Override
    public void onEnable() {
        cfg = Cfg.load(this, "pets.yml");
        pets = new PetService(this);
        boxes = new PetBoxes(this);
        getServer().getPluginManager().registerEvents(pets, this);
        getServer().getPluginManager().registerEvents(boxes, this);
        GenMenuApi.addDropBoost(pets::dropBoosts);
        GenMenuApi.libraryItems("pets", p -> pets.libraryItems());
        GenMenuApi.registerTab(cfg.str("menu.group", "loadout"), new PetsTab(this));
        AdminCommand admin = new AdminCommand(this);
        PluginCommand c = getCommand("genpets");
        if (c != null) {
            c.setExecutor(admin);
            c.setTabCompleter(admin);
        }
        PluginCommand mine = getCommand("pets");
        if (mine != null) {
            mine.setExecutor((sender, command, label, args) -> {
                if (sender instanceof Player p && !GenMenuApi.openTab(p, "pets")) GenMenuApi.openMenu(p);
                return true;
            });
        }
    }

    @Override
    public void onDisable() {
        try {
            GenMenuApi.unregisterTab("pets");
            GenMenuApi.libraryItems("pets", null);
        } catch (RuntimeException ignored) {
            // GenCore already gone
        }
    }

    public void reloadPets() {
        cfg = Cfg.load(this, "pets.yml");
    }

    public Cfg cfg() {
        return cfg;
    }

    public PetService pets() {
        return pets;
    }

    public PetBoxes boxes() {
        return boxes;
    }

    /** messages.&lt;key&gt; of pets.yml with placeholders. */
    public void send(Player p, String key, Object... ph) {
        String m = cfg.str("messages." + key, "");
        if (!m.isEmpty()) p.sendMessage(Text.color((java.util.Set.of("&8&l(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8&l)&8 ", "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8)&8 ", "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8)  ", "&8(&#E09A00G&#E6AA1Ce&#ECB938n&#F3C954P&#F9D870v&#FFE88CP&8) ", "&8(&#E09A00G&#E6AA1CE&#ECB938N&#F3C954P&#F9D870V&#FFE88CP&8) ").contains(cfg.str("messages.prefix", "")) ? "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8) " : cfg.str("messages.prefix", "")) + Text.fill(m, ph)));
    }

    public String message(String key, Object... ph) {
        return Text.fill(cfg.str("messages." + key, key), ph);
    }
}
