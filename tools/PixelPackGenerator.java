import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Generates small hand-authored pixel assets for the seven distributable packs. */
public final class PixelPackGenerator {
    private record Icon(String id, String base, int modelData, int primary, int accent, String shape) { }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 3) throw new IllegalArgumentException("Usage: PixelPackGenerator <resource-pack-root> [variant] [pack-format]");
        Path root = Path.of(args[0]);
        String variant = args.length >= 2 ? args[1] : "base";
        int packFormat = args.length >= 3 ? Integer.parseInt(args[2]) : 34;
        Path variantRoot = variant.equals("base") ? root : root.resolve(variant);
        writePack(variantRoot, "BreadSteal", packFormat, variant, List.of(
                new Icon("heart_fragment", "nether_star", 9101, 0xE53950, 0xFFB3C1, "heart"),
                new Icon("revival_beacon", "beacon", 9102, 0xB91C1C, 0xFFE8E8, "beacon")));
        writePack(variantRoot, "BreadRanked", packFormat, variant, List.of(
                new Icon("ranked_token", "echo_shard", 9111, 0x38BDF8, 0xE0F2FE, "token"),
                new Icon("division_badge", "paper", 9112, 0xF59E0B, 0xFEF3C7, "shield")));
        writePack(variantRoot, "BreadMoney", packFormat, variant, List.of(
                new Icon("cash_note", "paper", 9121, 0x22C55E, 0xDCFCE7, "note"),
                new Icon("market_token", "gold_nugget", 9122, 0xF59E0B, 0xFFF7CC, "coin")));
        writePack(variantRoot, "BreadLands", packFormat, variant, List.of(
                new Icon("claim_marker", "map", 9131, 0x16A34A, 0xDCFCE7, "marker"),
                new Icon("land_permit", "paper", 9132, 0x0EA5E9, 0xE0F2FE, "permit")));
        writePack(variantRoot, "BreadDuel", packFormat, variant, List.of(
                new Icon("duel_token", "echo_shard", 9141, 0xA855F7, 0xF3E8FF, "crossed"),
                new Icon("arena_key", "tripwire_hook", 9142, 0xF97316, 0xFFEDD5, "key")));
        writePack(variantRoot, "BreadAnarchy", packFormat, variant, List.of(
                new Icon("chaos_shard", "amethyst_shard", 9151, 0xDC2626, 0xFECACA, "shard"),
                new Icon("bounty_contract", "paper", 9152, 0x7F1D1D, 0xFEE2E2, "scroll")));
        writePack(variantRoot, "BreadOrigins", packFormat, variant, List.of(
                new Icon("origin_orb", "heart_of_the_sea", 9161, 0x8B5CF6, 0xEDE9FE, "orb"),
                new Icon("origin_relic", "amethyst_shard", 9162, 0x06B6D4, 0xCFFAFE, "relic")));
    }

    private static void writePack(Path root, String plugin, int packFormat, String variant, List<Icon> icons) throws IOException {
        Path pack = root.resolve(plugin);
        Files.createDirectories(pack.resolve("assets/minecraft/models/item"));
        Files.createDirectories(pack.resolve("assets/breadsmp/models/item"));
        Files.createDirectories(pack.resolve("assets/breadsmp/textures/item"));
        String metadata = packFormat >= 65
                ? "{\n  \"pack\": {\n    \"min_format\": [" + packFormat + ", 0],\n    \"max_format\": [" + packFormat + ", 2147483647],\n    \"description\": \"" + plugin + " resource pack for " + variant + "\"\n  }\n}\n"
                : "{\n  \"pack\": {\n    \"pack_format\": " + packFormat + ",\n    \"description\": \"" + plugin + " resource pack for " + variant + "\"\n  }\n}\n";
        Files.writeString(pack.resolve("pack.mcmeta"), metadata, StandardCharsets.UTF_8);
        List<String> bases = new ArrayList<>();
        for (Icon icon : icons) {
            if (!bases.contains(icon.base())) bases.add(icon.base());
            Path texture = pack.resolve("assets/breadsmp/textures/item/" + icon.id() + ".png");
            ImageIO.write(icon(icon), "PNG", texture.toFile());
        }
        for (String base : bases) {
            StringBuilder json = new StringBuilder("{\n  \"parent\": \"item/generated\",\n  \"textures\": {\"layer0\": \"minecraft:item/" + base + "\"},\n  \"overrides\": [\n");
            boolean first = true;
            for (Icon icon : icons) if (icon.base().equals(base)) {
                if (!first) json.append(",\n");
                json.append("    {\"predicate\": {\"custom_model_data\": ").append(icon.modelData()).append("}, \"model\": \"breadsmp:item/").append(icon.id()).append("\"}");
                first = false;
            }
            json.append("\n  ]\n}\n");
            Files.writeString(pack.resolve("assets/minecraft/models/item/" + base + ".json"), json, StandardCharsets.UTF_8);
            for (Icon icon : icons) if (icon.base().equals(base)) {
                Files.writeString(pack.resolve("assets/breadsmp/models/item/" + icon.id() + ".json"), "{\n  \"parent\": \"item/generated\",\n  \"textures\": {\"layer0\": \"breadsmp:item/" + icon.id() + "\"}\n}\n", StandardCharsets.UTF_8);
            }
        }
        Files.writeString(pack.resolve("README.txt"), plugin + " resource pack for " + variant + ". Drop this zip into your server pack distribution or merge it with your main pack.\n", StandardCharsets.UTF_8);
    }

    private static BufferedImage icon(Icon icon) {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_OFF);
        Color primary = new Color(icon.primary()), accent = new Color(icon.accent());
        Color shadow = shade(primary, 0.52f), deep = shade(primary, 0.32f), mid = shade(primary, 0.78f);
        Color ink = new Color(20, 17, 26, 235);
        g.setColor(new Color(0, 0, 0, 0)); g.fillRect(0, 0, 32, 32);
        switch (icon.shape()) {
            case "heart" -> drawHeart(g, ink, deep, shadow, primary, accent);
            case "beacon" -> drawBeacon(g, ink, deep, shadow, primary, accent);
            case "token" -> drawToken(g, ink, deep, shadow, primary, accent);
            case "shield" -> drawShield(g, ink, deep, shadow, primary, accent);
            case "note" -> drawNote(g, ink, deep, shadow, primary, accent);
            case "coin" -> drawCoin(g, ink, deep, shadow, primary, accent);
            case "marker" -> drawMarker(g, ink, deep, shadow, primary, accent);
            case "permit" -> drawPermit(g, ink, deep, shadow, primary, accent);
            case "crossed" -> drawCrossed(g, ink, deep, shadow, primary, accent);
            case "key" -> drawKey(g, ink, deep, shadow, primary, accent);
            case "shard" -> drawShard(g, ink, deep, shadow, primary, accent);
            case "scroll" -> drawScroll(g, ink, deep, shadow, primary, accent);
            case "orb" -> drawOrb(g, ink, deep, shadow, primary, accent);
            case "relic" -> drawRelic(g, ink, deep, shadow, primary, accent);
            default -> drawToken(g, ink, deep, shadow, primary, accent);
        }
        g.dispose();
        return image;
    }

    private static Color shade(Color color, float factor) {
        return new Color(Math.max(0, Math.min(255, Math.round(color.getRed() * factor))),
                Math.max(0, Math.min(255, Math.round(color.getGreen() * factor))),
                Math.max(0, Math.min(255, Math.round(color.getBlue() * factor))));
    }

    private static void polygon(Graphics2D g, Color color, int... points) {
        int[] x = new int[points.length / 2], y = new int[points.length / 2];
        for (int i = 0; i < points.length; i += 2) { x[i / 2] = points[i]; y[i / 2] = points[i + 1]; }
        g.setColor(color); g.fillPolygon(x, y, x.length);
    }

    private static void line(Graphics2D g, Color color, int x1, int y1, int x2, int y2) {
        g.setColor(color); g.drawLine(x1, y1, x2, y2);
    }

    private static void drawHeart(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 5, 8, 8, 4, 13, 4, 16, 8, 19, 4, 24, 4, 27, 8, 27, 14, 16, 27, 5, 14);
        polygon(g, deep, 7, 9, 9, 6, 13, 6, 16, 10, 19, 6, 23, 6, 25, 9, 25, 13, 16, 24, 7, 13);
        polygon(g, primary, 8, 9, 10, 7, 13, 7, 16, 12, 19, 7, 22, 7, 24, 9, 23, 13, 16, 22, 9, 13);
        polygon(g, shadow, 9, 13, 13, 16, 16, 22, 10, 15);
        g.setColor(accent); g.fillRect(10, 8, 3, 2); g.fillRect(20, 9, 2, 2); g.fillRect(14, 12, 2, 2);
        g.setColor(new Color(255, 255, 255, 190)); g.fillRect(11, 8, 1, 1);
    }

    private static void drawBeacon(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 7, 5, 25, 5, 25, 24, 21, 28, 11, 28, 7, 24);
        polygon(g, deep, 9, 7, 23, 7, 23, 22, 20, 25, 12, 25, 9, 22);
        g.setColor(primary); g.fillRect(10, 9, 12, 12); g.fillRect(12, 8, 8, 14);
        g.setColor(shadow); g.fillRect(10, 19, 12, 3); g.fillRect(19, 9, 3, 12);
        g.setColor(accent); g.fillRect(12, 10, 8, 3); g.fillRect(14, 13, 4, 8); g.fillRect(13, 15, 6, 2);
        g.setColor(new Color(255, 255, 255, 185)); g.fillRect(12, 10, 2, 2);
    }

    private static void drawToken(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillOval(4, 4, 24, 24);
        g.setColor(deep); g.fillOval(6, 6, 20, 20);
        g.setColor(primary); g.fillOval(8, 8, 16, 16);
        g.setColor(shadow); g.fillRect(9, 20, 13, 2); g.fillRect(20, 10, 2, 10);
        polygon(g, accent, 16, 10, 18, 14, 22, 14, 19, 17, 20, 21, 16, 18, 12, 21, 13, 17, 10, 14, 14, 14);
        g.setColor(new Color(255, 255, 255, 170)); g.fillRect(10, 10, 3, 2);
    }

    private static void drawShield(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 6, 5, 26, 5, 26, 17, 22, 24, 16, 28, 10, 24, 6, 17);
        polygon(g, deep, 8, 7, 24, 7, 24, 17, 21, 22, 16, 25, 11, 22, 8, 17);
        polygon(g, primary, 10, 8, 22, 8, 22, 16, 19, 20, 16, 23, 13, 20, 10, 16);
        polygon(g, accent, 11, 11, 21, 11, 21, 14, 18, 14, 18, 17, 15, 17, 15, 20, 12, 18);
        g.setColor(new Color(255, 255, 255, 165)); g.fillRect(11, 9, 5, 2);
    }

    private static void drawNote(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 5, 7, 23, 7, 27, 11, 27, 25, 5, 25);
        polygon(g, deep, 7, 9, 22, 9, 25, 12, 25, 23, 7, 23);
        g.setColor(primary); g.fillRect(8, 10, 15, 11); g.fillRect(10, 9, 11, 13);
        g.setColor(shadow); g.fillRect(8, 19, 15, 2); g.fillRect(20, 10, 3, 11);
        g.setColor(accent); g.fillOval(12, 12, 7, 7); g.setColor(primary); g.fillRect(14, 12, 3, 7);
        g.setColor(new Color(255, 255, 255, 170)); g.fillRect(9, 11, 3, 1);
        line(g, deep, 9, 22, 21, 22);
    }

    private static void drawCoin(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillOval(5, 4, 22, 24);
        g.setColor(deep); g.fillOval(7, 6, 18, 20);
        g.setColor(primary); g.fillOval(9, 8, 14, 16);
        g.setColor(shadow); g.fillRect(10, 21, 12, 2); g.fillRect(20, 10, 2, 11);
        g.setColor(accent); g.fillRect(15, 10, 3, 12); g.fillRect(12, 13, 9, 3); g.fillRect(14, 18, 5, 3);
        g.setColor(new Color(255, 255, 255, 180)); g.fillRect(11, 10, 3, 2);
    }

    private static void drawMarker(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 9, 4, 23, 4, 27, 8, 27, 15, 16, 28, 5, 15, 5, 8);
        polygon(g, deep, 11, 6, 21, 6, 24, 9, 24, 14, 16, 24, 8, 14, 8, 9);
        g.setColor(primary); g.fillOval(10, 7, 12, 12); g.setColor(shadow); g.fillRect(11, 16, 9, 3);
        g.setColor(accent); g.fillOval(14, 11, 4, 4); g.setColor(new Color(255, 255, 255, 180)); g.fillRect(12, 9, 3, 2);
        line(g, deep, 16, 22, 16, 29);
    }

    private static void drawPermit(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 6, 5, 22, 5, 27, 10, 27, 25, 6, 25);
        polygon(g, deep, 8, 7, 21, 7, 24, 10, 24, 23, 8, 23);
        g.setColor(primary); g.fillRect(9, 9, 13, 13); g.fillRect(11, 8, 9, 15);
        g.setColor(shadow); g.fillRect(9, 20, 13, 2); g.fillRect(20, 10, 2, 10);
        line(g, accent, 11, 13, 20, 13); line(g, accent, 11, 16, 20, 16); line(g, accent, 11, 19, 17, 19);
        g.setColor(new Color(255, 255, 255, 170)); g.fillRect(10, 10, 3, 1);
    }

    private static void drawCrossed(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillOval(4, 4, 24, 24); g.setColor(deep); g.fillOval(6, 6, 20, 20); g.setColor(primary); g.fillOval(8, 8, 16, 16);
        line(g, accent, 11, 11, 21, 21); line(g, accent, 21, 11, 11, 21);
        line(g, shadow, 12, 10, 22, 20); line(g, shadow, 20, 10, 10, 20);
        g.setColor(new Color(255, 255, 255, 180)); g.fillRect(10, 10, 3, 2);
    }

    private static void drawKey(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillOval(4, 4, 13, 13); g.fillRect(12, 11, 16, 7); g.fillRect(23, 16, 5, 7); g.fillRect(19, 16, 4, 4);
        g.setColor(deep); g.fillOval(6, 6, 9, 9); g.fillRect(13, 13, 13, 3); g.fillRect(21, 16, 4, 5);
        g.setColor(primary); g.fillOval(8, 8, 5, 5); g.fillRect(14, 13, 11, 3); g.fillRect(22, 16, 3, 4);
        g.setColor(accent); g.fillRect(9, 9, 2, 2); g.fillRect(17, 14, 6, 1); g.setColor(new Color(255, 255, 255, 170)); g.fillRect(15, 13, 3, 1);
    }

    private static void drawShard(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 15, 3, 25, 9, 22, 25, 15, 29, 8, 21, 10, 9);
        polygon(g, deep, 15, 6, 22, 10, 19, 23, 15, 26, 11, 20, 12, 10);
        polygon(g, primary, 15, 8, 20, 11, 18, 21, 15, 24, 13, 19, 14, 11);
        polygon(g, accent, 15, 9, 18, 12, 16, 18, 14, 16);
        line(g, new Color(255, 255, 255, 180), 15, 9, 16, 13);
    }

    private static void drawScroll(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillRect(7, 6, 18, 21); g.fillOval(5, 5, 7, 7); g.fillOval(20, 21, 7, 7);
        g.setColor(deep); g.fillRect(9, 8, 14, 17); g.fillOval(7, 7, 5, 5); g.fillOval(20, 22, 5, 5);
        g.setColor(primary); g.fillRect(11, 9, 10, 15); g.fillOval(8, 8, 4, 4); g.fillOval(20, 23, 4, 4);
        line(g, accent, 13, 12, 19, 12); line(g, accent, 13, 15, 19, 15); line(g, accent, 13, 18, 17, 18);
        g.setColor(new Color(255, 255, 255, 170)); g.fillRect(12, 10, 3, 1);
    }

    private static void drawOrb(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        g.setColor(ink); g.fillOval(4, 4, 24, 24); g.setColor(deep); g.fillOval(6, 6, 20, 20); g.setColor(primary); g.fillOval(8, 8, 16, 16);
        g.setColor(shadow); g.fillRect(9, 18, 13, 3); g.fillRect(19, 11, 3, 8);
        line(g, accent, 10, 16, 14, 11); line(g, accent, 14, 11, 20, 13); line(g, accent, 20, 13, 18, 19); line(g, accent, 18, 19, 12, 20);
        g.setColor(new Color(255, 255, 255, 190)); g.fillRect(10, 10, 3, 2);
    }

    private static void drawRelic(Graphics2D g, Color ink, Color deep, Color shadow, Color primary, Color accent) {
        polygon(g, ink, 16, 3, 24, 10, 24, 22, 16, 29, 8, 22, 8, 10);
        polygon(g, deep, 16, 6, 21, 11, 21, 21, 16, 26, 11, 21, 11, 11);
        polygon(g, primary, 16, 8, 19, 12, 19, 20, 16, 23, 13, 20, 13, 12);
        line(g, accent, 13, 14, 19, 14); line(g, accent, 16, 11, 16, 20);
        g.setColor(new Color(255, 255, 255, 185)); g.fillRect(14, 10, 2, 2);
    }
}
