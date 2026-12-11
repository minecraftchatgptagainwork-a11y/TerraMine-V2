package ru.terramine.core;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.GameRule;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import java.util.concurrent.ThreadLocalRandom;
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
    private TerraMineMenu menu;
    private static final String WORLD_NAME = "TerraMine";
    private final Queue<BlockChange> buildQueue = new ArrayDeque<>();
    private boolean buildingWorld = false;
    private record BlockChange(World world, int x, int y, int z, Material material) {}
    private record Theme(String name, Material floor, Material wall, Material trim, Material light, Material mine) {}
    private final Theme[] themes = new Theme[] {
        new Theme("Земля", Material.MOSS_BLOCK, Material.STONE_BRICKS, Material.MOSSY_STONE_BRICKS, Material.LANTERN, Material.DIRT),
        new Theme("Камень", Material.STONE, Material.DEEPSLATE_BRICKS, Material.POLISHED_ANDESITE, Material.LANTERN, Material.STONE),
        new Theme("Пустыня", Material.SANDSTONE, Material.CUT_SANDSTONE, Material.SMOOTH_SANDSTONE, Material.LANTERN, Material.SAND),
        new Theme("Лес", Material.MOSS_BLOCK, Material.MOSSY_COBBLESTONE, Material.SPRUCE_LOG, Material.SHROOMLIGHT, Material.OAK_LOG),
        new Theme("Лёд", Material.PACKED_ICE, Material.BLUE_ICE, Material.PACKED_ICE, Material.SEA_LANTERN, Material.PACKED_ICE),
        new Theme("Пещера", Material.TUFF, Material.COBBLED_DEEPSLATE, Material.CALCITE, Material.GLOWSTONE, Material.TUFF),
        new Theme("Незер", Material.BLACKSTONE, Material.POLISHED_BLACKSTONE_BRICKS, Material.NETHER_BRICKS, Material.SHROOMLIGHT, Material.NETHERRACK),
        new Theme("Джунгли", Material.MOSS_BLOCK, Material.MOSSY_COBBLESTONE, Material.JUNGLE_LOG, Material.SHROOMLIGHT, Material.MUD),
        new Theme("Глубины", Material.DEEPSLATE, Material.POLISHED_DEEPSLATE, Material.CRYING_OBSIDIAN, Material.SOUL_LANTERN, Material.DEEPSLATE),
        new Theme("Кристаллы", Material.AMETHYST_BLOCK, Material.PURPUR_BLOCK, Material.BUDDING_AMETHYST, Material.SEA_LANTERN, Material.AMETHYST_BLOCK),
        new Theme("Древняя шахта", Material.POLISHED_DEEPSLATE, Material.DEEPSLATE_BRICKS, Material.CHISELED_DEEPSLATE, Material.SOUL_LANTERN, Material.DEEPSLATE),
        new Theme("Затерянная шахта", Material.COBBLESTONE, Material.MOSSY_STONE_BRICKS, Material.CHAIN, Material.LANTERN, Material.COBBLESTONE)
    };

    @Override public void onEnable() {
        saveDefaultConfig();
        usersFile = new File(getDataFolder(), "users.yml");
        reportsFile = new File(getDataFolder(), "reports.yml");
        mutedFile = new File(getDataFolder(), "muted.yml");
        users = YamlConfiguration.loadConfiguration(usersFile);
        reports = YamlConfiguration.loadConfiguration(reportsFile);
        mutedData = YamlConfiguration.loadConfiguration(mutedFile);
        for (String id : mutedData.getStringList("players")) { try { muted.add(UUID.fromString(id)); } catch (IllegalArgumentException ignored) {} }
        menu = new TerraMineMenu(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(menu, this);
        for (String cmd : List.of("register","login","changepassword","god","fly","invsee","report","reports","reportresolve","unban","mute","unmute","terramine","tmresetpassword","menu","tmbalance","tmadmin")) {
            Objects.requireNonNull(getCommand(cmd), "Missing command " + cmd).setExecutor(this);
            getCommand(cmd).setTabCompleter(this);
        }
        getLogger().info("TerraMineCore включён. Язык: русский.");
    }
    @Override public void onDisable() { if (menu != null) menu.shutdown(); save(users, usersFile); save(reports, reportsFile); mutedData.set("players", muted.stream().map(UUID::toString).toList()); save(mutedData, mutedFile); }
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
        if (cmd.equals("tmresetpassword")) {
            if (s instanceof Player) { s.sendMessage(msg("Эта команда доступна только из консоли сервера.")); return true; }
            if (a.length != 2 || a[1].length() < 8 || a[1].length() > 64) {
                s.sendMessage("Использование: tmresetpassword <игрок> <новый_пароль_от_8_до_64_символов>");
                return true;
            }
            String targetName = a[0];
            String targetId = null;
            for (String id : users.getKeys(false)) {
                if (targetName.equalsIgnoreCase(users.getString(id + ".name", ""))) { targetId = id; break; }
            }
            if (targetId == null) { s.sendMessage("Аккаунт игрока " + targetName + " не найден."); return true; }
            String newSalt = salt();
            try {
                users.set(targetId + ".salt", newSalt);
                users.set(targetId + ".hash", hash(a[1], Base64.getDecoder().decode(newSalt)));
                users.set(targetId + ".fails", 0);
                save(users, usersFile);
                UUID targetUuid = UUID.fromString(targetId);
                authenticated.remove(targetUuid);
                Player online = Bukkit.getPlayer(targetUuid);
                if (online != null) {
                    online.kickPlayer("Пароль аккаунта был сброшен администрацией. Войди с новым паролем.");
                }
                s.sendMessage("Пароль аккаунта " + targetName + " успешно сброшен.");
            } catch (Exception ex) {
                s.sendMessage("Не удалось сбросить пароль: " + ex.getMessage());
                getLogger().severe("Password reset failed: " + ex);
            }
            return true;
        }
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
        if (cmd.equals("menu")) {
            if (!(s instanceof Player p)) { s.sendMessage("Команда доступна в игре."); return true; }
            if (!logged(p)) { p.sendMessage(msg("Сначала войди в аккаунт.")); return true; }
            menu.openMain(p);
            return true;
        }
        if (cmd.equals("tmbalance")) { menu.handleBalanceCommand(s, a); return true; }
        if (cmd.equals("tmadmin")) { menu.handleAdminCommand(s, a); return true; }
        if (cmd.equals("terramine")) {
            buildTerraMine(s, a);
            return true;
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


    private void buildTerraMine(CommandSender sender, String[] args) {
        if (!admin(sender)) { sender.sendMessage(msg("Недостаточно прав.")); return; }
        if (args.length != 2 || !args[0].equalsIgnoreCase("build") ||
                !(args[1].equalsIgnoreCase("all") || args[1].equalsIgnoreCase("earth"))) {
            sender.sendMessage(msg("Использование: §e/terramine build <all|earth>")); return;
        }
        if (buildingWorld) { sender.sendMessage(msg("Построение карты уже выполняется.")); return; }
        World world = Bukkit.getWorld(WORLD_NAME);
        if (world == null) {
            WorldCreator creator = new WorldCreator(WORLD_NAME).environment(World.Environment.NORMAL);
            creator.generateStructures(false);
            world = Bukkit.createWorld(creator);
        }
        if (world == null) { sender.sendMessage(msg("Не удалось создать отдельный мир TerraMine.")); return; }
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setTime(6000); world.setStorm(false); world.setThundering(false);
        buildQueue.clear();
        if (args[1].equalsIgnoreCase("earth")) buildMine(world, themes[0], 0, 0);
        else {
            buildSpawn(world);
            for (int i=0;i<themes.length;i++) buildMine(world, themes[i], (i%4)*220-330, (i/4)*150-150);
        }
        buildingWorld = true;
        final int total = buildQueue.size();
        final World targetWorld = world;
        sender.sendMessage(msg("Строительство запущено в отдельном мире TerraMine. Блоков в очереди: §e" + total));
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            int batch = 0;
            long deadline = System.nanoTime() + 4_000_000L;
            while (batch < 400 && System.nanoTime() < deadline && !buildQueue.isEmpty()) {
                BlockChange b = buildQueue.poll();
                b.world().getBlockAt(b.x(), b.y(), b.z()).setType(b.material(), false);
                batch++;
            }
            if (buildQueue.isEmpty()) {
                buildingWorld = false;
                task.cancel();
                sender.sendMessage(msg("Построение завершено. Изменений блоков: §e" + total));
                if (sender instanceof Player p && args[1].equalsIgnoreCase("all")) p.teleport(targetWorld.getSpawnLocation());
            }
        }, 1L, 1L);
    }

    private void setBlock(World w, int x, int y, int z, Material m) { buildQueue.add(new BlockChange(w,x,y,z,m)); }
    private void fill(World w,int x1,int y1,int z1,int x2,int y2,int z2,Material m) {
        for(int x=x1;x<=x2;x++) for(int y=y1;y<=y2;y++) for(int z=z1;z<=z2;z++) setBlock(w,x,y,z,m);
    }
    private void buildSpawn(World w) {
        int y=80;
        fill(w,-28,y,-28,28,y,28,Material.POLISHED_ANDESITE);
        fill(w,-8,y+1,-8,8,y+1,8,Material.SMOOTH_QUARTZ);
        fill(w,-3,y+2,-3,3,y+2,3,Material.SEA_LANTERN);
        for(int i=0;i<12;i++) {
            double angle=Math.PI*2*i/12;
            int x=(int)Math.round(Math.cos(angle)*21), z=(int)Math.round(Math.sin(angle)*21);
            fill(w,x-2,y+1,z-2,x+2,y+1,z+2,Material.DEEPSLATE_TILES);
            fill(w,x-1,y+2,z-1,x+1,y+4,z+1,Material.PURPUR_PILLAR);
            setBlock(w,x,y+5,z,Material.END_ROD);
        }
        w.setSpawnLocation(0,y+2,0);
    }
    private void buildMine(World w,Theme t,int ox,int oz) {
        int floor=64, x1=ox-80, x2=ox+79, z1=oz-40, z2=oz+39;
        fill(w,x1,floor,z1,x2,floor,z2,t.floor());
        for(int y=floor+1;y<=floor+40;y++) {
            for(int x=x1;x<=x2;x++) { setBlock(w,x,y,z1,t.wall()); setBlock(w,x,y,z2,t.wall()); }
            for(int z=z1;z<=z2;z++) { setBlock(w,x1,y,z,t.wall()); setBlock(w,x2,y,z,t.wall()); }
        }
        for(int x=ox-64;x<=ox+64;x+=32) {
            for(int y=floor+1;y<=floor+40;y++) { setBlock(w,x,y,z1+2,t.trim()); setBlock(w,x,y,z2-2,t.trim()); }
            for(int z=z1+2;z<=z2-2;z++) if((z-z1)%4==0) setBlock(w,x,floor+39,z,t.trim());
            setBlock(w,x,floor+38,z1+3,t.light()); setBlock(w,x,floor+38,z2-3,t.light());
        }
        if(t.name().equals("Земля")) {
            Material[] earth={Material.DIRT,Material.COARSE_DIRT,Material.SAND,Material.GRAVEL,Material.PODZOL,Material.MUD,Material.ROOTED_DIRT,Material.MYCELIUM};
            int[] weights={35,20,15,10,8,5,4,3};
            for(int x=ox-20;x<=ox+19;x++) for(int y=floor+1;y<=floor+40;y++) for(int z=oz-20;z<=oz+19;z++) {
                int roll=ThreadLocalRandom.current().nextInt(100),sum=0; Material chosen=earth[0];
                for(int i=0;i<weights.length;i++){sum+=weights[i];if(roll<sum){chosen=earth[i];break;}}
                setBlock(w,x,y,z,chosen);
            }
        } else fill(w,ox-20,floor+1,oz-20,ox+19,floor+40,oz+19,t.mine());
        fill(w,ox-22,floor+1,oz-22,ox+21,floor+1,oz+21,t.trim());
        for(int i=0;i<20;i++) {
            fill(w,ox-31+i,floor+1+i,oz-27,ox-28+i,floor+1+i,oz+27,t.trim());
            fill(w,ox+28-i,floor+1+i,oz-27,ox+31-i,floor+1+i,oz+27,t.trim());
        }
        fill(w,ox-5,floor+1,z2+1,ox+5,floor+6,z2+15,Material.AIR);
        fill(w,ox-5,floor,z2+1,ox+5,floor,z2+15,t.floor());
        for(int z=z2+1;z<=z2+15;z+=3) {
            for(int y=floor+1;y<=floor+6;y++){setBlock(w,ox-6,y,z,t.trim());setBlock(w,ox+6,y,z,t.trim());}
            fill(w,ox-6,floor+6,z,ox+6,floor+6,z,t.trim());
        }
        for(int x=x1+8;x<x2;x+=16) fill(w,x,floor+40,z1+1,x+1,floor+40,z2-1,t.trim());
        w.setBiome(ox,floor,oz,Biome.PLAINS);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMineBlock(BlockBreakEvent event) {
        Block block=event.getBlock(); World world=block.getWorld();
        if(!world.getName().equals(WORLD_NAME)) return;
        int x=block.getX(), y=block.getY(), z=block.getZ();
        int mineIndex=-1;
        for(int i=0;i<themes.length;i++) {
            int cx=(i%4)*220-330, cz=(i/4)*150-150;
            if(x>=cx-20 && x<=cx+19 && z>=cz-20 && z<=cz+19 && y>=65 && y<=104){mineIndex=i;break;}
        }
        if(mineIndex<0) return;
        Material original=block.getType();
        boolean allowed=mineIndex==0
            ? EnumSet.of(Material.DIRT,Material.COARSE_DIRT,Material.SAND,Material.GRAVEL,Material.PODZOL,Material.MUD,Material.ROOTED_DIRT,Material.MYCELIUM).contains(original)
            : original==themes[mineIndex].mine();
        if(!allowed || !logged(event.getPlayer())) return;
        if (event.getPlayer().getGameMode() == GameMode.SURVIVAL || event.getPlayer().getGameMode() == GameMode.ADVENTURE) {
            if (menu != null) menu.recordMineBlock(event.getPlayer(), original);
        }
        BlockData data=block.getBlockData().clone();
        Location location=block.getLocation();
        Bukkit.getScheduler().runTaskLater(this,()->{
            Block target=world.getBlockAt(location);
            if(target.getType()==Material.AIR) target.setBlockData(data,false);
        },6000L);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void restrictCommandsBeforeLogin(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (logged(player)) return;
        String raw = event.getMessage().trim();
        String root = raw.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (root.matches("/(?:[a-z0-9_-]+:)?(?:login|register)")) return;
        event.setCancelled(true);
        player.sendMessage(msg("Сначала войди или зарегистрируйся: §e/login§f или §e/register§f."));
    }

    private void requestConfiguredResourcePack(Player player) {
        String serverPack = Bukkit.getServer().getResourcePack();
        if (serverPack != null && !serverPack.isBlank()) return; // Paper already sends the server.properties pack.
        String url = getConfig().getString("resource-pack.url", "").trim();
        String sha1 = getConfig().getString("resource-pack.sha1", "").trim().toLowerCase(Locale.ROOT);
        if (url.isBlank()) return;
        if (!url.startsWith("https://") || !sha1.matches("[0-9a-f]{40}")) {
            getLogger().warning("Ресурс-пак не отправлен: укажи HTTPS URL и корректный SHA-1 (40 hex-символов) в config.yml.");
            return;
        }
        try {
            boolean required = getConfig().getBoolean("resource-pack.required", true);
            player.setResourcePack(url, sha1, required);
            getLogger().info("Отправлен ресурс-пак игроку " + player.getName() + (required ? " (обязательный)." : "."));
        } catch (IllegalArgumentException ex) {
            getLogger().warning("Не удалось отправить ресурс-пак: " + ex.getMessage());
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Player p=e.getPlayer(); authenticated.remove(p.getUniqueId());
        Bukkit.getScheduler().runTaskLater(this, () -> { if (p.isOnline() && !logged(p)) p.kickPlayer("Время на регистрацию или вход истекло (5 минут)."); }, 6000L);
        Bukkit.getScheduler().runTaskLater(this, () -> { if (p.isOnline()) requestConfiguredResourcePack(p); }, 40L);
        if(users.contains(p.getUniqueId().toString())) p.sendMessage(msg("Войди: §e/login <пароль>§f."));
        else p.sendMessage(msg("Создай аккаунт: §e/register <пароль> <повтор>§f."));
    }

    @EventHandler public void onResourcePackStatus(PlayerResourcePackStatusEvent event) {
        switch (event.getStatus()) {
            case SUCCESSFULLY_LOADED -> getLogger().info("Ресурс-пак TerraMine загружен игроком " + event.getPlayer().getName() + ".");
            case DECLINED -> getLogger().warning("Игрок " + event.getPlayer().getName() + " отклонил ресурс-пак TerraMine.");
            case FAILED_DOWNLOAD -> getLogger().warning("Не удалось скачать ресурс-пак TerraMine для " + event.getPlayer().getName() + ". Проверь URL и SHA-1.");
            default -> { }
        }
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
    @Override public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] args) {
        if (!admin(s)) return Collections.emptyList();
        String command = c.getName().toLowerCase(Locale.ROOT);
        if (command.equals("tmadmin")) {
            if (args.length == 1) return List.of("givecoins", "givexp", "setlevel", "unlockmine", "reset").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName).sorted().toList();
        }
        if (command.equals("tmbalance")) {
            if (args.length == 1) return List.of("set", "add", "take").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName).sorted().toList();
        }
        if (command.equals("terramine") && args.length == 1) return List.of("build");
        if (command.equals("terramine") && args.length == 2) return List.of("all", "earth");
        return Collections.emptyList();
    }
}
