package donuthost;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ProfileComponent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javax.net.ssl.SSLSocketFactory;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

/** Never sends chat or commands: it only reads, counts and shows. */
public class DonutHost implements ClientModInitializer {
    private enum Mode { NONE, GIVEAWAY, AUCTION }

    private volatile Mode mode = Mode.NONE;
    private volatile int round;
    private final Map<String, String> viewers = new HashMap<>();
    private static final String[] GAMES = {"Battle Royale", "Football",
            "RPS Duel", "Tug of War", "Boxing Match", "Archery Duel", "Dance Off", "Cooking Battle", "Snowball Duel", "Jousting",
            "Fishing Contest", "Diamond Mining", "Egg Hunt", "Apple Catch", "Cookie Clicker",
            "Mystery Chests", "Scratch Cards", "Golden Egg Hatch", "Fortune Cookies", "Treasure Dig", "Human Plinko", "Chess"};
    private static final Item[] ICONS = {Items.IRON_SWORD, Items.LEATHER,
            Items.SHEARS, Items.LEAD, Items.MACE, Items.TARGET, Items.MUSIC_DISC_CAT, Items.FURNACE, Items.SNOWBALL, Items.SHIELD,
            Items.FISHING_ROD, Items.DIAMOND_PICKAXE, Items.EGG, Items.APPLE, Items.COOKIE,
            Items.ENDER_CHEST, Items.BOOK, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE, Items.SAND, Items.SLIME_BALL, Items.QUARTZ_PILLAR};
    /** Duels and luck games: who is still waiting. Contests: everyone's score. */
    private final List<String> queue = new ArrayList<>();
    private final Map<String, Double> points = new HashMap<>();
    private String lastWinner = "", lastLoser = "";
    /** Plinko: each dropper's eight bounces (true = right), in the same order as the queue. */
    private final List<List<Boolean>> paths = new ArrayList<>();
    private String plinkoWinner = "";
    private int game;
    /** Arena units: radius 100, centre 0,0. Each fighter is {x, y, heading}. */
    private final Map<String, double[]> fighters = new LinkedHashMap<>();
    private final Map<String, java.util.function.Supplier<Identifier>> skins = new HashMap<>();
    private final List<String> eliminated = new ArrayList<>();
    private double zone = 100;
    private int battleTicks, fighterCount;
    private long introUntil;
    private final List<String> kickers = new ArrayList<>();
    private final List<Boolean> kickGood = new ArrayList<>();
    private int kickIndex, kickRound, kicksDone, totalKicks;
    private final List<String> introPlayers = new ArrayList<>();
    private boolean eliminating;
    private long endsAt, amount, minStep;
    private String topBidder;
    private Item auctionItem = Items.DIAMOND;
    private long worth;
    private String payCommand;
    private String champion;
    private long celebrateUntil;
    private String winTitle = "", winSource = "", winReward = "";
    private final Map<String, Long> entries = new LinkedHashMap<>();
    private String prize = "", joinWord = "!join";
    private long duration;
    private int length = 30;
    /** Timer is over, waiting for the host to choose a game. */
    private boolean closed;
    private int soundTicks, lastCount;

    private static final SoundEvent[] GAME_SOUNDS = {
            SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, SoundEvents.ENTITY_SLIME_ATTACK, SoundEvents.ENTITY_ITEM_PICKUP,
            SoundEvents.ENTITY_ITEM_PICKUP, SoundEvents.ENTITY_PLAYER_ATTACK_STRONG, SoundEvents.ENTITY_ARROW_HIT_PLAYER,
            SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundEvents.BLOCK_FIRE_AMBIENT, SoundEvents.ENTITY_SNOWBALL_THROW,
            SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, SoundEvents.ENTITY_FISHING_BOBBER_SPLASH, SoundEvents.BLOCK_STONE_BREAK,
            SoundEvents.ENTITY_CHICKEN_EGG, SoundEvents.ENTITY_ITEM_PICKUP, SoundEvents.ENTITY_PLAYER_BURP,
            SoundEvents.BLOCK_CHEST_OPEN, SoundEvents.ITEM_BOOK_PAGE_TURN, SoundEvents.ENTITY_CHICKEN_EGG,
            SoundEvents.ITEM_BOOK_PAGE_TURN, SoundEvents.BLOCK_SAND_BREAK, SoundEvents.BLOCK_SLIME_BLOCK_HIT};

    private void sound(SoundEvent event, float pitch) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (on("ui.sounds") && mc.player != null) mc.player.playSound(event, 1.0f, pitch);
    }

    private void music(int beat) {
        SoundEvent[] instruments = {SoundEvents.BLOCK_NOTE_BLOCK_HARP.value(), SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(),
                SoundEvents.BLOCK_NOTE_BLOCK_FLUTE.value(), SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(),
                SoundEvents.BLOCK_NOTE_BLOCK_GUITAR.value()};
        int[] scale = {0, 2, 4, 7, 9, 12, 14, 16};
        Random tune = new Random(game * 31L + 7);
        int[] melody = new int[16];
        for (int i = 0; i < melody.length; i++) melody[i] = scale[tune.nextInt(scale.length)];
        sound(instruments[game % instruments.length], (float) Math.pow(2, (melody[beat % 16] - 12) / 12.0));
        if (beat % 4 == 0) sound(SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), (float) Math.pow(2, (melody[beat % 16] - 12) / 12.0));
    }

    private void gameSounds() {
        if (System.currentTimeMillis() < introUntil) return;
        if (++soundTicks % 4 == 0 && on("ui.music")) music(soundTicks / 4);
        if (entries.size() < lastCount) sound(SoundEvents.ENTITY_VILLAGER_NO, 1.0f);
        lastCount = entries.size();
    }

    private void chooseGame() {
        closed = false;
        if (entries.size() == 1) win(entries.keySet().iterator().next());
        else startBattle();
    }
    private final Map<String, ItemStack> heads = new HashMap<>();
    private final Random random = new Random();
    private final Properties config = new Properties();
    private final Path dir = FabricLoader.getInstance().getConfigDir();
    private final Path log = dir.resolve("donuthost-money.csv");

    @Override
    public void onInitializeClient() {
        loadConfig();
        KeyBinding open = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.donuthost.menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, KeyBinding.Category.MISC));
        // Recolours payment lines: red for money out, green for money in.
        // Rebind these in Options > Controls > Key Binds.
        KeyBinding streakUp = streakKey("Win streak +1", GLFW.GLFW_KEY_EQUAL);
        KeyBinding streakDown = streakKey("Win streak -1", GLFW.GLFW_KEY_MINUS);
        KeyBinding streakReset = streakKey("Win streak reset", GLFW.GLFW_KEY_BACKSPACE);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (streakUp.wasPressed()) changeStreak(1);
            while (streakDown.wasPressed()) changeStreak(-1);
            while (streakReset.wasPressed()) changeStreak(-saved("streak", 0));
        });
        ClientReceiveMessageEvents.MODIFY_GAME.register((msg, overlay) -> {
            if (overlay || !on("ui.colours")) return msg;
            String text = msg.getString().replaceAll("§.", "").trim();
            if (match("sent", text) != null) return Text.literal(text).formatted(Formatting.RED);
            if (match("received", text) != null) return Text.literal(text).formatted(Formatting.GREEN);
            return msg;
        });
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> { if (!overlay) read(msg.getString()); });
        ClientReceiveMessageEvents.CHAT.register((msg, signed, sender, params, time) -> read(msg.getString()));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (open.wasPressed()) client.setScreen(new GameSelect(0));
            countdownSound();
            if (timerEnd > 0 && System.currentTimeMillis() >= timerEnd) {
                timerEnd = 0;
                sound(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.6f);
                say("Timer finished.");
            }
            if (mode == Mode.GIVEAWAY && eliminating) { gameSounds(); stepBattle(); }
            else if (mode != Mode.NONE && !(mode == Mode.GIVEAWAY && closed) && System.currentTimeMillis() >= endsAt) finish();
        });

        HudElementRegistry.addLast(Identifier.of("donuthost", "status"), (context, tick) -> {
            // Drawn first, so full-screen games and winner screens cover it.
            if (on("ui.winner") && System.currentTimeMillis() < celebrateUntil) drawCelebration(context);
            if (!(MinecraftClient.getInstance().currentScreen instanceof MoveTimer) && timerEnd > 0) drawTimer(context);
            if (mode == Mode.NONE) return;
            if (mode == Mode.GIVEAWAY) { drawPanel(context); drawCountdown(context); return; }
            if (on("ui.panel")) drawAuction(context);
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(literal("dh")
            .then(literal("giveaway").then(argument("seconds", IntegerArgumentType.integer(10, 3600))
                .then(argument("prize", StringArgumentType.greedyString()).executes(c -> {
                    giveaway(IntegerArgumentType.getInteger(c, "seconds"), StringArgumentType.getString(c, "prize"));
                    return 1;
                }))))
            .then(literal("auction").then(argument("seconds", IntegerArgumentType.integer(10, 3600))
                .then(argument("start", StringArgumentType.word())
                .then(argument("step", StringArgumentType.word()).executes(c -> {
                    if (mode == Mode.NONE) worth = 0;
                    start(Mode.AUCTION, IntegerArgumentType.getInteger(c, "seconds"),
                            parse(StringArgumentType.getString(c, "start")),
                            parse(StringArgumentType.getString(c, "step")));
                    return 1;
                })))))
            .then(literal("end").executes(c -> { if (mode != Mode.NONE) finish(); return 1; }))
            .then(literal("cancel").executes(c -> { mode = Mode.NONE; say("Cancelled."); return 1; }))
            .then(literal("in").then(argument("amount", StringArgumentType.word()).executes(c -> {
                manual(parse(StringArgumentType.getString(c, "amount")), 1); return 1; })))
            .then(literal("out").then(argument("amount", StringArgumentType.word()).executes(c -> {
                manual(parse(StringArgumentType.getString(c, "amount")), -1); return 1; })))
            .then(literal("undo").executes(c -> { undo(); return 1; }))
            .then(literal("stats").executes(c -> { say(stats()); return 1; }))));
    }

    private static final String[] TABS = {"Giveaway", "Auction", "Money", "Connections", "Menu look", "On / Off"};
    private static final String[][] THEMES = {{"Gold", "#FFC83D"}, {"Aqua", "#33D6E0"}, {"Rose", "#FF5C9A"}, {"Lime", "#7CE05A"}, {"Violet", "#A98BFF"}};
    private int tab;

    private boolean on(String key) { return !config.getProperty(key, "true").equals("false"); }

    private int accent() {
        try {
            return 0xFF000000 | Integer.parseInt(config.getProperty("ui.accent", "#FFC83D").replace("#", ""), 16);
        } catch (NumberFormatException e) {
            return 0xFFFFC83D;
        }
    }

    private class Menu extends Screen {
        private TextFieldWidget seconds, value, command, player, gameTime, money, hex;
        private int x, y;

        Menu() { super(Text.literal("antonlam's mod")); }

        @Override
        protected void init() {
            x = width / 2 - 200;
            y = height / 2 - 115;
            for (int i = 0; i < TABS.length; i++) {
                int n = i;
                button((tab == i ? "> " : "") + TABS[i], x + 6, y + 34 + i * 24, 90, () -> { tab = n; clearAndInit(); });
            }
            button("Close", x + 6, y + 202, 90, this::close);
            int cx = x + 112, cy = y + 52;
            if (tab == 0) {
                button("Games...", cx, cy, 88, () -> client.setScreen(new GameSelect(0)));
                button(GAMES[game], cx, cy + 22, 88, () -> client.setScreen(new GameSelect(0)));
                int left = cx + 94, right = cx + 187;
                seconds = field(left, cy, 89, "60", "Join secs");
                value = field(right, cy, 89, prize.isEmpty() ? "1m" : prize, "Prize");
                command = field(left, cy + 22, 89, joinWord, "Join command");
                command.setChangedListener(t -> {
                    if (t.isBlank()) return;
                    joinWord = t.trim().toLowerCase(Locale.ROOT);
                    config.setProperty("join", joinWord);
                });
                gameTime = field(right, cy + 22, 89, String.valueOf(length), "Game secs");
                gameTime.setChangedListener(t -> {
                    if (t.matches("\\d{1,4}")) length = Math.max(10, Integer.parseInt(t));
                });
                button("Start", left, cy + 44, 89, this::begin);
                button("End now", right, cy + 44, 89, () -> { if (mode != Mode.NONE) finish(); });
                button("Cancel", left, cy + 66, 89, () -> mode = Mode.NONE);
                button("Update prize", right, cy + 66, 89, () -> {
                    if (mode == Mode.GIVEAWAY && !value.getText().isBlank()) prize = value.getText().trim();
                });
                player = field(left, cy + 88, 89, "", "Player name");
                button("Add player", right, cy + 88, 89, () -> {
                    String ign = player.getText().trim();
                    if (mode != Mode.GIVEAWAY || eliminating || closed) { say("Entries aren't open."); return; }
                    if (!ign.matches("\\.?\\w{3,16}") || ign.equalsIgnoreCase("type")) { say("That isn't a valid name."); return; }
                    if (entries.keySet().stream().noneMatch(ign::equalsIgnoreCase)) {
                        entries.put(ign, System.currentTimeMillis());
                        player.setText("");
                    }
                });
                button("Copy winner /pay", left, cy + 110, 182, () -> {
                    if (payCommand != null) client.keyboard.setClipboard(payCommand);
                });
            } else if (tab == 1) {
                button("Set up an auction...", cx, cy, 276, () -> client.setScreen(new AuctionSetup()));
                button("End now", cx, cy + 26, 138, () -> { if (mode != Mode.NONE) finish(); });
                button("Cancel", cx + 144, cy + 26, 132, () -> mode = Mode.NONE);
            } else if (tab == 2) {
                money = field(cx, cy, 276, "1m", "Amount");
                button("Money in", cx, cy + 26, 138, () -> manual(parse(money.getText()), 1));
                button("Money out", cx + 144, cy + 26, 132, () -> manual(parse(money.getText()), -1));
                button("Undo last", cx, cy + 50, 138, DonutHost.this::undo);
                button("History", cx + 144, cy + 50, 132, () -> client.setScreen(new History()));
                toggle("Profit box", "ui.profit", cx, cy + 76);
                button("Move profit box", cx + 144, cy + 76, 132, () -> client.setScreen(new MoveHud()));
                button("Profit box colours", cx, cy + 102, 276, () -> client.setScreen(new Form("Profit colours",
                        new String[] {"hud.border", "hud.title", "hud.money", "hud.bg"},
                        new String[] {"Edge (hex, like #E8A317)", "Title", "Profit (losses stay red)", "Background"})));
            } else if (tab == 3) {
                button("Twitch / YouTube", cx, cy, 276, () -> client.setScreen(new Form("Streams",
                        new String[] {"join", "twitch", "youtube", "apikey"},
                        new String[] {"Join command", "Twitch channel", "YouTube live link", "YouTube API key (blank = keep saved)"})));
                button("Server chat lines", cx, cy + 26, 276, () -> client.setScreen(new Form("Settings",
                        new String[] {"received", "sent", "sold", "chat"},
                        new String[] {"Payment received line", "Payment sent line", "Auction sale line", "Player chat line"})));
            } else if (tab == 5) {
                String[][] switches = {{"Profit box", "ui.profit"}, {"Win streak", "ui.streak"}, {"Streak keys", "ui.keys"},
                        {"Money tracking", "ui.log"}, {"Chat colours", "ui.colours"}, {"Winner screen", "ui.winner"},
                        {"Countdown", "ui.intro"}, {"Game screen", "ui.arena"}, {"Join panel", "ui.panel"},
                        {"Twitch chat", "ui.twitch"}, {"YouTube chat", "ui.youtube"}};
                for (int i = 0; i < switches.length; i++)
                    toggle(switches[i][0], switches[i][1], cx + (i % 2) * 144, cy + (i / 2) * 26);
            } else {
                for (int i = 0; i < THEMES.length; i++) {
                    String colour = THEMES[i][1];
                    button(THEMES[i][0], cx + i * 56, cy, 52, () -> { config.setProperty("ui.accent", colour); clearAndInit(); });
                }
                hex = field(cx, cy + 36, 138, config.getProperty("ui.accent", "#FFC83D"), "Accent hex");
                hex.setChangedListener(t -> { if (t.matches("#[0-9a-fA-F]{6}")) config.setProperty("ui.accent", t); });
                toggle("Particles", "ui.particles", cx, cy + 62);
                toggle("Glow border", "ui.glow", cx + 144, cy + 62);
                toggle("Rainbow line", "ui.rainbow", cx, cy + 86);
                toggle("Wave title", "ui.wave", cx + 144, cy + 86);
                toggle("See-through", "ui.clear", cx, cy + 110);
            }
        }

        private void toggle(String label, String key, int bx, int by) {
            button(label + ": " + (on(key) ? "ON" : "OFF"), bx, by, 132, () -> {
                config.setProperty(key, String.valueOf(!on(key)));
                clearAndInit();
            });
        }

        @Override
        public void removed() { saveConfig(); }

        private TextFieldWidget field(int fx, int fy, int w, String start, String label) {
            TextFieldWidget f = new TextFieldWidget(textRenderer, fx, fy, w, 20, Text.literal(label));
            f.setText(start);
            f.setPlaceholder(Text.literal(label));
            return addDrawableChild(f);
        }

        private void button(String label, int bx, int by, int w, Runnable action) {
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> action.run())
                    .dimensions(bx, by, w, 20).build());
        }

        private void begin() {
            int time;
            try {
                time = Integer.parseInt(seconds.getText().trim());
            } catch (NumberFormatException e) {
                say("Seconds must be a number.");
                return;
            }
            if (time < 10 || time > 3600) { say("Use 10 to 3600 seconds."); return; }
            giveaway(time, value.getText());
        }

        @Override
        public void renderBackground(DrawContext g, int mouseX, int mouseY, float delta) {
            long now = System.currentTimeMillis();
            int colour = accent(), alpha = on("ui.clear") ? 0xC8000000 : 0xFF000000;
            if (on("ui.glow"))
                for (int i = 4; i > 0; i--)
                    g.fill(x - i, y - i, x + 400 + i, y + 230 + i, (colour & 0xFFFFFF) | 0x18000000);
            g.fillGradient(x, y, x + 400, y + 230, alpha | 0x2B2933, alpha | 0x0F0E13);
            g.fill(x, y + 27, x + 102, y + 230, 0x55000000);
            if (on("ui.particles"))
                for (int i = 0; i < 24; i++) {
                    int px = x + 104 + (i * 53) % 292;
                    int py = y + 226 - (int) ((now / 60 + i * 37) % 196);
                    g.fill(px, py, px + 2, py + 2, (colour & 0xFFFFFF) | 0x66000000);
                }
            for (int i = 0; i < 400; i += 4) {
                int line = on("ui.rainbow")
                        ? 0xFF000000 | java.awt.Color.HSBtoRGB((i / 400f + now % 4000 / 4000f) % 1f, 0.6f, 1f) : colour;
                g.fill(x + i, y + 26, x + i + 4, y + 28, line);
            }
            int tx = x + 10;
            String name = "ANTONLAM'S MOD";
            for (int i = 0; i < name.length(); i++) {
                String c = name.substring(i, i + 1);
                int bob = on("ui.wave") ? (int) Math.round(Math.sin(now / 180.0 + i * 0.6) * 2) : 0;
                g.drawTextWithShadow(textRenderer, c, tx, y + 10 + bob, colour);
                tx += textRenderer.getWidth(c);
            }
            g.drawTextWithShadow(textRenderer, TABS[tab], x + 112, y + 35, 0xFFFFFFFF);
            if (tab == 2) g.drawTextWithShadow(textRenderer, stats(), x + 112, y + 182, colour);
        }

        @Override
        public boolean shouldPause() { return false; }
    }

    /** "!join Steve" enters Steve. In game chat, "!join" alone enters the sender. */
    private void enter(String viewer, String sender, String message) {
        String[] p = message.trim().split("\\s+");
        if (mode != Mode.GIVEAWAY || eliminating || closed || !p[0].equalsIgnoreCase(joinWord)) return;
        String ign = p.length > 1 ? p[1] : sender;
        if (ign == null || !ign.matches("\\.?\\w{3,16}") || ign.equalsIgnoreCase("type")
                || sender != null && sender.equalsIgnoreCase("type")) return;
        if (viewers.containsKey(viewer)
                || entries.keySet().stream().anyMatch(ign::equalsIgnoreCase)) return;
        viewers.put(viewer, ign);
        entries.put(ign, System.currentTimeMillis());
    }

    private void win(String winner) {
        String source = viewers.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(winner))
                .map(Map.Entry::getKey).findFirst().orElse("");
        celebrate(winner, "ANTONLAM'S GIVEAWAY WINNER",
                source.startsWith("twitch:") ? "via Twitch \u2022 " + source.substring(7)
                        : source.startsWith("youtube:") ? "via YouTube"
                        : source.startsWith("game:") ? "via Minecraft" : "",
                "Prize: " + (parse(prize) > 0 ? "$" + prize : prize));
        long cash = parse(prize);
        sound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
        payCommand = cash > 0 ? "/pay " + winner + " " + cash : winner;
        say("Winner: " + winner + (cash > 0 ? ". To pay, type: " + payCommand : ". Give them: " + prize));
        mode = Mode.NONE;
    }

    private void startBattle() {
        eliminating = true;
        soundTicks = 0;
        lastCount = entries.size();
        sound(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f);
        fighters.clear();
        eliminated.clear();
        zone = 100;
        battleTicks = 0;
        introUntil = System.currentTimeMillis() + (on("ui.intro") ? 3000 : 0);
        fighterCount = entries.size();
        for (String name : entries.keySet()) {
            double a = random.nextDouble() * Math.PI * 2, r = Math.sqrt(random.nextDouble()) * 88;
            fighters.put(name, new double[] {Math.cos(a) * r, Math.sin(a) * r, random.nextDouble() * Math.PI * 2});
        }
        // A fresh random handful of entrants for the intro screen.
        introPlayers.clear();
        introPlayers.addAll(entries.keySet());
        Collections.shuffle(introPlayers, random);
        if (game == 1) {
            // Each round half miss, so the number of kicks is known and can be timed to fit the game length.
            totalKicks = 0;
            for (int n = fighterCount; n > 1; n -= n / 2) totalKicks += n;
            kicksDone = 0;
            kickRound = 0;
            newKickRound();
        }
        if (game >= 2) {
            queue.clear();
            queue.addAll(entries.keySet());
            Collections.shuffle(queue, random);
            points.clear();
            lastWinner = lastLoser = "";
            kicksDone = 0;
            totalKicks = fighterCount - 1;
            nextFirst = random.nextBoolean();
        }
        if (game == 20) setUpPlinko();
        say(GAMES[game] + "! " + fighterCount + " players, " + length + " seconds.");
    }

    /** One game tick: everyone wanders, the zone shrinks, and anyone touching it is out. */
    private void stepBattle() {
        if (System.currentTimeMillis() < introUntil) return;
        if (game == 1) { stepFootball(); return; }
        if (game == 20) { stepPlinko(); return; }
        if (game >= 2) { stepTimed(); return; }
        battleTicks++;
        zone = Math.max(0, 100 * (1 - battleTicks / (length * 20.0)));
        List<String> out = new ArrayList<>();
        String safest = null;
        double best = Double.MAX_VALUE;
        for (Map.Entry<String, double[]> e : fighters.entrySet()) {
            double[] p = e.getValue();
            p[2] += random.nextGaussian() * 0.3;
            // Near the edge they sometimes notice and turn back, but not always in time.
            if (Math.hypot(p[0], p[1]) > zone - 8 && random.nextDouble() < 0.12)
                p[2] = Math.atan2(-p[1], -p[0]) + random.nextGaussian() * 0.5;
            p[0] += Math.cos(p[2]) * 0.55;
            p[1] += Math.sin(p[2]) * 0.55;
            double d = Math.hypot(p[0], p[1]);
            if (d < best) { best = d; safest = e.getKey(); }
            if (d >= zone - 2) out.add(e.getKey());
        }
        // If everyone left is caught at once, the one nearest the middle survives.
        if (out.size() == fighters.size()) out.remove(safest);
        for (String name : out) {
            fighters.remove(name);
            entries.remove(name);
            eliminated.add(0, name); // newest first
        }
        if (!out.isEmpty()) say("Zone got " + (out.size() > 4 ? out.size() + " players" : String.join(", ", out)) + ". " + fighters.size() + " left.");
        if (fighters.size() == 1) {
            eliminating = false;
            win(fighters.keySet().iterator().next());
        }
    }

    private void newKickRound() {
        kickRound++;
        kickIndex = 0;
        kickers.clear();
        kickers.addAll(entries.keySet());
        Collections.shuffle(kickers, random);
        kickGood.clear();
        for (int i = 0; i < kickers.size(); i++) kickGood.add(i >= kickers.size() / 2);
        Collections.shuffle(kickGood, random);
    }

    /** Resolves every kick that is due by now, so the winner is found exactly when the game time ends. */
    private void stepFootball() {
        long due = (long) ((System.currentTimeMillis() - introUntil) / (length * 1000.0) * totalKicks);
        while (kicksDone < Math.min(due, totalKicks)) {
            if (!kickGood.get(kickIndex)) {
                String name = kickers.get(kickIndex);
                entries.remove(name);
                eliminated.add(0, name);
            }
            kicksDone++;
            if (++kickIndex < kickers.size()) continue;
            if (entries.size() == 1) {
                eliminating = false;
                win(entries.keySet().iterator().next());
                return;
            }
            newKickRound();
        }
    }

    private void drawFootball(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight();
        int cx = w / 2, left = 104, right = w - 104, top = 34, bottom = h - 6;
        g.fill(0, 0, w, h, 0xFF0E0D12);
        g.drawCenteredTextWithShadow(font, "ANTONLAM'S FIELD GOAL KNOCKOUT", cx, 6, 0xFFFFD23F);
        g.drawCenteredTextWithShadow(font, "Round " + kickRound + " \u2022 " + entries.size() + " left", cx, 20, 0xFFFFFFFF);
        nameList(g, "STILL IN (" + entries.size() + ")", new ArrayList<>(entries.keySet()), 4, h, 0xFF55FF55);
        nameList(g, "OUT (" + eliminated.size() + ")", eliminated, w - 100, h, 0xFFFF5555);

        g.fill(left, top, right, bottom, 0xFF3F7A36);
        for (int ly = top + 8; ly < bottom; ly += 24) g.fill(left, ly, right, ly + 1, 0x66FFFFFF);
        int bar = top + (bottom - top) / 3;
        g.fill(cx - 46, bar, cx + 46, bar + 3, 0xFFFFD23F);
        g.fill(cx - 46, top + 6, cx - 43, bar, 0xFFFFD23F);
        g.fill(cx + 43, top + 6, cx + 46, bar, 0xFFFFD23F);
        g.fill(cx - 1, bar, cx + 2, bar + 30, 0xFFFFD23F);

        if (kickIndex >= kickers.size() || totalKicks == 0) return;
        String name = kickers.get(kickIndex);
        boolean good = kickGood.get(kickIndex);
        double done = (System.currentTimeMillis() - introUntil) / (length * 1000.0) * totalKicks;
        float part = (float) Math.max(0, Math.min(1, done - kicksDone));
        float flight = Math.min(1, part / 0.7f);

        g.getMatrices().pushMatrix();
        g.getMatrices().translate(cx, bottom - 30);
        g.getMatrices().scale(1.5f, 1.5f);
        body(g, skinOf(name), part < 0.15f ? -3 : 0);
        g.getMatrices().popMatrix();
        g.drawCenteredTextWithShadow(font, name, cx, bottom - 65, 0xFFFFFFFF);

        // A good kick goes between the posts; a miss drifts wide.
        float endX = cx + (good ? 0 : kickIndex % 2 == 0 ? -80 : 80), endY = bar - 24;
        float startX = cx + 12, startY = bottom - 14;
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(startX + (endX - startX) * flight,
                startY + (endY - startY) * flight - (float) Math.sin(flight * Math.PI) * 24);
        g.getMatrices().rotate(flight * 12);
        g.fill(-6, -3, 6, 3, 0xFF8B4A22);
        g.fill(-4, -4, 4, 4, 0xFF8B4A22);
        g.fill(-3, -1, 3, 0, 0xFFFFFFFF);
        g.getMatrices().popMatrix();

        if (part >= 0.7f) line(g, good ? "IT'S GOOD!" : "NO GOOD!", cx, bar + 40, 2.5f, good ? 0xFF55FF88 : 0xFFFF5555);
    }

    /** Duels, contests and luck games all finish exactly when the game time runs out. */
    private void stepTimed() {
        double time = (System.currentTimeMillis() - introUntil) / (length * 1000.0);
        if (game >= 10 && game < 15) {
            for (String name : queue) points.merge(name, random.nextDouble(), Double::sum);
            if (time >= 1) {
                eliminating = false;
                win(Collections.max(queue, Comparator.comparingDouble((String n) -> points.getOrDefault(n, 0.0))));
            }
            return;
        }
        while (kicksDone < Math.min((long) (time * (duel() ? totalKicks + 0.6 : totalKicks)), totalKicks)) {
            String loser;
            if (duel()) {
                String a = queue.remove(0), b = queue.remove(0);
                boolean first = nextFirst;
                nextFirst = random.nextBoolean();
                lastWinner = first ? a : b;
                loser = first ? b : a;
                queue.add(lastWinner);
            } else loser = queue.remove(0);
            lastLoser = loser;
            entries.remove(loser);
            eliminated.add(0, loser);
            kicksDone++;
        }
        if (entries.size() == 1 && (!duel() || time >= 1)) {
            eliminating = false;
            win(entries.keySet().iterator().next());
        }
    }

    private boolean nextFirst;

    /** A real short game: Scholar's Mate if white wins, Fool's Mate if black does. Squares are file, rank. */
    private void chess(DrawContext g, int cx, int cy, float part, boolean whiteWins, String white, String black, boolean done) {
        String[] moves = whiteWins ? new String[] {"e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7"}
                : new String[] {"f2f3", "e7e5", "g2g4", "d8h4"};
        char[] board = ("RNBQKBNRPPPPPPPP" + " ".repeat(32) + "pppppppprnbqkbnr").toCharArray();
        float at = done ? moves.length : part * moves.length;
        for (int i = 0; i < (int) at; i++) {
            String m = moves[i];
            int from = m.charAt(0) - 'a' + (m.charAt(1) - '1') * 8, to = m.charAt(2) - 'a' + (m.charAt(3) - '1') * 8;
            board[to] = board[from];
            board[from] = ' ';
        }
        int size = 18, x = cx - size * 4, y = cy - size * 4 + 14;
        g.fill(x - 4, y - 4, x + size * 8 + 4, y + size * 8 + 4, 0xFF5A3418);
        for (int i = 0; i < 64; i++) {
            int px = x + (i % 8) * size, py = y + (7 - i / 8) * size;
            g.fill(px, py, px + size, py + size, (i % 8 + i / 8) % 2 == 0 ? 0xFFB07848 : 0xFFF0D9B0);
            if (board[i] != ' ') piece(g, Character.toUpperCase(board[i]), px + 1, py + 1,
                    Character.isUpperCase(board[i]) ? 0xFFFFFFFF : 0xFF202028);
        }
        line(g, white + " (white)", cx, y + size * 8 + 8, 1f, 0xFFFFFFFF);
        line(g, black + " (black)", cx, y - 16, 1f, 0xFFFFFFFF);
        if (done) line(g, "CHECKMATE!", cx, cy + 6, 3f, 0xFFFF3030);
    }

    /** A 16x16 chess piece: a shape for each type on a shared base. */
    private static void piece(DrawContext g, char type, int x, int y, int colour) {
        int edge = colour == 0xFFFFFFFF ? 0xFF404048 : 0xFFD0D0D8;
        int[][] shape = switch (type) {
            case 'P' -> new int[][] {{6, 5, 10, 9}, {7, 9, 9, 13}};
            case 'R' -> new int[][] {{4, 3, 6, 6}, {7, 3, 9, 6}, {10, 3, 12, 6}, {5, 6, 11, 13}};
            case 'N' -> new int[][] {{5, 3, 11, 7}, {3, 5, 7, 8}, {7, 7, 11, 13}};
            case 'B' -> new int[][] {{7, 1, 9, 3}, {6, 3, 10, 9}, {7, 9, 9, 13}};
            case 'Q' -> new int[][] {{3, 2, 5, 6}, {7, 1, 9, 6}, {11, 2, 13, 6}, {4, 6, 12, 8}, {6, 8, 10, 13}};
            default -> new int[][] {{7, 0, 9, 6}, {5, 2, 11, 4}, {4, 6, 12, 9}, {6, 9, 10, 13}};
        };
        for (int[] r : shape) g.fill(x + r[0] - 1, y + r[1] - 1, x + r[2] + 1, y + r[3] + 1, edge);
        g.fill(x + 2, y + 12, x + 14, y + 16, edge);
        for (int[] r : shape) g.fill(x + r[0], y + r[1], x + r[2], y + r[3], colour);
        g.fill(x + 3, y + 13, x + 13, y + 15, colour);
    }

    private static void gameIcon(DrawContext g, int which, int x, int y) {
        if (which == 21) piece(g, 'K', x, y, 0xFFFFFFFF);
        else icon(g, ICONS[which], x, y);
    }

    private float panelScale() { return saved("panel.size", 100) / 100f; }

    private void player(DrawContext g, String name, int x, int y, float size) {
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x, y);
        g.getMatrices().scale(size, size);
        body(g, skinOf(name), 0);
        g.getMatrices().popMatrix();
    }

    private void drawTimed(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight(), cx = w / 2, cy = h / 2;
        long now = System.currentTimeMillis();
        g.fill(0, 0, w, h, 0xFF0E0D12);
        g.fill(104, 30, w - 104, h - 6, duel() ? 0xFF2A1F3D : game < 15 ? 0xFF1F3A2C : 0xFF3A2D1C);
        g.drawCenteredTextWithShadow(font, "ANTONLAM'S " + GAMES[game].toUpperCase(Locale.ROOT), cx, 6, 0xFFFFD23F);
        long left = Math.max(0, (introUntil + length * 1000L - now + 999) / 1000);
        g.drawCenteredTextWithShadow(font, entries.size() + " left \u2022 " + left + "s", cx, 19, 0xFFFFFFFF);
        nameList(g, "STILL IN (" + entries.size() + ")", new ArrayList<>(entries.keySet()), 4, h, 0xFF55FF55);
        nameList(g, "OUT (" + eliminated.size() + ")", eliminated, w - 100, h, 0xFFFF5555);
        int bob = (int) (Math.sin(now / 150.0) * 4);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(cx - 16, 36 + bob);
        g.getMatrices().scale(2f, 2f);
        gameIcon(g, game, 0, 0);
        g.getMatrices().popMatrix();

        if (duel()) {
            double step = (now - introUntil) / (length * 1000.0) * (totalKicks + 0.6);
            boolean result = kicksDone > 0 && (step - kicksDone < 0.55 || queue.size() < 2);
            if (!result && queue.size() < 2) return;
            String a = result ? lastWinner : queue.get(0), b = result ? lastLoser : queue.get(1);
            int jump = result ? (int) (Math.abs(Math.sin(now / 140.0)) * 22) : 0;
            float fall = result ? (float) Math.min(1, Math.max(0, (step - kicksDone) * 6)) : 0;
            float part = (float) Math.min(1, Math.max(0, result ? 1 : kicksDone == 0 ? step : (step - kicksDone - 0.55) / 0.45));
            if (game == 21) { chess(g, cx, cy, part, result ? true : nextFirst, a, b, result); return; }
            int lunge = 0;
            if (!result) {
                if (game == 4 || game == 9) lunge = (int) (Math.abs(Math.sin(now / (game == 4 ? 110.0 : 300.0))) * (game == 4 ? 26 : 44));
                if (game == 6 || game == 7) jump = (int) (Math.abs(Math.sin(now / 120.0)) * 12);
                // Health bars trade blows, and the loser's runs out.
                for (int side = 0; side < 2; side++) {
                    boolean wins = side == 0 == nextFirst;
                    float hp = 1 - part * (wins ? 0.6f : 1f);
                    int bx = cx - 90 + side * 120;
                    g.fill(bx, cy - 66, bx + 60, cy - 60, 0xFF401010);
                    g.fill(bx, cy - 66, bx + (int) (60 * hp), cy - 60, hp > 0.4f ? 0xFF44DD55 : 0xFFFF4444);
                }
                if (game == 5 || game == 8)
                    for (int side = 0; side < 2; side++) {
                        float f = ((now + side * 350) % 700) / 700f;
                        int px = cx - 45 + (int) (90 * (side == 0 ? f : 1 - f));
                        int py = cy + 16 + side * 12 - (int) (Math.sin(f * Math.PI) * 28);
                        if (game == 8) disc(g, px, py, 4, 0xFFFFFFFF);
                        else {
                            g.fill(px - 7, py, px + 7, py + 1, 0xFFC89858);
                            g.fill(side == 0 ? px + 5 : px - 7, py - 1, side == 0 ? px + 7 : px - 5, py + 2, 0xFFDDDDDD);
                        }
                    }
                if (game == 2) {
                    String[] hands = {"ROCK", "PAPER", "SCISSORS"};
                    line(g, hands[(int) (now / 150 % 3)], cx - 60, cy - 58, 1.4f, 0xFFFFD23F);
                    line(g, hands[(int) (now / 190 % 3)], cx + 60, cy - 58, 1.4f, 0xFFFFD23F);
                }
            }
            player(g, a, cx - 60 + lunge, cy + 10 - jump, 2.2f);
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(cx + 60 - lunge, cy + 45);
            g.getMatrices().rotate(fall * (float) Math.PI / 2);
            player(g, b, 0, -35, 2.2f);
            g.getMatrices().popMatrix();
            line(g, result ? a + " WINS!" : "VS", cx, cy - 46, 2f, result ? 0xFF55FF88 : 0xFFFF5555);
            g.drawCenteredTextWithShadow(font, a, cx - 60, cy + 52, 0xFFFFFFFF);
            g.drawCenteredTextWithShadow(font, b, cx + 60, cy + 64, 0xFFFFFFFF);
        } else if (game < 15) {
            List<String> top = new ArrayList<>(queue);
            top.sort(Comparator.comparingDouble((String n) -> points.getOrDefault(n, 0.0)).reversed());
            double most = Math.max(1, points.getOrDefault(top.get(0), 0.0));
            int rows = Math.min(top.size(), Math.max(1, (h - 80) / 18));
            for (int i = 0; i < rows; i++) {
                String name = top.get(i);
                double score = points.getOrDefault(name, 0.0);
                int y = 72 + i * 18;
                player(g, name, 118, y + 4, 0.5f);
                g.fill(128, y, 128 + (int) ((w - 260) * score / most), y + 12, i == 0 ? 0xFFC9A030 : 0xFF3E7D5A);
                g.drawTextWithShadow(font, name + "  " + (int) score, 132, y + 2, 0xFFFFFFFF);
            }
        } else {
            if (queue.isEmpty()) return;
            player(g, queue.get(0), cx, cy + 20, 2.5f);
            g.drawCenteredTextWithShadow(font, queue.get(0) + " is trying their luck...", cx, cy + 66, 0xFFFFFFFF);
            if (!lastLoser.isEmpty()) line(g, lastLoser + " had bad luck!", cx, h - 20, 1.2f, 0xFFFF7777);
        }
    }

    private static final String[] FILTERS = {"All", "Classic", "1v1", "Contest", "Luck"};
    private static final int[] CARD_COLOURS = {0xFF7A2E2E, 0xFF3F7A36, 0xFF4B2F73, 0xFF1F5C7A, 0xFF8A6420};

    private static int group(int i) { return i < 2 ? 1 : i < 10 ? 2 : i < 15 ? 3 : i == 21 ? 2 : 4; }

    private boolean duel() { return game >= 2 && game < 10 || game == 21; }

    private int lastBeep;

    /** Seconds left in the last three seconds of entries, otherwise 0. */
    private int countdown() {
        if (mode != Mode.GIVEAWAY || closed || eliminating) return 0;
        long ms = endsAt - System.currentTimeMillis();
        return ms > 0 && ms <= 3000 ? (int) ((ms + 999) / 1000) : 0;
    }

    private void countdownSound() {
        int n = countdown();
        if (n != 0 && n != lastBeep) sound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f + (3 - n) * 0.35f);
        lastBeep = n;
    }

    private void drawCountdown(DrawContext g) {
        int n = countdown();
        if (n == 0) return;
        // 0 at the start of each second, 1 at the end.
        float t = 1 - ((endsAt - System.currentTimeMillis()) % 1000) / 1000f;
        int cx = g.getScaledWindowWidth() / 2, cy = g.getScaledWindowHeight() / 3;
        int colour = n == 3 ? 0x55FF55 : n == 2 ? 0xFFC83D : 0xFF5555;
        int alpha = (int) (255 * (1 - t * 0.6f)) << 24;
        for (int i = 0; i < 16; i++) {
            double angle = i * Math.PI / 8 + t * 1.5;
            int px = cx + (int) (Math.cos(angle) * (25 + t * 60)), py = cy + (int) (Math.sin(angle) * (25 + t * 60));
            g.fill(px - 2, py - 2, px + 2, py + 2, alpha | colour);
        }
        float size = 5 + 5 * (float) Math.pow(1 - Math.min(1, t * 3), 2);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(cx, cy - 4 * size);
        g.getMatrices().scale(size, size);
        g.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer, String.valueOf(n), 0, 0, 0xFF000000 | colour);
        g.getMatrices().popMatrix();
        line(g, "ENTRIES CLOSING", cx, cy + 44, 1.6f, 0xFFFFFFFF);
    }

    private static final String[] PAGES = {"Stream", "Entries", "Games", "Game options"};

    /** The H menu: pages down the side. */
    private class GameSelect extends Screen {
        private final int filter, page;
        private final List<Integer> cards = new ArrayList<>();
        private int cardW, cardH, side = 92, left;

        GameSelect(int filter) { this(filter, 2); }

        GameSelect(int filter, int page) {
            super(Text.literal("Games"));
            this.filter = filter;
            this.page = page;
        }

        private void hit(int x, int y, int w, int h, Runnable action) {
            addDrawableChild(ButtonWidget.builder(Text.empty(), b -> action.run()).dimensions(x, y, w, h).build());
        }

        private void button(String label, int row, int column, Runnable action) {
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> action.run())
                    .dimensions(side + 8 + column * 124, 32 + row * 24, 120, 20).build());
        }

        private TextFieldWidget field(int row, String label, String value) {
            TextFieldWidget f = new TextFieldWidget(textRenderer, side + 90, 32 + row * 24, 158, 20, Text.literal(label));
            f.setMaxLength(200);
            f.setText(value);
            return addDrawableChild(f);
        }

        private void setting(int row, String label, String key) {
            field(row, label, config.getProperty(key, "")).setChangedListener(t -> config.setProperty(key, t.trim()));
        }

        @Override
        protected void init() {
            cardW = Math.min(100, (width - side - 16) / 4);
            cardH = Math.min(38, (height - 74) / 6);
            left = side + (width - side - cardW * 4) / 2;
            for (int i = 0; i < PAGES.length; i++) {
                int n = i;
                hit(6, 32 + i * 24, side - 14, 20, () -> client.setScreen(new GameSelect(0, n)));
            }
            hit(6, height - 24, side - 14, 18, this::close);
            cards.clear();
            if (page == 0) {
                setting(0, "Twitch", "twitch");
                setting(1, "YouTube link", "youtube");
                // The saved key is never shown on screen.
                field(2, "API key", "").setChangedListener(t -> { if (!t.isBlank()) config.setProperty("apikey", t.trim()); });
            } else if (page == 1) {
                TextFieldWidget secs = field(0, "Seconds", config.getProperty("secs", "60"));
                TextFieldWidget win = field(1, "Prize", prize);
                field(2, "Join word", joinWord).setChangedListener(t -> {
                    if (!t.isBlank()) { joinWord = t.trim().toLowerCase(Locale.ROOT); config.setProperty("join", joinWord); }
                });
                TextFieldWidget name = field(3, "Add player", "");
                button("Start", 4, 0, () -> {
                    int time;
                    try { time = Integer.parseInt(secs.getText().trim()); } catch (NumberFormatException e) { time = 0; }
                    if (time < 10 || time > 3600) { say("Use 10 to 3600 seconds."); return; }
                    config.setProperty("secs", String.valueOf(time));
                    giveaway(time, win.getText());
                });
                button("Add player", 4, 1, () -> {
                    String ign = name.getText().trim();
                    if (mode != Mode.GIVEAWAY || eliminating || closed || !ign.matches("\\.?\\w{3,16}")) return;
                    entries.putIfAbsent(ign, System.currentTimeMillis());
                    name.setText("");
                });
                button("Close entries", 5, 0, () -> { if (mode != Mode.NONE) finish(); });
                button("Cancel", 5, 1, () -> { mode = Mode.NONE; eliminating = false; });
                button("Copy winner /pay", 6, 0, () -> { if (payCommand == null) say("No winner yet.");
                    else { client.keyboard.setClipboard(payCommand); say("Copied: " + payCommand); } });
            } else if (page == 3) {
                addDrawableChild(new SliderWidget(side + 8, 32, 244, 20, Text.empty(), saved("hud.alpha", 60) / 100.0) {
                    { updateMessage(); }

                    @Override
                    protected void updateMessage() {
                        setMessage(Text.literal("Giveaway solidness: " + Math.round(value * 100) + "%"));
                    }

                    @Override
                    protected void applyValue() {
                        config.setProperty("hud.alpha", String.valueOf(Math.round(value * 100)));
                    }
                });
                button("Move giveaway", 1, 0, () -> client.setScreen(new MoveHud()));
                button("Music: " + (on("ui.music") ? "ON" : "OFF"), 2, 0, () -> {
                    config.setProperty("ui.music", String.valueOf(!on("ui.music")));
                    clearAndInit();
                });
                button("Sounds: " + (on("ui.sounds") ? "ON" : "OFF"), 2, 1, () -> {
                    config.setProperty("ui.sounds", String.valueOf(!on("ui.sounds")));
                    clearAndInit();
                });
                TextFieldWidget timer = field(3, "Timer seconds", String.valueOf(saved("timer.secs", 30)));
                timer.setChangedListener(t -> { if (t.matches("\\d{1,4}")) config.setProperty("timer.secs", t); });
                button("Start timer", 4, 0, () -> {
                    int secs = saved("timer.secs", 30);
                    if (secs < 1) { say("Enter at least 1 second."); return; }
                    timerEnd = System.currentTimeMillis() + secs * 1000L;
                    client.setScreen(null);
                });
                button("Stop timer", 4, 1, () -> timerEnd = 0);
                addDrawableChild(new SliderWidget(side + 8, 32 + 6 * 24, 244, 20, Text.empty(), (saved("panel.size", 100) - 50) / 150.0) {
                    { updateMessage(); }

                    @Override
                    protected void updateMessage() {
                        setMessage(Text.literal("Giveaway size: " + Math.round(50 + value * 150) + "%"));
                    }

                    @Override
                    protected void applyValue() {
                        config.setProperty("panel.size", String.valueOf(Math.round(50 + value * 150)));
                    }
                });
                button("Game length: " + length + "s", 5, 1, () -> {
                    length = length >= 120 ? 15 : length + 15;
                    clearAndInit();
                });
                button("Move timer", 5, 0, () -> client.setScreen(new MoveTimer()));
            } else {
                for (int i = 0; i < FILTERS.length; i++) {
                    int n = i;
                    hit(left + i * cardW * 4 / FILTERS.length, 26, cardW * 4 / FILTERS.length - 2, 16,
                            () -> client.setScreen(new GameSelect(n)));
                }
                for (int i = 0; i < GAMES.length; i++) if (filter == 0 || group(i) == filter) cards.add(i);
                cards.add(-1);
                for (int i = 0; i < cards.size(); i++) {
                    int pick = cards.get(i);
                    hit(left + (i % 4) * cardW, 46 + (i / 4) * cardH, cardW - 4, cardH - 3, () -> {
                        boolean waiting = mode == Mode.GIVEAWAY && closed;
                        if (mode != Mode.NONE && !waiting) { say("Finish or cancel the current one first."); return; }
                        game = pick < 0 ? random.nextInt(GAMES.length) : pick;
                        if (waiting) { client.setScreen(null); chooseGame(); }
                        else client.setScreen(new GameSelect(0, 1));
                    });
                }
            }
        }

        @Override
        public void removed() { saveConfig(); }

        @Override
        public void renderBackground(DrawContext g, int mouseX, int mouseY, float delta) {
            g.fill(0, 0, width, height, 0x80000000);
        }

        /** Our own scene behind each card: stars, ocean sunset, cave, lava or snow peaks. */
        private void scenery(DrawContext g, int kind, int x, int y, int w, int h) {
            int[] top = {0xE01A1040, 0xE0E0703A, 0xE03A3A44, 0xE05A1010, 0xE05A8FD8};
            int[] bottom = {0xE05A2A80, 0xE06A2A5A, 0xE014141A, 0xE0200606, 0xE0B8D8F0};
            g.fillGradient(x, y, x + w, y + h, top[kind], bottom[kind]);
            if (kind == 1) g.fill(x, y + h - 9, x + w, y + h, 0xD0205080);
            else if (kind == 4) {
                for (int peak = 14; peak < w; peak += 30)
                    for (int r = 0; r < 14; r++)
                        g.fill(x + Math.max(0, peak - r), y + h - 14 + r, x + Math.min(w, peak + r + 1), y + h - 13 + r,
                                r < 4 ? 0xFFFFFFFF : 0xFF5A6E8C);
            } else {
                int dot = kind == 0 ? 0xFFFFFFFF : kind == 2 ? 0xFF55E0D0 : 0xFFFF9020;
                for (int i = 0; i < 14; i++) {
                    int px = x + (i * 37 + 5) % (w - 2), py = y + 3 + (i * 17) % (h - 5);
                    g.fill(px, py, px + 1, py + 1, dot);
                }
            }
        }

        private void tabBox(DrawContext g, String text, int x, int y, int w, int h, boolean selected) {
            g.fill(x, y, x + w, y + h, selected ? 0xC0C8992E : 0x70303030);
            g.drawCenteredTextWithShadow(textRenderer, textRenderer.trimToWidth(text, w - 2), x + w / 2, y + (h - 8) / 2, 0xFFFFFFFF);
        }

        private void card(DrawContext g, int i, boolean hover) {
            int pick = cards.get(i);
            int x = left + (i % 4) * cardW, y = 46 + (i / 4) * cardH, w = cardW - 4, h = cardH - 3;
            g.getMatrices().pushMatrix();
            if (hover) {
                // The card under the mouse pops out.
                g.getMatrices().translate(x + w / 2f, y + h / 2f);
                g.getMatrices().scale(1.15f, 1.15f);
                g.getMatrices().translate(-x - w / 2f, -y - h / 2f);
            }
            scenery(g, pick < 0 ? 0 : group(pick), x, y, w, h);
            int hue = java.awt.Color.HSBtoRGB((pick + 1) * 0.137f, 0.9f, 1f) & 0xFFFFFF;
            g.fillGradient(x, y, x + w, y + h, 0xB0000000 | hue, 0x30000000 | hue);
            g.fill(x, y, x + w, y + 2, hover || pick == game ? 0xFFFFD23F : 0x66FFFFFF);
            String name = pick < 0 ? "Random game" : GAMES[pick];
            int space = name.lastIndexOf(' ');
            boolean wrap = textRenderer.getWidth(name) > w - 34 && space > 0;
            g.drawTextWithShadow(textRenderer, wrap ? name.substring(0, space) : name, x + 3, y + 5, 0xFFFFFFFF);
            if (wrap) g.drawTextWithShadow(textRenderer, name.substring(space + 1), x + 3, y + 15, 0xFFFFFFFF);
            disc(g, x + w - 15, y + h / 2 + 1, 13, 0x70FFFFFF);
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(x + w - 27, y + h / 2f - 11);
            g.getMatrices().scale(1.5f, 1.5f);
            if (pick < 0) icon(g, Items.RESPAWN_ANCHOR, 0, 0); else gameIcon(g, pick, 0, 0);
            g.getMatrices().popMatrix();
            g.getMatrices().popMatrix();
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            icon(g, Items.CHEST, 8, 5);
            g.drawTextWithShadow(textRenderer, "ANTONLAM'S GIVEAWAYS", 28, 9, 0xFFFFC83D);
            g.fill(6, 23, width - 6, 24, 0x60FFFFFF);
            g.fill(side - 3, 28, side - 2, height - 6, 0x60FFFFFF);
            for (int i = 0; i < PAGES.length; i++)
                tabBox(g, PAGES[i], 6, 32 + i * 24, side - 14, 20, i == page);
            g.drawTextWithShadow(textRenderer, entries.size() + " entries", 8, height - 38, 0xFF55FF55);
            tabBox(g, "Done (Esc)", 6, height - 24, side - 14, 18, false);
            if (page < 2) {
                String[] labels = page == 0 ? new String[] {"Twitch", "YouTube", "API key"}
                        : new String[] {"Seconds", "Prize", "Join word", "Player"};
                for (int i = 0; i < labels.length; i++)
                    g.drawTextWithShadow(textRenderer, labels[i], side + 8, 38 + i * 24, 0xFFDDDDDD);
            }
            if (page == 3) g.drawTextWithShadow(textRenderer, "Timer secs", side + 8, 38 + 3 * 24, 0xFFDDDDDD);
            if (page != 2) return;
            for (int i = 0; i < FILTERS.length; i++)
                tabBox(g, FILTERS[i], left + i * cardW * 4 / FILTERS.length, 26, cardW * 4 / FILTERS.length - 2, 16, i == filter);
            int over = -1;
            for (int i = 0; i < cards.size(); i++) {
                int x = left + (i % 4) * cardW, y = 46 + (i / 4) * cardH;
                if (mouseX >= x && mouseX < x + cardW - 4 && mouseY >= y && mouseY < y + cardH - 3) over = i;
                else card(g, i, false);
            }
            if (over >= 0) card(g, over, true);
            g.drawTextWithShadow(textRenderer, "Click a game to " + (closed && mode == Mode.GIVEAWAY ? "start it" : "select it"),
                    left, height - 12, 0xFFAAAAAA);
        }

        @Override
        public boolean shouldPause() { return false; }
    }

    private static final int HUD_W = 118, HUD_H = 48;
    private long hudToday, hudRead;

    private KeyBinding streakKey(String name, int key) {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding(name, InputUtil.Type.KEYSYM, key, KeyBinding.Category.MISC));
    }

    private void changeStreak(int by) {
        if (!on("ui.keys")) return;
        config.setProperty("streak", String.valueOf(Math.max(0, saved("streak", 0) + by)));
        saveConfig();
    }

    private int colour(String key, String fallback) {
        String hex = config.getProperty(key, fallback);
        if (!hex.matches("#[0-9a-fA-F]{6}")) hex = fallback;
        return 0xFF000000 | Integer.parseInt(hex.substring(1), 16);
    }

    /** 22020000000 becomes 22.02B. */
    private static String shortMoney(long v) {
        String[] units = {"", "K", "M", "B", "T"};
        double n = Math.abs((double) v);
        int u = 0;
        while (n >= 1000 && u < units.length - 1) { n /= 1000; u++; }
        return new java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols.getInstance(Locale.US)).format(n) + units[u];
    }

    private int saved(String key, int fallback) {
        try {
            return Integer.parseInt(config.getProperty(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Kept on screen even if the window has been made smaller since it was placed. */
    private int hudX() {
        int w = MinecraftClient.getInstance().getWindow().getScaledWidth();
        return Math.max(0, Math.min(w - HUD_W, saved("hud.x", w - HUD_W - 6)));
    }

    private int hudY() {
        int h = MinecraftClient.getInstance().getWindow().getScaledHeight();
        return Math.max(0, Math.min(h - HUD_H, saved("hud.y", 6)));
    }

    private int hudAlpha() {
        return Math.max(0, Math.min(100, saved("hud.alpha", 60))) * 255 / 100 << 24;
    }

    private static final String[] PALETTE = {"#4A3A12", "#E8A317", "#E8C25A", "#55FF55", "#FF5555",
            "#33D6E0", "#3F6BFF", "#A98BFF", "#FF5C9A", "#FFFFFF", "#202020"};

    private void nextColour(String key) {
        String now = config.getProperty(key, "");
        int i = Arrays.asList(PALETTE).indexOf(now.toUpperCase(Locale.ROOT));
        config.setProperty(key, PALETTE[(i + 1) % PALETTE.length]);
    }

    /** When the on-screen timer runs out, or 0 while it is stopped. */
    private long timerEnd;
    private static final int TIMER_W = 70, TIMER_H = 24;

    private void drawTimer(DrawContext g) {
        long left = timerEnd > 0 ? Math.max(0, (timerEnd - System.currentTimeMillis() + 999) / 1000)
                : saved("timer.secs", 30);
        int x = panelAt("timer.x", g.getScaledWindowWidth() - TIMER_W - 2),
                y = panelAt("timer.y", g.getScaledWindowHeight() - TIMER_H - 2);
        g.fill(x, y, x + TIMER_W, y + TIMER_H, 0x001C1C1C | hudAlpha());
        line(g, String.format("%d:%02d", left / 60, left % 60), x + TIMER_W / 2, y + 5, 1.8f,
                left <= 3 ? 0xFFFF5555 : 0xFFFFFFFF);
    }

    /** Drag the timer anywhere. */
    private class MoveTimer extends Screen {
        private boolean dragging, wasDown = true;
        private int grabX, grabY;

        MoveTimer() { super(Text.literal("Move timer")); }

        @Override
        protected void init() {
            addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> client.setScreen(new GameSelect(0, 3)))
                    .dimensions(width / 2 - 50, height - 28, 100, 20).build());
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            boolean down = GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            int x = panelAt("timer.x", width - TIMER_W - 2), y = panelAt("timer.y", height - TIMER_H - 2);
            if (down && !wasDown && mouseX >= x && mouseX < x + TIMER_W && mouseY >= y && mouseY < y + TIMER_H) {
                dragging = true;
                grabX = mouseX - x;
                grabY = mouseY - y;
            }
            if (!down) dragging = false;
            wasDown = down;
            if (dragging) {
                config.setProperty("timer.x", String.valueOf(mouseX - grabX));
                config.setProperty("timer.y", String.valueOf(mouseY - grabY));
            }
            drawTimer(g);
            g.drawCenteredTextWithShadow(textRenderer, "Drag the timer, then press Done", width / 2, height - 44, 0xFFFFFFFF);
        }

        @Override
        public void removed() { saveConfig(); }

        @Override
        public boolean shouldPause() { return false; }
    }

    private int panelAt(String key, int max) { return Math.max(1, Math.min(max, saved(key, 6))); }

    /** Drag the giveaway panel anywhere. */
    private class MoveHud extends Screen {
        private boolean dragging, wasDown = true;
        private int grabX, grabY;

        MoveHud() { super(Text.literal("Move giveaway")); }

        @Override
        protected void init() {
            addDrawableChild(ButtonWidget.builder(Text.literal("Done"), b -> client.setScreen(new GameSelect(0, 3)))
                    .dimensions(width / 2 - 50, height - 28, 100, 20).build());
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            boolean down = GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
            int pw = (int) (240 * panelScale()), ph = (int) (118 * panelScale());
            int x = panelAt("panel.x", width - pw - 2), y = panelAt("panel.y", height - ph - 2);
            if (down && !wasDown && mouseX >= x && mouseX < x + pw && mouseY >= y && mouseY < y + ph) {
                dragging = true;
                grabX = mouseX - x;
                grabY = mouseY - y;
            }
            if (!down) dragging = false;
            wasDown = down;
            if (dragging) {
                config.setProperty("panel.x", String.valueOf(mouseX - grabX));
                config.setProperty("panel.y", String.valueOf(mouseY - grabY));
            }
            g.fill(x, y, x + pw, y + ph, 0x001C1C1C | hudAlpha());
            g.drawCenteredTextWithShadow(textRenderer, "GIVEAWAY - drag me", x + pw / 2, y + ph / 2 - 4, 0xFFFFC83D);
        }

        @Override
        public void removed() { saveConfig(); }

        @Override
        public boolean shouldPause() { return false; }
    }

    /** One random dropper is the winner and lands in the middle; everyone else lands somewhere else. */
    private void setUpPlinko() {
        plinkoWinner = queue.get(random.nextInt(queue.size()));
        paths.clear();
        for (String name : queue) {
            int rights = 4;
            while (!name.equals(plinkoWinner) && rights == 4) rights = Integer.bitCount(random.nextInt(256));
            List<Boolean> path = new ArrayList<>();
            for (int i = 0; i < 8; i++) path.add(i < rights);
            Collections.shuffle(path, random);
            paths.add(path);
        }
    }

    private double fallTime() { return Math.min(3000, length * 400.0); }

    /** When each drop starts, spread so that the last one lands as the game time ends. */
    private double dropAt(int i) { return i * (length * 1000.0 - fallTime()) / Math.max(1, queue.size() - 1); }

    private void stepPlinko() {
        double t = System.currentTimeMillis() - introUntil;
        while (kicksDone < queue.size() && t >= dropAt(kicksDone) + fallTime()) {
            String name = queue.get(kicksDone++);
            if (!name.equals(plinkoWinner)) {
                entries.remove(name);
                eliminated.add(0, name);
            }
        }
        if (t >= length * 1000.0) {
            eliminating = false;
            win(plinkoWinner);
        }
    }

    private void head(DrawContext g, String name, int x, int y) {
        Identifier skin = skinOf(name);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x, y);
        g.getMatrices().scale(1.4f, 1.4f);
        part(g, skin, -4, -4, 8, 8, 8, 8);
        part(g, skin, -4, -4, 40, 8, 8, 8);
        g.getMatrices().popMatrix();
    }

    private void drawPlinko(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight(), cx = w / 2;
        int slot = Math.max(12, Math.min(30, (w - 208) / 9)), top = 40, floor = h - 8;
        int row = Math.max(8, (floor - 40 - top) / 8);
        double t = System.currentTimeMillis() - introUntil;
        g.fill(0, 0, w, h, 0xFF0E0D12);
        g.drawCenteredTextWithShadow(font, "ANTONLAM'S HUMAN PLINKO", cx, 6, 0xFFFFD23F);
        int dropped = 0;
        while (dropped < queue.size() && t >= dropAt(dropped)) dropped++;
        g.drawCenteredTextWithShadow(font, dropped + "/" + queue.size() + " dropped", cx, 19, 0xFFFFFFFF);
        nameList(g, "STILL IN (" + entries.size() + ")", new ArrayList<>(entries.keySet()), 4, h, 0xFF55FF55);
        nameList(g, "OUT (" + eliminated.size() + ")", eliminated, w - 100, h, 0xFFFF5555);

        for (int r = 0; r < 8; r++)
            for (int j = 0; j < r + 2; j++) {
                int px = cx + (int) ((j - (r + 1) / 2.0) * slot), py = top + r * row;
                g.fill(px - 2, py - 2, px + 2, py + 2, 0xFFFFFFFF);
            }
        for (int k = 0; k < 9; k++) {
            int sx = cx + (k - 4) * slot;
            g.fill(sx - slot / 2 + 1, floor - 32, sx + slot / 2 - 1, floor, k == 4 ? 0xFFE8C25A : 0xFF33323A);
            g.drawCenteredTextWithShadow(font, k == 4 ? "WIN" : "x", sx, floor - 10, 0xFFFFFFFF);
        }

        int[] stacked = new int[9];
        for (int i = 0; i < dropped; i++) {
            List<Boolean> path = paths.get(i);
            String name = queue.get(i);
            double p = Math.min(1, (t - dropAt(i)) / fallTime());
            if (p >= 1) {
                int k = (int) path.stream().filter(b -> b).count();
                head(g, name, cx + (k - 4) * slot, floor - 16 - Math.min(3, stacked[k]++) * 8);
                continue;
            }
            // Eight bounces, each half a slot left or right, then the drop into the slot.
            double u = p * 9, offset = 0;
            int bounce = Math.min(8, (int) u);
            for (int b = 0; b < bounce; b++) offset += path.get(b) ? 0.5 : -0.5;
            if (bounce < 8) offset += (path.get(bounce) ? 0.5 : -0.5) * (u - bounce);
            double y = top - 10 + u * row - Math.sin((u - bounce) * Math.PI) * 5;
            if (bounce >= 8) y = top - 10 + 8 * row + (u - 8) * (floor - 16 - (top - 10 + 8 * row));
            int px = cx + (int) (offset * slot);
            head(g, name, px, (int) y);
            if (queue.size() <= 20) g.drawCenteredTextWithShadow(font, name, px, (int) y - 16, 0xFFFFFFFF);
        }
    }

    private static void disc(DrawContext g, int cx, int cy, int r, int color) {
        for (int dy = -r; dy < r; dy++) {
            int half = (int) Math.sqrt(r * (double) r - (dy + 0.5) * (dy + 0.5));
            g.fill(cx - half, cy + dy, cx + half, cy + dy + 1, color);
        }
    }

    private Identifier skinOf(String name) {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerListEntry online = mc.getNetworkHandler() == null ? null : mc.getNetworkHandler().getPlayerListEntry(name);
        if (online != null) return online.getSkinTextures().body().texturePath();
        return skins.computeIfAbsent(name, n -> {
            var lookup = mc.getPlayerSkinCache().getSupplier(ProfileComponent.ofDynamic(n));
            return () -> lookup.get().getTextures().body().texturePath();
        }).get();
    }

    /** A column of names beside the arena, with a count of any that don't fit. */
    private void nameList(DrawContext g, String title, List<String> names, int x, int h, int color) {
        TextRenderer font = MinecraftClient.getInstance().textRenderer;
        g.fill(x, 18, x + 96, h - 4, 0x66000000);
        g.drawTextWithShadow(font, title, x + 4, 22, color);
        int rows = Math.max(1, (h - 44) / 10);
        int shown = names.size() > rows ? rows - 1 : names.size();
        for (int i = 0; i < shown; i++)
            g.drawTextWithShadow(font, font.trimToWidth(names.get(i), 90), x + 4, 34 + i * 10, color);
        if (shown < names.size())
            g.drawTextWithShadow(font, "+" + (names.size() - shown) + " more", x + 4, 34 + shown * 10, 0xFFAAAAAA);
    }

    /** A whole standing player, feet at y = 16. A non-zero step lifts one leg. */
    private static void body(DrawContext g, Identifier skin, float step) {
        part(g, skin, -4, -16, 8, 8, 8, 8);
        part(g, skin, -4, -16, 40, 8, 8, 8);
        part(g, skin, -4, -8, 20, 20, 8, 12);
        part(g, skin, -8, -8, 44, 20, 4, 12);
        part(g, skin, 4, -8, 36, 52, 4, 12);
        part(g, skin, -4, 4 + (int) Math.min(0, step), 4, 20, 4, 12);
        part(g, skin, 0, 4 + (int) Math.min(0, -step), 20, 52, 4, 12);
    }

    /** The 3, 2, 1 screen shown after sign-ups close. */
    private void drawIntro(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight();
        float fit = Math.min(w / 480f, h / 270f);
        long now = System.currentTimeMillis();
        float t = now % 100000 / 1000f;

        g.fill(0, 0, w, h, 0xFF08070C);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(w / 2f, h / 2f);
        g.getMatrices().scale(fit, fit);
        for (int i = 0; i < 14; i++) {
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(0, -58);
            g.getMatrices().rotate(t / 4 + i * (float) Math.PI / 7);
            g.fill(0, -4, 420, 4, 0x22C9783A);
            g.getMatrices().popMatrix();
        }

        line(g, "ANTONLAM'S GIVEAWAYS", 0, -126, 1.2f, 0xFFD9B45A);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(-40, -98);
        g.getMatrices().scale(5f, 5f);
        gameIcon(g, game, 0, 0);
        g.getMatrices().popMatrix();
        line(g, GAMES[game].toUpperCase(Locale.ROOT), 0, -6, 4f, 0xFFB5772F);
        line(g, fighterCount + " PLAYERS \u2022 " + (game == 0 ? "LAST ONE STANDING" : game < 2 ? "KNOCKOUT" : duel() ? "1V1 BRACKET" : game < 15 ? "CONTEST" : game == 20 ? "LAND ON WIN" : "LUCK"), 0, 36, 1.3f, 0xFFFFFFFF);
        String count = String.valueOf(Math.max(1, (introUntil - now + 999) / 1000));
        line(g, count, 0, -48, 12f, 0xFFFFFF55);

        int shown = Math.min(5, introPlayers.size());
        for (int i = 0; i < shown; i++) {
            g.getMatrices().pushMatrix();
            g.getMatrices().translate((i - (shown - 1) / 2f) * 90, 92 + (float) Math.sin(t * 4 + i) * 3);
            g.getMatrices().scale(2.4f, 2.4f);
            body(g, skinOf(introPlayers.get(i)), 0);
            g.getMatrices().popMatrix();
        }
        g.getMatrices().popMatrix();
    }

    private void drawArena(DrawContext g) {
        if (System.currentTimeMillis() < introUntil) { drawIntro(g); return; }
        if (game == 1) { drawFootball(g); return; }
        if (game == 20) { drawPlinko(g); return; }
        if (game >= 2) { drawTimed(g); return; }
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight();
        int cx = w / 2, cy = h / 2 + 4, radius = (int) Math.max(40, Math.min((h - 24) * 0.48, w / 2.0 - 104));
        g.fill(0, 0, w, h, 0xFF0E0D12);
        disc(g, cx, cy, radius, 0xFF6E1A1A);
        int safe = (int) (radius * zone / 100);
        disc(g, cx, cy, safe + 2, 0xFFE8B53A);
        disc(g, cx, cy, safe, 0xFF2B3322);
        g.drawCenteredTextWithShadow(font, "ANTONLAM'S BATTLE ROYALE  |  " + fighters.size() + "/" + fighterCount + " alive",
                cx, 4, 0xFFFFD23F);

        nameList(g, "STILL IN (" + fighters.size() + ")", new ArrayList<>(fighters.keySet()), 4, h, 0xFF55FF55);
        nameList(g, "OUT (" + eliminated.size() + ")", eliminated, w - 100, h, 0xFFFF5555);

        float size = Math.max(0.5f, radius / 180f);
        List<Map.Entry<String, double[]>> order = new ArrayList<>(fighters.entrySet());
        order.sort(Comparator.comparingDouble((Map.Entry<String, double[]> e) -> e.getValue()[1]));
        for (Map.Entry<String, double[]> e : order) {
            double[] p = e.getValue();
            Identifier skin = skinOf(e.getKey());
            float step = (float) Math.sin(battleTicks * 0.7 + p[2]) * 2;
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(cx + (float) (p[0] * radius / 100), cy + (float) (p[1] * radius / 100));
            g.getMatrices().scale(size, size);
            body(g, skin, step);
            g.getMatrices().popMatrix();
            if (fighters.size() <= 10)
                g.drawCenteredTextWithShadow(font, e.getKey(), cx + (int) (p[0] * radius / 100),
                        cy + (int) (p[1] * radius / 100 + 17 * size), 0xFFFFFFFF);
        }
    }

    private void celebrate(String winner, String title, String source, String reward) {
        champion = winner;
        winTitle = title;
        winSource = source;
        winReward = reward;
        celebrateUntil = System.currentTimeMillis() + 10_000;
    }

    /** Winner screen: light rays, their skin dancing on gold, a name card, floating loot and confetti. */
    private void drawCelebration(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerListEntry online = mc.getNetworkHandler() == null ? null : mc.getNetworkHandler().getPlayerListEntry(champion);
        Identifier skin = (online != null ? online.getSkinTextures()
                : mc.getPlayerSkinCache().getSupplier(ProfileComponent.ofDynamic(champion)).get().getTextures())
                .body().texturePath();
        float t = System.currentTimeMillis() % 100000 / 130f;
        int w = mc.getWindow().getScaledWidth(), h = mc.getWindow().getScaledHeight();
        float fit = Math.min(w / 480f, h / 270f);

        g.fill(0, 0, w, h, 0xD80E0C16);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(w / 2f, h / 2f);
        g.getMatrices().scale(fit, fit);

        for (int i = 0; i < 14; i++) {
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(-155, -5);
            g.getMatrices().rotate(t / 25 + i * (float) Math.PI / 7);
            g.fill(0, -7, 420, 7, 0x22FFC83D);
            g.getMatrices().popMatrix();
        }

        int[] colors = {0xFFFFC83D, 0xFF33D6A6, 0xFFFF4F9A, 0xFF44C8F5, 0xFFFF7A45, 0xFF9B6BFF};
        for (int i = 0; i < 40; i++) {
            int px = (i * 137) % 480 - 240;
            int py = (int) ((i * 71 + t * (3 + i % 4)) % 270) - 135;
            int size = 2 + i % 3;
            g.fill(px, py, px + size, py + size, colors[i % colors.length]);
        }

        // Gold block under the character.
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(-191, 42);
        g.getMatrices().scale(4.5f, 4.5f);
        icon(g, Items.GOLD_BLOCK, 0, 0);
        g.getMatrices().popMatrix();

        g.getMatrices().pushMatrix();
        g.getMatrices().translate(-155 + (float) Math.sin(t / 3) * 3, -8 - Math.abs((float) Math.sin(t / 1.5f)) * 8);
        g.getMatrices().rotate((float) Math.sin(t / 3) * 0.08f);
        g.getMatrices().scale(4f, 4f);
        part(g, skin, -4, -16, 8, 8, 8, 8);    // head
        part(g, skin, -4, -16, 40, 8, 8, 8);   // hat layer
        part(g, skin, -4, -8, 20, 20, 8, 12);  // body
        part(g, skin, -4, 4, 4, 20, 4, 12);    // legs
        part(g, skin, 0, 4, 20, 52, 4, 12);
        arm(g, skin, -6, 2.4f + (float) Math.sin(t) * 0.4f, 44, 20); // waving
        arm(g, skin, 6, -0.15f, 36, 52);
        g.getMatrices().popMatrix();

        g.fill(-72, -77, 232, 57, 0xFFC9A030);
        g.fill(-68, -73, 228, 53, 0xF0806520);
        g.fill(-64, -69, 224, -67, 0xFFFFD75E);
        line(g, winTitle, 80, -60, 1.4f, 0xFFFFD23F);
        line(g, champion, 80, -38, 3.5f, 0xFFFFFFFF);
        line(g, winSource, 80, 7, 1.3f, 0xFFB98CFF);
        line(g, winReward, 80, 30, 1.3f, 0xFFFFFFFF);

        Item[] loot = {Items.DIAMOND, Items.EMERALD, Items.TOTEM_OF_UNDYING, Items.SLIME_BALL, Items.DIAMOND, Items.EMERALD};
        int[][] spots = {{-228, -10}, {-112, 0}, {-96, -95}, {-58, -48}, {190, 80}, {20, 72}};
        for (int i = 0; i < loot.length; i++) {
            g.getMatrices().pushMatrix();
            g.getMatrices().translate(spots[i][0], spots[i][1] + (float) Math.sin(t / 2 + i) * 6);
            g.getMatrices().scale(1.8f, 1.8f);
            icon(g, loot[i], 0, 0);
            g.getMatrices().popMatrix();
        }
        g.getMatrices().popMatrix();
    }

    /** Centred text, shrunk if it would spill out of the name card. */
    private static void line(DrawContext g, String text, int x, int y, float size, int color) {
        TextRenderer font = MinecraftClient.getInstance().textRenderer;
        float scale = Math.min(size, 280f / Math.max(1, font.getWidth(text)));
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x, y);
        g.getMatrices().scale(scale, scale);
        g.drawCenteredTextWithShadow(font, text, 0, 0, color);
        g.getMatrices().popMatrix();
    }

    private static void arm(DrawContext g, Identifier skin, int shoulder, float angle, int u, int v) {
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(shoulder, -6);
        g.getMatrices().rotate(angle);
        part(g, skin, -2, -2, u, v, 4, 12);
        g.getMatrices().popMatrix();
    }

    private static void part(DrawContext g, Identifier skin, int x, int y, int u, int v, int w, int h) {
        g.drawTexture(RenderPipelines.GUI_TEXTURED, skin, x, y, u, v, w, h, w, h, 64, 64);
    }

    private String hint() { return joinWord + " <name>"; }

    private void fromStream(int mine, String viewer, String message) {
        MinecraftClient.getInstance().execute(() -> { if (round == mine) enter(viewer, null, message); });
    }

    private boolean live(int mine) { return round == mine && mode == Mode.GIVEAWAY; }

    private void notify(String text) { MinecraftClient.getInstance().execute(() -> say(text)); }

    private void connectStreams() {
        int mine = ++round;
        String twitch = config.getProperty("twitch", "").trim().replaceAll(".*/|#|@", "").toLowerCase(Locale.ROOT);
        String video = config.getProperty("youtube", "").trim();
        String key = config.getProperty("apikey", "").trim();
        if (on("ui.twitch") && !twitch.isEmpty()) background(() -> readTwitch(mine, twitch));
        if (on("ui.youtube") && !video.isEmpty() && !key.isEmpty()) background(() -> readYouTube(mine, video, key));
    }

    private static void background(Runnable task) {
        Thread t = new Thread(task, "antonlam-stream");
        t.setDaemon(true);
        t.start();
    }

    private void readTwitch(int mine, String channel) {
        try (Socket socket = SSLSocketFactory.getDefault().createSocket("irc.chat.twitch.tv", 6697)) {
            socket.setSoTimeout(2000);
            Writer out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out.write("NICK justinfan48213\r\nJOIN #" + channel + "\r\n");
            out.flush();
            notify("Reading Twitch chat: " + channel);
            Pattern chat = Pattern.compile("^:(\\w+)!\\S+ PRIVMSG #\\S+ :(.*)$");
            while (live(mine)) {
                try {
                    String line = in.readLine();
                    if (line == null) break;
                    if (line.startsWith("PING")) { out.write("PONG :tmi.twitch.tv\r\n"); out.flush(); }
                    Matcher m = chat.matcher(line);
                    if (m.find()) fromStream(mine, "twitch:" + m.group(1), m.group(2));
                } catch (SocketTimeoutException ignored) { }
            }
            if (live(mine)) notify("Twitch chat disconnected.");
        } catch (IOException e) {
            notify("Couldn't connect to Twitch chat.");
        }
    }

    private static JsonObject get(HttpClient http, String url) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IOException("YouTube error " + r.statusCode());
        return JsonParser.parseString(r.body()).getAsJsonObject();
    }

    private void readYouTube(int mine, String video, String key) {
        Matcher m = Pattern.compile("(?:v=|youtu\\.be/|live/)([\\w-]{11})").matcher(video);
        String id = m.find() ? m.group(1) : video;
        String api = "https://www.googleapis.com/youtube/v3/";
        long started = System.currentTimeMillis() - 2000;
        try {
            HttpClient http = HttpClient.newHttpClient();
            String chatId = get(http, api + "videos?part=liveStreamingDetails&id=" + id + "&key=" + key)
                    .getAsJsonArray("items").get(0).getAsJsonObject()
                    .getAsJsonObject("liveStreamingDetails").get("activeLiveChatId").getAsString();
            notify("Reading YouTube chat.");
            String page = "";
            while (live(mine)) {
                JsonObject data = get(http, api + "liveChat/messages?part=snippet&maxResults=2000&liveChatId="
                        + chatId + "&key=" + key + page);
                data.getAsJsonArray("items").forEach(item -> {
                    JsonObject x = item.getAsJsonObject().getAsJsonObject("snippet");
                    if (x.has("displayMessage") && x.has("authorChannelId")
                            && Instant.parse(x.get("publishedAt").getAsString()).toEpochMilli() >= started)
                        fromStream(mine, "youtube:" + x.get("authorChannelId").getAsString(),
                                x.get("displayMessage").getAsString());
                });
                page = "&pageToken=" + data.get("nextPageToken").getAsString();
                Thread.sleep(Math.max(5000, data.get("pollingIntervalMillis").getAsLong()));
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            notify("Couldn't read YouTube chat. Check the link, API key and that you're live.");
        }
    }

    private void drawAuction(DrawContext g) {
        TextRenderer font = MinecraftClient.getInstance().textRenderer;
        long left = Math.max(0, (endsAt - System.currentTimeMillis() + 999) / 1000);
        int x = 6, y = 6;
        g.fill(x, y, x + 200, y + 78, 0x901C1C1C);
        icon(g, auctionItem, x + 4, y + 4);
        g.drawTextWithShadow(font, font.trimToWidth(auctionItem.getName().getString(), 170), x + 24, y + 8, 0xFFFFC83D);
        g.drawTextWithShadow(font, worth > 0 ? "Worth: $" + money(worth) : "AUCTION", x + 6, y + 24, 0xFFAAAAAA);
        g.drawTextWithShadow(font, topBidder == null ? "Min bid: $" + money(amount)
                : font.trimToWidth(topBidder + ": $" + money(amount), 188), x + 6, y + 36, 0xFF55FF55);
        g.drawTextWithShadow(font, "Time: " + String.format("%d:%02d", left / 60, left % 60), x + 6, y + 48, 0xFFFFFFFF);
        g.drawTextWithShadow(font, "Type: bid <amount> (raise $" + money(minStep) + ")", x + 6, y + 64, 0xFFAAAAAA);
    }

    /** Pick any item, then set its worth, the minimum bid and the timer. */
    private class AuctionSetup extends Screen {
        private final ButtonWidget[] results = new ButtonWidget[6];
        private final Item[] found = new Item[6];
        private TextFieldWidget search, worthField, minBid, raise, time;

        AuctionSetup() { super(Text.literal("Auction")); }

        @Override
        protected void init() {
            int x = width / 2 - 150, y = height / 2 - 100;
            search = box(x + 20, y + 10, 280, "", "Search item");
            for (int i = 0; i < results.length; i++) {
                int n = i;
                results[i] = addDrawableChild(ButtonWidget.builder(Text.empty(), b -> {
                    auctionItem = found[n];
                }).dimensions(x + 20 + (i % 2) * 150, y + 36 + (i / 2) * 22, 130, 20).build());
            }
            worthField = box(x, y + 130, 70, "1m", "Worth");
            minBid = box(x + 77, y + 130, 70, "500k", "Min bid");
            raise = box(x + 154, y + 130, 70, "100k", "Min raise");
            time = box(x + 231, y + 130, 69, "60", "Seconds");
            addDrawableChild(ButtonWidget.builder(Text.literal("Start auction"), b -> startAuction())
                    .dimensions(x + 48, y + 180, 100, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> client.setScreen(new Menu()))
                    .dimensions(x + 152, y + 180, 100, 20).build());
            search.setChangedListener(this::find);
            find("");
        }

        private TextFieldWidget box(int x, int y, int w, String start, String label) {
            TextFieldWidget f = new TextFieldWidget(textRenderer, x, y, w, 20, Text.literal(label));
            f.setText(start);
            return addDrawableChild(f);
        }

        /** Shortest matching names first, so "diamond" lists Diamond before Diamond Chestplate. */
        private void find(String typed) {
            String q = typed.trim().toLowerCase(Locale.ROOT);
            List<Item> matches = new ArrayList<>();
            for (Item item : Registries.ITEM) {
                if (item != Items.AIR && (item.getName().getString().toLowerCase(Locale.ROOT).contains(q)
                        || Registries.ITEM.getId(item).getPath().contains(q))) matches.add(item);
            }
            matches.sort(Comparator.comparingInt((Item i) -> i.getName().getString().length()));
            for (int i = 0; i < results.length; i++) {
                results[i].visible = i < matches.size();
                if (i >= matches.size()) continue;
                found[i] = matches.get(i);
                results[i].setMessage(found[i].getName());
            }
        }

        private void startAuction() {
            int secs;
            try {
                secs = Integer.parseInt(time.getText().trim());
            } catch (NumberFormatException e) {
                say("Seconds must be a number.");
                return;
            }
            if (secs < 10 || secs > 3600) { say("Use 10 to 3600 seconds."); return; }
            long value = parse(worthField.getText().trim()), min = parse(minBid.getText().trim()),
                    step = parse(raise.getText().trim());
            if (value <= 0 || min <= 0 || step <= 0) { say("Bad amount. Try 500k or 2.5m."); return; }
            if (mode != Mode.NONE) { say("Finish or cancel the current one first."); return; }
            worth = value;
            start(Mode.AUCTION, secs, min, step);
            client.setScreen(null);
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            int x = width / 2 - 150, y = height / 2 - 100;
            g.drawTextWithShadow(textRenderer, "Search any item", x + 20, y - 2, 0xFFAAAAAA);
            for (int i = 0; i < results.length; i++)
                if (results[i].visible) icon(g, found[i], x + (i % 2) * 150, y + 38 + (i / 2) * 22);
            g.drawCenteredTextWithShadow(textRenderer, "Selected: " + auctionItem.getName().getString(),
                    width / 2, y + 106, 0xFFFFC83D);
            int labelWidth = textRenderer.getWidth("Selected: " + auctionItem.getName().getString());
            icon(g, auctionItem, width / 2 - labelWidth / 2 - 20, y + 102);
            String[] labels = {"Worth", "Min bid", "Min raise", "Seconds"};
            for (int i = 0; i < 4; i++) g.drawTextWithShadow(textRenderer, labels[i], x + i * 77, y + 119, 0xFFAAAAAA);
        }

        @Override
        public boolean shouldPause() { return false; }
    }

    private class History extends Screen {
        History() { super(Text.literal("History")); }

        @Override
        protected void init() {
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> client.setScreen(new Menu()))
                    .dimensions(width / 2 - 50, height - 28, 100, 20).build());
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            g.drawCenteredTextWithShadow(textRenderer, "Last money entries", width / 2, 12, 0xFFFFD700);
            try {
                List<String> lines = Files.exists(log) ? Files.readAllLines(log) : List.of();
                int y = 28;
                for (int i = lines.size() - 1; i >= 0 && y < height - 44; i--, y += 12) {
                    String[] p = lines.get(i).split(",", 3);
                    long v = Long.parseLong(p[1]);
                    g.drawCenteredTextWithShadow(textRenderer, (v > 0 ? "+$" : "-$") + money(Math.abs(v)) + "  " + p[2],
                            width / 2, y, v > 0 ? 0xFF55FF55 : 0xFFFF5555);
                }
            } catch (IOException | RuntimeException e) {
                g.drawCenteredTextWithShadow(textRenderer, "Couldn't read the log.", width / 2, 28, 0xFFFF5555);
            }
        }
    }

    private class Form extends Screen {
        private final String[] keys, labels;
        private final TextFieldWidget[] fields;

        Form(String title, String[] keys, String[] labels) {
            super(Text.literal(title));
            this.keys = keys;
            this.labels = labels;
            this.fields = new TextFieldWidget[keys.length];
        }

        @Override
        protected void init() {
            for (int i = 0; i < keys.length; i++) {
                fields[i] = new TextFieldWidget(textRenderer, width / 2 - 150, 36 + i * 36, 300, 20, Text.literal(labels[i]));
                fields[i].setMaxLength(200);
                if (!keys[i].equals("apikey")) fields[i].setText(config.getProperty(keys[i], keys[i].equals("join") ? joinWord : ""));
                addDrawableChild(fields[i]);
            }
            addDrawableChild(ButtonWidget.builder(Text.literal("Save"), b -> {
                for (int i = 0; i < keys.length; i++) {
                    String v = fields[i].getText().trim();
                    // A blank key or command keeps the saved one; the key is never shown on screen.
                    if (v.isEmpty() && (keys[i].equals("apikey") || keys[i].equals("join"))) continue;
                    config.setProperty(keys[i], v);
                }
                joinWord = config.getProperty("join", joinWord).toLowerCase(Locale.ROOT);
                saveConfig();
                client.setScreen(new Menu());
            }).dimensions(width / 2 - 102, 184, 100, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> client.setScreen(new Menu()))
                    .dimensions(width / 2 + 2, 184, 100, 20).build());
        }

        @Override
        public void render(DrawContext g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            for (int i = 0; i < keys.length; i++)
                g.drawTextWithShadow(textRenderer, labels[i], width / 2 - 150, 25 + i * 36, 0xFFAAAAAA);
        }
    }

    private void saveConfig() {
        try (Writer w = Files.newBufferedWriter(dir.resolve("donuthost.properties"))) {
            config.store(w, "antonlam's mod settings");
        } catch (IOException e) {
            say("Couldn't save settings.");
        }
    }

    private void giveaway(int seconds, String text) {
        if (text.isBlank()) { say("Enter a prize."); return; }
        if (mode == Mode.NONE) prize = text.trim();
        start(Mode.GIVEAWAY, seconds, 0, 0);
    }

    private void drawPanel(DrawContext g) {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        if (eliminating) { if (on("ui.arena")) drawArena(g); return; }
        if (!on("ui.panel")) return;
        long now = System.currentTimeMillis();
        long left = Math.max(0, (endsAt - now + 999) / 1000);
        float zoom = panelScale();
        int w = 240, x = panelAt("panel.x", g.getScaledWindowWidth() - (int) (w * zoom) - 2),
                y = panelAt("panel.y", g.getScaledWindowHeight() - (int) (120 * zoom));
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x, y);
        g.getMatrices().scale(zoom, zoom);
        g.getMatrices().translate(-x, -y);
        g.fill(x - 1, y - 1, x + w + 1, y + 119, 0x00B8962E | hudAlpha() / 2);
        g.fill(x, y, x + w, y + 118, 0x001C1C1C | hudAlpha());

        icon(g, Items.CHEST, x + 4, y + 2);
        g.drawTextWithShadow(font, "GIVEAWAY", x + 24, y + 6, 0xFFFFC83D);
        String count = String.valueOf(entries.size());
        int badge = x + w - 28 - font.getWidth(count);
        g.fill(badge, y + 2, x + w - 3, y + 17, 0xFF3A3010);
        icon(g, Items.PLAYER_HEAD, badge + 2, y + 1);
        g.drawTextWithShadow(font, count, badge + 21, y + 6, 0xFFFFFFFF);
        g.fill(x, y + 19, x + w, y + 20, 0xFF5A4A1A);

        icon(g, Items.CLOCK, x + 4, y + 27);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x + 23, y + 27);
        g.getMatrices().scale(1.7f, 1.7f);
        g.drawTextWithShadow(font, closed ? "CLOSED" : String.format("%d:%02d", left / 60, left % 60), 0, 0,
                closed ? 0xFFFF5555 : 0xFFFFFFFF);
        g.getMatrices().popMatrix();

        g.fill(x + 93, y + 24, x + 94, y + 46, 0xFF555555);
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x + 99, y + 27);
        g.getMatrices().scale(2f, 2f);
        g.drawTextWithShadow(font, "$", 0, 0, 0xFF55FF55);
        g.getMatrices().popMatrix();
        g.drawTextWithShadow(font, "PRIZE", x + 114, y + 25, 0xFF888888);
        long cash = parse(prize);
        g.drawTextWithShadow(font, font.trimToWidth(cash > 0 ? "$" + prize : prize, 46), x + 114, y + 36, 0xFFFFC83D);

        g.fill(x + 161, y + 24, x + 162, y + 46, 0xFF555555);
        if (closed) g.drawTextWithShadow(font, "Entries closed", x + 166, y + 31, 0xFFFF5555);
        else {
            g.drawTextWithShadow(font, "Type in chat", x + 167, y + 25, 0xFF888888);
            g.drawTextWithShadow(font, font.trimToWidth(joinWord, 68), x + 167, y + 36, 0xFFFFC83D);
        }
        g.fill(x, y + 49, x + w, y + 50, 0xFF5A4A1A);

        List<Map.Entry<String, Long>> newest = new ArrayList<>(entries.entrySet());
        Collections.reverse(newest);
        for (int i = 0; i < Math.min(8, newest.size()); i++) {
            String name = newest.get(i).getKey();
            int cx = x + 5 + (i % 2) * 118, cy = y + 53 + (i / 2) * 13;
            g.fill(cx, cy, cx + 112, cy + 12, (i == 0 ? 0x004A3B10 : 0x002A2A2A) | hudAlpha());
            PlayerListEntry player = mc.getNetworkHandler() == null ? null : mc.getNetworkHandler().getPlayerListEntry(name);
            if (player != null) PlayerSkinDrawer.draw(g, player.getSkinTextures(), cx + 2, cy + 2, 8);
            else if (name.startsWith(".")) g.fill(cx + 2, cy + 2, cx + 10, cy + 10, 0xFF7A5230);
            else drawHead(g, name, cx + 1, cy + 1);
            long ago = (now - newest.get(i).getValue()) / 1000;
            String age = ago < 60 ? ago + "s" : ago / 60 + "m";
            g.drawTextWithShadow(font, font.trimToWidth(name, 78), cx + 13, cy + 2, i == 0 ? 0xFFFFD700 : 0xFFDDDDDD);
            g.drawTextWithShadow(font, age, cx + 110 - font.getWidth(age), cy + 2, 0xFF888888);
        }
        if (newest.size() > 8) {
            String more = "+" + (newest.size() - 8) + " more";
            g.drawTextWithShadow(font, more, x + w - 6 - font.getWidth(more), y + 107, 0xFF888888);
        }
        g.getMatrices().popMatrix();
    }

    /** Shows the skin of a player who isn't in the tab list; Minecraft looks it up by name. */
    private void drawHead(DrawContext g, String name, int x, int y) {
        ItemStack head = heads.computeIfAbsent(name, n -> {
            ItemStack stack = new ItemStack(Items.PLAYER_HEAD);
            stack.set(DataComponentTypes.PROFILE, ProfileComponent.ofDynamic(n));
            return stack;
        });
        g.getMatrices().pushMatrix();
        g.getMatrices().translate(x, y);
        g.getMatrices().scale(0.65f, 0.65f);
        g.drawItem(head, 0, 0);
        g.getMatrices().popMatrix();
    }

    private static void icon(DrawContext g, Item item, int x, int y) {
        g.drawItem(new ItemStack(item), x, y);
    }

    private void start(Mode next, int seconds, long value, long step) {
        if (mode != Mode.NONE) { say("Finish or cancel the current one first."); return; }
        if ((next == Mode.AUCTION && value <= 0) || (next == Mode.AUCTION && step <= 0)) { say("Bad amount. Try 500k or 2.5m."); return; }
        mode = next;
        amount = value;
        minStep = step;
        topBidder = null;
        entries.clear();
        viewers.clear();
        fighters.clear();
        eliminating = false;
        closed = false;
        duration = seconds * 1000L;
        endsAt = System.currentTimeMillis() + seconds * 1000L;
        say(next == Mode.GIVEAWAY
                ? "Started. Tell chat to type: " + joinWord
                : "Started. Tell chat to type: bid <amount>");
        if (next == Mode.GIVEAWAY) connectStreams();
    }

    private void finish() {
        if (mode == Mode.GIVEAWAY) {
            List<String> names = new ArrayList<>(entries.keySet());
            if (eliminating) say("Battle stopped, no winner.");
            else if (names.isEmpty()) say("Giveaway over, nobody entered.");
            else {
                if (!closed) {
                    closed = true;
                    sound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f);
                }
                say("Entries closed. Press H and choose a game.");
                return;
            }
        } else {
            if (topBidder == null) say("Auction over, no bids.");
            else {
                celebrate(topBidder, "ANTONLAM'S AUCTION WINNER", "via Minecraft",
                        auctionItem.getName().getString() + " for $" + money(amount));
                say("Winner: " + topBidder + " gets " + auctionItem.getName().getString() + " for $" + money(amount)
                        + ". Wait for payment before handing over.");
            }
        }
        mode = Mode.NONE;
    }

    private void read(String raw) {
        String text = raw.replaceAll("§.", "").trim();

        Matcher paid = match("received", text);
        if (paid != null) { record(Math.max(0, parse(paid.group(2))), "from " + paid.group(1)); return; }
        Matcher sent = match("sent", text);
        if (sent != null) { record(-Math.max(0, parse(sent.group(2))), "paid " + sent.group(1)); return; }
        Matcher sold = match("sold", text);
        if (sold != null) { record(Math.max(0, parse(sold.group(2))), "sale to " + sold.group(1)); return; }

        Matcher chat = match("chat", text);
        if (chat == null || mode == Mode.NONE) return;
        String name = chat.group(1);
        String message = chat.group(2).trim();
        String body = message.toLowerCase(Locale.ROOT);
        if (name.equalsIgnoreCase(MinecraftClient.getInstance().getSession().getUsername())) return;

        if (mode == Mode.GIVEAWAY) enter("game:" + name, name, message);
        if (mode == Mode.AUCTION && body.startsWith("bid ")) {
            long bid = parse(body.substring(4).trim());
            long needed = topBidder == null ? amount : amount + minStep;
            if (bid >= needed) {
                amount = bid;
                topBidder = name;
                // Anti-snipe: a late bid leaves at least 10 seconds.
                endsAt = Math.max(endsAt, System.currentTimeMillis() + 10_000);
                say("Top bid: " + name + " $" + money(bid));
            }
        }
    }

    private Matcher match(String key, String text) {
        try {
            String regex = config.getProperty(key, "");
            if (regex.isBlank()) return null;
            Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(text);
            return m.groupCount() >= 2 && m.find() ? m : null;
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    private void loadConfig() {
        // Guessed formats. Edit config/donuthost.properties to match the real lines.
        String oldReceived = "^(\\.?\\w{3,16}) paid you \\$([\\d.,]+[KMBT]?)";
        String newReceived = "^(\\.?\\w{3,16}) pa(?:id|yed) you \\$?([\\d.,]+[KMBT]?)";
        config.setProperty("received", newReceived);
        config.setProperty("sold", "^(\\.?\\w{3,16}) bought your .+ for \\$([\\d.,]+[KMBT]?)");
        String oldChat = "(\\.?\\b\\w{3,16})\\s*(?::|»)\\s+(.+)$";
        // Anchored: nothing before the name may contain a separator, so text inside a message can't pose as a sender.
        String newChat = "^(?:[^:»]*?[\\s\\]])?(\\.?\\b\\w{3,16})\\s*(?::|»)\\s+(.+)$";
        config.setProperty("chat", newChat);
        config.setProperty("sent", "^You paid (\\.?\\w{3,16}) \\$([\\d.,]+[KMBT]?)");
        Path file = dir.resolve("donuthost.properties");
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file)) { config.load(r); }
                if (oldChat.equals(config.getProperty("chat"))) config.setProperty("chat", newChat);
                if (oldReceived.equals(config.getProperty("received"))) config.setProperty("received", newReceived);
            } else {
                try (Writer w = Files.newBufferedWriter(file)) { config.store(w, "Chat patterns (regex)"); }
            }
        } catch (IOException e) {
            System.err.println("antonlam's mod config: " + e);
        }
        joinWord = config.getProperty("join", joinWord);
    }

    static long parse(String s) {
        try {
            String t = s.replace("$", "").replace(",", "").toUpperCase(Locale.ROOT);
            int unit = "KMBT".indexOf(t.charAt(t.length() - 1));
            if (unit >= 0) t = t.substring(0, t.length() - 1);
            return new BigDecimal(t).movePointRight((unit + 1) * 3).longValueExact();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String money(long v) { return String.format(Locale.US, "%,d", v); }

    private void manual(long value, int sign) {
        if (value > 0) record(sign * value, "manual"); else say("Bad amount.");
    }

    private void record(long value, String note) {
        if (value == 0 || !note.equals("manual")) return;
        try {
            Files.writeString(log, System.currentTimeMillis() + "," + value + "," + note.replace(',', ' ') + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null) client.player.sendMessage(Text.literal(
                    "[Host] " + (value > 0 ? "+$" : "-$") + money(Math.abs(value)) + " " + note)
                    .formatted(value > 0 ? Formatting.GREEN : Formatting.RED), false);
        } catch (IOException e) {
            say("Couldn't save that entry!");
        }
    }

    private void undo() {
        try {
            List<String> lines = Files.readAllLines(log);
            if (lines.isEmpty()) return;
            String removed = lines.remove(lines.size() - 1);
            Files.write(log, lines);
            say("Removed: " + removed.substring(removed.indexOf(',') + 1));
        } catch (IOException e) {
            say("Nothing to undo.");
        }
    }

    private String stats() {
        long today = 0, total = 0;
        long midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        try {
            if (Files.exists(log)) for (String line : Files.readAllLines(log)) {
                String[] p = line.split(",", 3);
                long value = Long.parseLong(p[1]);
                total += value;
                if (Long.parseLong(p[0]) >= midnight) today += value;
            }
            return "Profit today: $" + money(today) + " | All time: $" + money(total);
        } catch (IOException | RuntimeException e) {
            return "Couldn't read the money log.";
        }
    }

    private static void say(String s) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) client.player.sendMessage(Text.literal("[Host] " + s), false);
    }
}
