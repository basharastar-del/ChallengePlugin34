package com.pvortex.wheel;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.time.Duration;
import java.util.*;

public class ChallengeWheelPlugin extends JavaPlugin implements Listener {

    private NamespacedKey wheelEntityKey;
    private World challengeWorld;
    private Location wheelCenter;
    private final List<Entity> wheelEntities = new ArrayList<>();
    private TextDisplay centerText;
    private TextDisplay headerDisplay;

    private final Set<UUID> frozenPlayers = new HashSet<>();
    private final Map<UUID, Location> returnLocations = new HashMap<>();
    private final Map<UUID, Location> finishLocations = new HashMap<>();
    private final Deque<String> recentChallenges = new ArrayDeque<>();
    private final Random random = new Random();
    private boolean isSpinning = false;

    private static final Material[] WHEEL_COLORS = {
            Material.RED_CONCRETE, Material.ORANGE_CONCRETE, Material.YELLOW_CONCRETE,
            Material.LIME_CONCRETE, Material.LIGHT_BLUE_CONCRETE, Material.PURPLE_CONCRETE,
            Material.PINK_CONCRETE, Material.CYAN_CONCRETE
    };

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.wheelEntityKey = new NamespacedKey(this, "wheel_entity");
        Bukkit.getPluginManager().registerEvents(this, this);
        createChallengeWorld();
    }

    @Override
    public void onDisable() {
        removeWheel();
    }

    private void createChallengeWorld() {
        String worldName = getConfig().getString("settings.challenge-world-name", "challenge_world");
        challengeWorld = Bukkit.getWorld(worldName);
        if (challengeWorld == null) {
            WorldCreator wc = new WorldCreator(worldName);
            wc.generator(new VoidGenerator());
            wc.environment(World.Environment.NORMAL);
            wc.generateStructures(false);
            challengeWorld = wc.createWorld();
            if (challengeWorld != null) {
                challengeWorld.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
                challengeWorld.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
                challengeWorld.setGameRule(GameRule.DO_MOB_SPAWNING, false);
                challengeWorld.setTime(6000);
            }
        }
    }

    private void spawnRealWheel(Location center) {
        removeWheel();
        this.wheelCenter = center.clone().add(0, 3.0, 0);
        World world = wheelCenter.getWorld();
        if (world == null) return;

        for (int y = -3; y <= 0; y++) {
            Block b = wheelCenter.clone().add(0, y, -1).getBlock();
            b.setType(Material.DARK_OAK_LOG);
        }
        wheelCenter.clone().add(0, 2.3, 0).getBlock().setType(Material.GOLD_BLOCK);

        double radius = 2.0;
        int segments = 12;
        for (int i = 0; i < segments; i++) {
            double angle = (2 * Math.PI * i) / segments;
            double x = Math.cos(angle) * radius;
            double y = Math.sin(angle) * radius;
            Location blockLoc = wheelCenter.clone().add(x, y, 0);

            BlockDisplay bd = (BlockDisplay) world.spawnEntity(blockLoc, EntityType.BLOCK_DISPLAY);
            bd.setBlock(WHEEL_COLORS[i % WHEEL_COLORS.length].createBlockData());
            bd.setTransformation(new Transformation(
                    new Vector3f(-0.45f, -0.45f, -0.2f),
                    new AxisAngle4f(),
                    new Vector3f(0.9f, 0.9f, 0.4f),
                    new AxisAngle4f()
            ));
            bd.getPersistentDataContainer().set(wheelEntityKey, PersistentDataType.BYTE, (byte) 1);
            wheelEntities.add(bd);
        }

        headerDisplay = (TextDisplay) world.spawnEntity(wheelCenter.clone().add(0, 3.2, 0), EntityType.TEXT_DISPLAY);
        headerDisplay.text(Component.text("CHALLENGE WHEEL").color(NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
        headerDisplay.setBillboard(Display.Billboard.CENTER);
        headerDisplay.getPersistentDataContainer().set(wheelEntityKey, PersistentDataType.BYTE, (byte) 1);
        wheelEntities.add(headerDisplay);

        centerText = (TextDisplay) world.spawnEntity(wheelCenter.clone().add(0, 0, 0.4), EntityType.TEXT_DISPLAY);
        centerText.text(Component.text("Type /wheel spin").color(NamedTextColor.WHITE));
        centerText.setBillboard(Display.Billboard.CENTER);
        centerText.getPersistentDataContainer().set(wheelEntityKey, PersistentDataType.BYTE, (byte) 1);
        wheelEntities.add(centerText);
    }

    private void removeWheel() {
        for (Entity e : wheelEntities) {
            if (e.isValid()) e.remove();
        }
        wheelEntities.clear();
        centerText = null;
        headerDisplay = null;
        wheelCenter = null;
    }

    private void spinWheel(Player player) {
        if (isSpinning) {
            player.sendMessage(Component.text("The wheel is already spinning!", NamedTextColor.RED));
            return;
        }
        if (wheelCenter == null || centerText == null || headerDisplay == null) {
            player.sendMessage(Component.text("Build the wheel first using /wheel setup", NamedTextColor.RED));
            return;
        }

        List<String> pool = getConfig().getStringList("challenges");
        if (pool.isEmpty()) {
            player.sendMessage(Component.text("Challenges list is empty in config.yml!", NamedTextColor.RED));
            return;
        }

        isSpinning = true;
        int totalTicks = Math.max(25, getConfig().getInt("settings.spin-ticks", 50));
        boolean freeze = getConfig().getBoolean("settings.freeze-player-during-spin", true);
        int preventRepeat = Math.max(0, getConfig().getInt("settings.prevent-repeat-last", 10));

        if (freeze) frozenPlayers.add(player.getUniqueId());

        new BukkitRunnable() {
            int tick = 0;

            @Override
            public void run() {
                if (tick >= totalTicks) {
                    String winner = pickChallenge(pool, preventRepeat);
                    centerText.text(Component.text(winner).color(NamedTextColor.GREEN).decorate(TextDecoration.BOLD));
                    headerDisplay.text(Component.text("WINNER!").color(NamedTextColor.AQUA).decorate(TextDecoration.BOLD));

                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
                    player.showTitle(Title.title(
                            Component.text("CHALLENGE!").color(NamedTextColor.GOLD),
                            Component.text(winner).color(NamedTextColor.AQUA),
                            Title.Times.times(Duration.ofMillis(200), Duration.ofSeconds(3), Duration.ofMillis(500))
                    ));
                    Bukkit.broadcast(Component.text(player.getName() + " rolled: " + winner, NamedTextColor.YELLOW));

                    frozenPlayers.remove(player.getUniqueId());
                    isSpinning = false;

                    handleChallengeOutcome(player, winner);
                    cancel();
                    return;
                }

                int stepDelay = (tick < totalTicks * 0.6) ? 1 : (tick < totalTicks * 0.85 ? 2 : 4);
                if (tick % stepDelay == 0) {
                    String preview = pool.get(random.nextInt(pool.size()));
                    centerText.text(Component.text(preview).color(NamedTextColor.YELLOW));
                    float pitch = 0.7f + ((float) tick / totalTicks) * 0.9f;
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, pitch);
                }
                tick++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void handleChallengeOutcome(Player player, String challenge) {
        if (challenge.startsWith("PARKOUR")) {
            buildAndTeleportParkour(player, challenge);
        } else if (challenge.startsWith("MLG")) {
            giveMLGChallenge(player, challenge);
        } else if (challenge.startsWith("ORE")) {
            player.sendMessage(Component.text("Go mine: " + challenge + " (No teleport needed!)", NamedTextColor.AQUA));
        }
    }

    private void buildAndTeleportParkour(Player player, String challengeName) {
        if (challengeWorld == null) createChallengeWorld();
        if (challengeWorld == null) {
            player.sendMessage(Component.text("Could not load challenge_world!", NamedTextColor.RED));
            return;
        }

        returnLocations.put(player.getUniqueId(), player.getLocation());

        Location origin = new Location(challengeWorld, 0, 100, 0);
        Material themeBlock = getParkourMaterial(challengeName);

        for (int x = -6; x <= 6; x++) {
            for (int y = -2; y <= 10; y++) {
                for (int z = -2; z <= 35; z++) {
                    origin.clone().add(x, y, z).getBlock().setType(Material.AIR);
                }
            }
        }

        for (int x = -2; x <= 2; x++) {
            for (int z = -1; z <= 2; z++) {
                origin.clone().add(x, -1, z).getBlock().setType(Material.EMERALD_BLOCK);
            }
        }

        int curX = 0;
        int curY = 0;
        int curZ = 4;
        for (int i = 0; i < 8; i++) {
            int gapZ = 2 + random.nextInt(2);
            int shiftX = random.nextInt(3) - 1;
            int shiftY = (random.nextBoolean() ? 1 : 0);

            curX = Math.max(-3, Math.min(3, curX + shiftX));
            curY = Math.min(4, curY + shiftY);
            curZ += gapZ;

            origin.clone().add(curX, curY, curZ).getBlock().setType(themeBlock);
        }

        Location finishPlatform = origin.clone().add(curX, curY, curZ + 3);
        for (int x = -1; x <= 1; x++) {
            for (int z = 0; z <= 2; z++) {
                finishPlatform.clone().add(x, 0, z).getBlock().setType(Material.GOLD_BLOCK);
            }
        }
        Location finishPoint = finishPlatform.clone().add(0, 1, 1);
        finishPoint.getBlock().setType(Material.LIGHT_WEIGHTED_PRESSURE_PLATE);
        finishLocations.put(player.getUniqueId(), finishPoint);

        Location spawnLoc = origin.clone().add(0.5, 0.5, 0.5);
        spawnLoc.setYaw(0);
        player.teleport(spawnLoc);
        player.sendMessage(Component.text("Teleported to " + challengeName + "! Reach the GOLD platform to return.", NamedTextColor.GREEN));
        player.sendMessage(Component.text("Type /wheel leave anytime to return.", NamedTextColor.GRAY));
    }

    private Material getParkourMaterial(String name) {
        String lower = name.toLowerCase();
        if (lower.contains("ice")) return Material.PACKED_ICE;
        if (lower.contains("nether")) return Material.NETHER_BRICKS;
        if (lower.contains("end")) return Material.END_STONE_BRICKS;
        if (lower.contains("slime")) return Material.SLIME_BLOCK;
        if (lower.contains("glass")) return Material.LIGHT_BLUE_STAINED_GLASS;
        if (lower.contains("quartz")) return Material.QUARTZ_BLOCK;
        if (lower.contains("gold")) return Material.GOLD_BLOCK;
        if (lower.contains("iron")) return Material.IRON_BLOCK;
        if (lower.contains("obsidian")) return Material.OBSIDIAN;
        if (lower.contains("snow")) return Material.SNOW_BLOCK;
        if (lower.contains("sand")) return Material.SANDSTONE;
        if (lower.contains("amethyst")) return Material.AMETHYST_BLOCK;
        if (lower.contains("deepslate")) return Material.DEEPSLATE_BRICKS;
        return Material.STONE_BRICKS;
    }

    private void giveMLGChallenge(Player player, String name) {
        Material mlgMat = Material.WATER_BUCKET;
        if (name.contains("Slime")) mlgMat = Material.SLIME_BLOCK;
        else if (name.contains("Bed")) mlgMat = Material.RED_BED;
        else if (name.contains("Scaffolding")) mlgMat = Material.SCAFFOLDING;
        else if (name.contains("Boat")) mlgMat = Material.OAK_BOAT;
        else if (name.contains("Snow")) mlgMat = Material.POWDER_SNOW_BUCKET;
        else if (name.contains("Cobweb")) mlgMat = Material.COBWEB;
        else if (name.contains("Pearl")) mlgMat = Material.ENDER_PEARL;

        player.getInventory().addItem(new ItemStack(mlgMat, 1));
        player.teleport(player.getLocation().add(0, 35, 0));
        player.sendMessage(Component.text("MLG DROP! Survive using your item!", NamedTextColor.RED).decorate(TextDecoration.BOLD));
    }

    private String pickChallenge(List<String> pool, int preventRepeat) {
        List<String> candidates = new ArrayList<>();
        for (String c : pool) {
            if (!recentChallenges.contains(c)) candidates.add(c);
        }
        if (candidates.isEmpty()) candidates.addAll(pool);
        String chosen = candidates.get(random.nextInt(candidates.size()));
        recentChallenges.addLast(chosen);
        while (recentChallenges.size() > preventRepeat) recentChallenges.removeFirst();
        return chosen;
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();

        if (frozenPlayers.contains(id)) {
            Location from = event.getFrom();
            Location to = event.getTo();
            if (from.getX() != to.getX() || from.getZ() != to.getZ()) {
                event.setTo(new Location(from.getWorld(), from.getX(), to.getY(), from.getZ(), to.getYaw(), to.getPitch()));
            }
            return;
        }

        Location finish = finishLocations.get(id);
        if (finish != null && player.getWorld().equals(finish.getWorld())) {
            if (player.getLocation().distanceSquared(finish) < 2.25) {
                finishLocations.remove(id);
                Location back = returnLocations.remove(id);
                if (back != null) player.teleport(back);
                player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
                player.sendMessage(Component.text("PARKOUR COMPLETED! Welcome back.", NamedTextColor.GREEN).decorate(TextDecoration.BOLD));
            } else if (player.getLocation().getY() < 85) {
                player.teleport(new Location(challengeWorld, 0.5, 100.5, 0.5));
                player.sendMessage(Component.text("You fell! Try again.", NamedTextColor.RED));
            }
        }
    }

    @EventHandler
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(wheelEntityKey, PersistentDataType.BYTE)) {
            event.setCancelled(true);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("wheel")) return false;
        if (args.length == 0) {
            sender.sendMessage(Component.text("Usage: /wheel <setup|spin|leave|reload|remove>", NamedTextColor.YELLOW));
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "setup" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Players only.");
                    return true;
                }
                Location inFront = player.getLocation().add(player.getLocation().getDirection().setY(0).normalize().multiply(4));
                spawnRealWheel(inFront);
                player.sendMessage(Component.text("Real 3D Challenge Wheel built! Type /wheel spin", NamedTextColor.GREEN));
            }
            case "spin" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Players only.");
                    return true;
                }
                spinWheel(player);
            }
            case "leave" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Players only.");
                    return true;
                }
                Location back = returnLocations.remove(player.getUniqueId());
                finishLocations.remove(player.getUniqueId());
                if (back != null) {
                    player.teleport(back);
                    player.sendMessage(Component.text("Returned to main world.", NamedTextColor.GREEN));
                } else {
                    player.sendMessage(Component.text("You are not in a challenge room.", NamedTextColor.GRAY));
                }
            }
            case "reload" -> {
                reloadConfig();
                sender.sendMessage(Component.text("config.yml reloaded.", NamedTextColor.GREEN));
            }
            case "remove" -> {
                removeWheel();
                sender.sendMessage(Component.text("Wheel removed.", NamedTextColor.GRAY));
            }
            default -> sender.sendMessage(Component.text("Unknown subcommand.", NamedTextColor.RED));
        }
        return true;
    }

    public static class VoidGenerator extends ChunkGenerator {
    }
}
