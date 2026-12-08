package ru.terramine.core;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class TerraMineCore extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private final Set<UUID> authenticated = ConcurrentHashMap.newKeySet();
    private final Set<UUID> god = ConcurrentHashMap.newKeySet();
    private final Set<UUID> flying = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> loginExpiry = new ConcurrentHashMap<>();
    private File usersFile, reportsFile, mutedFile;
    private YamlConfiguration users, reports, mutedData;
    private final Set<UUID> muted = ConcurrentHashMap.newKeySet();
    private final SecureRandom random = new SecureRandom();

    @Override public void onEnable() {
        saveDefaultConfig();
        usersFile = new File(getDataFolder(), "users.yml");
        reportsFile = new File(getDataFolder(), "reports.yml");
        mutedFile = new File(getDataFolder(), "muted.yml");
        users = YamlConfiguration.loadConfiguration(usersFile);
        reports = YamlConfiguration.loadConfiguration(reportsFile);
        mutedData = YamlConfiguration.loadConfiguration(mutedFile);
        for (String id : mutedData.getStringList("players")) { try { muted.add(UUID.fromString(id)); } catch (IllegalArgumentException ignored) {} }
        Bukkit.getPluginManager().registerEvents(this, this);
        for (String cmd : List.of("register","login","changepassword","god","fly","invsee","report","reports","reportresolve","unban","mute","unmute")) {
            Objects.requireNonNull(getCommand(cmd), "Missing command " + cmd).setExecutor(this);
            getCommand(cmd).setTabCompleter(this);
        }
        getLogger().info("TerraMineCore включён. Язык: русский.");
    }
    @Override public void onDisable() { save(users, usersFile); save(reports, reportsFile); mutedData.set("players", muted.stream().map(UUID::toString).toList()); save(mutedData, mutedFile); }
    private void save(YamlConfiguration y, File f) { try { y.save(f); } catch (Exception e) { getLogger().severe("Не удалось сохранить " + f.getName() + ": " + e.getMessage()); } }
    private String msg(String s) { return "§8[§bTerraMine§8] §f" + s; }
    private boolean admin(CommandSender s) { return s.hasPermission("terramine.admin"); }
    private boolean logged(Player p) { return authenticated.contains(p.getUniqueId()); }

    private String hash(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 160000, 256);
        byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        spec.clearPassword();
        return Base64.getEncoder().encodeToString(key);
    }
    private String salt() { byte[] b = new byte[16]; random.nextBytes(b); return Base64.getEncoder().encodeToString(b); }
    private boolean verify(String pass, String salt, String expected) {
        try { return java.security.MessageDigest.isEqual(hash(pass, Base64.getDecoder().decode(salt)).getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { return false; }
    }
    private void register(Player p, String pass) {
        String id = p.getUniqueId().toString();
        if (users.contains(id)) { p.sendMessage(msg("Ты уже зарегистрирован. Используй §e/login <пароль>§f.")); return; }
        if (pass.length() < 8 || pass.length() > 64) { p.sendMessage(msg("Пароль должен содержать от 8 до 64 символов.")); return; }
        String salt = salt();
        try {
            users.set(id + ".name", p.getName()); users.set(id + ".salt", salt); users.set(id + ".hash", hash(pass, Base64.getDecoder().decode(salt)));
            save(users, usersFile); authenticated.add(p.getUniqueId());
            p.sendMessage(msg("Регистрация завершена. Добро пожаловать!"));
        } catch (Exception e) { p.sendMessage(msg("Ошибка сохранения аккаунта. Сообщи администрации.")); getLogger().severe(e.toString()); }
    }
    private void login(Player p, String pass) {
        String id = p.getUniqueId().toString();
        if (!users.contains(id)) { p.sendMessage(msg("Сначала зарегистрируйся: §e/register <пароль> <повтор>§f.")); return; }
        if (loginExpiry.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis()) { p.kickPlayer("Слишком много попыток входа. Попробуй позже."); return; }
        if (verify(pass, users.getString(id + ".salt",""), users.getString(id + ".hash",""))) {
            authenticated.add(p.getUniqueId()); users.set(id + ".fails", 0); save(users, usersFile); p.sendMessage(msg("Вход выполнен! Приятной игры."));
        } else {
            int fails = users.getInt(id + ".fails", 0) + 1; users.set(id + ".fails", fails);
            if (fails >= 5) loginExpiry.put(p.getUniqueId(), System.currentTimeMillis() + 300000L);
            save(users, usersFile); p.sendMessage(msg("Неверный пароль. Попытка " + fails + " из 5."));
        }
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String cmd = c.getName().toLowerCase(Locale.ROOT);
        if (cmd.equals("register") && s instanceof Player p) {
            if (a.length != 2 || !a[0].equals(a[1])) { p.sendMessage(msg("Использование: §e/register <пароль> <повтор>")); return true; }
            register(p, a[0]); return true;
        }
        if (cmd.equals("login") && s instanceof Player p) { if (a.length != 1) p.sendMessage(msg("Использование: §e/login <пароль>")); else login(p,a[0]); return true; }
        if (cmd.equals("changepassword") && s instanceof Player p) {
            if (!logged(p)) { p.sendMessage(msg("Сначала войди в аккаунт.")); return true; }
            if (a.length != 2 || !a[0].equals(a[1]) || a[0].length()<8 || a[0].length()>64) { p.sendMessage(msg("Использование: §e/changepassword <новый> <повтор>, минимум 8 символов.")); return true; }
            String id=p.getUniqueId().toString(), salt=salt(); try { users.set(id+".salt",salt); users.set(id+".hash",hash(a[0],Base64.getDecoder().decode(salt))); users.set(id+".fails",0); save(users,usersFile); p.sendMessage(msg("Пароль изменён.")); } catch(Exception ex){p.sendMessage(msg("Не удалось сменить пароль."));} return true;
        }
        if (cmd.equals("report") && s instanceof Player p) {
            if (!logged(p)) { p.sendMessage(msg("Сначала войди в аккаунт.")); return true; }
            if (a.length < 2) { p.sendMessage(msg("Использование: §e/report <игрок> <причина>")); return true; }
            String target=a[0]; String reason=String.join(" ",Arrays.copyOfRange(a,1,a.length));
            int next=reports.getInt("next-id",1); String key=String.valueOf(next);
            reports.set("next-id",next+1); reports.set("items."+key+".reporter",p.getName()); reports.set("items."+key+".target",target);
            reports.set("items."+key+".reason",reason); reports.set("items."+key+".time",System.currentTimeMillis()); reports.set("items."+key+".status","Открыт");
            save(reports,reportsFile); p.sendMessage(msg("Жалоба №"+key+" отправлена администрации."));
            for(Player staff:Bukkit.getOnlinePlayers()) if(admin(staff)) staff.sendMessage(msg("§cНовая жалоба №"+key+" §fна §e"+target+"§f: "+reason));
            return true;
        }
        if (cmd.equals("reports")) {
            if (!admin(s)) { s.sendMessage(msg("Недостаточно прав.")); return true; }
            ConfigurationSection sec=reports.getConfigurationSection("items"); int open=0;
            if(sec!=null) for(String key:sec.getKeys(false)) if("Открыт".equals(reports.getString("items."+key+".status"))) { open++; s.sendMessage("§e#"+key+" §f"+reports.getString("items."+key+".reporter")+" → "+reports.getString("items."+key+".target")+"§7: "+reports.getString("items."+key+".reason")); }
            s.sendMessage(msg("Открытых жалоб: §e"+open)); return true;
        }
        if (cmd.equals("unban")) {
            if (!admin(s)) { s.sendMessage(msg("Недостаточно прав.")); return true; }
            if (a.length != 1 || !a[0].matches("[A-Za-z0-9_]{3,16}")) { s.sendMessage(msg("Использование: /unban <ник>")); return true; }
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "pardon " + a[0]);
            s.sendMessage(msg("Запрос на разбан отправлен для §e" + a[0] + "§f."));
            return true;
        }
        if (cmd.equals("mute")) {
            if (!admin(s)) { s.sendMessage(msg("Недостаточно прав.")); return true; }
            if (a.length != 1 || !a[0].matches("[A-Za-z0-9_]{3,16}")) { s.sendMessage(msg("Использование: /mute <ник> (игрок должен быть онлайн)")); return true; }
            Player target = Bukkit.getPlayerExact(a[0]);
            if (target == null) { s.sendMessage(msg("Игрок должен быть онлайн.")); return true; }
            muted.add(target.getUniqueId());
            mutedData.set("players", muted.stream().map(UUID::toString).toList()); save(mutedData, mutedFile);
            s.sendMessage(msg("Игрок §e" + target.getName() + "§f больше не может писать в чат."));
            target.sendMessage(msg("Тебе запрещено писать в чат администрацией."));
            return true;
        }
        if (cmd.equals("unmute")) {
            if (!admin(s)) { s.sendMessage(msg("Недостаточно прав.")); return true; }
            if (a.length != 1 || !a[0].matches("[A-Za-z0-9_]{3,16}")) { s.sendMessage(msg("Использование: /unmute <ник> (игрок должен быть онлайн)")); return true; }
            Player target = Bukkit.getPlayerExact(a[0]);
            if (target == null) { s.sendMessage(msg("Игрок должен быть онлайн.")); return true; }
            muted.remove(target.getUniqueId());
            mutedData.set("players", muted.stream().map(UUID::toString).toList()); save(mutedData, mutedFile);
            s.sendMessage(msg("Мут с игрока §e" + target.getName() + "§f снят."));
            target.sendMessage(msg("Администрация сняла с тебя мут."));
            return true;
        }
        if (cmd.equals("reportresolve")) {
            if(!admin(s)){s.sendMessage(msg("Недостаточно прав."));return true;}
            if(a.length!=1 || !reports.contains("items."+a[0])){s.sendMessage(msg("Использование: §e/reportresolve <номер>"));return true;}
            reports.set("items."+a[0]+".status","Решена"); save(reports,reportsFile); s.sendMessage(msg("Жалоба №"+a[0]+" закрыта.")); return true;
        }
        if (List.of("god","fly","invsee").contains(cmd) && !admin(s)) { s.sendMessage(msg("Недостаточно прав.")); return true; }
        if (cmd.equals("god") && s instanceof Player p) {
            if(god.remove(p.getUniqueId())) p.sendMessage(msg("Режим бога выключен.")); else {god.add(p.getUniqueId());p.sendMessage(msg("Режим бога включён."));} return true;
        }
        if (cmd.equals("fly") && s instanceof Player p) {
            boolean on=!p.getAllowFlight(); p.setAllowFlight(on); p.setFlying(on); p.sendMessage(msg("Полёт "+(on?"включён.":"выключен."))); return true;
        }
        if (cmd.equals("invsee")) {
            if(a.length!=1){s.sendMessage(msg("Использование: §e/invsee <игрок>"));return true;}
            Player target=Bukkit.getPlayerExact(a[0]); if(target==null){s.sendMessage(msg("Игрок не найден или не в сети."));return true;}
            if(s instanceof Player p) p.openInventory(target.getInventory()); else s.sendMessage(msg("Команда доступна в игре.")); return true;
        }
        return false;
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Player p=e.getPlayer(); authenticated.remove(p.getUniqueId());
        Bukkit.getScheduler().runTaskLater(this, () -> { if (p.isOnline() && !logged(p)) p.kickPlayer("Время на регистрацию или вход истекло (5 минут)."); }, 6000L);
        if(users.contains(p.getUniqueId().toString())) p.sendMessage(msg("Войди: §e/login <пароль>§f."));
        else p.sendMessage(msg("Создай аккаунт: §e/register <пароль> <повтор>§f."));
    }
    @EventHandler public void onQuit(PlayerQuitEvent e) { authenticated.remove(e.getPlayer().getUniqueId()); god.remove(e.getPlayer().getUniqueId()); }
    @EventHandler public void onMove(PlayerMoveEvent e) {
        Player p=e.getPlayer(); if(!users.contains(p.getUniqueId().toString()) || !logged(p)) {
            Location f=e.getFrom(), t=e.getTo(); if(t!=null && (f.getBlockX()!=t.getBlockX() || f.getBlockZ()!=t.getBlockZ() || f.getBlockY()!=t.getBlockY())) e.setTo(f);
        }
    }
    @EventHandler public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        if (muted.contains(p.getUniqueId())) { e.setCancelled(true); p.sendMessage(msg("У тебя мут. Писать в чат нельзя.")); return; }
        if (!logged(p)) { e.setCancelled(true); p.sendMessage(msg("Сначала войди в аккаунт.")); }
    }
    @EventHandler public void hidePluginCommands(PlayerCommandPreprocessEvent e) {
        if (admin(e.getPlayer())) return;
        String command = e.getMessage().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (command.matches("/(?:[a-z0-9_-]+:)?(?:plugins|pl)")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(msg("Эта команда недоступна."));
        }
    }
    @EventHandler public void hidePluginTab(PlayerCommandSendEvent e) {
        if (admin(e.getPlayer())) return;
        e.getCommands().removeIf(command -> command.equalsIgnoreCase("plugins") || command.equalsIgnoreCase("pl") || command.endsWith(":plugins") || command.endsWith(":pl"));
    }
    @EventHandler public void onBreak(BlockBreakEvent e) { if(!logged(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if(!logged(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { if(!logged(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onDamage(EntityDamageEvent e) { if(e.getEntity() instanceof Player p && god.contains(p.getUniqueId())) e.setCancelled(true); }
    @Override public List<String> onTabComplete(CommandSender s, Command c, String a, String[] args) { return Collections.emptyList(); }
}
