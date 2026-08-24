package com.example.deathreset;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class DeathResetPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private boolean enabled;
    private boolean resetting;
    private UUID resetInitiator;
    private long activeWorldPlayerTicks;
    private long activeWorldTrackingTicks;
    private final Set<UUID> hiddenSidebars = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        enabled = getConfig().getBoolean("enabled", true);
        activeWorldPlayerTicks = getConfig().getLong("active-world-player-ticks", 0L);
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("deathreset").setExecutor(this);
        getCommand("deathreset").setTabCompleter(this);
        getCommand("join").setExecutor(this);
        getCommand("lobby").setExecutor(this);
        getCommand("hide").setExecutor(this);
        getCommand("show").setExecutor(this);
        getCommand("resetseed").setExecutor(this);
        getCommand("activeworld").setExecutor(this);
        getCommand("resetcounters").setExecutor(this);
        Bukkit.getScheduler().runTaskTimer(this, this::updateLobbySidebars, 20L, 20L);
        getLogger().info("DeathReset enabled. Lobby: " + getLobbyWorldName()
                + ", active world: " + getActiveWorldName());
    }

    private String getLobbyWorldName() {
        return getConfig().getString("lobby-world", "world");
    }

    private String getActiveWorldName() {
        return getConfig().getString("active-world", "world1");
    }

    private String getNetherWorldName() {
        return "nether_" + getActiveWorldName();
    }

    private String getEndWorldName() {
        return "end_" + getActiveWorldName();
    }

    private boolean isActiveDimension(World world) {
        String worldName = world.getName();
        return worldName.equals(getActiveWorldName())
                || worldName.equals(getNetherWorldName())
                || worldName.equals(getEndWorldName());
    }

    private World generateActiveWorld() {
        long seed = ThreadLocalRandom.current().nextLong();
        boolean hardcore = true;
        try {
            World lobby = Bukkit.getWorld(getLobbyWorldName());
            if (lobby == null || !deleteAllActiveWorldFolders(lobby)) {
                return null;
            }
        } catch (IOException ex) {
            getLogger().severe("Could not remove old active dimensions: " + ex.getMessage());
            return null;
        }
        World world = Bukkit.createWorld(WorldCreator.name(getActiveWorldName())
                .seed(seed)
                .hardcore(hardcore)
                .generateStructures(getConfig().getBoolean("generate-structures", true)));
        if (world == null) return null;
        if (!createDimensions(seed, hardcore)) {
            Bukkit.unloadWorld(world, false);
            try {
                deleteRecursively(world.getWorldFolder().toPath());
            } catch (IOException ex) {
                getLogger().warning("Could not clean up incomplete active world: " + ex.getMessage());
            }
            return null;
        }
        if (hardcore) world.setDifficulty(Difficulty.HARD);
        activeWorldPlayerTicks = 0L;
        activeWorldTrackingTicks = 0L;
        getConfig().set("last-seed", seed);
        getConfig().set("active-world-player-ticks", 0L);
        getConfig().set("last-active-world-locations", null);
        saveConfig();
        return world;
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        if (!enabled || resetting) return;
        if (!isActiveDimension(event.getEntity().getWorld())) return;

        // Let death and respawn processing finish before unloading world1.
        Bukkit.getScheduler().runTaskLater(this,
            () -> resetWorld("player death: " + event.getEntity().getName(), event.getEntity().getUniqueId()), 2L);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        World lobby = Bukkit.getWorld(getLobbyWorldName());
        if (lobby == null) return;
        if (isActiveDimension(event.getPlayer().getWorld()) || resetting) {
            event.setRespawnLocation(lobby.getSpawnLocation());
            Bukkit.getScheduler().runTask(this, () -> clearPlayerState(event.getPlayer()));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        World lobby = Bukkit.getWorld(getLobbyWorldName());
        if (lobby == null) return;
        Bukkit.getScheduler().runTask(this, () -> {
            Player player = event.getPlayer();
            player.teleport(lobby.getSpawnLocation());
            player.saveData();
            updateLobbySidebar(player);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPortal(PlayerPortalEvent event) {
        World fromWorld = event.getFrom().getWorld();
        if (fromWorld == null) return;

        World destination;
        Location from = event.getFrom();
        double coordinateScale = 1.0;
        if (fromWorld.getName().equals(getActiveWorldName())) {
            if (event.getCause() == TeleportCause.NETHER_PORTAL) {
                destination = getOrCreateDimension(getNetherWorldName(), World.Environment.NETHER);
                coordinateScale = 1.0 / 8.0;
            } else if (event.getCause() == TeleportCause.END_PORTAL) {
                destination = getOrCreateDimension(getEndWorldName(), World.Environment.THE_END);
            } else {
                return;
            }
        } else if (fromWorld.getName().equals(getNetherWorldName())) {
            destination = Bukkit.getWorld(getActiveWorldName());
            coordinateScale = 8.0;
        } else if (fromWorld.getName().equals(getEndWorldName())) {
            destination = Bukkit.getWorld(getActiveWorldName());
        } else {
            return;
        }

        if (destination != null) {
            event.setTo(new Location(destination, from.getX() * coordinateScale, from.getY(),
                from.getZ() * coordinateScale,
                    from.getYaw(), from.getPitch()));
        }
    }

    private World getOrCreateDimension(String worldName, World.Environment environment) {
        World dimension = Bukkit.getWorld(worldName);
        if (dimension != null) return dimension;
        World active = Bukkit.getWorld(getActiveWorldName());
        if (active == null) return null;
        long seed = getConfig().contains("last-seed")
                ? getConfig().getLong("last-seed") : active.getSeed();
        return Bukkit.createWorld(WorldCreator.name(worldName)
                .environment(environment)
                .seed(seed)
                .hardcore(true)
                .generateStructures(getConfig().getBoolean("generate-structures", true)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // Keep inventory and player state across disconnects and server restarts.
        saveLastActiveWorldLocation(event.getPlayer());
        event.getPlayer().saveData();
    }

    private void updateLobbySidebars() {
        trackActiveWorldTime();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getWorld().getName().equals(getLobbyWorldName())
                    && !hiddenSidebars.contains(player.getUniqueId())) {
                updateLobbySidebar(player);
            }
        }
    }

    private void trackActiveWorldTime() {
        boolean playerInActiveWorld = Bukkit.getOnlinePlayers().stream()
                .anyMatch(player -> isActiveDimension(player.getWorld()));
        if (!playerInActiveWorld) return;
        activeWorldPlayerTicks += 20L;
        activeWorldTrackingTicks += 20L;
        if (activeWorldTrackingTicks >= 1200L) {
            getConfig().set("active-world-player-ticks", activeWorldPlayerTicks);
            saveConfig();
            activeWorldTrackingTicks = 0L;
        }
    }

    private void updateLobbySidebar(Player player) {
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null) return;
        Scoreboard scoreboard = manager.getNewScoreboard();
        Objective objective = scoreboard.registerNewObjective("deathreset", "dummy", ChatColor.GOLD + "DragonfirePeaks.us");
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);
        objective.getScore(ChatColor.AQUA + "Resets: " + ChatColor.WHITE
            + getConfig().getInt("reset-count", 0)).setScore(7);
        objective.getScore(ChatColor.GREEN + "Deaths: " + ChatColor.WHITE
            + getPlayerResetCount(player.getUniqueId())).setScore(6);
        objective.getScore(ChatColor.LIGHT_PURPLE + "Days: " + ChatColor.WHITE
            + (activeWorldPlayerTicks / 24000L)).setScore(5);
        objective.getScore(ChatColor.AQUA + "/join").setScore(4);
        objective.getScore(ChatColor.BLUE + "/lobby").setScore(3);
        objective.getScore(ChatColor.RED + "/resetseed").setScore(2);
        objective.getScore(ChatColor.GOLD + "/hide ").setScore(1);
        hideScoreNumbers(objective);
        player.setScoreboard(scoreboard);
    }

    private void hideScoreNumbers(Objective objective) {
        try {
            Class<?> numberFormatClass = Class.forName("org.bukkit.scoreboard.NumberFormat");
            Object blank = numberFormatClass.getMethod("blank").invoke(null);
            objective.getClass().getMethod("setNumberFormat", numberFormatClass).invoke(objective, blank);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void hideSidebar(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(color("&eOnly players can use this command."));
            return;
        }
        if (player.hasPermission("deathreset.admin")) {
            sender.sendMessage(color("&eThis command is for non-OP players."));
            return;
        }
        if (hiddenSidebars.remove(player.getUniqueId())) {
            updateLobbySidebar(player);
            sender.sendMessage(color("&aThe sidebar has been shown."));
            return;
        }
        hiddenSidebars.add(player.getUniqueId());
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager != null) player.setScoreboard(manager.getNewScoreboard());
        sender.sendMessage(color("&7The sidebar has been hidden."));
    }

    private void showSidebar(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(color("&eOnly players can use this command."));
            return;
        }
        if (player.hasPermission("deathreset.admin")) {
            sender.sendMessage(color("&eThis command is for non-OP players."));
            return;
        }
        hiddenSidebars.remove(player.getUniqueId());
        updateLobbySidebar(player);
        sender.sendMessage(color("&aThe sidebar has been shown."));
    }

    private int getPlayerResetCount(UUID playerId) {
        return getConfig().getInt("player-reset-counts." + playerId, 0);
    }

    private void recordReset() {
        getConfig().set("reset-count", getConfig().getInt("reset-count", 0) + 1);
        if (resetInitiator != null) {
            String path = "player-reset-counts." + resetInitiator;
            getConfig().set(path, getConfig().getInt(path, 0) + 1);
        }
        saveConfig();
        resetInitiator = null;
    }

    private void resetCounters(CommandSender sender) {
        getConfig().set("reset-count", 0);
        getConfig().set("player-reset-counts", null);
        saveConfig();
        updateLobbySidebars();
        sender.sendMessage(color("&aAll reset counters have been cleared."));
    }

    private void resetWorld(String reason) {
        resetWorld(reason, null);
    }

    private void resetWorld(String reason, UUID initiator) {
        if (resetting) return;
        resetting = true;
        resetInitiator = initiator;
        World oldWorld = Bukkit.getWorld(getActiveWorldName());
        if (oldWorld == Bukkit.getWorld(getLobbyWorldName())) oldWorld = null;
        if (oldWorld == null && Bukkit.getWorld(getLobbyWorldName()) == null) {
            getLogger().severe("Lobby world does not exist: " + getLobbyWorldName());
            resetting = false;
            return;
        }

        Bukkit.broadcastMessage(color(getConfig().getString("messages.reset-start", "&cResetting world...")));
        World lobby = Bukkit.getWorld(getLobbyWorldName());
        if (lobby == null) {
            getLogger().severe("Lobby world does not exist: " + getLobbyWorldName());
            resetting = false;
            return;
        }

        movePlayersToLobby(lobby);

        final World activeWorld = oldWorld;
        final World lobbyWorld = lobby;
        // Give teleports time to finish, then retry unload if Bukkit still sees players there.
        Bukkit.getScheduler().runTaskLater(this, () -> unloadAndGenerate(activeWorld, lobbyWorld, 0), 5L);
    }

    private void unloadAndGenerate(World activeWorld, World lobbyWorld, int attempt) {
        if (activeWorld != null) {
            movePlayersToLobby(lobbyWorld);
            if (!activeWorld.getPlayers().isEmpty() && attempt < 12) {
                Bukkit.getScheduler().runTaskLater(this,
                        () -> unloadAndGenerate(activeWorld, lobbyWorld, attempt + 1), 5L);
                return;
            }
            if (!activeWorld.getPlayers().isEmpty() || !Bukkit.unloadWorld(activeWorld, true)) {
                getLogger().severe("Could not unload active world " + activeWorld.getName()
                        + " after " + attempt + " retries. Reset aborted.");
                resetting = false;
                return;
            }
            try {
                deleteRecursively(activeWorld.getWorldFolder().toPath());
            } catch (IOException ex) {
                getLogger().severe("Failed to delete old world1: " + ex.getMessage());
                resetting = false;
                return;
            }
        }

        try {
            if (!deleteAllActiveWorldFolders(lobbyWorld)) {
                if (attempt < 12) {
                    getLogger().warning("Active dimensions are still unloading; retrying in 5 ticks.");
                    Bukkit.getScheduler().runTaskLater(this,
                            () -> unloadAndGenerate(null, lobbyWorld, attempt + 1), 5L);
                } else {
                    getLogger().severe("Could not fully remove nether_world1 and end_world1 after 12 retries. Reset aborted.");
                    resetting = false;
                }
                return;
            }
            getLogger().info("Verified old world1 and active dimensions removed; creating a fresh run.");
        } catch (IOException ex) {
            getLogger().severe("Failed to delete old world: " + ex.getMessage());
            resetting = false;
            return;
        }

        long seed = ThreadLocalRandom.current().nextLong();
            boolean hardcore = true;
        boolean structures = getConfig().getBoolean("generate-structures", true);

        WorldCreator creator = WorldCreator.name(getActiveWorldName())
                .seed(seed)
                .hardcore(hardcore)
                .generateStructures(structures);

        World newWorld = Bukkit.createWorld(creator);
        if (newWorld == null) {
            getLogger().severe("Failed to create replacement world.");
            resetting = false;
            return;
        }

        if (!createDimensions(seed, hardcore)) {
            Bukkit.unloadWorld(newWorld, false);
            getLogger().severe("Failed to create Nether and End dimensions for " + getActiveWorldName() + ".");
            resetting = false;
            return;
        }

        if (hardcore) newWorld.setDifficulty(Difficulty.HARD);

        getConfig().set("last-seed", seed);
        activeWorldPlayerTicks = 0L;
        activeWorldTrackingTicks = 0L;
        getConfig().set("active-world-player-ticks", 0L);
        getConfig().set("last-active-world-locations", null);
        saveConfig();
        recordReset();
        broadcastResetComplete(seed);
        getLogger().info("World reset complete. New seed: " + seed);
        resetting = false;
    }

    private boolean createDimensions(long seed, boolean hardcore) {
        World nether = Bukkit.createWorld(WorldCreator.name(getNetherWorldName())
                .environment(World.Environment.NETHER)
                .seed(seed)
                .hardcore(hardcore)
                .generateStructures(getConfig().getBoolean("generate-structures", true)));
        World end = Bukkit.createWorld(WorldCreator.name(getEndWorldName())
                .environment(World.Environment.THE_END)
                .seed(seed)
                .hardcore(hardcore)
                .generateStructures(getConfig().getBoolean("generate-structures", true)));
        if (nether != null && end != null) {
            nether.setDifficulty(Difficulty.HARD);
            end.setDifficulty(Difficulty.HARD);
            return true;
        }
        if (nether != null) Bukkit.unloadWorld(nether, false);
        if (end != null) Bukkit.unloadWorld(end, false);
        try {
            deleteRecursively(Bukkit.getWorldContainer().toPath().resolve(getNetherWorldName()));
            deleteRecursively(Bukkit.getWorldContainer().toPath().resolve(getEndWorldName()));
        } catch (IOException ex) {
            getLogger().warning("Could not clean up incomplete dimensions: " + ex.getMessage());
        }
        return false;
    }

    private boolean unloadAndDeleteDimension(String worldName) throws IOException {
        World dimension = Bukkit.getWorld(worldName);
        if (dimension != null && !Bukkit.unloadWorld(dimension, true)) {
            getLogger().warning("Could not unload dimension " + worldName + ".");
            return false;
        }
        deleteRecursively(Bukkit.getWorldContainer().toPath().resolve(worldName));
        return true;
    }

    private boolean deleteAllActiveWorldFolders(World lobby) throws IOException {
        if (Bukkit.getWorld(getActiveWorldName()) != null) {
            getLogger().warning("Active world is still loaded and cannot be deleted yet.");
            return false;
        }
        Path activeFolder = Bukkit.getWorldContainer().toPath().resolve(getActiveWorldName());
        deletePlayerData(activeFolder);
        deleteRecursively(activeFolder);
        if (Files.exists(activeFolder)) {
            getLogger().warning("Active world folder still exists after deletion: " + getActiveWorldName());
            return false;
        }
        String[] dimensionNames = {
                getNetherWorldName(),
                getEndWorldName()
        };
        for (String dimensionName : dimensionNames) {
            World dimension = Bukkit.getWorld(dimensionName);
            Path dimensionFolder = dimension == null
                    ? Bukkit.getWorldContainer().toPath().resolve(dimensionName)
                    : dimension.getWorldFolder().toPath();
            if (dimension != null) {
                for (Player player : new ArrayList<>(dimension.getPlayers())) {
                    player.teleport(lobby.getSpawnLocation());
                }
                if (!dimension.getPlayers().isEmpty() || !Bukkit.unloadWorld(dimension, true)) {
                    getLogger().warning("Could not unload " + dimensionName + " yet.");
                    return false;
                }
            }
            getLogger().info("Deleting dimension data at " + dimensionFolder + ".");
            deletePlayerData(dimensionFolder);
            deleteRecursively(dimensionFolder);
            if (Files.exists(dimensionFolder)) {
                getLogger().warning("Dimension folder still exists after deletion: " + dimensionName);
                return false;
            }
            getLogger().info("Removed old dimension " + dimensionName + ".");
        }
        return true;
    }

    private void deletePlayerData(Path worldFolder) throws IOException {
        Path playerData = worldFolder.resolve("playerdata");
        if (Files.exists(playerData)) {
            deleteRecursively(playerData);
            getLogger().info("Removed playerdata from " + worldFolder.getFileName() + ".");
        }
    }

    private void movePlayersToLobby(World lobby) {
        for (Player player : new ArrayList<>(Bukkit.getOnlinePlayers())) {
            saveLastActiveWorldLocation(player);
            player.teleport(lobby.getSpawnLocation());
            clearPlayerState(player);
            player.saveData();
        }
    }

    private void saveLastActiveWorldLocation(Player player) {
        if (!player.getWorld().getName().equals(getActiveWorldName())) return;
        String path = "last-active-world-locations." + player.getUniqueId();
        Location location = player.getLocation();
        getConfig().set(path + ".seed", player.getWorld().getSeed());
        getConfig().set(path + ".world", player.getWorld().getName());
        getConfig().set(path + ".x", location.getX());
        getConfig().set(path + ".y", location.getY());
        getConfig().set(path + ".z", location.getZ());
        getConfig().set(path + ".yaw", location.getYaw());
        getConfig().set(path + ".pitch", location.getPitch());
        saveConfig();
    }

    private Location getLastActiveWorldLocation(Player player, World active) {
        String path = "last-active-world-locations." + player.getUniqueId();
        if (!getConfig().contains(path) || getConfig().getLong(path + ".seed") != active.getSeed()
                || !active.getName().equals(getConfig().getString(path + ".world"))) {
            return null;
        }
        return new Location(active,
                getConfig().getDouble(path + ".x"),
                getConfig().getDouble(path + ".y"),
                getConfig().getDouble(path + ".z"),
                (float) getConfig().getDouble(path + ".yaw"),
                (float) getConfig().getDouble(path + ".pitch"));
    }

    private boolean sendPlayerToLobby(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(color("&eOnly players can use this command."));
            return true;
        }
        World lobby = Bukkit.getWorld(getLobbyWorldName());
        if (lobby == null) {
            sender.sendMessage(color("&cThe lobby world is not available."));
            return true;
        }
        saveLastActiveWorldLocation(player);
        player.teleport(lobby.getSpawnLocation());
        player.saveData();
        sender.sendMessage(color("&aYou have been sent to the lobby."));
        return true;
    }

    private void showActiveWorld(CommandSender sender) {
        sender.sendMessage(color("&6DeathReset active-world debug:"));
        sender.sendMessage(worldStatus("overworld", getLobbyWorldName()));
        sender.sendMessage(worldStatus("the_nether", "world_nether"));
        sender.sendMessage(worldStatus("the_end", "world_the_end"));
        sender.sendMessage(worldStatus(getActiveWorldName()));
        sender.sendMessage(worldStatus(getNetherWorldName()));
        sender.sendMessage(worldStatus(getEndWorldName()));
        sender.sendMessage(color("&7Resetting: &f" + resetting));
    }

    private void broadcastResetComplete(long seed) {
        Bukkit.broadcastMessage(color("&aWorld Reset Complete"));
    }

    private String worldStatus(String worldName) {
        return worldStatus(worldName, worldName);
    }

    private String worldStatus(String label, String worldName) {
        World world = Bukkit.getWorld(worldName);
        if (world == null) return color("&7" + label + " (&f" + worldName + "&7): &cunloaded");
        String seed = getConfig().contains("last-seed")
            ? Long.toString(getConfig().getLong("last-seed")) : "unknown";
        return color("&7" + label + " (&f" + worldName + "&7): &aloaded &7reset-seed=&f" + seed
                + " &7players=&f" + world.getPlayers().size());
    }

    private void clearPlayerState(Player player) {
        player.getInventory().clear();
        player.getInventory().setArmorContents(null);
        player.getInventory().setExtraContents(null);
        player.setExp(0f);
        player.setLevel(0);
        player.setTotalExperience(0);
        player.setSaturation(0f);
        player.setExhaustion(0f);
        player.setFireTicks(0);
        player.setGameMode(GameMode.SURVIVAL);
    }

    private void clearPersistentPlayerData() {
        File playerData = new File(Bukkit.getWorldContainer(), getActiveWorldName() + File.separator + "playerdata");
        if (!playerData.isDirectory()) return;
        File[] files = playerData.listFiles((dir, name) -> name.endsWith(".dat") || name.endsWith(".dat_old"));
        if (files == null) return;
        for (File file : files) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException ex) {
                getLogger().warning("Could not delete playerdata " + file.getName() + ": " + ex.getMessage());
            }
        }
    }

    private void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ex) {
                    throw new DeleteException(ex);
                }
            });
        } catch (DeleteException ex) {
            throw ex.cause;
        }
    }

    private static final class DeleteException extends RuntimeException {
        private final IOException cause;
        private DeleteException(IOException cause) { this.cause = cause; }
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("lobby")) {
            return sendPlayerToLobby(sender);
        }
        if (command.getName().equalsIgnoreCase("hide")) {
            hideSidebar(sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("show")) {
            showSidebar(sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("activeworld")) {
            if (!sender.hasPermission("deathreset.admin")) {
                sender.sendMessage(color(getConfig().getString("messages.no-permission", "&cYou do not have permission.")));
                return true;
            }
            showActiveWorld(sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("resetcounters")) {
            if (!sender.hasPermission("deathreset.admin")) {
                sender.sendMessage(color(getConfig().getString("messages.no-permission", "&cYou do not have permission.")));
                return true;
            }
            resetCounters(sender);
            return true;
        }
        if (command.getName().equalsIgnoreCase("resetseed")) {
            resetWorld("resetseed command by " + sender.getName(),
                    sender instanceof Player player ? player.getUniqueId() : null);
            return true;
        }
        if (command.getName().equalsIgnoreCase("join")
            || (args.length > 0 && args[0].equalsIgnoreCase("join"))) {
            World active = Bukkit.getWorld(getActiveWorldName());
            if (active == null) {
                if (resetting) {
                    sender.sendMessage(color("&eThe new world is still generating. Please wait for the completion message."));
                } else {
                    sender.sendMessage(color(getConfig().getString("messages.join-start", "&eJoining new world, please hold...")));
                    active = generateActiveWorld();
                    if (active == null) {
                        sender.sendMessage(color("&cThe new world could not be generated."));
                        return true;
                    }
                        broadcastResetComplete(active.getSeed());
                }
            }
            if (active != null && sender instanceof Player player) {
                Location lastLocation = getLastActiveWorldLocation(player, active);
                player.setFoodLevel(20);
                player.setSaturation(0f);
                player.setExhaustion(0f);
                player.teleport(lastLocation == null ? active.getSpawnLocation() : lastLocation);
                sender.sendMessage(color("&aJoined Active World"));
            } else if (active != null) {
                sender.sendMessage(color("&eOnly players can join the world."));
            }
            return true;
        }
        if (!sender.hasPermission("deathreset.admin")) {
            sender.sendMessage(color(getConfig().getString("messages.no-permission", "&cNo permission.")));
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            World world = Bukkit.getWorld(getActiveWorldName());
            sender.sendMessage(color("&6DeathReset &7status:"));
            sender.sendMessage(color("&7Lobby: &f" + getLobbyWorldName()));
            sender.sendMessage(color("&7Active world: &f" + getActiveWorldName()));
            sender.sendMessage(color("&7Enabled: &f" + enabled));
            sender.sendMessage(color("&7Hardcore replacement: &f" + getConfig().getBoolean("hardcore", true)));
            sender.sendMessage(color("&7Current seed: &f" + (world == null ? "not generated" : world.getSeed())));
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "reset" -> resetWorld("manual command by " + sender.getName(),
                sender instanceof Player player ? player.getUniqueId() : null);
            case "resetseed" -> resetWorld("resetseed command by " + sender.getName(),
                sender instanceof Player player ? player.getUniqueId() : null);
            case "enable" -> { enabled = true; getConfig().set("enabled", true); saveConfig(); sender.sendMessage(color("&aDeathReset enabled.")); }
            case "disable" -> { enabled = false; getConfig().set("enabled", false); saveConfig(); sender.sendMessage(color("&eDeathReset disabled.")); }
            case "reload" -> { reloadConfig(); enabled = getConfig().getBoolean("enabled", true); sender.sendMessage(color("&aDeathReset configuration reloaded.")); }
            default -> sender.sendMessage(color("&eUsage: /deathreset <status|reset|resetseed|join|enable|disable|reload>"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            return List.of("status", "reset", "resetseed", "join", "enable", "disable", "reload").stream()
                    .filter(s -> s.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
