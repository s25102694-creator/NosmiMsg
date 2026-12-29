package ru.nosmiworld.nosmimsg;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class NosmiMsg extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {

    private final MiniMessage mm = MiniMessage.miniMessage();
    private final Map<UUID, UUID> lastMessaged = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> toggledOff = ConcurrentHashMap.newKeySet();
    private final Set<UUID> socialSpy = ConcurrentHashMap.newKeySet();

    private static final Set<String> MSG_COMMANDS = Set.of(
            "m", "msg", "tell", "w", "whisper", "pm",
            "emsg", "etell", "ewhisper", "essentials:msg", "essentials:tell", "essentials:w", "essentials:m"
    );

    private static final Set<String> REPLY_COMMANDS = Set.of(
            "r", "reply", "ereply", "essentials:r", "essentials:reply"
    );

    @Override
    public void onEnable() {
        saveDefaultConfig();
        registerCommands();
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("NosmiMsg успешно запущен на Nosmiworld!");
    }

    private void registerCommands() {
        String[] cmds = {"msg", "reply", "msgtoggle", "socialspy", "nosmimsg"};
        for (String cmd : cmds) {
            if (getCommand(cmd) != null) {
                getCommand(cmd).setExecutor(this);
                getCommand(cmd).setTabCompleter(this);
            }
        }
    }

    // Жёсткий перехват команд до EssentialsX и других плагинов
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPreprocess(PlayerCommandPreprocessEvent event) {
        if (!getConfig().getBoolean("settings.override-essentials", true)) return;

        String raw = event.getMessage().trim();
        if (!raw.startsWith("/")) return;

        String withoutSlash = raw.substring(1);
        String[] split = withoutSlash.split("\\s+", 2);
        String label = split[0].toLowerCase(Locale.ROOT);
        String rest = split.length > 1 ? split[1] : "";

        if (MSG_COMMANDS.contains(label)) {
            event.setCancelled(true);
            String[] args = rest.isEmpty() ? new String[0] : rest.split("\\s+");
            handleMsg(event.getPlayer(), args);
        } else if (REPLY_COMMANDS.contains(label)) {
            event.setCancelled(true);
            String[] args = rest.isEmpty() ? new String[0] : rest.split("\\s+");
            handleReply(event.getPlayer(), args);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        cooldowns.remove(uuid);
        if (getConfig().getBoolean("settings.clear-reply-on-quit", false)) {
            lastMessaged.remove(uuid);
            lastMessaged.values().removeIf(val -> val.equals(uuid));
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);

        if (name.equals("nosmimsg")) {
            if (!sender.hasPermission("nosmimsg.admin")) return true;
            reloadConfig();
            sendRaw(sender, "messages.reloaded");
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("Команда доступна только игрокам.");
            return true;
        }

        switch (name) {
            case "msg" -> handleMsg(player, args);
            case "reply" -> handleReply(player, args);
            case "msgtoggle" -> {
                if (toggledOff.remove(player.getUniqueId())) {
                    sendRaw(player, "messages.toggle-on");
                    playSound(player, "sounds.send");
                } else {
                    toggledOff.add(player.getUniqueId());
                    sendRaw(player, "messages.toggle-off");
                    playSound(player, "sounds.error");
                }
            }
            case "socialspy" -> {
                if (!player.hasPermission("nosmimsg.spy")) return true;
                if (socialSpy.remove(player.getUniqueId())) {
                    sendRaw(player, "messages.spy-off");
                } else {
                    socialSpy.add(player.getUniqueId());
                    sendRaw(player, "messages.spy-on");
                }
            }
        }
        return true;
    }

    private void handleMsg(Player sender, String[] args) {
        if (args.length < 2) {
            sendRaw(sender, "messages.usage-msg");
            playSound(sender, "sounds.error");
            return;
        }

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            target = Bukkit.getPlayer(args[0]);
        }

        if (target == null || !target.isOnline() || !sender.canSee(target)) {
            String msg = getConfig().getString("messages.player-not-found", "<red>Игрок не найден.");
            sender.sendMessage(mm.deserialize(msg, Placeholder.unparsed("target", args[0])));
            playSound(sender, "sounds.error");
            return;
        }

        String text = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        deliverMessage(sender, target, text);
    }

    private void handleReply(Player sender, String[] args) {
        if (args.length < 1) {
            sendRaw(sender, "messages.usage-reply");
            playSound(sender, "sounds.error");
            return;
        }

        UUID targetId = lastMessaged.get(sender.getUniqueId());
        if (targetId == null) {
            sendRaw(sender, "messages.no-reply-target");
            playSound(sender, "sounds.error");
            return;
        }

        Player target = Bukkit.getPlayer(targetId);
        if (target == null || !target.isOnline() || !sender.canSee(target)) {
            sendRaw(sender, "messages.no-reply-target");
            playSound(sender, "sounds.error");
            return;
        }

        String text = String.join(" ", args);
        deliverMessage(sender, target, text);
    }

    private void deliverMessage(Player sender, Player target, String message) {
        if (sender.getUniqueId().equals(target.getUniqueId())) {
            sendRaw(sender, "messages.self-message");
            playSound(sender, "sounds.error");
            return;
        }

        if (toggledOff.contains(target.getUniqueId()) && !sender.hasPermission("nosmimsg.bypass.toggle")) {
            String msg = getConfig().getString("messages.target-toggled", "<red>У игрока выключено ЛС.");
            sender.sendMessage(mm.deserialize(msg, Placeholder.unparsed("target", target.getName())));
            playSound(sender, "sounds.error");
            return;
        }

        // Проверка антиспама (3 секунды по умолчанию)
        if (!sender.hasPermission("nosmimsg.bypass.cooldown")) {
            double cdSeconds = getConfig().getDouble("settings.cooldown-seconds", 3.0);
            long cdMillis = (long) (cdSeconds * 1000L);
            long now = System.currentTimeMillis();
            Long lastTime = cooldowns.get(sender.getUniqueId());

            if (lastTime != null && (now - lastTime) < cdMillis) {
                double left = (cdMillis - (now - lastTime)) / 1000.0;
                String formattedLeft = String.format(Locale.US, "%.1f", Math.max(0.1, left));
                String cdMsg = getConfig().getString("messages.cooldown", "<red>Подождите <time> сек.");
                sender.sendMessage(mm.deserialize(cdMsg, Placeholder.unparsed("time", formattedLeft)));
                playSound(sender, "sounds.error");
                return;
            }
            cooldowns.put(sender.getUniqueId(), now);
        }

        // Формирование красивых компонентов (сообщение игрока через unparsed, чтобы не ломать теги)
        String sendTemplate = getConfig().getString("messages.format-send", "<gray>Вы -> <target>: <message>");
        String recvTemplate = getConfig().getString("messages.format-receive", "<gray><sender> -> Вам: <message>");

        Component sendComp = mm.deserialize(
                sendTemplate,
                Placeholder.unparsed("sender", sender.getName()),
                Placeholder.unparsed("target", target.getName()),
                Placeholder.unparsed("message", message)
        );

        Component recvComp = mm.deserialize(
                recvTemplate,
                Placeholder.unparsed("sender", sender.getName()),
                Placeholder.unparsed("target", target.getName()),
                Placeholder.unparsed("message", message)
        );

        sender.sendMessage(sendComp);
        target.sendMessage(recvComp);

        playSound(sender, "sounds.send");
        playSound(target, "sounds.receive");

        lastMessaged.put(sender.getUniqueId(), target.getUniqueId());
        lastMessaged.put(target.getUniqueId(), sender.getUniqueId());

              // Прослушка для админов (/socialspy)
        String spyTemplate = getConfig().getString("messages.format-spy", "<dark_gray>[<red>SPY</red>] <gray><sender> <dark_gray>➔ <gray><target><dark_gray>: <italic><gray><message>");
        Component spyComp = mm.deserialize(
                spyTemplate,
                Placeholder.unparsed("sender", sender.getName()),
                Placeholder.unparsed("target", target.getName()),
                Placeholder.unparsed("message", message)
        );

        for (UUID spyId : socialSpy) {
            if (spyId.equals(sender.getUniqueId()) || spyId.equals(target.getUniqueId())) continue;
            Player spyPlayer = Bukkit.getPlayer(spyId);
            if (spyPlayer != null && spyPlayer.isOnline()) {
                spyPlayer.sendMessage(spyComp);
            }
        }
    }

    private void sendRaw(CommandSender sender, String path) {
        String raw = getConfig().getString(path);
        if (raw != null && !raw.isEmpty()) {
            sender.sendMessage(mm.deserialize(raw));
        }
    }

    private void playSound(Player player, String path) {
        if (!getConfig().getBoolean(path + ".enabled", true)) return;
        String soundName = getConfig().getString(path + ".sound", "ENTITY_EXPERIENCE_ORB_PICKUP");
        float volume = (float) getConfig().getDouble(path + ".volume", 0.7);
        float pitch = (float) getConfig().getDouble(path + ".pitch", 1.0);

        if (soundName == null || soundName.isEmpty()) return;
        NamespacedKey key = NamespacedKey.minecraft(soundName.toLowerCase(Locale.ROOT));
        Sound sound = Registry.SOUNDS.get(key);
        if (sound != null) {
            player.playSound(player.getLocation(), sound, volume, pitch);
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (command.getName().equalsIgnoreCase("msg") && args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (sender instanceof Player sp && !sp.canSee(p)) continue;
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    names.add(p.getName());
                }
            }
            return names;
        }
        return Collections.emptyList();
    }
}
