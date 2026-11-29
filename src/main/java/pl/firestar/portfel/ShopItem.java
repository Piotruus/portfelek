package pl.firestar.portfel;

import org.bukkit.configuration.ConfigurationSection;

public final class ShopItem {
    public final String id;
    public final String category;
    public final int slot;
    public final long price;
    public final ConfigurationSection section;

    public ShopItem(String id, String category, int slot, long price, ConfigurationSection section) {
        this.id = id;
        this.category = category;
        this.slot = slot;
        this.price = price;
        this.section = section;
    }

    public String permission() {
        String p = section.getString("permission");
        return (p == null || p.isBlank()) ? null : p;
    }
}
