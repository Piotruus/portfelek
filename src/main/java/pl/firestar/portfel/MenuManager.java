package pl.firestar.portfel;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

public final class MenuManager implements Listener {
    private final FirestarPortfel plugin;
    private final Map<UUID, Long> lastClick = new HashMap<>();

    public MenuManager(FirestarPortfel plugin) {
        this.plugin = plugin;
    }

    public static final class PortfelHolder implements InventoryHolder {
        public final boolean confirm;
        public Category category;
        public Inventory inv;
        public final Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        public BukkitTask anim;

        public PortfelHolder(boolean confirm) {
            this.confirm = confirm;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    private void later(Runnable r) {
        Bukkit.getScheduler().runTask(plugin, r);
    }

    // ---------------------------------------------------------------
    //  Otwieranie
    // ---------------------------------------------------------------

    public void open(Player p) {
        Category c = plugin.shop().defaultCategory();
        if (c == null) {
            plugin.send(p, "unknown-category");
            return;
        }
        openCategory(p, c, true);
    }

    public void openCategory(Player p, Category cat, boolean animate) {
        PortfelHolder h = new PortfelHolder(false);
        h.category = cat;
        String title = cfg().getString("gui.title", "&8Portfel » %category%")
                .replace("%category%", cat.section.getString("title", cat.id));
        h.inv = Bukkit.createInventory(h, 54, Text.c(title));

        applyLayout(h.inv, "gui.layout");
        renderBottom(p, h);

        boolean anim = animate && cfg().getBoolean("gui.animation.enabled", true);
        if (!anim) {
            for (ShopItem it : cat.items) placeItem(p, h, it);
        }
        p.openInventory(h.inv);
        plugin.sound(p, "open");
        if (anim) startAnimation(p, h);
    }

    private void startAnimation(Player p, PortfelHolder h) {
        long delay = Math.max(1, cfg().getLong("gui.animation.delay-ticks", 2));
        h.anim = new BukkitRunnable() {
            int row = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.getOpenInventory().getTopInventory().getHolder() != h) {
                    cancel();
                    return;
                }
                for (ShopItem it : h.category.items) {
                    if (it.slot / 9 == row) placeItem(p, h, it);
                }
                if (++row > 4) cancel();
            }
        }.runTaskTimer(plugin, 1L, delay);
    }

    /** Rysuje ramke wg wzoru: kazdy znak = wpis z gui.legend (znak bez wpisu = puste miejsce). */
    private void applyLayout(Inventory inv, String path) {
        List<String> layout = cfg().getStringList(path + ".layout");
        ConfigurationSection legend = cfg().getConfigurationSection("gui.legend");
        if (legend == null) return;
        Map<Character, ItemStack> cache = new HashMap<>();
        for (int row = 0; row < inv.getSize() / 9 && row < layout.size(); row++) {
            String line = layout.get(row);
            for (int col = 0; col < 9 && col < line.length(); col++) {
                char ch = line.charAt(col);
                ItemStack it = cache.get(ch);
                if (it == null && !cache.containsKey(ch)) {
                    ConfigurationSection def = legend.getConfigurationSection(String.valueOf(ch));
                    it = def == null ? null : ItemBuilder.build(def, Map.of(), null, null);
                    cache.put(ch, it);
                }
                if (it != null) inv.setItem(row * 9 + col, it.clone());
            }
        }
    }

    private Map<String, String> base(UUID id) {
        Map<String, String> ph = new HashMap<>();
        ph.put("%balance%", Money.fmt(plugin.wallet().get(id)));
        ph.put("%spent%", Money.fmt(plugin.wallet().getSpent(id)));
        ph.put("%discount%", String.valueOf(plugin.wallet().discount()));
        ph.put("%currency%", plugin.currency());
        return ph;
    }

    private Map<String, String> priceMap(Player p, ShopItem it) {
        Map<String, String> ph = base(p.getUniqueId());
        long bal = plugin.wallet().get(p.getUniqueId());
        long price = plugin.price(it);
        ph.put("%price%", Money.fmt(price));
        ph.put("%old_price%", Money.fmt(it.price));
        ph.put("%after%", Money.fmt(bal - price));
        ph.put("%missing%", Money.fmt(Math.max(0, price - bal)));
        ph.put("%item%", Text.strip(it.section.getString("name", it.id)));
        return ph;
    }

    // ---------------------------------------------------------------
    //  Dolny pasek: saldo, info, nagroda, kategorie, zamknij
    // ---------------------------------------------------------------

    private void renderBottom(Player p, PortfelHolder h) {
        Map<String, String> ph = base(p.getUniqueId());
        ConfigurationSection b = cfg().getConfigurationSection("gui.bottom");

        if (b != null) {
            for (String key : new String[]{"balance", "info"}) {
                ConfigurationSection s = b.getConfigurationSection(key);
                if (s != null) h.inv.setItem(s.getInt("slot", 45), ItemBuilder.build(s, ph, null, null));
            }

            ConfigurationSection d = b.getConfigurationSection("daily");
            if (d != null) {
                int slot = d.getInt("slot", 47);
                long rem = plugin.daily().remaining(p.getUniqueId());
                boolean ready = rem <= 0;
                Map<String, String> dph = new HashMap<>(ph);
                dph.put("%time%", Text.duration(rem));
                dph.put("%min%", Money.fmt(plugin.daily().min()));
                dph.put("%max%", Money.fmt(plugin.daily().max()));
                h.inv.setItem(slot, ItemBuilder.build(d, dph, d.getStringList(ready ? "lore-ready" : "lore-cooldown"), ready));
                h.actions.put(slot, (pl, click) -> {
                    plugin.daily().claim(pl);
                    renderBottom(pl, h);
                });
            }

            ConfigurationSection close = b.getConfigurationSection("close");
            if (close != null) {
                int slot = close.getInt("slot", 53);
                h.inv.setItem(slot, ItemBuilder.build(close, ph, null, null));
                h.actions.put(slot, (pl, click) -> {
                    plugin.sound(pl, "click");
                    later(pl::closeInventory);
                });
            }
        }

        for (Category c : plugin.shop().all()) {
            boolean sel = c.id.equals(h.category.id);
            List<String> lore = new ArrayList<>(c.section.getStringList("lore"));
            lore.addAll(cfg().getStringList(sel ? "gui.lore-selected" : "gui.lore-select"));
            h.inv.setItem(c.slot, ItemBuilder.build(c.section, ph, lore, sel));
            h.actions.put(c.slot, (pl, click) -> {
                if (sel) return;
                plugin.sound(pl, "category");
                later(() -> openCategory(pl, c, true));
            });
        }
    }

    // ---------------------------------------------------------------
    //  Produkty
    // ---------------------------------------------------------------

    private void placeItem(Player p, PortfelHolder h, ShopItem it) {
        long bal = plugin.wallet().get(p.getUniqueId());
        long price = plugin.price(it);
        Map<String, String> ph = priceMap(p, it);

        List<String> lore = new ArrayList<>(it.section.getStringList("lore"));
        if (plugin.wallet().discount() > 0) lore.addAll(cfg().getStringList("gui.lore-discount"));
        boolean perm = it.permission() == null || p.hasPermission(it.permission());
        String key = !perm ? "gui.lore-no-permission" : (bal >= price ? "gui.lore-can-buy" : "gui.lore-cannot-buy");
        lore.addAll(cfg().getStringList(key));

        h.inv.setItem(it.slot, ItemBuilder.build(it.section, ph, lore, null));
        h.actions.put(it.slot, (pl, click) -> onShopClick(pl, h, it));
    }

    private void refreshAll(Player p, PortfelHolder h) {
        renderBottom(p, h);
        for (ShopItem it : h.category.items) placeItem(p, h, it);
    }

    private int freeSlots(Player p) {
        int n = 0;
        for (ItemStack s : p.getInventory().getStorageContents()) {
            if (s == null || s.getType().isAir()) n++;
        }
        return n;
    }

    private boolean notEnoughSpace(Player p, ShopItem it) {
        int need = it.section.getInt("required-slots", 0);
        if (need > 0 && freeSlots(p) < need) {
            plugin.send(p, "no-space", "%slots%", String.valueOf(need));
            plugin.sound(p, "error");
            return true;
        }
        return false;
    }

    private void onShopClick(Player p, PortfelHolder h, ShopItem it) {
        if (it.permission() != null && !p.hasPermission(it.permission())) {
            plugin.send(p, "no-permission");
            plugin.sound(p, "error");
            return;
        }
        long price = plugin.price(it);
        long bal = plugin.wallet().get(p.getUniqueId());
        if (bal < price) {
            plugin.send(p, "not-enough", "%price%", Money.fmt(price), "%missing%", Money.fmt(price - bal),
                    "%balance%", Money.fmt(bal));
            plugin.sound(p, "error");
            return;
        }
        if (notEnoughSpace(p, it)) return;
        plugin.sound(p, "click");
        if (cfg().getBoolean("settings.confirm-purchase", true)) {
            later(() -> openConfirm(p, h.category, it));
        } else {
            purchase(p, it);
            refreshAll(p, h);
        }
    }

    private void openConfirm(Player p, Category back, ShopItem it) {
        PortfelHolder h = new PortfelHolder(true);
        h.category = back;
        h.inv = Bukkit.createInventory(h, 45, Text.c(cfg().getString("gui.confirm-title", "&8Potwierdzenie")));
        applyLayout(h.inv, "gui.confirm");

        Map<String, String> ph = priceMap(p, it);

        ConfigurationSection prod = cfg().getConfigurationSection("gui.confirm.product");
        ConfigurationSection acc = cfg().getConfigurationSection("gui.confirm.accept");
        ConfigurationSection can = cfg().getConfigurationSection("gui.confirm.cancel");

        if (prod != null) {
            List<String> lore = new ArrayList<>(prod.getStringList("lore"));
            if (plugin.wallet().discount() > 0) lore.addAll(cfg().getStringList("gui.lore-discount"));
            h.inv.setItem(prod.getInt("slot", 22), ItemBuilder.build(prod, ph, lore, null));
        }
        if (acc != null) {
            int slot = acc.getInt("slot", 20);
            h.inv.setItem(slot, ItemBuilder.build(acc, ph, null, null));
            h.actions.put(slot, (pl, click) -> {
                purchase(pl, it);
                later(() -> openCategory(pl, back, false));
            });
        }
        if (can != null) {
            int slot = can.getInt("slot", 24);
            h.inv.setItem(slot, ItemBuilder.build(can, ph, null, null));
            h.actions.put(slot, (pl, click) -> {
                plugin.sound(pl, "click");
                later(() -> openCategory(pl, back, false));
            });
        }
        p.openInventory(h.inv);
    }

    // ---------------------------------------------------------------
    //  Zakup
    // ---------------------------------------------------------------

    public boolean purchase(Player p, ShopItem it) {
        UUID id = p.getUniqueId();
        long price = plugin.price(it);
        if (notEnoughSpace(p, it)) return false;
        if (!plugin.wallet().take(id, price)) {
            long bal = plugin.wallet().get(id);
            plugin.send(p, "not-enough", "%price%", Money.fmt(price), "%missing%", Money.fmt(price - bal),
                    "%balance%", Money.fmt(bal));
            plugin.sound(p, "error");
            return false;
        }
        plugin.wallet().addSpent(id, price);
        runCommands(p, it);

        String name = Text.strip(it.section.getString("name", it.id));
        plugin.send(p, "bought", "%item%", name, "%price%", Money.fmt(price));
        plugin.sound(p, "buy");
        showBossBar(p, name, price);
        if (it.section.getBoolean("broadcast", false)) {
            plugin.broadcast("bought-broadcast", "%player%", p.getName(), "%item%", name);
        }
        plugin.getLogger().info("[Zakup] " + p.getName() + " kupil " + it.category + "/" + it.id
                + " za " + Money.fmt(price) + " " + plugin.currency());
        return true;
    }

    private void showBossBar(Player p, String name, long price) {
        ConfigurationSection c = cfg().getConfigurationSection("settings.bossbar");
        if (c == null || !c.getBoolean("enabled", true)) return;
        BossBar.Color color;
        BossBar.Overlay overlay;
        try {
            color = BossBar.Color.valueOf(c.getString("color", "GREEN").toUpperCase());
        } catch (IllegalArgumentException ex) {
            color = BossBar.Color.GREEN;
        }
        try {
            overlay = BossBar.Overlay.valueOf(c.getString("overlay", "PROGRESS").toUpperCase());
        } catch (IllegalArgumentException ex) {
            overlay = BossBar.Overlay.PROGRESS;
        }
        final BossBar bar = BossBar.bossBar(
                Text.c(plugin.m("bossbar-bought", "%item%", name, "%price%", Money.fmt(price))),
                1f, color, overlay);
        p.showBossBar(bar);
        final int total = Math.max(1, c.getInt("seconds", 4)) * 20;
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    cancel();
                    return;
                }
                t += 2;
                if (t >= total) {
                    p.hideBossBar(bar);
                    cancel();
                    return;
                }
                bar.progress(Math.max(0f, 1f - (float) t / total));
            }
        }.runTaskTimer(plugin, 2L, 2L);
    }

    public void runCommands(Player p, ShopItem it) {
        for (String c : it.section.getStringList("commands")) {
            String cmd = c.replace("%player%", p.getName());
            if (cmd.startsWith("/")) cmd = cmd.substring(1);
            if (cmd.isBlank()) continue;
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        }
    }

    // ---------------------------------------------------------------
    //  Eventy
    // ---------------------------------------------------------------

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof PortfelHolder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;

        BiConsumer<Player, ClickType> action = h.actions.get(e.getSlot());
        if (action == null) return;

        long now = System.currentTimeMillis();
        long cd = cfg().getLong("settings.click-cooldown-ms", 250);
        Long last = lastClick.get(p.getUniqueId());
        if (last != null && now - last < cd) return;
        lastClick.put(p.getUniqueId(), now);

        action.accept(p, e.getClick());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof PortfelHolder) e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof PortfelHolder h && h.anim != null) h.anim.cancel();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.wallet().touch(p);
        if (cfg().getBoolean("settings.join-daily-reminder", true)) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (p.isOnline() && plugin.daily().isReady(p.getUniqueId())) plugin.send(p, "daily-ready-join");
            }, 60L);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastClick.remove(e.getPlayer().getUniqueId());
    }
}
