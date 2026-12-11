package ru.terramine.core;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class TerraMineMenu implements Listener {
    private static final int MENU_SIZE = 54;
    private static final long MAX_BALANCE = 9_000_000_000_000_000L;
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("dd.MM HH:mm", Locale.ROOT);

    private final TerraMineCore plugin;
    private final File balancesFile;
    private final File progressFile;
    private final File storageFile;
    private final YamlConfiguration balances;
    private final YamlConfiguration progress;
    private final YamlConfiguration storage;

    private static final String[] MINE_NAMES = {
            "Земля", "Камень", "Пустыня", "Лес", "Лёд", "Пещера",
            "Незер", "Джунгли", "Глубины", "Кристаллы", "Древняя шахта", "Затерянная шахта"
    };
    private static final Material[] MINE_ICONS = {
            Material.DIRT, Material.STONE, Material.SANDSTONE, Material.OAK_LOG,
            Material.PACKED_ICE, Material.TUFF, Material.NETHERRACK, Material.MOSS_BLOCK,
            Material.DEEPSLATE, Material.AMETHYST_BLOCK, Material.CHISELED_DEEPSLATE, Material.MOSSY_COBBLESTONE
    };
    private static final int[] MINE_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23};

    private static final class MenuHolder implements InventoryHolder {
        private final String page;
        private Inventory inventory;

        private MenuHolder(String page) {
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class StorageHolder implements InventoryHolder {
        private final UUID owner;
        private Inventory inventory;

        private StorageHolder(UUID owner) {
            this.owner = owner;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public TerraMineMenu(TerraMineCore plugin) {
        this.plugin = plugin;
        this.balancesFile = new File(plugin.getDataFolder(), "balances.yml");
        this.progressFile = new File(plugin.getDataFolder(), "progress.yml");
        this.storageFile = new File(plugin.getDataFolder(), "storage.yml");
        this.balances = YamlConfiguration.loadConfiguration(balancesFile);
        this.progress = YamlConfiguration.loadConfiguration(progressFile);
        this.storage = YamlConfiguration.loadConfiguration(storageFile);

        Bukkit.getScheduler().runTaskTimer(plugin, this::saveDirtyData, 100L, 100L);
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Inventory top = player.getOpenInventory().getTopInventory();
            if (top.getHolder() instanceof StorageHolder holder) {
                saveStorage(holder.owner, top);
            }
        }
        saveAll();
    }

    private String id(UUID uuid) {
        return uuid.toString();
    }

    private String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private long balance(UUID uuid) {
        return Math.max(0L, balances.getLong(id(uuid), 0L));
    }

    private long xp(UUID uuid) {
        return Math.max(0L, progress.getLong(id(uuid) + ".xp", 0L));
    }

    private long minedBlocks(UUID uuid) {
        return Math.max(0L, progress.getLong(id(uuid) + ".blocks-mined", 0L));
    }

    private int unlockedMines(UUID uuid) {
        return Math.max(1, Math.min(MINE_NAMES.length, progress.getInt(id(uuid) + ".unlocked-mines", 1)));
    }

    private long xpForNextLevel(int level) {
        long base = Math.max(1L, plugin.getConfig().getLong("progression.base-xp-per-level", 100L));
        long growth = Math.max(0L, plugin.getConfig().getLong("progression.xp-growth-per-level", 50L));
        try {
            return Math.addExact(base, Math.multiplyExact((long) Math.max(0, level - 1), growth));
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private int maxLevel() {
        return Math.max(1, plugin.getConfig().getInt("progression.max-level", 100));
    }

    private int level(UUID uuid) {
        long remaining = xp(uuid);
        int level = 1;
        int maximum = maxLevel();
        while (level < maximum) {
            long required = xpForNextLevel(level);
            if (remaining < required) {
                break;
            }
            remaining -= required;
            level++;
        }
        return level;
    }

    private long xpIntoLevel(UUID uuid) {
        long remaining = xp(uuid);
        int current = level(uuid);
        for (int i = 1; i < current; i++) {
            long required = xpForNextLevel(i);
            if (remaining < required) {
                return 0L;
            }
            remaining -= required;
        }
        return remaining;
    }

    private int xpPercent(UUID uuid) {
        int current = level(uuid);
        if (current >= maxLevel()) {
            return 100;
        }
        long required = xpForNextLevel(current);
        if (required <= 0L || required == Long.MAX_VALUE) {
            return 0;
        }
        return (int) Math.min(100L, (xpIntoLevel(uuid) * 100L) / required);
    }

    public void recordMineBlock(Player player, Material material) {
        if (player == null || material == null) {
            return;
        }
        if (!plugin.getConfig().getBoolean("progression.enabled", true)) {
            return;
        }
        String playerId = id(player.getUniqueId());
        int defaultXp = Math.max(0, plugin.getConfig().getInt("progression.default-xp-per-block", 1));
        int awardedXp = Math.max(0, plugin.getConfig().getInt("progression.xp-by-block." + material.name(), defaultXp));
        try {
            progress.set(playerId + ".xp", Math.addExact(xp(player.getUniqueId()), awardedXp));
            progress.set(playerId + ".blocks-mined", Math.addExact(minedBlocks(player.getUniqueId()), 1L));
        } catch (ArithmeticException ex) {
            plugin.getLogger().warning("Прогресс игрока " + player.getName() + " достиг предельного значения.");
        }
    }

    public void openMain(Player player) {
        Inventory inventory = createMenu("main", "§8✦ §6TerraMine §8• §fЛичный кабинет");
        UUID uuid = player.getUniqueId();
        int currentLevel = level(uuid);
        long totalXp = xp(uuid);
        long needed = xpForNextLevel(currentLevel);
        int percent = xpPercent(uuid);

        ItemStack profile = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta skull = (SkullMeta) profile.getItemMeta();
        if (skull != null) {
            skull.setOwningPlayer(player);
            skull.setDisplayName("§6§l" + player.getName());
            skull.setLore(List.of(
                    "§7Твой личный профиль TerraMine",
                    "",
                    "§fУровень: §e" + currentLevel,
                    "§fВсего XP: §b" + number(totalXp),
                    "§fОткрыто шахт: §a" + unlockedMines(uuid) + "§7/§a12",
                    "",
                    "§8Прогресс сохраняется за твоим UUID"
            ));
            profile.setItemMeta(skull);
        }
        inventory.setItem(4, profile);

        inventory.setItem(10, item(Material.GOLD_NUGGET, 20261208, "§6§lTerraMine Coin", List.of(
                "§e" + number(balance(uuid)) + " TM",
                "§7Твой текущий баланс",
                "",
                "§8Валюта личного аккаунта"
        )));
        inventory.setItem(13, item(Material.EXPERIENCE_BOTTLE, 20261233, "§b§lОпыт шахтёра", List.of(
                "§fВсего опыта: §b" + number(totalXp) + " XP",
                "§fДо следующего уровня: §b" + number(Math.max(0L, needed - xpIntoLevel(uuid))) + " XP",
                "",
                "§8" + progressBar(percent) + " §b" + percent + "%",
                "§7XP начисляется за добычу в шахтах"
        )));
        inventory.setItem(16, item(Material.NETHER_STAR, 0, "§e§lУровень " + currentLevel, List.of(
                "§7Твой уровень шахтёра",
                "§fДобыто блоков: §e" + number(minedBlocks(uuid)),
                "§fСледующая цель: §6" + (currentLevel >= maxLevel() ? "Максимальный уровень" : "Уровень " + (currentLevel + 1))
        )));

        inventory.setItem(19, item(Material.CHEST, 20261213, "§6§lЛичный склад", List.of(
                "§7Персональное хранилище",
                "§fВместимость: §e54 слота",
                "",
                "§aНажми, чтобы открыть"
        )));
        inventory.setItem(21, item(Material.END_PORTAL_FRAME, 20261265, "§a§lШахты TerraMine", List.of(
                "§7Все 12 локаций",
                "§fОткрыто: §a" + unlockedMines(uuid) + "§7/§a12",
                "",
                "§aНажми, чтобы посмотреть шахты"
        )));
        inventory.setItem(23, item(Material.IRON_PICKAXE, 20261266, "§b§lИнструменты", List.of(
                "§7Особые инструменты шахт",
                "§7Их свойства и доступность",
                "",
                "§aНажми, чтобы открыть"
        )));
        inventory.setItem(25, item(Material.EMERALD, 20261234, "§d§lУлучшения", List.of(
                "§7Магнит, скорость, удача и другое",
                "§8Модули появятся по этапам",
                "",
                "§aПосмотреть систему улучшений"
        )));
        inventory.setItem(28, item(Material.BOOK, 20261260, "§e§lЗадания", List.of(
                "§7Испытания и поручения",
                "§8Система заданий готовится",
                "",
                "§aОткрыть раздел"
        )));
        inventory.setItem(30, item(Material.FIREWORK_STAR, 20261262, "§d§lНаграды", List.of(
                "§7Награды за прогресс",
                "§8Система наград готовится",
                "",
                "§aОткрыть раздел"
        )));
        inventory.setItem(32, item(Material.IRON_INGOT, 20261261, "§f§lСтатистика", List.of(
                "§7Твои достижения и добыча",
                "§fБлоков: §e" + number(minedBlocks(uuid)),
                "§fУровень: §e" + currentLevel,
                "",
                "§aОткрыть подробности"
        )));
        inventory.setItem(34, item(Material.CLOCK, 20261263, "§6§lИстория", List.of(
                "§7Последние операции с TM",
                "§8Покупки и начисления",
                "",
                "§aОткрыть историю"
        )));
        inventory.setItem(40, item(Material.COMPARATOR, 20261264, "§7§lНастройки", List.of(
                "§7Звуки интерфейса и информация",
                "",
                "§aОткрыть настройки"
        )));
        inventory.setItem(42, item(Material.WRITABLE_BOOK, 0, "§b§lКак играть", List.of(
                "§7Добывай блоки в шахтах",
                "§7Получай XP и повышай уровень",
                "§7Открывай новые локации",
                "",
                "§aНажми, чтобы прочитать"
        )));
        inventory.setItem(49, item(Material.BARRIER, 0, "§cЗакрыть", List.of("§7Закрыть меню")));
        player.openInventory(inventory);
        playClick(player);
    }

    private void openWallet(Player player) {
        UUID uuid = player.getUniqueId();
        Inventory inventory = createMenu("wallet", "§8✦ §6TerraMine §8• §fКошелёк");
        inventory.setItem(22, item(Material.GOLD_NUGGET, 20261208, "§6§lTerraMine Coin", List.of(
                "§e" + number(balance(uuid)) + " TM",
                "",
                "§7Твой личный баланс",
                "§8Баланс сохраняется за UUID игрока"
        )));
        inventory.setItem(30, item(Material.PAPER, 0, "§f§lИстория операций", List.of(
                "§7Последние начисления и списания",
                "§7Операции отображаются в разделе истории",
                "",
                "§eНажми, чтобы открыть журнал"
        )));
        inventory.setItem(32, item(Material.GOLD_INGOT, 0, "§e§lКак получить TM", List.of(
                "§7TM будет начисляться игровыми системами",
                "§8Магазин и награды подключаются отдельными этапами",
                "§cПродажа и получение TM пока не реализованы"
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openMines(Player player) {
        Inventory inventory = createMenu("mines", "§8✦ §6TerraMine §8• §fШахты");
        int unlocked = unlockedMines(player.getUniqueId());
        for (int i = 0; i < MINE_NAMES.length; i++) {
            boolean open = i < unlocked;
            List<String> lore = new ArrayList<>();
            lore.add(open ? "§a§lОТКРЫТА" : "§c§lЗАКРЫТА");
            lore.add("");
            lore.add(open ? "§7Локация доступна тебе." : "§7Сначала открой предыдущую шахту.");
            lore.add("§8Номер локации: " + (i + 1));
            lore.add("");
            lore.add(open ? "§eНажми, чтобы перейти" : "§8Требования будут показаны после настройки прогрессии");
            inventory.setItem(MINE_SLOTS[i], item(MINE_ICONS[i], 0,
                    (open ? "§a" : "§7") + "§l" + MINE_NAMES[i], lore));
        }
        inventory.setItem(31, item(Material.MAP, 0, "§6§lПуть шахтёра", List.of(
                "§fТвой доступ: §a" + unlocked + "§7/§a12",
                "§7Открывай локации по мере развития",
                "§8Требования следующих шахт настраиваются отдельно"
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openTools(Player player) {
        Inventory inventory = createMenu("tools", "§8✦ §6TerraMine §8• §fИнструменты");
        inventory.setItem(10, item(Material.IRON_SHOVEL, 20261220, "§6§lЛопата Земли", List.of("§7Инструмент первой шахты", "§8Характеристики и покупка подключаются следующим этапом")));
        inventory.setItem(12, item(Material.IRON_PICKAXE, 20261221, "§7§lКирка Камня", List.of("§7Инструмент второй шахты", "§8Доступ зависит от открытия локации")));
        inventory.setItem(14, item(Material.NETHERITE_PICKAXE, 20261222, "§5§lКирка Глубин", List.of("§7Специальный инструмент", "§8Станет доступна на поздней локации")));
        inventory.setItem(16, item(Material.IRON_AXE, 20261223, "§2§lТопор Леса", List.of("§7Инструмент лесной локации", "§8Система инструментов дополняется")));
        inventory.setItem(19, item(Material.SHEARS, 20261224, "§f§lНожницы", List.of("§7Специальный инструмент", "§8Точная шахта и правила добычи будут настроены")));
        inventory.setItem(21, item(Material.DIAMOND_HOE, 20261225, "§a§lМотыга", List.of("§7Специальный инструмент", "§8Профиль добычи будет утверждён отдельно")));
        inventory.setItem(23, item(Material.FISHING_ROD, 20261226, "§b§lУдочка", List.of("§7Дополнительный инструмент", "§8Не является инструментом шахт по умолчанию")));
        inventory.setItem(31, item(Material.SHIELD, 0, "§c§lЗащита предметов", List.of(
                "§7Планируется персональная привязка инструментов",
                "§7Защита от выбрасывания и передачи",
                "§8Не считать эту защиту включённой до отдельной реализации"
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openProgressPage(Player player, String page, String title, Material icon, int model, List<String> description) {
        Inventory inventory = createMenu(page, "§8✦ §6TerraMine §8• §f" + title);
        inventory.setItem(22, item(icon, model, "§6§l" + title, description));
        inventory.setItem(31, item(Material.BOOK, 0, "§7Статус системы", List.of(
                "§eРаздел запланирован",
                "§7Сейчас отображается структура будущей системы.",
                "§8Покупки и награды не активированы."
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openStatistics(Player player) {
        UUID uuid = player.getUniqueId();
        long playTicks = 0L;
        try {
            playTicks = player.getStatistic(Statistic.PLAY_ONE_MINUTE);
        } catch (IllegalArgumentException ignored) {
        }
        long minutes = Math.max(0L, playTicks / 20L / 60L);
        Inventory inventory = createMenu("stats", "§8✦ §6TerraMine §8• §fСтатистика");
        inventory.setItem(20, item(Material.IRON_INGOT, 20261261, "§f§lДобыча TerraMine", List.of(
                "§fБлоков добыто: §e" + number(minedBlocks(uuid)),
                "§7Учитываются только блоки в шахтах",
                "§8Данные сохраняются по UUID"
        )));
        inventory.setItem(22, item(Material.EXPERIENCE_BOTTLE, 0, "§b§lОпыт и уровень", List.of(
                "§fУровень: §e" + level(uuid),
                "§fВсего XP: §b" + number(xp(uuid)),
                "§fПрогресс: §b" + xpPercent(uuid) + "%"
        )));
        inventory.setItem(24, item(Material.CLOCK, 20261263, "§6§lВремя в игре", List.of(
                "§fНаиграно: §e" + (minutes / 60) + " ч. " + (minutes % 60) + " мин.",
                "§7Время Minecraft на этом аккаунте"
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openHistory(Player player) {
        Inventory inventory = createMenu("history", "§8✦ §6TerraMine §8• §fИстория операций");
        List<String> history = progress.getStringList(id(player.getUniqueId()) + ".history");
        if (history.isEmpty()) {
            inventory.setItem(22, item(Material.PAPER, 0, "§7История пока пуста", List.of(
                    "§7Здесь будут отображаться изменения TM",
                    "§7и важные операции аккаунта."
            )));
        } else {
            int slot = 10;
            for (String line : history.subList(0, Math.min(7, history.size()))) {
                inventory.setItem(slot, item(Material.PAPER, 0, "§fОперация", List.of("§7" + line)));
                slot += 1;
            }
        }
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openSettings(Player player) {
        Inventory inventory = createMenu("settings", "§8✦ §6TerraMine §8• §fНастройки");
        boolean sounds = progress.getBoolean(id(player.getUniqueId()) + ".settings.sounds", true);
        inventory.setItem(22, item(sounds ? Material.NOTE_BLOCK : Material.BARRIER, 0,
                sounds ? "§a§lЗвуки включены" : "§c§lЗвуки выключены",
                List.of("§7Нажми, чтобы переключить звук интерфейса", "", "§eТекущее состояние: " + (sounds ? "§aВКЛ" : "§cВЫКЛ"))));
        inventory.setItem(31, item(Material.PAPER, 0, "§6§lРесурс-пак TerraMine", List.of(
                "§7Сервер автоматически предлагает ресурспак при входе.",
                "§7Если он не загрузился, проверь настройки сервера.",
                "§8Текстуры интерфейса требуют ресурс-пак."
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openHelp(Player player) {
        Inventory inventory = createMenu("help", "§8✦ §6TerraMine §8• §fПутеводитель");
        inventory.setItem(20, item(Material.IRON_PICKAXE, 20261266, "§6§lДобыча", List.of(
                "§7Выбирай открытую шахту",
                "§7Используй её специальный инструмент",
                "§7Добывай разрешённые блоки"
        )));
        inventory.setItem(22, item(Material.EXPERIENCE_BOTTLE, 0, "§b§lОпыт", List.of(
                "§7XP начисляется за добычу блоков в шахтах",
                "§7Продажа предметов не даёт XP",
                "§8Точные значения настраиваются в config.yml"
        )));
        inventory.setItem(24, item(Material.GOLD_NUGGET, 20261208, "§e§lВалюта TM", List.of(
                "§7TerraMine Coin — основная валюта",
                "§7Баланс индивидуален для каждого игрока"
        )));
        addFooter(inventory);
        player.openInventory(inventory);
        playClick(player);
    }

    private void openStorage(Player player) {
        UUID owner = player.getUniqueId();
        StorageHolder holder = new StorageHolder(owner);
        Inventory inventory = Bukkit.createInventory(holder, 54, "§8✦ §6TerraMine §8• §fЛичный склад");
        holder.inventory = inventory;

        Object stored = storage.get(id(owner) + ".contents");
        if (stored instanceof ItemStack[] items) {
            for (int i = 0; i < Math.min(items.length, inventory.getSize()); i++) {
                inventory.setItem(i, items[i]);
            }
        } else if (stored instanceof List<?> list) {
            for (int i = 0; i < Math.min(list.size(), inventory.getSize()); i++) {
                Object value = list.get(i);
                if (value instanceof ItemStack stack) {
                    inventory.setItem(i, stack);
                }
            }
        }
        player.openInventory(inventory);
        playClick(player);
    }

    private void saveStorage(UUID owner, Inventory inventory) {
        storage.set(id(owner) + ".contents", inventory.getContents());
        save(storage, storageFile);
    }

    private Inventory createMenu(String page, String title) {
        MenuHolder holder = new MenuHolder(page);
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, title);
        holder.inventory = inventory;
        decorate(inventory);
        return inventory;
    }

    private void decorate(Inventory inventory) {
        ItemStack dark = pane(Material.BLACK_STAINED_GLASS_PANE);
        ItemStack gold = pane(Material.YELLOW_STAINED_GLASS_PANE);
        for (int slot = 0; slot < 9; slot++) {
            inventory.setItem(slot, dark);
            inventory.setItem(45 + slot, dark);
        }
        for (int row = 1; row < 5; row++) {
            inventory.setItem(row * 9, dark);
            inventory.setItem(row * 9 + 8, dark);
        }
        for (int slot : new int[]{0, 8, 45, 53}) {
            inventory.setItem(slot, gold);
        }
    }

    private void addFooter(Inventory inventory) {
        inventory.setItem(45, pane(Material.YELLOW_STAINED_GLASS_PANE));
        inventory.setItem(49, item(Material.ARROW, 0, "§e§lНазад", List.of("§7Вернуться в главное меню")));
        inventory.setItem(53, item(Material.BARRIER, 0, "§c§lЗакрыть", List.of("§7Закрыть меню")));
    }

    private ItemStack pane(Material material) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(" ");
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack item(Material material, int modelData, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(lore);
            if (modelData > 0) {
                meta.setCustomModelData(modelData);
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    private String progressBar(int percent) {
        int filled = Math.max(0, Math.min(10, percent / 10));
        return "§a" + "▰".repeat(filled) + "§8" + "▱".repeat(10 - filled);
    }

    private void playClick(Player player) {
        if (progress.getBoolean(id(player.getUniqueId()) + ".settings.sounds", true)) {
            player.playSound(player.getLocation(), org.bukkit.Sound.UI_BUTTON_CLICK, 0.45f, 1.15f);
        }
    }

    private void goToMine(Player player, int index) {
        if (index < 0 || index >= MINE_NAMES.length || index >= unlockedMines(player.getUniqueId())) {
            return;
        }
        World world = Bukkit.getWorld("TerraMine");
        if (world == null) {
            player.sendMessage("§8[§bTerraMine§8] §fМир TerraMine ещё не создан. Администратор должен выполнить §e/terramine build all§f.");
            return;
        }
        int ox = (index % 4) * 220 - 330;
        int oz = (index / 4) * 150 - 150;
        Location entrance = new Location(world, ox + 0.5, 65.5, oz + 55.5);
        player.teleport(entrance);
        player.sendMessage("§8[§bTerraMine§8] §fТы прибыл в шахту §e" + MINE_NAMES[index] + "§f.");
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof StorageHolder holder) {
            if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())) {
                event.setCancelled(true);
            }
            return;
        }
        if (!(top.getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= top.getSize()) {
            return;
        }
        if (slot == 49 && !holder.page.equals("main")) {
            openMain(player);
            return;
        }
        if (slot == 53 || (holder.page.equals("main") && slot == 49)) {
            player.closeInventory();
            return;
        }
        playClick(player);

        switch (holder.page) {
            case "main" -> {
                switch (slot) {
                    case 10 -> openWallet(player);
                    case 19 -> openStorage(player);
                    case 21 -> openMines(player);
                    case 23 -> openTools(player);
                    case 25 -> openProgressPage(player, "upgrades", "Улучшения", Material.EMERALD, 0,
                            List.of("§7Магнит, скорость, удача и другие модули.", "§8Покупки и уровни улучшений будут добавлены после утверждения баланса."));
                    case 28 -> openProgressPage(player, "quests", "Задания", Material.BOOK, 20261260,
                            List.of("§7Ежедневные, постоянные и сюжетные задания.", "§8Состав и награды будут утверждены отдельно."));
                    case 30 -> openProgressPage(player, "rewards", "Награды", Material.FIREWORK_STAR, 20261262,
                            List.of("§7Награды за прогресс и достижения.", "§8Получение наград пока не активировано."));
                    
                    case 13, 16, 32 -> openStatistics(player);
                    case 34 -> openHistory(player);
                    case 40 -> openSettings(player);
                    case 42 -> openHelp(player);
                    case 4 -> openStatistics(player);
                    default -> {
                    }
                }
            }
            case "mines" -> {
                for (int i = 0; i < MINE_SLOTS.length; i++) {
                    if (MINE_SLOTS[i] == slot) {
                        if (i < unlockedMines(player.getUniqueId())) {
                            goToMine(player, i);
                        } else {
                            player.sendMessage("§8[§bTerraMine§8] §fШахта §e" + MINE_NAMES[i] + "§f пока закрыта.");
                        }
                        return;
                    }
                }
            }
            case "wallet" -> {
                if (slot == 30) openHistory(player);
            }
            case "settings" -> {
                if (slot == 22) {
                    String path = id(player.getUniqueId()) + ".settings.sounds";
                    boolean enabled = !progress.getBoolean(path, true);
                    progress.set(path, enabled);
                    save(progress, progressFile);
                    openSettings(player);
                }
            }
            default -> {
            }
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
            return;
        }
        if (top.getHolder() instanceof StorageHolder holder
                && (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onStorageClose(InventoryCloseEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof StorageHolder holder) {
            saveStorage(holder.owner, top);
        }
    }

    private void saveAll() {
        save(balances, balancesFile);
        save(progress, progressFile);
        save(storage, storageFile);
    }

    private void saveDirtyData() {
        save(progress, progressFile);
    }

    private void save(YamlConfiguration yaml, File file) {
        try {
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            yaml.save(file);
        } catch (Exception ex) {
            plugin.getLogger().severe("Не удалось сохранить " + file.getName() + ": " + ex.getMessage());
        }
    }

    private void addHistory(UUID uuid, String action) {
        String path = id(uuid) + ".history";
        List<String> history = new ArrayList<>(progress.getStringList(path));
        String timestamp = LocalDateTime.now().format(HISTORY_TIME);
        history.add(0, timestamp + " — " + action);
        if (history.size() > 20) {
            history = new ArrayList<>(history.subList(0, 20));
        }
        progress.set(path, history);
        save(progress, progressFile);
    }

    public void handleBalanceCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("terramine.admin")) {
            sender.sendMessage("§cНедостаточно прав.");
            return;
        }
        if (args.length != 3 || !(args[0].equalsIgnoreCase("set")
                || args[0].equalsIgnoreCase("add") || args[0].equalsIgnoreCase("take"))) {
            sender.sendMessage("§eИспользование: /tmbalance <set|add|take> <игрок> <TM>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("§cИгрок должен быть онлайн.");
            return;
        }
        try {
            long amount = Long.parseLong(args[2]);
            if (amount < 0 || amount > MAX_BALANCE) {
                throw new NumberFormatException();
            }
            UUID uuid = target.getUniqueId();
            long current = balance(uuid);
            long next;
            if (args[0].equalsIgnoreCase("set")) {
                next = amount;
            } else if (args[0].equalsIgnoreCase("add")) {
                next = Math.addExact(current, amount);
            } else {
                if (current < amount) {
                    sender.sendMessage("§cУ игрока недостаточно TM.");
                    return;
                }
                next = current - amount;
            }
            if (next > MAX_BALANCE) {
                throw new NumberFormatException();
            }
            balances.set(id(uuid), next);
            save(balances, balancesFile);
            addHistory(uuid, "Баланс изменён: " + number(current) + " → " + number(next) + " TM");
            sender.sendMessage("§8[§bTerraMine§8] §fБаланс игрока §e" + target.getName() + "§f: §6" + number(next) + " TM.");
            target.sendMessage("§8[§bTerraMine§8] §fТвой баланс TM изменён: §6" + number(next) + " TM.");
        } catch (Exception ex) {
            sender.sendMessage("§cНекорректная сумма или переполнение баланса.");
        }
    }

    public void handleAdminCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("terramine.admin")) {
            sender.sendMessage("§cНедостаточно прав.");
            return;
        }
        if (args.length != 3) {
            sender.sendMessage("§eИспользование: /tmadmin <givecoins|givexp|setlevel|unlockmine|reset> <игрок> <значение>");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("§cИгрок должен быть онлайн.");
            return;
        }
        UUID uuid = target.getUniqueId();
        String key = id(uuid);
        try {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "givecoins" -> {
                    long amount = Long.parseLong(args[2]);
                    if (amount < 0 || amount > MAX_BALANCE) throw new NumberFormatException();
                    long next = Math.addExact(balance(uuid), amount);
                    if (next > MAX_BALANCE) throw new NumberFormatException();
                    balances.set(key, next);
                    save(balances, balancesFile);
                    addHistory(uuid, "Выдано " + number(amount) + " TM");
                    sender.sendMessage("§aВыдано " + number(amount) + " TM игроку " + target.getName() + ".");
                    target.sendMessage("§aТебе начислено " + number(amount) + " TM.");
                }
                case "givexp" -> {
                    long amount = Long.parseLong(args[2]);
                    if (amount < 0) throw new NumberFormatException();
                    progress.set(key + ".xp", Math.addExact(xp(uuid), amount));
                    save(progress, progressFile);
                    sender.sendMessage("§aВыдано " + number(amount) + " XP игроку " + target.getName() + ".");
                    target.sendMessage("§bТебе начислено " + number(amount) + " XP.");
                }
                case "setlevel" -> {
                    int wanted = Integer.parseInt(args[2]);
                    if (wanted < 1 || wanted > maxLevel()) throw new NumberFormatException();
                    long total = 0L;
                    for (int level = 1; level < wanted; level++) {
                        total = Math.addExact(total, xpForNextLevel(level));
                    }
                    progress.set(key + ".xp", total);
                    save(progress, progressFile);
                    sender.sendMessage("§aИгроку " + target.getName() + " установлен уровень " + wanted + ".");
                    target.sendMessage("§eТвой уровень TerraMine изменён: " + wanted + ".");
                }
                case "unlockmine" -> {
                    int mine = Integer.parseInt(args[2]);
                    if (mine < 1 || mine > MINE_NAMES.length) throw new NumberFormatException();
                    progress.set(key + ".unlocked-mines", mine);
                    save(progress, progressFile);
                    sender.sendMessage("§aИгроку " + target.getName() + " открыты шахты до «" + MINE_NAMES[mine - 1] + "».");
                    target.sendMessage("§aТебе открыты шахты до «" + MINE_NAMES[mine - 1] + "».");
                }
                case "reset" -> {
                    progress.set(key + ".xp", 0L);
                    progress.set(key + ".blocks-mined", 0L);
                    progress.set(key + ".unlocked-mines", 1);
                    progress.set(key + ".history", Collections.emptyList());
                    save(progress, progressFile);
                    sender.sendMessage("§eПрогресс игрока " + target.getName() + " сброшен. Баланс TM не изменён.");
                    target.sendMessage("§eТвой прогресс TerraMine был сброшен администрацией.");
                }
                default -> sender.sendMessage("§eПодкоманды: givecoins, givexp, setlevel, unlockmine, reset.");
            }
        } catch (Exception ex) {
            sender.sendMessage("§cНекорректное значение или переполнение.");
        }
    }
}
