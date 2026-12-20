package com.fenghuo.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 战区定义：4 张内置旋转对称地图 + core/maps/*.fhmap 里的自定义地图（地图编辑器导出）。
 * 原先是 enum，现改为普通类保持 name()/ordinal()/values()/valueOf() 兼容调用方。
 * 自定义地图 v1 仅读取正方形战区（width == height，16..512），与 Sim/BattlefieldView 的单一 Model.MAP 对齐。
 */
public final class Battlefield {

    private static final List<Battlefield> ALL = new ArrayList<>();
    private static final int[] EMPTY = new int[0];
    private static final Battlefield[] BUILTINS;

    public static final Battlefield RIVER = builtin("RIVER", 0, "怒江渡口", "RIVER CROSSING", "FH-MAP-01");
    public static final Battlefield LAKES = builtin("LAKES", 1, "洪泽水网", "LAKES & MARSH", "FH-MAP-02");
    public static final Battlefield FOREST = builtin("FOREST", 2, "密林隘口", "DEEP FOREST", "FH-MAP-03");
    public static final Battlefield CANYON = builtin("CANYON", 3, "黄土峡谷", "DRY CANYON", "FH-MAP-04");
    public static final Battlefield OCEAN = builtin("OCEAN", 4, "珊瑚海峡", "CORAL STRAIT", "FH-MAP-05");

    static {
        BUILTINS = new Battlefield[]{RIVER, LAKES, FOREST, CANYON, OCEAN};
        reloadCustom();
    }

    /** 自定义地图里的预置建筑（side: 0=P, 1=E, Model.SIDE_NEUTRAL=中立平民建筑）。 */
    public static final class PreBuilding {
        public final int side;
        public final String type;
        public final int tx, ty;
        public PreBuilding(int side, String type, int tx, int ty) {
            this.side = side;
            this.type = type;
            this.tx = tx;
            this.ty = ty;
        }
    }

    private final String key;
    private final int ordinal;
    private final String cnTitle;
    private final String enTitle;
    private final String code;
    private final boolean custom;
    private final int width, height;
    private final int[] tiles;
    private final File sourceFile;
    private final long sourceModified;
    private final String template;
    private final int spawnPx, spawnPy, spawnEx, spawnEy;
    private final int clearRadius;
    private final int[][] mineralNodes;
    private final int[][] grainNodes;
    private final List<PreBuilding> preBuildings;

    private Battlefield(String key, int ordinal, String cnTitle, String enTitle, String code, boolean custom,
                        int width, int height, int[] tiles, File sourceFile, long sourceModified, String template,
                        int spawnPx, int spawnPy, int spawnEx, int spawnEy, int clearRadius,
                        int[][] mineralNodes, int[][] grainNodes, List<PreBuilding> preBuildings) {
        this.key = key;
        this.ordinal = ordinal;
        this.cnTitle = cnTitle;
        this.enTitle = enTitle;
        this.code = code;
        this.custom = custom;
        this.width = width;
        this.height = height;
        this.tiles = tiles;
        this.sourceFile = sourceFile;
        this.sourceModified = sourceModified;
        this.template = template;
        this.spawnPx = spawnPx;
        this.spawnPy = spawnPy;
        this.spawnEx = spawnEx;
        this.spawnEy = spawnEy;
        this.clearRadius = clearRadius;
        this.mineralNodes = mineralNodes == null ? new int[0][] : mineralNodes;
        this.grainNodes = grainNodes == null ? new int[0][] : grainNodes;
        this.preBuildings = preBuildings == null ? Collections.<PreBuilding>emptyList() : preBuildings;
    }

    private static Battlefield builtin(String key, int ord, String cn, String en, String code) {
        int size = 80;
        int[][] nodes = "OCEAN".equals(key)
            ? new int[][]{{18, 59}, {61, 20}, {26, 51}, {53, 28}, {40, 58}, {39, 21}, {35, 47}, {44, 32}}
            : new int[][]{{14, 65}, {65, 14}, {23, 52}, {56, 27}, {37, 46}, {42, 33}};
        Battlefield bf = new Battlefield(key, ord, cn, en, code, false, size, size, null, null, 0L, key,
            7, size - 9, size - 9, 7, 12,
            nodes, null, null);
        ALL.add(bf);
        return bf;
    }

    // ================== 访问器 ==================

    public String name() { return key; }
    public int ordinal() { return ordinal; }
    public String cnTitle() { return cnTitle; }
    public String enTitle() { return enTitle; }
    public String code() { return code; }
    public String template() { return template; }
    public boolean isCustom() { return custom; }
    public int width() { return width; }
    public int height() { return height; }
    public int[] tiles() { return tiles; }
    public File sourceFile() { return sourceFile; }
    public long sourceModified() { return sourceModified; }
    public int spawnPx() { return spawnPx; }
    public int spawnPy() { return spawnPy; }
    public int spawnEx() { return spawnEx; }
    public int spawnEy() { return spawnEy; }
    public int clearRadius() { return clearRadius; }
    public int[][] mineralNodes() { return mineralNodes; }
    public int[][] grainNodes() { return grainNodes; }
    public List<PreBuilding> preBuildings() { return preBuildings; }

    /** 展示名：内置用中文图名，自定义用编辑器里填的地图名。 */
    public String displayName() { return cnTitle != null && !cnTitle.isEmpty() ? cnTitle : key; }

    // ================== 列表 / 查找 ==================

    public static Battlefield[] values() {
        synchronized (ALL) {
            return ALL.toArray(new Battlefield[0]);
        }
    }

    public static Battlefield[] builtins() {
        return BUILTINS.clone();
    }

    public static Battlefield find(String key) {
        if (key == null) return null;
        synchronized (ALL) {
            for (Battlefield b : ALL) if (b.key.equals(key)) return b;
        }
        return null;
    }

    /** enum 兼容：按 name() 查找；也兼容按显示名/图号查找（方便 FH_SNAP_MAP 等调试入口）。 */
    public static Battlefield valueOf(String key) {
        Battlefield bf = find(key);
        if (bf != null) return bf;
        synchronized (ALL) {
            for (Battlefield b : ALL) {
                if (key != null && (key.equals(b.cnTitle) || key.equals(b.code) || key.equals(b.enTitle)
                    || key.equals(stripExt(b.sourceFile == null ? "" : b.sourceFile.getName())))) {
                    return b;
                }
            }
        }
        throw new IllegalArgumentException("No Battlefield: " + key);
    }

    // ================== 生成地形 ==================

    public void fill(int[] terrain) {
        if (custom) {
            Arrays.fill(terrain, 0);
            if (tiles != null) System.arraycopy(tiles, 0, terrain, 0, Math.min(tiles.length, terrain.length));
            return;
        }
        fillBuiltin(this, width, terrain);
    }

    private static void fillBuiltin(Battlefield bf, int size, int[] terrain) {
        if (bf == OCEAN) { fillOcean(size, terrain); return; }
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = y * size + x;
                if (i > terrain.length - 1 - i) continue;
                double dx = x - (size - 1) / 2.0, dy = y - (size - 1) / 2.0;
                double route = Math.abs(dx + dy);
                boolean start = Math.hypot(x - 7, y - (size - 9)) < 12
                    || Math.hypot(y - 7, x - (size - 9)) < 12;
                boolean water;
                if (bf == RIVER) {
                    water = Math.abs(dy - 5 * Math.sin(dx * .15)) < 3.7;
                } else if (bf == LAKES) {
                    water = ellipse(dx, dy, 17, 10, 16, 10)
                        || ellipse(dx, dy, -17, -10, 16, 10);
                } else {
                    water = ellipse(dx, dy, 26, 19, 10, 8)
                        || ellipse(dx, dy, -26, -19, 10, 8);
                }
                boolean crossing = bf == RIVER && Math.abs(Math.abs(dx) - 20) < 2.5;
                double canyon = Math.abs(dy + 9 * Math.sin(dx * .10));
                boolean pass = Math.abs(Math.abs(dx) - 24) < 3;
                boolean cliff = bf == CANYON && !pass && Math.abs(dx) < 34
                    && canyon > 5 && canyon < 13 + 2 * Math.cos(dx * .32);
                boolean road = bf == CANYON ? canyon < 2 || pass && canyon < 17
                    : route < 1.9 || crossing && Math.abs(dy) < 11;
                double grove = Math.sin(x * .21) * Math.cos(y * .26) + .37 * Math.sin((x + y) * .49);
                int tile = start ? 0 : water && !crossing && !cliff ? 5 : cliff ? 4 : road ? 2
                    : grove > (bf == FOREST ? .24 : .57) ? 3 : grove < -.47 ? 1 : 0;
                if (bf == CANYON && !start) {
                    int rx = x - 17, ry = y - 21;
                    int length = 11 - Math.abs(ry) / 2;
                    int halfWidth = rx > 4 && rx < 9 ? 6 : 5;
                    if (rx >= 0 && rx <= length && Math.abs(ry) <= halfWidth) {
                        if (rx == length || Math.abs(ry) == halfWidth) tile = 4;
                        else if (rx <= 2) tile = Math.abs(ry) <= 2 ? 7 + rx : 4;
                        else tile = 6;
                    }
                }
                terrain[i] = terrain[terrain.length - 1 - i] = tile;
            }
        }
    }

    /** 海战图：两座对角母岛 + 中央八座珊瑚岛礁，60% 以上为连通海域，舰船可环绕群岛机动。 */
    private static void fillOcean(int size, int[] terrain) {
        int[][] home = {{13, 65}, {66, 14}};
        int[][] isles = {
            {29, 50, 6, 4}, {50, 29, 6, 4}, {43, 57, 5, 4}, {36, 22, 5, 4},
            {21, 41, 4, 3}, {58, 38, 4, 3}, {37, 46, 3, 3}, {42, 33, 3, 3}
        };
        double road = Math.sqrt(290.0);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double grove = Math.sin(x * .21) * Math.cos(y * .26) + .37 * Math.sin((x + y) * .49);
                boolean start = Math.hypot(x - 7, y - (size - 9)) < 12 || Math.hypot(y - 7, x - (size - 9)) < 12;
                int tile = start ? 0 : 5;
                if (!start) {
                    for (int hi = 0; hi < home.length && tile == 5; hi++) {
                        double hx = home[hi][0], hy = home[hi][1];
                        double wob = 1.0 + .10 * Math.sin(Math.atan2(y - hy, x - hx) * 3.0 + .7);
                        double e = ell(x, y, hx, hy, 21, 18);
                        if (e < wob * wob) {
                            double r = Math.sqrt(e) / wob;
                            if (r > .86) tile = 1;
                            else if (r < .16) tile = 0;
                            else {
                                double rd = hi == 0 ? Math.abs((x - 7) * 11 + (y - 71) * 13) / road
                                    : Math.abs((72 - x) * 11 + (8 - y) * 13) / road;
                                tile = rd < .85 && r < .84 ? 2 : (grove > .42 && r > .35 ? 3 : 0);
                            }
                        }
                    }
                    if (tile == 5) {
                        for (int[] q : isles) {
                            double e = ell(x, y, q[0], q[1], q[2], q[3]);
                            if (e < 1.0) {
                                double r = Math.sqrt(e);
                                tile = r > .78 ? 1 : r < .30 ? 0 : (grove > .30 && r > .42 && r < .72 ? 3 : 0);
                                break;
                            }
                        }
                    }
                }
                terrain[y * size + x] = tile;
            }
        }
    }

    private static double ell(double x, double y, double cx, double cy, double rx, double ry) {
        double dx = (x - cx) / rx, dy = (y - cy) / ry;
        return dx * dx + dy * dy;
    }

    static float elevation(int tile) {
        switch (tile) {
            case 6: return 1.5f;
            case 7: return .38f;
            case 8: return .76f;
            case 9: return 1.13f;
            default: return 0;
        }
    }

    private static boolean ellipse(double x, double y, int cx, int cy, int rx, int ry) {
        return Math.pow((x - cx) / rx, 2) + Math.pow((y - cy) / ry, 2) < 1;
    }

    // ================== 自定义地图加载（core/maps/*.fhmap） ==================

    /** 地图目录：环境变量优先，其次 core/maps、../core/maps、maps、工程兜底目录。 */
    public static File mapsDir() {
        String env = System.getenv("FH_MAPS_DIR");
        if (env != null && !env.isEmpty()) return new File(env);
        String[] candidates = {
            "core/maps",
            "../core/maps",
            "../../core/maps",
            "maps",
            "core/src/main/resources/maps"
        };
        for (String c : candidates) {
            File f = new File(c);
            if (f.isDirectory()) return f;
        }
        File fallback = new File("F:/烽火山河【rts项目开发】/10_工程/烽火山河-rts/core/maps");
        if (fallback.isDirectory()) return fallback;
        return new File("core/maps");
    }

    /** 重新扫描 core/maps（编辑器新存的地图回到选图界面即可看到，无需重启游戏）。 */
    public static synchronized void reloadCustom() {
        synchronized (ALL) {
            List<Battlefield> kept = new ArrayList<>();
            for (Battlefield b : BUILTINS) kept.add(b);
            ALL.clear();
            ALL.addAll(kept);
        }
        File dir = mapsDir();
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".fhmap"));
        if (files == null || files.length == 0) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            try {
                Battlefield bf = parseCustom(f);
                if (bf == null) continue;
                synchronized (ALL) {
                    // 文件名去重
                    String key = bf.key;
                    int n = 2;
                    while (keyTaken(key)) key = bf.key + "_" + (n++);
                    if (!key.equals(bf.key)) {
                        Battlefield renamed = new Battlefield(key, bf.ordinal, bf.cnTitle, bf.enTitle, bf.code, true,
                            bf.width, bf.height, bf.tiles, bf.sourceFile, bf.sourceModified, bf.template,
                            bf.spawnPx, bf.spawnPy, bf.spawnEx, bf.spawnEy, bf.clearRadius,
                            bf.mineralNodes, bf.grainNodes, bf.preBuildings);
                        bf = renamed;
                    }
                    int ord = ALL.size();
                    Battlefield withOrd = new Battlefield(bf.key, ord, bf.cnTitle, bf.enTitle, bf.code, true,
                        bf.width, bf.height, bf.tiles, bf.sourceFile, bf.sourceModified, bf.template,
                        bf.spawnPx, bf.spawnPy, bf.spawnEx, bf.spawnEy, bf.clearRadius,
                        bf.mineralNodes, bf.grainNodes, bf.preBuildings);
                    ALL.add(withOrd);
                }
            } catch (Throwable t) {
                System.err.println("[Battlefield] skip custom map " + f.getName() + " : " + t);
            }
        }
    }

    private static boolean keyTaken(String key) {
        for (Battlefield b : ALL) if (b.key.equals(key)) return true;
        return false;
    }

    private static Battlefield parseCustom(File f) throws Exception {
        String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        Map<String, Object> root = JsonLite.obj(JsonLite.parse(text));
        if (root == null) return null;
        String format = JsonLite.str(root.get("format"));
        if (format == null || !format.startsWith("fenghuo-map/")) {
            System.err.println("[Battlefield] unsupported format in " + f.getName());
            return null;
        }
        int w = JsonLite.integer(root.get("width"), -1);
        int h = JsonLite.integer(root.get("height"), -1);
        if (w != h || w < 16 || w > 512) {
            System.err.println("[Battlefield] skip " + f.getName() + " : 游戏本体 v1 仅支持 16–512 的正方形战区，当前 " + w + "x" + h);
            return null;
        }
        List<Object> terrainList = JsonLite.arr(root.get("terrain"));
        if (terrainList == null || terrainList.size() != w * h) {
            System.err.println("[Battlefield] skip " + f.getName() + " : terrain 长度不符");
            return null;
        }
        int[] tiles = new int[w * h];
        for (int i = 0; i < tiles.length; i++) {
            int v = JsonLite.integer(terrainList.get(i), 0);
            tiles[i] = Math.max(0, Math.min(63, v));
        }
        String base = stripExt(f.getName());
        String title = JsonLite.str(root.get("name"));
        if (title == null || title.trim().isEmpty()) title = base;
        String code = JsonLite.str(root.get("code"));
        if (code == null || code.trim().isEmpty()) code = "FH-USR";
        String en = JsonLite.str(root.get("enName"));
        if (en == null || en.isEmpty()) en = "CUSTOM SECTOR";
        String template = JsonLite.str(root.get("template"));
        if (template == null) template = "CUSTOM";
        String key = "CUSTOM_" + sanitizeKey(base);

        int px = 7, py = h - 9, ex = w - 9, ey = 7, clearRadius = 12;
        List<Object> spawns = JsonLite.arr(root.get("spawns"));
        if (spawns != null) {
            for (Object so : spawns) {
                Map<String, Object> s = JsonLite.obj(so);
                if (s == null) continue;
                String side = JsonLite.str(s.get("side"));
                int sx = JsonLite.integer(s.get("hqX"), 0);
                int sy = JsonLite.integer(s.get("hqY"), 0);
                if ("P".equalsIgnoreCase(side)) { px = sx; py = sy; }
                else if ("E".equalsIgnoreCase(side)) { ex = sx; ey = sy; }
                clearRadius = JsonLite.integer(s.get("clearRadius"), clearRadius);
            }
        }
        px = clamp(px, 0, w - 3);
        py = clamp(py, 0, h - 3);
        ex = clamp(ex, 0, w - 3);
        ey = clamp(ey, 0, h - 3);

        List<int[]> mineral = new ArrayList<>();
        List<int[]> grain = new ArrayList<>();
        List<Object> nodes = JsonLite.arr(root.get("nodes"));
        if (nodes != null) {
            for (Object no : nodes) {
                Map<String, Object> n = JsonLite.obj(no);
                if (n == null) continue;
                int nx = JsonLite.integer(n.get("x"), -1);
                int ny = JsonLite.integer(n.get("y"), -1);
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                String kind = JsonLite.str(n.get("kind"));
                if ("mineral".equalsIgnoreCase(kind)) mineral.add(new int[]{nx, ny});
                else if ("grain".equalsIgnoreCase(kind)) grain.add(new int[]{nx, ny});
                // 其他自定义资源点：v1 仅透传保留，待后续接扩展资源系统
            }
        }

        List<PreBuilding> pre = new ArrayList<>();
        List<Object> blds = JsonLite.arr(root.get("buildings"));
        if (blds != null) {
            for (Object bo : blds) {
                Map<String, Object> b = JsonLite.obj(bo);
                if (b == null) continue;
                String type = JsonLite.str(b.get("type"));
                if (type == null || !Model.BUILDINGS.containsKey(type)) continue;
                Model.BuildingDef def = Model.BUILDINGS.get(type);
                String side = JsonLite.str(b.get("side"));
                int sd;
                if (def.civil) sd = Model.SIDE_NEUTRAL; // 沪上平民建筑：只作为中立的预置景观，不隶属 P/E
                else if ("P".equalsIgnoreCase(side)) sd = 0;
                else if ("E".equalsIgnoreCase(side)) sd = 1;
                else continue;
                int tx = JsonLite.integer(b.get("tx"), -1);
                int ty = JsonLite.integer(b.get("ty"), -1);
                if (tx < 0 || ty < 0 || tx + def.w > w || ty + def.h > h) continue;
                pre.add(new PreBuilding(sd, type, tx, ty));
            }
        }

        return new Battlefield(key, 0, title.trim(), en, code.trim(), true, w, h, tiles, f, f.lastModified(), template,
            px, py, ex, ey, Math.max(6, Math.min(20, clearRadius)), mineral.toArray(new int[0][]),
            grain.toArray(new int[0][]), pre);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String sanitizeKey(String base) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(Character.toUpperCase(c));
            }
        }
        if (sb.length() == 0) return "MAP" + Integer.toHexString(base.hashCode()).toUpperCase();
        if (sb.length() > 40) sb.setLength(40);
        return sb.toString();
    }

    private static String stripExt(String fn) {
        int i = fn.lastIndexOf('.');
        return i > 0 ? fn.substring(0, i) : fn;
    }
}