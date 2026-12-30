package com.example.chess;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class ChessClient implements ClientModInitializer {
    static final String TAG = "!chess ";
    static char[][] board = newBoard();
    static String opponent, invitedBy, invited;
    static boolean iAmWhite, whiteTurn, over;
    static boolean[] touched = new boolean[64]; // squares whose piece has moved, for castling
    static Boolean drawByWhite; // who has a draw offer open, or null
    static String status = "No game. Use /chess invite <name>";

    // Each theme: name, light square, dark square, frame, base (vanilla block textures).
    static final String[][] THEMES = {
        {"Classic Wood", "birch_planks", "dark_oak_planks", "stripped_spruce_log", "stone_bricks"},
        {"Quartz", "quartz_block_side", "polished_blackstone", "polished_blackstone_bricks", "blackstone"},
        {"Nether", "crimson_planks", "blackstone", "nether_bricks", "polished_blackstone_bricks"},
        {"Ocean", "prismarine_bricks", "dark_prismarine", "dark_prismarine", "prismarine_bricks"},
        {"The End", "end_stone_bricks", "purpur_block", "obsidian", "end_stone_bricks"},
        {"Red Wool", "white_wool", "red_wool", "stripped_oak_log", "bricks"},
    };
    static int theme;

    private static Path themeFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("chess-theme.txt");
    }

    static void loadTheme() {
        try {
            theme = Math.floorMod(Integer.parseInt(Files.readString(themeFile()).trim()), THEMES.length);
        } catch (IOException | NumberFormatException e) {
            theme = 0; // nothing saved yet
        }
    }

    static void saveTheme() {
        try {
            Files.writeString(themeFile(), String.valueOf(theme));
        } catch (IOException e) {
            say("Couldn't save your board colours");
        }
    }

    static Identifier block(String name) {
        return Identifier.withDefaultNamespace("textures/block/" + name + ".png");
    }

    @Override
    public void onInitializeClient() {
        loadTheme();
        KeyMapping open = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.chess.open", InputConstants.KEY_H, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (open.consumeClick()) mc.setScreen(new ChessScreen());
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
                literal("chess")
                        .then(literal("invite").then(argument("name", StringArgumentType.word()).executes(c -> {
                            invited = StringArgumentType.getString(c, "name");
                            send(invited, "invite");
                            say("Invite sent to " + invited);
                            return 1;
                        })))
                        .then(literal("draw").executes(c -> {
                            if (opponent == null || over) { say("No game in progress"); return 0; }
                            if (drawByWhite != null && drawByWhite != iAmWhite) {
                                send(opponent, "drawaccept");
                                agreeDraw();
                            } else {
                                drawByWhite = iAmWhite;
                                send(opponent, "draw");
                                say("Draw offered");
                            }
                            return 1;
                        }))
                        .then(literal("accept").executes(c -> {
                            if (invitedBy == null) { say("No invite to accept"); return 0; }
                            send(invitedBy, "accept");
                            start(invitedBy, false);
                            return 1;
                        }))));

        // Vanilla /msg arrives as chat; many server plugins send it as a game message.
        ClientReceiveMessageEvents.ALLOW_CHAT.register((msg, signed, sender, type, time) ->
                receive(msg.getString(), sender == null ? null : sender.name()));
        ClientReceiveMessageEvents.ALLOW_GAME.register((msg, overlay) -> receive(msg.getString(), null));
    }

    static void send(String to, String body) {
        Minecraft mc = Minecraft.getInstance();
        mc.getConnection().sendCommand("msg " + to + " " + TAG + mc.getUser().getName() + " " + body);
    }

    /** Returns false to hide chess messages from chat. */
    static boolean receive(String text, String sender) {
        int at = text.indexOf(TAG);
        if (at < 0) return true;
        String[] p = text.substring(at + TAG.length()).trim().split(" ");
        if (p.length < 2) return true;
        String from = p[0];
        if (from.equalsIgnoreCase(Minecraft.getInstance().getUser().getName())) return false; // our own echo
        boolean genuine = sender != null ? sender.equalsIgnoreCase(from)
                : text.substring(0, at).contains(from);
        if (!genuine) return true;

        if (p[1].equals("invite")) {
            invitedBy = from;
            say(from + " wants to play chess. Type /chess accept");
        } else if (p[1].equals("accept") && from.equalsIgnoreCase(invited)) {
            start(from, true);
        } else if (from.equalsIgnoreCase(opponent) && !over) {
            if (p[1].equals("draw")) {
                drawByWhite = !iAmWhite;
                say(from + " offers a draw. /chess draw to accept, or make your move to decline");
            } else if (p[1].equals("drawaccept") && drawByWhite != null && drawByWhite == iAmWhite) {
                agreeDraw();
            } else if (p[1].equals("move") && p.length == 3 && p[2].matches("[0-7]{4}[QRBN]")
                    && whiteTurn != iAmWhite) {
                int[] m = p[2].chars().map(ch -> ch - '0').toArray();
                if (legal(m[0], m[1], m[2], m[3])) apply(m[0], m[1], m[2], m[3], p[2].charAt(4));
            }
        }
        return false;
    }

    static void start(String other, boolean white) {
        opponent = other;
        iAmWhite = white;
        whiteTurn = true;
        invited = invitedBy = null;
        board = newBoard();
        touched = new boolean[64];
        drawByWhite = null;
        over = false;
        status = "White to move";
        say("Game started with " + other + ". You are " + (white ? "white" : "black") + ". Press H");
    }

    static void agreeDraw() {
        over = true;
        drawByWhite = null;
        status = "Draw agreed";
        say(status);
    }

    static void say(String s) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[Chess] " + s), false);
    }

    // Uppercase = white, lowercase = black, space = empty.
    static char[][] newBoard() {
        String[] rows = {"rnbqkbnr", "pppppppp", "        ", "        ",
                "        ", "        ", "PPPPPPPP", "RNBQKBNR"};
        char[][] b = new char[8][];
        for (int i = 0; i < 8; i++) b[i] = rows[i].toCharArray();
        return b;
    }

    static boolean reaches(int r, int c, int tr, int tc) {
        char p = board[r][c], t = board[tr][tc];
        if (p == ' ' || (r == tr && c == tc)) return false;
        boolean white = Character.isUpperCase(p);
        if (t != ' ' && Character.isUpperCase(t) == white) return false;
        int dr = tr - r, dc = tc - c, ar = Math.abs(dr), ac = Math.abs(dc);
        switch (Character.toLowerCase(p)) {
            case 'n': return ar * ac == 2;
            case 'k': return ar <= 1 && ac <= 1;
            case 'p': {
                int d = white ? -1 : 1;
                if (dc == 0 && t == ' ') {
                    return dr == d || (r == (white ? 6 : 1) && dr == 2 * d && board[r + d][c] == ' ');
                }
                return ac == 1 && dr == d && t != ' ';
            }
            case 'r': if (dr != 0 && dc != 0) return false; break;
            case 'b': if (ar != ac) return false; break;
            default: if (dr != 0 && dc != 0 && ar != ac) return false;
        }
        int sr = Integer.signum(dr), sc = Integer.signum(dc);
        for (int y = r + sr, x = c + sc; y != tr || x != tc; y += sr, x += sc) {
            if (board[y][x] != ' ') return false;
        }
        return true;
    }

    static boolean inCheck(boolean white) {
        char king = white ? 'K' : 'k';
        for (int kr = 0; kr < 8; kr++) for (int kc = 0; kc < 8; kc++) {
            if (board[kr][kc] != king) continue;
            for (int r = 0; r < 8; r++) for (int c = 0; c < 8; c++) {
                if (Character.isUpperCase(board[r][c]) != white && reaches(r, c, kr, kc)) return true;
            }
        }
        return false;
    }

    static boolean legal(int r, int c, int tr, int tc) {
        char p = board[r][c], t = board[tr][tc];
        if (p == ' ' || Character.isUpperCase(p) != whiteTurn) return false;
        if (Character.toLowerCase(p) == 'k' && Math.abs(tc - c) == 2) return canCastle(r, c, tr, tc);
        if (!reaches(r, c, tr, tc)) return false;
        board[tr][tc] = p;
        board[r][c] = ' ';
        boolean ok = !inCheck(whiteTurn);
        board[r][c] = p;
        board[tr][tc] = t;
        return ok;
    }

    static boolean canCastle(int r, int c, int tr, int tc) {
        int home = whiteTurn ? 7 : 0, rookCol = tc > c ? 7 : 0, step = tc > c ? 1 : -1;
        if (r != home || tr != home || c != 4 || touched[home * 8 + 4] || touched[home * 8 + rookCol]
                || board[home][rookCol] != (whiteTurn ? 'R' : 'r') || inCheck(whiteTurn)) return false;
        for (int x = c + step; x != rookCol; x += step) if (board[home][x] != ' ') return false;
        char king = board[r][c];
        boolean safe = true;
        for (int x = c + step; safe && x != tc + step; x += step) {
            board[r][c] = ' ';
            board[r][x] = king;
            safe = !inCheck(whiteTurn);
            board[r][x] = ' ';
            board[r][c] = king;
        }
        return safe;
    }

    static void apply(int r, int c, int tr, int tc, char promo) {
        char p = board[r][c];
        if (Character.toLowerCase(p) == 'k' && Math.abs(tc - c) == 2) {
            int rookCol = tc > c ? 7 : 0;
            board[r][(c + tc) / 2] = board[r][rookCol];
            board[r][rookCol] = ' ';
        }
        if (p == 'P' && tr == 0) p = promo;
        if (p == 'p' && tr == 7) p = Character.toLowerCase(promo);
        touched[r * 8 + c] = touched[tr * 8 + tc] = true;
        if (drawByWhite != null && drawByWhite != whiteTurn) drawByWhite = null;
        board[tr][tc] = p;
        board[r][c] = ' ';
        whiteTurn = !whiteTurn;

        boolean canMove = false;
        for (int a = 0; a < 64 && !canMove; a++)
            for (int b = 0; b < 64 && !canMove; b++)
                canMove = legal(a / 8, a % 8, b / 8, b % 8);
        String side = whiteTurn ? "White" : "Black";
        if (canMove) status = side + " to move" + (inCheck(whiteTurn) ? " (check)" : "");
        else status = inCheck(whiteTurn) ? "Checkmate! " + side + " loses" : "Stalemate";
        over = !canMove;
        say(status);
    }

    static class ChessScreen extends Screen {
        private static final int SIZE = 24;
        private int selRow = -1, selCol = -1;
        private int promoRow = -1, promoCol = -1; // waiting for a promotion choice

        ChessScreen() { super(Component.literal("Chess")); }

        // Black sees the board turned around.
        private static int flip(int i) { return opponent != null && !iAmWhite ? 7 - i : i; }

        private static final Identifier GOLD = block("gold_block");

        @Override
        protected void init() {
            addRenderableWidget(Button.builder(Component.literal("Colours"),
                            button -> minecraft.setScreen(new ThemeScreen(this)))
                    .bounds(boardLeft() - 62, boardTop(), 46, 20).build());
        }

        // Repeats a texture over an area, cropping the last tile.
        private static void tile(GuiGraphics g, Identifier tex, int x, int y, int w, int h, int size) {
            for (int dy = 0; dy < h; dy += size) for (int dx = 0; dx < w; dx += size) {
                g.blit(RenderPipelines.GUI_TEXTURED, tex, x + dx, y + dy, 0, 0,
                        Math.min(size, w - dx), Math.min(size, h - dy), size, size);
            }
        }

        // A textured block with a lit top-left edge and a shaded bottom-right edge.
        private static void slab(GuiGraphics g, Identifier tex, int x, int y, int w, int h) {
            g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF15100C);
            tile(g, tex, x, y, w, h, 16);
            g.fill(x, y, x + w, y + 1, 0x70FFFFFF);
            g.fill(x, y, x + 1, y + h, 0x70FFFFFF);
            g.fill(x, y + h - 2, x + w, y + h, 0x80000000);
            g.fill(x + w - 2, y, x + w, y + h, 0x80000000);
        }

        // 12x12 pixel-art pieces, in the order K Q R B N P. The outline is added when drawn.
        private static final String[][] SPRITES = {
            {"", ".....##", "....####", ".....##", "..##.##.##", ".##########", ".##########",
                    "..########", "...######", "...######", "..########", ""},
            {"", ".....##", ".#...##...#", ".##..##..##", ".##.####.##", ".##########", "..########",
                    "...######", "...######", "..########", ".##########", ""},
            {"", "", "..##.##.##", "..##.##.##", "..########", "...######", "...######",
                    "...######", "...######", "..########", ".##########", ""},
            {"", ".....##", "....####", "...###.#", "...##.##", "...#.###", "...######",
                    "....####", ".....##", "...######", "..########", ""},
            {"", "....#.#", "....####", "...######", "..##.####", ".########", ".###.####",
                    ".....####", "....####", "...######", "..########", ""},
            {"", "", ".....##", "....####", "....####", ".....##", "....####",
                    ".....##", "....####", "...######", "..########", ""},
        };

        private static boolean solid(String[] s, int x, int y) {
            return y >= 0 && y < s.length && x >= 0 && x < s[y].length() && s[y].charAt(x) == '#';
        }

        // White pieces are quartz coloured, black pieces obsidian coloured.
        private static void piece(GuiGraphics g, int type, boolean white, int px, int py) {
            String[] s = SPRITES[type];
            int body = white ? 0xFFF4F0E8 : 0xFF2E2440;
            int shade = white ? 0xFFC2B8A8 : 0xFF17101F;
            int edge = white ? 0xFF2B2622 : 0xFFB7A6D9;
            for (int y = 0; y < 12; y++) for (int x = 0; x < 12; x++) {
                int colour;
                if (solid(s, x, y)) colour = solid(s, x + 1, y) && solid(s, x, y + 1) ? body : shade;
                else if (solid(s, x - 1, y) || solid(s, x + 1, y) || solid(s, x, y - 1) || solid(s, x, y + 1))
                    colour = edge;
                else continue;
                g.fill(px + x * 2, py + y * 2, px + x * 2 + 2, py + y * 2 + 2, colour);
            }
        }

        private int boardLeft() { return width / 2 - SIZE * 4; }

        // Leaves room for the status text above and the base below.
        private int boardTop() { return height / 2 - 97; }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            int left = boardLeft(), top = boardTop(), span = SIZE * 8;

            String[] t = THEMES[theme];
            Identifier light = block(t[1]), dark = block(t[2]), frame = block(t[3]), base = block(t[4]);

            // Base: a neck, a wider foot, then the wooden tabletop.
            slab(g, base, left + 16, top + span + 7, span - 32, 8);
            slab(g, base, left - 14, top + span + 14, span + 28, 8);
            slab(g, frame, left - 8, top - 8, span + 16, span + 16);
            for (int cx : new int[] {left - 7, left + span + 1})
                for (int cy : new int[] {top - 7, top + span + 1}) tile(g, GOLD, cx, cy, 6, 6, 6);
            g.fill(left - 1, top - 1, left + span + 1, top + span + 1, 0xFF15100C);

            for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
                int r = flip(y), c = flip(x), px = left + x * SIZE, py = top + y * SIZE;
                tile(g, (x + y) % 2 == 0 ? light : dark, px, py, SIZE, SIZE, SIZE);
                if (r == selRow && c == selCol) g.fill(px, py, px + SIZE, py + SIZE, 0x9055FF55);
                int i = "KQRBNPkqrbnp".indexOf(board[r][c]);
                if (i >= 0) piece(g, i % 6, i < 6, px, py);
                // Green markers on the squares the selected piece can move to.
                if (selRow >= 0 && opponent != null && !over && whiteTurn == iAmWhite
                        && legal(selRow, selCol, r, c)) {
                    g.fill(px + 9, py + 9, px + 15, py + 15, 0xFF1E5E12);
                    g.fill(px + 10, py + 10, px + 14, py + 14, 0xFF7CFC5A);
                }
            }
            g.drawCenteredString(font, status, width / 2, top - 19, 0xFFFFFFFF);

            // The promotion choices sit to the right of the board.
            if (promoRow >= 0) {
                int px = left + span + 16;
                g.drawCenteredString(font, "Promote", px + SIZE / 2, top + 36, 0xFFFFFFFF);
                for (int i = 0; i < 4; i++) {
                    int py = top + 48 + i * SIZE;
                    slab(g, light, px, py, SIZE, SIZE);
                    piece(g, i + 1, iAmWhite, px, py);
                }
            }
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (super.mouseClicked(event, doubleClick)) return true; // the Colours button
            int x = Math.floorDiv((int) event.x() - boardLeft(), SIZE);
            int y = Math.floorDiv((int) event.y() - boardTop(), SIZE);
            if (opponent == null || over || whiteTurn != iAmWhite) return true;
            int choice = Math.floorDiv((int) event.y() - (boardTop() + 48), SIZE);
            int promoLeft = boardLeft() + SIZE * 8 + 16;
            if (promoRow >= 0 && event.x() >= promoLeft && event.x() < promoLeft + SIZE
                    && choice >= 0 && choice < 4) {
                move(promoRow, promoCol, "QRBN".charAt(choice));
                return true;
            }
            if (x < 0 || x > 7 || y < 0 || y > 7) return true;
            promoRow = -1;

            int r = flip(y), c = flip(x);
            char p = board[r][c];
            if (p != ' ' && Character.isUpperCase(p) == iAmWhite) {
                selRow = r;
                selCol = c;
            } else if (selRow >= 0 && legal(selRow, selCol, r, c)) {
                if (Character.toLowerCase(board[selRow][selCol]) == 'p' && (r == 0 || r == 7)) {
                    promoRow = r;
                    promoCol = c;
                } else {
                    move(r, c, 'Q');
                }
            }
            return true;
        }

        private void move(int r, int c, char promo) {
            send(opponent, "move " + selRow + selCol + r + c + promo);
            apply(selRow, selCol, r, c, promo);
            selRow = selCol = promoRow = -1;
        }

        @Override
        public boolean isPauseScreen() { return false; }
    }

    // The colour menu, drawn on the vanilla book.
    static class ThemeScreen extends Screen {
        private static final Identifier BOOK = Identifier.withDefaultNamespace("textures/gui/book.png");
        private static final int ROW = 20;
        private final Screen parent;

        ThemeScreen(Screen parent) {
            super(Component.literal("Board Colours"));
            this.parent = parent;
        }

        private int bookLeft() { return width / 2 - 96; }

        private int bookTop() { return (height - 216) / 2; }

        @Override
        protected void init() {
            addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose())
                    .bounds(width / 2 - 50, bookTop() + 194, 100, 20).build());
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            int left = bookLeft(), top = bookTop();
            g.blit(RenderPipelines.GUI_TEXTURED, BOOK, left, top, 0, 0, 192, 192, 256, 256);
            g.drawString(font, "Board Colours", left + 56, top + 18, 0xFF000000, false);
            for (int i = 0; i < THEMES.length; i++) {
                int y = top + 34 + i * ROW;
                boolean hover = rowAt(mouseX, mouseY) == i;
                if (i == theme) g.fill(left + 34, y - 1, left + 156, y + 18, 0x503C8C28);
                else if (hover) g.fill(left + 34, y - 1, left + 156, y + 18, 0x30000000);
                // A 2x2 preview of the squares.
                for (int k = 0; k < 4; k++) {
                    Identifier tex = block(THEMES[i][k == 0 || k == 3 ? 1 : 2]);
                    g.blit(RenderPipelines.GUI_TEXTURED, tex, left + 38 + (k % 2) * 8, y + 1 + (k / 2) * 8,
                            0, 0, 8, 8, 8, 8);
                }
                g.drawString(font, THEMES[i][0], left + 60, y + 5, 0xFF000000, false);
            }
        }

        private int rowAt(double x, double y) {
            int row = Math.floorDiv((int) y - (bookTop() + 33), ROW);
            return x >= bookLeft() + 34 && x < bookLeft() + 156 && row >= 0 && row < THEMES.length ? row : -1;
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            int row = rowAt(event.x(), event.y());
            if (row < 0) return super.mouseClicked(event, doubleClick);
            theme = row;
            saveTheme();
            return true;
        }

        @Override
        public void onClose() { minecraft.setScreen(parent); }

        @Override
        public boolean isPauseScreen() { return false; }
    }
}
