package com.oriacraft.landclaimshop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class LandClaimShop extends JavaPlugin implements Listener {

    /** نفس المفتاح اللي بلجن OREOCoin بيستخدمه: oreocoin:coin_type = "oreo" */
    private final NamespacedKey coinTypeKey = NamespacedKey.fromString("oreocoin:coin_type");
    private NamespacedKey claimKey;

    /** مين اشترى أنهي كرت (مرة واحدة لكل لاعب لكل كرت) */
    private File purchasesFile;
    private YamlConfiguration purchases;

    private record Product(int amount, int price, int slot, TextColor color, String model) {}
    private final List<Product> products = new ArrayList<>();

    /** Holder عشان نعرف إن الـ GUI بتاعتنا */
    private static class ShopHolder implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }

    @Override
    public void onEnable() {
        claimKey = new NamespacedKey(this, "claim_amount");
        saveDefaultConfig();
        purchasesFile = new File(getDataFolder(), "purchases.yml");
        purchases = YamlConfiguration.loadConfiguration(purchasesFile);
        loadProducts();
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("LandClaimShop enabled with " + products.size() + " products.");
    }

    private void loadProducts() {
        products.clear();
        reloadConfig();
        ConfigurationSection sec = getConfig().getConfigurationSection("products");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            ConfigurationSection p = sec.getConfigurationSection(key);
            if (p == null) continue;
            products.add(new Product(p.getInt("amount"), p.getInt("price"), p.getInt("slot"),
                    parseColor(p.getString("color", "gold")),
                    p.getString("item-model", "")));
        }
    }

    // ------------------------------------------------------------ purchases

    private boolean hasPurchased(UUID id, int amount) {
        return purchases.getIntegerList("players." + id).contains(amount);
    }

    private void markPurchased(UUID id, int amount) {
        List<Integer> list = new ArrayList<>(purchases.getIntegerList("players." + id));
        if (!list.contains(amount)) list.add(amount);
        purchases.set("players." + id, list);
        savePurchases();
    }

    /** amount == null يعني امسح كل مشتريات اللاعب */
    private void resetPurchases(UUID id, Integer amount) {
        if (amount == null) {
            purchases.set("players." + id, null);
        } else {
            List<Integer> list = new ArrayList<>(purchases.getIntegerList("players." + id));
            list.remove(amount);
            purchases.set("players." + id, list.isEmpty() ? null : list);
        }
        savePurchases();
    }

    private void savePurchases() {
        try {
            purchases.save(purchasesFile);
        } catch (IOException ex) {
            getLogger().severe("Could not save purchases.yml: " + ex.getMessage());
        }
    }

    private TextColor parseColor(String raw) {
        if (raw == null) return NamedTextColor.GOLD;
        if (raw.startsWith("#")) {
            TextColor hex = TextColor.fromHexString(raw);
            return hex != null ? hex : NamedTextColor.GOLD;
        }
        NamedTextColor named = NamedTextColor.NAMES.value(raw.toLowerCase());
        return named != null ? named : NamedTextColor.GOLD;
    }

    private TextColor colorFor(int amount) {
        for (Product pr : products) if (pr.amount() == amount) return pr.color();
        return NamedTextColor.GOLD;
    }

    private NamespacedKey modelFor(int amount) {
        for (Product pr : products) {
            if (pr.amount() == amount && pr.model() != null && !pr.model().isBlank()) {
                return NamespacedKey.fromString(pr.model());
            }
        }
        return null;
    }

    private boolean isClaimRod(ItemStack item) {
        return item != null && item.getType() == Material.BLAZE_ROD && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(claimKey, PersistentDataType.INTEGER);
    }

    // ---------------------------------------------------------------- items

    private ItemStack createRod(int amount) {
        ItemStack rod = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = rod.getItemMeta();
        meta.displayName(Component.text("Claim Blocks " + amount, colorFor(amount))
                .decoration(TextDecoration.BOLD, true)
                .decoration(TextDecoration.ITALIC, false));
        List<Component> loreLines = new ArrayList<>();
        loreLines.add(Component.text("+" + amount + " claim blocks", NamedTextColor.GREEN)
                .decoration(TextDecoration.ITALIC, false));
        if (getConfig().getBoolean("redeem-enabled", true)) {
            loreLines.add(Component.text("Right-click to redeem", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(loreLines);
        meta.setMaxStackSize(1);
        meta.addEnchant(Enchantment.UNBREAKING, 1, true);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS);
        meta.getPersistentDataContainer().set(claimKey, PersistentDataType.INTEGER, amount);
        NamespacedKey model = modelFor(amount);
        if (model != null) meta.setItemModel(model);
        rod.setItemMeta(meta);
        return rod;
    }

    private boolean isOreoCoin(ItemStack item) {
        if (item == null || item.getType() != Material.PAPER || !item.hasItemMeta()) return false;
        String type = item.getItemMeta().getPersistentDataContainer()
                .get(coinTypeKey, PersistentDataType.STRING);
        return "oreo".equals(type);
    }

    private int countCoins(Player p) {
        int total = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) {
            if (isOreoCoin(it)) total += it.getAmount();
        }
        return total;
    }

    private void takeCoins(Player p, int amount) {
        ItemStack[] contents = p.getInventory().getStorageContents();
        int left = amount;
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack it = contents[i];
            if (!isOreoCoin(it)) continue;
            int take = Math.min(left, it.getAmount());
            left -= take;
            if (take == it.getAmount()) contents[i] = null;
            else it.setAmount(it.getAmount() - take);
        }
        p.getInventory().setStorageContents(contents);
    }

    // ------------------------------------------------------------------ GUI

    private void openShop(Player player) {
        Inventory inv = Bukkit.createInventory(new ShopHolder(), 27,
                Component.text(getConfig().getString("gui-title", "Claim Blocks Shop")));
        for (Product pr : products) {
            ItemStack icon = createRod(pr.amount());
            ItemMeta meta = icon.getItemMeta();
            List<Component> lore = new ArrayList<>(meta.lore());
            lore.add(Component.empty());
            lore.add(Component.text("Price: " + pr.price() + " OREO Coin", NamedTextColor.YELLOW)
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Click to buy", NamedTextColor.AQUA)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            icon.setItemMeta(meta);
            inv.setItem(pr.slot(), icon);
        }
        player.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof ShopHolder)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        if (!(e.getWhoClicked() instanceof Player player)) return;

        for (Product pr : products) {
            if (pr.slot() != e.getSlot()) continue;
            if (hasPurchased(player.getUniqueId(), pr.amount())) {
                String msg = getConfig().getString("messages.already-bought",
                        "You already bought Claim Blocks %amount% before. You can't buy it again.")
                        .replace("%amount%", String.valueOf(pr.amount()));
                player.sendMessage(Component.text(msg, NamedTextColor.RED));
                return;
            }
            if (countCoins(player) < pr.price()) {
                player.sendMessage(Component.text("You need " + pr.price() + " OREO Coin.", NamedTextColor.RED));
                return;
            }
            takeCoins(player, pr.price());
            markPurchased(player.getUniqueId(), pr.amount());
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(createRod(pr.amount()));
            leftover.values().forEach(i -> player.getWorld().dropItemNaturally(player.getLocation(), i));
            player.sendMessage(Component.text("Bought Claim Blocks " + pr.amount()
                    + " for " + pr.price() + " OREO Coin.", NamedTextColor.GREEN));
            return;
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof ShopHolder) e.setCancelled(true);
    }

    // ------------------------------------------------------- anvil protection

    /** يمنع تغيير اسم العصايات (أو دمجها) في الأنفيل */
    @EventHandler
    public void onAnvil(PrepareAnvilEvent e) {
        if (isClaimRod(e.getInventory().getFirstItem()) || isClaimRod(e.getInventory().getSecondItem())) {
            e.setResult(null);
        }
    }

    // --------------------------------------------------------------- redeem

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        // الكرت بيشتغل بالكليك اليمين إلا لو redeem-enabled: false
        if (!getConfig().getBoolean("redeem-enabled", true)) return;
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = e.getItem();
        if (item == null || item.getType() != Material.BLAZE_ROD || !item.hasItemMeta()) return;
        Integer amount = item.getItemMeta().getPersistentDataContainer()
                .get(claimKey, PersistentDataType.INTEGER);
        if (amount == null) return;

        e.setCancelled(true);
        Player p = e.getPlayer();
        if (getConfig().getBoolean("consume-on-use", true)) item.setAmount(item.getAmount() - 1);

        String cmd = getConfig().getString("redeem-command", "acb %player% %amount%")
                .replace("%player%", p.getName())
                .replace("%amount%", String.valueOf(amount));
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        p.sendMessage(Component.text("Redeemed Claim Blocks " + amount + "!", NamedTextColor.GOLD));
    }

    // ------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase("landshopreload")) {
            loadProducts();
            sender.sendMessage(Component.text("Reloaded.", NamedTextColor.GREEN));
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("landshopreset")) {
            if (args.length < 1) {
                sender.sendMessage(Component.text("Usage: /landshopreset <player> [amount|all]", NamedTextColor.RED));
                return true;
            }
            OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (target == null) {
                sender.sendMessage(Component.text("Player not found (they must have joined before).", NamedTextColor.RED));
                return true;
            }
            Integer amt = null;
            if (args.length >= 2 && !args[1].equalsIgnoreCase("all")) {
                try {
                    amt = Integer.parseInt(args[1]);
                } catch (NumberFormatException ex) {
                    sender.sendMessage(Component.text("Usage: /landshopreset <player> [amount|all]", NamedTextColor.RED));
                    return true;
                }
            }
            resetPurchases(target.getUniqueId(), amt);
            sender.sendMessage(Component.text("Purchases reset for " + args[0] + ".", NamedTextColor.GREEN));
            return true;
        }
        if (sender instanceof Player p) openShop(p);
        else sender.sendMessage("Players only.");
        return true;
    }
}
