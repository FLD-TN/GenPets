package com.dex.genpets;

import com.dex.gencore.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /genpets give &lt;player&gt; &lt;pet&gt; [level] [amount], /genpets box &lt;player&gt; &lt;box&gt; [amount],
 * /genpets reload. give and box work from the console (crates, Gold Shop, kits).
 */
public final class AdminCommand implements TabExecutor {

    private final GenPetsPlugin plugin;

    public AdminCommand(GenPetsPlugin plugin) {
        this.plugin = plugin;
    }

    private static void say(CommandSender s, String m) {
        s.sendMessage(Text.color(m));
    }

    private static int num(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] a) {
        if (!s.hasPermission("genpets.admin")) {
            say(s, "&#FF6B6B✘ Bạn không có quyền");
            return true;
        }
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> {
                plugin.reloadPets();
                say(s, "&#7CFC9A✔ Đã tải lại pets.yml");
            }
            case "give", "box" -> {
                if (a.length < 3) {
                    say(s, "&#FF6B6B✘ /" + label + " give <người> <pet> [cấp] [số]  |  /" + label + " box <người> <hộp> [số]");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(a[1]);
                if (target == null) {
                    say(s, "&#FF6B6B✘ Người chơi không online: &f" + a[1]);
                    return true;
                }
                List<ItemStack> items = new ArrayList<>();
                if (sub.equals("give")) {
                    int level = a.length > 3 ? num(a[3], 1) : 1;
                    int n = Math.max(1, Math.min(36, a.length > 4 ? num(a[4], 1) : 1));
                    for (int i = 0; i < n; i++) {
                        ItemStack it = plugin.pets().item(a[2], level);
                        if (it != null) items.add(it);
                    }
                } else {
                    ItemStack it = plugin.boxes().item(a[2], a.length > 3 ? num(a[3], 1) : 1);
                    if (it != null) items.add(it);
                }
                if (items.isEmpty()) {
                    say(s, "&#FF6B6B✘ Không có id đó trong pets.yml: &f" + a[2]);
                    return true;
                }
                for (ItemStack it : items) {
                    for (ItemStack left : target.getInventory().addItem(it).values()) {
                        target.getWorld().dropItemNaturally(target.getLocation(), left);
                    }
                }
                say(s, "&#7CFC9A✔ Đã phát &f" + a[2] + " &#7CFC9Acho &f" + target.getName());
            }
            default -> {
                say(s, "&#FFD166/" + label + " give <người> <pet> [cấp] [số] &7- phát pet");
                say(s, "&#FFD166/" + label + " box <người> <hộp> [số] &7- phát Pet Box");
                say(s, "&#FFD166/" + label + " reload &7- tải lại pets.yml");
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String label, String[] a) {
        if (!s.hasPermission("genpets.admin")) return List.of();
        List<String> out = new ArrayList<>();
        if (a.length == 1) out.addAll(List.of("give", "box", "reload"));
        else if (a.length == 2) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        else if (a.length == 3) out.addAll(a[0].equalsIgnoreCase("box") ? plugin.boxes().ids() : plugin.pets().ids());
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
