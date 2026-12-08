package ru.terramine.core;

import org.bukkit.*;
import org.bukkit.block.Biome;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;

/** Builds a NEW TerraMine world; it never edits the server's existing world. */
public final class TerraMineCore extends JavaPlugin implements CommandExecutor, Listener {
    private static final String WORLD_NAME = "TerraMine";
    private final Queue<BlockChange> queue = new ArrayDeque<>();
    private boolean building = false;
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
        Objects.requireNonNull(getCommand("terramine")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("TerraMineCore готов. Новая карта создаётся командой /terramine build all");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("terramine.admin")) { sender.sendMessage("§cНедостаточно прав."); return true; }
        if (args.length < 2 || !args[0].equalsIgnoreCase("build")) {
            sender.sendMessage("§eИспользование: /terramine build <all|earth>"); return true;
        }
        if (building) { sender.sendMessage("§cПостроение уже выполняется."); return true; }
        World world = Bukkit.getWorld(WORLD_NAME);
        if (world == null) {
            WorldCreator creator = new WorldCreator(WORLD_NAME).environment(World.Environment.NORMAL);
            creator.generateStructures(false);
            world = Bukkit.createWorld(creator);
        }
        if (world == null) { sender.sendMessage("§cНе удалось создать мир TerraMine."); return true; }
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setTime(6000); world.setStorm(false); world.setThundering(false);
        queue.clear();
        if (args[1].equalsIgnoreCase("earth")) buildMine(world, themes[0], 0, 0);
        else if (args[1].equalsIgnoreCase("all")) {
            buildSpawn(world);
            for (int i=0;i<themes.length;i++) buildMine(world, themes[i], (i%4)*220-330, (i/4)*150-150);
        } else { sender.sendMessage("§cВыбери all или earth."); return true; }
        building = true;
        sender.sendMessage("§aПостроение запущено в отдельном мире §fTerraMine§a. Очередь блоков: §f"+queue.size());
        final int total = queue.size();
        final World targetWorld = world;
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            int batch = 0;
            while (batch < 3500 && !queue.isEmpty()) { BlockChange b=queue.poll(); b.world().getBlockAt(b.x(),b.y(),b.z()).setType(b.material(), false); batch++; }
            if (queue.isEmpty()) {
                building=false; task.cancel();
                sender.sendMessage("§aГотово! Построено изменений блоков: §f"+total+"§a. Существующий мир не затронут.");
                if (sender instanceof Player p && args[1].equalsIgnoreCase("all")) p.teleport(targetWorld.getSpawnLocation());
            }
        }, 1L, 1L);
        return true;
    }

    private void set(World w,int x,int y,int z,Material m){ queue.add(new BlockChange(w,x,y,z,m)); }
    private void fill(World w,int x1,int y1,int z1,int x2,int y2,int z2,Material m){
        for(int x=x1;x<=x2;x++) for(int y=y1;y<=y2;y++) for(int z=z1;z<=z2;z++) set(w,x,y,z,m);
    }
    private void buildSpawn(World w) {
        int y=80; fill(w,-28,y,-28,28,y,28,Material.POLISHED_ANDESITE);
        fill(w,-8,y+1,-8,8,y+1,8,Material.SMOOTH_QUARTZ);
        fill(w,-3,y+2,-3,3,y+2,3,Material.SEA_LANTERN);
        for(int i=0;i<12;i++){ double a=Math.PI*2*i/12; int x=(int)Math.round(Math.cos(a)*21), z=(int)Math.round(Math.sin(a)*21);
            fill(w,x-2,y+1,z-2,x+2,y+1,z+2,Material.DEEPSLATE_TILES);
            fill(w,x-1,y+2,z-1,x+1,y+4,z+1,Material.PURPUR_PILLAR);
            set(w,x,y+5,z,Material.END_ROD);
        }
        w.setSpawnLocation(0,y+2,0);
    }
    private void buildMine(World w,Theme t,int ox,int oz) {
        int floor=64, x1=ox-80, x2=ox+79, z1=oz-40, z2=oz+39;
        fill(w,x1,floor,z1,x2,floor,z2,t.floor());
        // 40-block-high hall perimeter, with a clear open interior.
        for(int y=floor+1;y<=floor+40;y++){
            for(int x=x1;x<=x2;x+=1){ set(w,x,y,z1,t.wall()); set(w,x,y,z2,t.wall()); }
            for(int z=z1;z<=z2;z+=1){ set(w,x1,y,z,t.wall()); set(w,x2,y,z,t.wall()); }
        }
        // Four grand arches/columns along each long side.
        for(int x=ox-64;x<=ox+64;x+=32){
            for(int y=floor+1;y<=floor+40;y++){ set(w,x,y,z1+2,t.trim()); set(w,x,y,z2-2,t.trim()); }
            for(int z=z1+2;z<=z2-2;z++){ if((z-z1)%4==0) set(w,x,floor+39,z,t.trim()); }
            set(w,x,floor+38,z1+3,t.light()); set(w,x,floor+38,z2-3,t.light());
        }
        // Central 40x40x40 shaft with themed block material and safe access rim.
        if (t.name().equals("Земля")) {
            Material[] earth = {Material.DIRT, Material.COARSE_DIRT, Material.SAND, Material.GRAVEL, Material.PODZOL, Material.MUD, Material.ROOTED_DIRT, Material.MYCELIUM};
            int[] weights = {35,20,15,10,8,5,4,3};
            for (int x=ox-20;x<=ox+19;x++) for (int y=floor+1;y<=floor+40;y++) for (int z=oz-20;z<=oz+19;z++) {
                int roll=ThreadLocalRandom.current().nextInt(100), sum=0; Material chosen=earth[0];
                for(int i=0;i<weights.length;i++){sum+=weights[i]; if(roll<sum){chosen=earth[i];break;}}
                set(w,x,y,z,chosen);
            }
        } else fill(w,ox-20,floor+1,oz-20,ox+19,floor+40,oz+19,t.mine());
        fill(w,ox-22,floor+1,oz-22,ox+21,floor+1,oz+21,t.trim());
        // Side stair runs, two broad stepped approaches.
        for(int i=0;i<20;i++){
            fill(w,ox-31+i,floor+1+i,oz-27,ox-28+i,floor+1+i,oz+27,t.trim());
            fill(w,ox+28-i,floor+1+i,oz-27,ox+31-i,floor+1+i,oz+27,t.trim());
        }
        // Entrance corridor, 15 blocks long, aligned to the south wall.
        fill(w,ox-5,floor+1,z2+1,ox+5,floor+6,z2+15,Material.AIR);
        fill(w,ox-5,floor,z2+1,ox+5,floor,z2+15,t.floor());
        for(int z=z2+1;z<=z2+15;z+=3){ for(int y=floor+1;y<=floor+6;y++){set(w,ox-6,y,z,t.trim());set(w,ox+6,y,z,t.trim());} fill(w,ox-6,floor+6,z,ox+6,floor+6,z,t.trim()); }
        // Decorative high ceiling ribs.
        for(int x=x1+8;x<x2;x+=16) fill(w,x,floor+40,z1+1,x+1,floor+40,z2-1,t.trim());
        w.setBiome(ox, floor, oz, Biome.PLAINS);
    }
    @EventHandler(ignoreCancelled = true)
    public void onMineBlock(BlockBreakEvent event) {
        Block block = event.getBlock(); World world = block.getWorld();
        if (!world.getName().equals(WORLD_NAME)) return;
        int x=block.getX(), y=block.getY(), z=block.getZ();
        int mineIndex=-1, centerX=0, centerZ=0;
        for(int i=0;i<themes.length;i++) {
            int cx=(i%4)*220-330, cz=(i/4)*150-150;
            if(x>=cx-20 && x<=cx+19 && z>=cz-20 && z<=cz+19 && y>=65 && y<=104){mineIndex=i;centerX=cx;centerZ=cz;break;}
        }
        if(mineIndex<0) return;
        Material original=block.getType();
        boolean allowed = mineIndex==0
            ? EnumSet.of(Material.DIRT,Material.COARSE_DIRT,Material.SAND,Material.GRAVEL,Material.PODZOL,Material.MUD,Material.ROOTED_DIRT,Material.MYCELIUM).contains(original)
            : original==themes[mineIndex].mine();
        if(!allowed) return;
        BlockData data=block.getBlockData().clone();
        Location location=block.getLocation();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Block target=world.getBlockAt(location);
            if(target.getType()==Material.AIR) target.setBlockData(data,false);
        }, 6000L);
    }

}
