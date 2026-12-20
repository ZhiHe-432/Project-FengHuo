package com.fenghuo.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.PriorityQueue;
import java.util.Comparator;
import java.util.Collections;

/**
 * 确定性模拟内核（纯 JDK，不依赖渲染框架）。
 * 桌面端与安卓端共用这一份 Sim，保证双端规则与数值一致。
 */
public class Sim {

    public static final int P = 0, E = 1;

    public final List<Model.Unit> units = new ArrayList<>();
    public final List<Model.Building> buildings = new ArrayList<>();
    public final List<Model.Projectile> projectiles = new ArrayList<>();
    public final List<Model.Particle> particles = new ArrayList<>();

    /** 弹道与特效对象池：预创建后全程复用，运行期不再 new（预创建量按满场交火峰值给） */
    public final ObjectPool<Model.Projectile> projectilePool = new ObjectPool<>("projectile", Model.Projectile::new, 64, 512);
    public final ObjectPool<Model.Particle> particlePool = new ObjectPool<>("particle", Model.Particle::new, 1024, 8192);

    /** 自检开关：FH_FX=1 时每帧灌入弹道与粒子，专门验证池子复用/回收是否闭环 */
    private static final boolean FX_TEST = System.getenv("FH_FX") != null;
    private int fxTick;
    private static final double FX_TAU = Math.PI * 2.0;
    /** 粒子软上限：超过后自动降级为只保留闪光/爆炸核心，保证满场交火丝滑。 */
    private static final int FX_SOFT_CAP = 5200;
    /** 本局战区边长（格）。构造时从 Model.MAP 固化，数组容量与它一致；MainApp 换图前先 setMapSize 再 new Sim()。 */
    public final int side;
    public final int[] terrain;
    /** 高程场：本局的地形高度，渲染与寻路共用这一份实例。 */
    public final TerrainField field;

    public Sim() {
        this.side = Model.MAP;
        int nav = side * side;
        this.terrain = new int[nav];
        this.field = new TerrainField();
        this.waterBodies = new int[nav];
        this.homeWater = new int[2];
        this.navG = new int[nav];
        this.navKey = new int[nav];
        this.navFrom = new int[nav];
        this.navEpoch = new int[nav];
        this.navClosed = new int[nav];
        this.navHeap = new int[nav];
        this.navHeapKey = new int[nav];
        this.flowDist = new int[nav];
        this.flowQueue = new int[nav];
        this.flowPass = new byte[nav];
        this.mineralNodes = BUILTIN_MINERAL_NODES;
        this.grainNodes = EMPTY_NODES;
    }

    // 四资源：资金 / 粮草 / 矿产 / 电力，下标 0=P 1=E
    public final double[] funds = new double[2];
    public final double[] grain = new double[2];
    public final double[] mineral = new double[2];
    public final double[] power = new double[2];

    public double pop = 0;
    public static final double[] POP_CAP = {0, 30, 60, 90, 120};
    public double popCap = POP_CAP[1];
    /** 玩家本局备战方案允许生产的型号；空集表示不限制（AI/测试）。 */
    public final java.util.Set<String> playerRoster = new java.util.LinkedHashSet<>();
    public void setPlayerRoster(java.util.Collection<String> ids) {
        playerRoster.clear();
        if (ids != null) for (String id : ids) if (id != null && !id.isEmpty()) playerRoster.add(id);
    }
    public double time = 0;
    public double aiTimer = 8;
    public boolean gameOver = false;
    public String result = "";
    public boolean surrendered = false;
    public int nextId = 1;
    public int hqLevelP = 1;
    public int hqLevelE = 1;

    // 双方阵营归属（顶层可选：国民革命军 / 人民武装）
    public int factionP = Model.SIDE_KMT;
    public int factionE = Model.SIDE_PLA;


    // 超武状态：充能 / 就位 / 已发动 / 已被对方侦察到
    public final double[] superCharge = new double[2];
    public final boolean[] superReady = new boolean[2];
    public final boolean[] superFired = new boolean[2];
    public final boolean[] superSeen = new boolean[2];
    // ===== 指挥官播报事件计数：MainApp 每帧比对，值变了就播一条语音。Sim 不依赖音频层 =====
    public int evUnitReady, evBldStart, evBldReady, evNewOptions, evNewUnits, evLowPower, evRaid, evUpgStart, evUpgDone;
    public String evBldStartType = "", evBldDoneType = "", evNewOptionsType = "", evNewUnitsType = "";
    // ===== 开火/出厂事件：只记录最近一次，MainApp 轮询做音效节流，不产生每帧对象 =====
    public int evShot;
    public String evShotWeapon = "", evShotRole = "";
    public double evShotX, evShotY, evUnitReadyX, evUnitReadyY;
    public String evUnitReadyType = "";
    private boolean evPrevBlackout; public double evRaidAt = -99; public double evPowerWarnAt = -99;
    public String[] superType = {"artillery", "sapper"};
    public static final double SUPER_CHARGE = 240;
    static final double SUPER_NOTICE = 3;
    private static final int SUPER_GRAIN = 140, SUPER_MINERAL = 100, SUPER_POWER = 12;
    private final double[] impactTime = {-1,-1}, impactX = new double[2], impactY = new double[2];
    private final int[] remainingWaves = new int[2];

    public final List<Model.Target> selected = new ArrayList<>();
    public String buildMode = null;
    public boolean excludePatrolHold = false;
    public final List<List<Integer>> groups = new ArrayList<>();

    private final Random rng = new Random(20261123);
    private static final int[][] DIRS = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};

    // 矿产争夺点（格坐标）
    static final int[][] BUILTIN_MINERAL_NODES = {{14,65},{65,14},{23,52},{56,27},{37,46},{42,33}};
    private static final int[][] EMPTY_NODES = new int[0][];
    /** 本局生效的资源点：内置图走内置坐标，自定义图读取 .fhmap 的 nodes。 */
    private int[][] mineralNodes;
    private int[][] grainNodes;
    Battlefield battlefield = Battlefield.RIVER;

    /** 地图预置的中立平民建筑：只挡路/作景观，不参与生产、索敌、胜负与资源结算。 */
    public static boolean isCivilBuilding(Model.Building b) {
        return b != null && Model.isCivilBuilding(b.type);
    }

    // ================= 初始化 =================

    public void reset() {
        // 容器清理必须先归还池子，否则对象只被丢引用，池子拿不回来
        projectilePool.recycleAll(projectiles);
        particlePool.recycleAll(particles);
        units.clear(); buildings.clear();
        selected.clear(); groups.clear();
        java.util.Arrays.fill(focusReserved, 0f);
        focusTimer = 0;
        funds[0] = 500;  funds[1] = 400;
        grain[0] = 200;  grain[1] = 160;
        mineral[0] = 100; mineral[1] = 80;
        power[0] = 0;    power[1] = 0;
        pop = 0; time = 0; aiTimer = 8; popCap = POP_CAP[1];
        gameOver = false; result = ""; surrendered = false; nextId = 1; buildMode = null;
        evUnitReady = evBldStart = evBldReady = evNewOptions = evNewUnits = evLowPower = evRaid = evUpgStart = evUpgDone = 0;
        evBldStartType = evBldDoneType = evNewOptionsType = evNewUnitsType = "";
        evShot = 0;
        evShotWeapon = evShotRole = evUnitReadyType = "";
        evShotX = evShotY = evUnitReadyX = evUnitReadyY = 0;
        hqLevelP = 1; hqLevelE = 1;
        factionP = Model.SIDE_KMT; factionE = Model.SIDE_PLA;
        for (int i = 0; i < 2; i++) {
            superCharge[i] = 0; superReady[i] = false; superFired[i] = false; superSeen[i] = false;
            impactTime[i]=-1;
            remainingWaves[i]=0;
        }
        superType[0] = factionSuper(factionP);
        superType[1] = factionSuper(factionE);
        battlefield.fill(terrain);
        field.build(terrain);
        mineralNodes = battlefield.mineralNodes().length > 0 ? battlefield.mineralNodes() : BUILTIN_MINERAL_NODES;
        grainNodes = battlefield.grainNodes().length > 0 ? battlefield.grainNodes() : EMPTY_NODES;
        for (int[] node : mineralNodes) {
            if (node[0] < 0 || node[1] < 0 || node[0] >= side || node[1] >= side) continue;
            int i = node[1] * side + node[0];
            if (terrain[i] < 4) terrain[i] = 1;
        }
        int px = 7, py = side - 9, ex = side - 9, ey = 7;
        if (battlefield.isCustom()) {
            px = battlefield.spawnPx(); py = battlefield.spawnPy();
            ex = battlefield.spawnEx(); ey = battlefield.spawnEy();
        }
        placeBuilding(P, "hq", px, py, true);
        placeBuilding(E, "hq", ex, ey, true);
        if (battlefield.isCustom()) {
            // 预置建筑：P/E 两方军事建筑 + 地图编辑器摆放的中立平民建筑；与已有建筑占格重叠则跳过
            for (Battlefield.PreBuilding pb : battlefield.preBuildings()) {
                Model.BuildingDef bd = Model.BUILDINGS.get(pb.type);
                if (bd == null) continue;
                if (pb.tx < 0 || pb.ty < 0 || pb.tx + bd.w > side || pb.ty + bd.h > side) continue;
                boolean overlap = false;
                for (Model.Building b : buildings) {
                    if (b.dead) continue;
                    if (pb.tx < b.tx + b.w && pb.tx + bd.w > b.tx && pb.ty < b.ty + b.h && pb.ty + bd.h > b.ty) {
                        overlap = true; break;
                    }
                }
                if (!overlap) placeBuilding(pb.side, pb.type, pb.tx, pb.ty, true);
            }
        }
        cacheWaterBodies();
    }

    /** 选阵营开局：playerFaction 为玩家顶层阵营，AI 取默认对手。 */
    public void startGame(int playerFaction) {
        this.startGame(playerFaction, enemyOf(playerFaction));
    }

    /** 指定双方阵营开局：playerFaction / enemyFaction 均为顶层阵营 id，允许镜像对战。 */
    public void startGame(int playerFaction, int enemyFaction) {
        Commander.setPlayerFaction(playerFaction);
        reset();
        factionP = playerFaction;
        factionE = isValidFaction(enemyFaction) ? enemyFaction : enemyOf(playerFaction);
        superType[0] = factionSuper(factionP);
        superType[1] = factionSuper(factionE);
    }

    private static boolean isValidFaction(int faction) {
        return faction >= Model.SIDE_KMT && faction <= CampaignRoster.EUROPE;
    }

    /** 阵营编制校验：华夏 0 含国共两军（0/1），其余顶层阵营只准本阵营型号。 */
    private static boolean factionAllowsUnit(int faction, Model.UnitDef def) {
        if (def == null) return false;
        if (faction == Model.SIDE_KMT) return def.faction == Model.SIDE_KMT || def.faction == Model.SIDE_PLA;
        return def.faction == faction;
    }

    private static String factionSuper(int faction) {
        return faction == Model.SIDE_KMT || faction == CampaignRoster.USA ? "artillery" : "sapper";
    }

    /** 玩家阵营对应的默认 AI 对手。 */
    public static int enemyOf(int playerFaction) {
        if (playerFaction == Model.SIDE_KMT || playerFaction == CampaignRoster.AUXILIARY) return CampaignRoster.JAPAN;
        if (playerFaction == CampaignRoster.JAPAN) return Model.SIDE_KMT;
        if (playerFaction == CampaignRoster.USA || playerFaction == CampaignRoster.SOVIET) return CampaignRoster.JAPAN;
        return Model.SIDE_KMT;
    }

    /** AI 按自身阵营与当前科技等级挑一个可用单位。 */
    private String aiUnit(String role) {
        List<String> ids = new ArrayList<>();
        for (java.util.Map.Entry<String, Model.UnitDef> e : Model.UNITS.entrySet()) {
            Model.UnitDef d = e.getValue();
            if (d.faction != factionE || !d.role.equals(role) || d.tier > hqLevelE) continue;
            ids.add(e.getKey());
        }
        if (ids.isEmpty()) return null;
        return ids.get(rng.nextInt(ids.size()));
    }

    public boolean isWater(int x, int y) {
        if (x < 0 || y < 0 || x >= Model.MAP || y >= Model.MAP) return false;
        return terrain[y * Model.MAP + x] == 5;
    }

    public boolean tileBlocked(int x, int y) {
        if (x < 0 || y < 0 || x >= Model.MAP || y >= Model.MAP) return true;
        if (terrain[y * Model.MAP + x] == 3 || terrain[y * Model.MAP + x] == 4) return true;
        if (terrain[y * Model.MAP + x] == 5 || terrain[y * Model.MAP + x] >= 7) return true; // 建筑不能下水
        for (Model.Building b : buildings) {
            if (!b.dead && x >= b.tx && x < b.tx + b.w && y >= b.ty && y < b.ty + b.h) return true;
        }
        return false;
    }

    /** 按兵种判定格子可通过性：舰船仅走水；其余不可下水；树林仅步兵/炮兵/装甲车/轻型坦克(护甲≤2)可穿；建筑占地一律不可入。 */
    public boolean passable(int x, int y, String role, int armor) {
        if (x < 0 || y < 0 || x >= Model.MAP || y >= Model.MAP) return false;
        int t = terrain[y * Model.MAP + x];
        boolean naval = role != null && role.equals("ship");
        if (naval) return t == 5;
        if (t == 5 || t == 4) return false;
        if (t == 3) {
            if (role != null && (role.equals("inf") || role.equals("arty") || role.equals("afv") || role.equals("spec"))) return true;
            return role != null && role.equals("tank") && armor <= 2;
        }
        for (int bi = 0; bi < buildings.size(); bi++) {
            Model.Building b = buildings.get(bi);
            if (!b.dead && x >= b.tx && x < b.tx + b.w && y >= b.ty && y < b.ty + b.h) return false;
        }
        return true;
    }

    /** 该格是否被其他不可叠堆的地面单位占据；步兵/炮兵可挤格，不占位。 */
    private boolean unitBlocksTile(int cx, int cy, Model.Unit self) {
        for (int ui = 0; ui < units.size(); ui++) {
            Model.Unit o = units.get(ui);
            if (o.dead || o == self || o.alt > 0) continue;
            if (o.role.equals("inf") || o.role.equals("arty")) continue;
            int ox = (int) (o.x / Model.TILE), oy = (int) (o.y / Model.TILE);
            if (ox == cx && oy == cy) return true;
        }
        return false;
    }

    /** 按占地格数检查落点是否可落脚：地形可通行 + 不与其他载具叠堆。重坦预留 2×2。 */
    public boolean footprintFree(double wx, double wy, Model.Unit self) {
        if (self == null) return true;
        int cx = (int) (wx / Model.TILE), cy = (int) (wy / Model.TILE);
        if (self.cells >= 2) {
            for (int y = cy; y < cy + 2; y++) for (int x = cx; x < cx + 2; x++) {
                if (!passable(x, y, self.role, self.armor)) return false;
                if (unitBlocksTile(x, y, self)) return false;
            }
            return true;
        }
        return passable(cx, cy, self.role, self.armor) && !unitBlocksTile(cx, cy, self);
    }

    /** 以 (sx,sy) 为中心向外螺旋寻找可落脚空地；找不到则退到最近可通行格，绝不返回不可通行点。返回世界坐标。 */
    public double[] findFreeSpot(Model.Unit u, double sx, double sy) {
        if (footprintFree(sx, sy, u)) return new double[]{sx, sy};
        for (int r = 1; r <= 12; r++) {
            for (int dy = -r; dy <= r; dy++) for (int dx = -r; dx <= r; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dy)) != r) continue;
                double wx = sx + dx * Model.TILE, wy = sy + dy * Model.TILE;
                if (footprintFree(wx, wy, u)) {
                    if (u.cells >= 2) return new double[]{(wx / Model.TILE + 1) * Model.TILE, (wy / Model.TILE + 1) * Model.TILE};
                    return new double[]{wx, wy};
                }
            }
        }
        double[] near = passablePointNear(u, sx, sy, 24);
        return near != null ? near : new double[]{sx, sy};
    }

    /** 世界坐标所在格是否能被该单位通行（只看地形/建筑，不判单位占位）。 */
    private boolean terrainPassableAt(Model.Unit u, double wx, double wy) {
        if (u == null) return false;
        int tx = (int) Math.floor(wx / Model.TILE);
        int ty = (int) Math.floor(wy / Model.TILE);
        return passable(tx, ty, u.role, u.armor);
    }

    /** 把命令点收口到可通行位置：原点可走则原样返回，否则退到附近可通行格中心；找不到返回 null。 */
    private double[] passablePointNear(Model.Unit u, double wx, double wy, int maxR) {
        if (u == null) return null;
        int tx = (int) Math.floor(wx / Model.TILE), ty = (int) Math.floor(wy / Model.TILE);
        if (passable(tx, ty, u.role, u.armor)) return new double[]{wx, wy};
        int[] np = nearestPassable(tx, ty, u.role, u.armor, maxR);
        if (np == null) return null;
        return new double[]{np[0] * Model.TILE + Model.TILE / 2.0, np[1] * Model.TILE + Model.TILE / 2.0};
    }

    /**
     * 给地面/水面单位规划移动：终点若在水里/悬崖/建筑里，退到最近可通行格并只走到岸边；
     * 若目标在前方被河道/障碍隔断，只保留 A* 给出的可达部分路径，绝不保留指向水面的直线终点。
     */
    private boolean applyGroundDestination(Model.Unit u, double wx, double wy, boolean useFreeSpot) {
        if (u == null) return false;
        double px = wx, py = wy;
        if (useFreeSpot) {
            double[] spot = footprintFree(wx, wy, u) ? new double[]{wx, wy} : findFreeSpot(u, wx, wy);
            if (spot != null) { px = spot[0]; py = spot[1]; }
        }
        int gx = (int) Math.floor(px / Model.TILE), gy = (int) Math.floor(py / Model.TILE);
        boolean directOk = passable(gx, gy, u.role, u.armor);
        List<int[]> p = findPath((int) u.x, (int) u.y, (int) px, (int) py, u.role, u.armor);
        if (p == null) {
            if (u.path == null) u.path = new ArrayList<>(); else u.path.clear();
            u.hasDest = false;
            u.curSpeed = 0;
            return false;
        }
        u.path = new ArrayList<>(p);
        if (p.isEmpty()) {
            int sx = (int) Math.floor(u.x / Model.TILE), sy = (int) Math.floor(u.y / Model.TILE);
            // 空路径只有在“起点和终点同格”时才是可精确收尾的近点；隔河时 A* 也会退化成空路径
            if (!directOk || sx != gx || sy != gy) {
                u.hasDest = false;
                u.curSpeed = 0;
                return false;
            }
            u.hasDest = true; u.destX = px; u.destY = py;
            return true;
        }
        int[] last = p.get(p.size() - 1);
        if (directOk) {
            if (last[0] == gx && last[1] == gy) {
                u.hasDest = true; u.destX = px; u.destY = py;
            } else {
                // 目标在河/墙另一侧：A* 只走到了可达岸点，走到最后路点就停，别直冲水面
                u.hasDest = false;
            }
            return true;
        }
        // 点击点在不可通行区：findPath 已把终点吸附到可通行格，这里以最后路点格心收尾
        u.hasDest = true;
        u.destX = last[0] * Model.TILE + Model.TILE / 2.0;
        u.destY = last[1] * Model.TILE + Model.TILE / 2.0;
        return true;
    }

    // ================= 实体生成 =================

    public Model.Building placeBuilding(int side, String type, int tx, int ty, boolean free) {
        Model.BuildingDef d = Model.BUILDINGS.get(type);
        if (d == null) return null;
        if (d.civil) side = Model.SIDE_NEUTRAL; // 平民建筑固定为中立，不能归属 P/E
        if (!free && !canBuild(side,type,tx,ty)) return null;
        Model.Building b = new Model.Building(nextId++, side, type, tx, ty);
        b.queue = new ArrayList<>();
        b.queueItems = new ArrayList<>();
        buildings.add(b);
        if (!free) {
            spend(side, d.cost);
            b.constructionStarted = time;
            b.constructionDone = false;
            if (side == P) { evBldStart++; evBldStartType = type; }
        }
        return b;
    }

    private final int[] waterBodies;
    private final int[] homeWater;

    private void cacheWaterBodies() {
        java.util.Arrays.fill(waterBodies,-1);
        java.util.Arrays.fill(homeWater,-1);
        double[] closest={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        int size=Model.MAP;
        for (int i=0;i<terrain.length;i++) {
            if (terrain[i]!=5 || waterBodies[i]!=-1) continue;
            java.util.ArrayDeque<Integer> open=new java.util.ArrayDeque<>();
            waterBodies[i]=i;
            open.add(i);
            while (!open.isEmpty()) {
                int j=open.remove(), x=j%size, y=j/size;
                // Match the harbor to each headquarters' original footprint.
                for (Model.Building base:buildings) {
                    if (!base.type.equals("hq")) continue;
                    double d=Math.hypot(x+.5-base.x()/Model.TILE,y+.5-base.y()/Model.TILE);
                    if (d<closest[base.side]) {
                        closest[base.side]=d;
                        homeWater[base.side]=i;
                    }
                }
                for (int k=0;k<4;k++) {
                    int nx=x+DIRS[k][0], ny=y+DIRS[k][1], at=ny*size+nx;
                    if (isWater(nx,ny) && waterBodies[at]==-1) {
                        waterBodies[at]=i;
                        open.add(at);
                    }
                }
            }
        }
    }

    boolean canBuild(int side, String type, int tx, int ty) {
        Model.BuildingDef d = Model.BUILDINGS.get(type);
        if (d == null || d.civil || d.tier > hqLevel(side) || funds[side] < d.cost || (d.powerCost > 0 && d.powerCost > powerAvailable(side))
            || type.equals("apron") && countOf(side,"apron") >= apronLimit(side)) return false;
        if (type.equals("superweapon") && (hqLevel(side)<4 || hasSuper(side) || superFired[side])) return false;
        if (!type.equals("shipyard")) return canPlaceNear(side,tx,ty,d.w,d.h);
        for (int y=ty;y<ty+d.h;y++) for (int x=tx;x<tx+d.w;x++) {
            if (!isWater(x,y) || waterBodies[y*Model.MAP+x]!=homeWater[side]) return false;
            for (Model.Building b:buildings) {
                if (!b.dead && x>=b.tx && x<b.tx+b.w && y>=b.ty && y<b.ty+b.h) return false;
            }
        }
        return true;
    }

    /** 地面高度：直接读连续高程场，单位/建筑/影子全都跟着山坡走。 */
    float groundHeight(double wx,double wy) {
        return field.hWorld((float)wx, (float)wy);
    }

    public boolean toggleRepair(int side, Model.Building b) {
        if (b == null || b.dead || b.side != side) return false;   // 指挥中心也允许自修：慢速回血换经济
        if (b.hp >= b.maxHp) return false;
        b.repairing = !b.repairing;
        return true;
    }
    public int sellRefund(Model.Building b) {
        if (b == null) return 0;
        Model.BuildingDef d = Model.BUILDINGS.get(b.type);
        return (int) (d.cost * SELL_REFUND);
    }

    public boolean sellBuilding(int side, Model.Building b) {
        if (b == null || b.dead || b.side != side) return false;
        if (b.type.equals("hq")) return false;
        funds[side] += sellRefund(b);
        releaseParked(b);
        b.kill();
        return true;
    }

    /** 停机坪没了：坪上的战斗机立刻起飞，轰炸机按‘找不到停机坪’的既有逻辑坠毁。 */
    private void releaseParked(Model.Building b) {
        for (Model.Unit u : units) {
            if (u.dead) continue;
            if (u.homePad == b) { u.homePad = null; u.homePadX = 0; u.homePadY = 0; }
            if (!u.landed) continue;
            if (!onPadOf(u, b)) continue;
            if ("bomber".equals(u.role)) { crashInAir(u); continue; }
            launchFromPad(u);
        }
    }

    /** 落地单位是否停在这座停机坪的机位上。 */
    private boolean onPadOf(Model.Unit u, Model.Building b) {
        if (b == null || b.dead || b.side != u.side) return false;
        if (!b.type.equals("apron") && !b.type.equals("airfield")) return false;
        double halfW = b.w * Model.TILE / 2.0 + 16;
        double halfH = b.h * Model.TILE / 2.0 + 16;
        return Math.abs(u.x - b.x()) <= halfW && Math.abs(u.y - b.y()) <= halfH;
    }

    private void launchFromPad(Model.Unit u) {
        u.landed = false;
        u.alt = 1; u.airState = 1;
        u.returning = false; u.landTarget = null;
        u.hold = false; u.patrolling = false;
        u.padX = 0; u.padY = 0;
        // 保留 homePad 绑定：外出任务期间机位仍占住，返航优先回原坪。
        u.hasDest = false; u.path = new ArrayList<>();
        u.fuel = u.maxFuel * 0.6;
    }

    public Model.Unit spawnUnit(int side, String type, double x, double y) {
        Model.Unit u = new Model.Unit(nextId++, side, type, x, y);
        // 编队指挥官加成：出生时按"该编队挂的指挥官"一次性结算（只在生成时算，不进逐帧）
        Commander.applyToUnit(u);
        if (Model.isArtilleryUnit(u)) Model.artilleryInit(u);
        units.add(u);
        if (u.alt > 0) u.firstSortie = true;
        if (side == P) pop += Model.UNITS.get(type).pop;
        return u;
    }

    private void spawnAtDoor(Model.Building b, String type) {
        double doorX = (b.tx + b.w / 2.0) * Model.TILE;
        double doorY = (b.ty + b.h) * Model.TILE + 6;
        // 出厂点横向对齐各生产建筑模型的真实门洞（与 MainApp 门框烘焙坐标换算一致，1 世界单位=20 战场单位）
        int spawnFac = b.side == P ? factionP : factionE;
        if (spawnFac == CampaignRoster.JAPAN) {
            // 日军建筑门洞横向偏移（按 g3dj 包围盒/门洞局部坐标换算：1 世界单位=20 战场单位）
            if (b.type.equals("airfield")) doorX += 13.46;
            else if (b.type.equals("barracks")) doorX -= 5.97;
            else if (b.type.equals("warfactory")) doorX -= 5.17;
        } else if (b.type.equals("airfield")) doorX += 30.8;
        else if (b.type.equals("barracks")) doorX -= 5.2;
        else if (b.type.equals("warfactory")) doorX += 0.4;
        else if (b.type.equals("shipyard")) doorX -= 20.2;
        if (Model.UNITS.get(type).role.equals("ship")) {
            if (spawnShipFromDock(b, type)) return;
            int[] berth = isWater(b.tx,b.ty) ? new int[]{b.tx,b.ty} : null;
            if (berth != null) {
                double x = (berth[0]+.5)*Model.TILE, y = (berth[1]+.5)*Model.TILE;
                Model.Unit ship = spawnUnit(b.side,type,x,y);
                ship.productionSpawned = b.lastProduced = time;
                double[] free = findFreeSpot(ship,x,y);
                ship.x = free[0];
                ship.y = free[1];
                if (b.hasRally) moveUnitTo(ship,b.rallyX,b.rallyY);
                return;
            }
        }
        Model.Unit u = spawnUnit(b.side, type, doorX, doorY);
        u.productionSpawned = b.lastProduced = time;
        if (u.alt == 0) { u.prodExit = (float)Math.min(30.0, b.h * Model.TILE * 0.30); }
        double[] spot = findFreeSpot(u, doorX, doorY);
        u.x = spot[0]; u.y = spot[1];
        if (u.alt > 0) {
            // 飞机不铺地面 A* 路径：出厂先直飞集合点（若已设），否则直接进近自己的机位。
            u.path = new ArrayList<>();
            if (b.hasRally) { u.hasDest = true; u.destX = b.rallyX; u.destY = b.rallyY; }
            else { u.hasDest = false; }
            return;
        }
        double rx = b.hasRally ? b.rallyX : doorX;
        double ry = b.hasRally ? b.rallyY : doorY + Model.TILE;
        List<int[]> p = findPath((int) u.x, (int) u.y, (int) rx, (int) ry, u.role, u.armor);
        u.path = p == null ? new ArrayList<>() : p;
    }

    /** 各舰船模型按战场像素计的可见船长（对应 models/<id>.obj 实测 Z 向长度×20）。 */
    private static double shipHullLength(String type) {
        if (type == null) return 76.0;
        switch (type) {
            case "jp_yamato": return 128.0;
            case "jp_akagi": return 127.0;
            case "jp_nagato": return 115.0;
            case "jp_takao": return 107.0;
            case "jp_kagero": return 87.0;
            case "jp_gunboat": return 75.0;
            case "jp_hayabusa": return 65.0;
            case "us_iowa": return 131.0;
            case "us_essex": return 127.0;
            case "us_northcarolina": return 115.0;
            case "us_cleveland": return 103.0;
            case "us_fletcher": return 85.0;
            case "us_pt": return 63.0;
            case "us_sc497": return 55.0;
            case "su_gunboat": return 73.0;
            case "kmt_gunboat": return 67.0;
            case "pla_skiff": return 53.0;
            default: return 76.0;
        }
    }

    /** 船厂水口中心（滑道正中，朝南 +Y 开口；各阵营模型滑道/水槽位置不同，按 g3dj 实测换算）。 */
    private double[] shipyardMouth(Model.Building b) {
        int fac = b.side == P ? factionP : factionE;
        int lv = Math.max(1, Math.min(3, b.level));
        if (fac == CampaignRoster.JAPAN) {
            // 按 jp_shipyard*.g3dj 逐级包围盒中心实测：水槽中线 x≈0（滑道/U形港池居中），口线取水槽南缘。
            if (lv >= 3) return new double[]{b.x() + 1.1, b.y() + 28.5};
            if (lv == 2) return new double[]{b.x(), b.y() + 29.4};
            return new double[]{b.x(), b.y() + 28.6};
        }
        if (fac == CampaignRoster.USA) {
            // 按 us_shipyard*.g3dj 实测：港池 sy_harbor_water_0 中心 x、南缘 z。
            if (lv >= 3) return new double[]{b.x() + 13.6, b.y() + 22.9};
            if (lv == 2) return new double[]{b.x() + 14.3, b.y() + 24.3};
            return new double[]{b.x() + 14.5, b.y() + 24.4};
        }
        // 华夏/苏军沿用 shipyard*.g3dj：船槽 sy_water_0 中心 x、南缘 z。
        if (lv >= 3) return new double[]{b.x() + 0.9, b.y() + 34.8};
        return new double[]{b.x() - 0.5, b.y() + 36.1};
    }

    /** 舰船出厂：从水口内侧沿滑道正向驶出到口外，再恢复常规移动/交战；失败时回退到旧的泊位出生。 */
    private boolean spawnShipFromDock(Model.Building b, String type) {
        if (!isWater(b.tx, b.ty)) return false;
        Model.UnitDef def = Model.UNITS.get(type);
        if (def == null) return false;
        double[] mouth = shipyardMouth(b);
        double len = shipHullLength(type);
        double endX = mouth[0], endY = mouth[1] + len * 0.50 + 8.0;
        if (!passable((int)Math.floor(endX / Model.TILE), (int)Math.floor(endY / Model.TILE), "ship", def.armor)) return false;
        Model.Unit ship = spawnUnit(b.side, type, endX, endY);
        ship.productionSpawned = b.lastProduced = time;
        double[] free = findFreeSpot(ship, endX, endY);
        endX = free[0]; endY = free[1];
        double exitDist = len * 0.96 + 8.0;
        double startX = endX, startY = endY - exitDist;
        ship.facing = ship.turretFacing = Math.PI * 0.5;
        if (ship.auxFacing != null) java.util.Arrays.fill(ship.auxFacing, Math.PI * 0.5);
        // 集合点路径按口外终点规划；滑行结束后直接衔接，不打断出坞动画
        ship.x = endX; ship.y = endY;
        if (b.hasRally) moveUnitTo(ship, b.rallyX, b.rallyY);
        ship.x = startX; ship.y = startY;
        ship.dockExitX0 = startX; ship.dockExitY0 = startY;
        ship.dockExitX1 = endX; ship.dockExitY1 = endY;
        ship.dockExitFacing = Math.PI * 0.5;
        ship.dockExitDur = Math.max(1.05, Math.min(2.2, 0.85 + len / 110.0));
        return true;
    }

    /** 船坞出厂滑行（纯标量插值，零分配）：smoothstep 先起步加速、出坞前缓停，尾流照常采样。 */
    private void updateDockExit(Model.Unit u, double dt) {
        double dur = u.dockExitDur;
        double t = time - u.productionSpawned;
        if (t >= dur) {
            u.x = u.dockExitX1; u.y = u.dockExitY1;
            u.dockExitDur = 0.0; u.curSpeed = 0.0;
            return;
        }
        double q = Math.max(0.0, Math.min(1.0, t / dur));
        double e = q * q * (3.0 - 2.0 * q);
        double dist = Math.hypot(u.dockExitX1 - u.dockExitX0, u.dockExitY1 - u.dockExitY0);
        u.x = u.dockExitX0 + (u.dockExitX1 - u.dockExitX0) * e;
        u.y = u.dockExitY0 + (u.dockExitY1 - u.dockExitY0) * e;
        u.facing = u.dockExitFacing;
        u.curSpeed = dist * 6.0 * q * (1.0 - q) / dur;
        updateShipWake(u, dt);
    }

    /** 面板"集合点"按钮进入选点模式，左键地图设置；新兵出厂后自动前往。 */
    public void setRally(Model.Building b, double x, double y) {
        if (b == null) return;
        b.rallyX = x; b.rallyY = y; b.hasRally = true;
    }

    public static boolean isFactory(String type) {
        return type.equals("barracks") || type.equals("warfactory")
                || type.equals("shipyard") || type.equals("airfield");
    }

    private void spend(int side, int cost) { funds[side] -= cost; }

    private double wealth(int side) { return funds[side]; }

    // ================= 寻路 =================
    // v2（2026-12-10）：数组复用 + 每帧预算 + 目标不可达兜底 + 路径拉直。
    // 旧实现保留为 findPathLegacy，FH_FASTPATH=0 可一键回退。

    private static final boolean FASTPATH = !"0".equals(System.getenv("FH_FASTPATH"));

    private final int[] navG;
    private final int[] navKey;
    private final int[] navFrom;
    private final int[] navEpoch;
    private final int[] navClosed;
    private final int[] navHeap;
    private final int[] navHeapKey;
    private int navHeapSize = 0;
    private int navEpochSeq = 0;
    private int navPopKey = 0;

    // P0 群体层：同目标共享流场（BFS 距离场，复用一个 nav 大小数组）
    private final int[] flowDist;
    private final int[] flowQueue;
    private final byte[] flowPass;
    private int flowGoalTx, flowGoalTy;
    // P0 战斗层：每目标预定量伤害，用于防过量集火（按 id 索引，随 nextId 增长扩容）
    private float[] focusReserved = new float[256];
    private double focusTimer = 0;

    /** 每 8ms 一个预算窗口，累计寻路耗时；超预算的请求直接降级为“尽力而为”的短路径。 */
    private long navWindowStart = 0L;
    private long navSpentNs = 0L;
    private long navBudgetNs = 1_600_000L;

    public List<int[]> findPath(int sx, int sy, int tx, int ty) {
        return findPath(sx, sy, tx, ty, "inf", 0);
    }

    public List<int[]> findPath(int sx, int sy, int tx, int ty, String role) {
        return findPath(sx, sy, tx, ty, role, 0);
    }

    public List<int[]> findPath(int sx, int sy, int tx, int ty, String role, int armor) {
        int gx = tx / Model.TILE, gy = ty / Model.TILE;
        sx /= Model.TILE; sy /= Model.TILE;
        if (sx < 0 || sy < 0 || sx >= Model.MAP || sy >= Model.MAP) return null;
        if (gx < 0 || gy < 0 || gx >= Model.MAP || gy >= Model.MAP) return null;
        if (!FASTPATH) return findPathLegacy(sx, sy, gx, gy, role, armor);

        // 终点站在水里 / 台地上 / 建筑里：退到最近可走格，别让单位原地僵住。
        if (!passable(gx, gy, role, armor)) {
            int[] np = nearestPassable(gx, gy, role, armor, 24);
            if (np == null) return null;
            gx = np[0]; gy = np[1];
        }
        int size = Model.MAP;
        int start = sy * size + sx, goal = gy * size + gx;
        if (start == goal) return new ArrayList<>();

        long t0 = System.nanoTime();
        if (t0 - navWindowStart > 8_000_000L) { navWindowStart = t0; navSpentNs = 0L; }
        boolean tight = navSpentNs > navBudgetNs;   // 本窗预算用完：只给短程结果

        navEpochSeq++;
        int ep = navEpochSeq;
        navHeapSize = 0;

        int h0 = heuristic(sx, sy, gx, gy);
        navG[start] = 0; navKey[start] = h0 * 4096 + h0; navFrom[start] = -1;
        navEpoch[start] = ep; navClosed[start] = 0;
        navPush(start, navKey[start]);

        int bestNode = start, bestH = h0, iter = 0;
        int iterCap = tight ? 600 : 5000;
        int found = -1;

        while (navHeapSize > 0) {
            int cur = navPop();
            if (navEpoch[cur] != ep || navClosed[cur] == ep) continue;
            if (navKey[cur] != navPopKey) continue;          // 堆里的旧条目
            navClosed[cur] = ep;
            if (cur == goal) { found = cur; break; }
            int cx = cur % size, cy = cur / size;
            int ch = heuristic(cx, cy, gx, gy);
            if (ch < bestH) { bestH = ch; bestNode = cur; }
            if (++iter > iterCap) break;
            float here = field.hCell(cx, cy);
            for (int k = 0; k < DIRS.length; k++) {
                int nx = cx + DIRS[k][0], ny = cy + DIRS[k][1];
                if (!passable(nx, ny, role, armor)) continue;
                float there = field.hCell(nx, ny);
                // 坡度上限：一格内高差超过 13（约 22°）就绕路，缓坡照上
                if (Math.abs(here - there) > 13f) continue;
                boolean diag = DIRS[k][0] != 0 && DIRS[k][1] != 0;
                if (diag && (!passable(nx, cy, role, armor) || !passable(cx, ny, role, armor))) continue;
                int ni = ny * size + nx;
                int ng = navG[cur] + (diag ? 14 : 10);
                if (navEpoch[ni] == ep && navClosed[ni] == ep) continue;
                if (navEpoch[ni] != ep || ng < navG[ni]) {
                    navEpoch[ni] = ep; navClosed[ni] = 0;
                    navG[ni] = ng; navFrom[ni] = cur;
                    int nh = heuristic(nx, ny, gx, gy);
                    navKey[ni] = (ng + nh) * 4096 + nh;
                    navPush(ni, navKey[ni]);
                }
            }
        }
        navSpentNs += System.nanoTime() - t0;

        int endNode = found >= 0 ? found : bestNode;
        List<int[]> raw = new ArrayList<>();
        int guard = 0;
        for (int i = endNode; i >= 0; i = navFrom[i]) {
            raw.add(new int[]{i % size, i / size});
            if (++guard > 4096) break;
        }
        Collections.reverse(raw);
        return smoothPath(raw, role, armor);
    }

    /** 二叉堆（按 key 小根），下标与 key 平行存放，避免每次查询 new 对象。 */
    private void navPush(int idx, int key) {
        int i = navHeapSize++;
        navHeap[i] = idx; navHeapKey[i] = key;
        while (i > 0) {
            int p = (i - 1) >> 1;
            if (navHeapKey[p] <= navHeapKey[i]) break;
            int ti = navHeap[p], tk = navHeapKey[p];
            navHeap[p] = navHeap[i]; navHeapKey[p] = navHeapKey[i];
            navHeap[i] = ti; navHeapKey[i] = tk;
            i = p;
        }
    }

    private int navPop() {
        int top = navHeap[0];
        navPopKey = navHeapKey[0];
        navHeapSize--;
        if (navHeapSize > 0) {
            navHeap[0] = navHeap[navHeapSize]; navHeapKey[0] = navHeapKey[navHeapSize];
            int i = 0;
            while (true) {
                int l = 2 * i + 1, r = l + 1, m = i;
                if (l < navHeapSize && navHeapKey[l] < navHeapKey[m]) m = l;
                if (r < navHeapSize && navHeapKey[r] < navHeapKey[m]) m = r;
                if (m == i) break;
                int ti = navHeap[i], tk = navHeapKey[i];
                navHeap[i] = navHeap[m]; navHeapKey[i] = navHeapKey[m];
                navHeap[m] = ti; navHeapKey[m] = tk;
                i = m;
            }
        }
        return top;
    }

    /**
     * 路径拉直：从当前点往最远的可直视点跳，把 A* 的 8 方向锯齿压成 3~6 个路点。
     * 这是“单位沿格线画锯齿、贴墙蹭”的主要观感来源，压平后走位明显自然。
     */
    private List<int[]> smoothPath(List<int[]> raw, String role, int armor) {
        if (raw == null) return new ArrayList<>();
        int n = raw.size();
        if (n <= 1) return new ArrayList<>();
        List<int[]> out = new ArrayList<>();
        int i = 0;
        // 起点格只作直线通行性锚点，不再塞进路点：否则每次重算路径都要求单位先掉头
        // 回到自己脚下格心，追击/频繁改道时就会围着格心原地转圈。
        int guard = 0;
        while (i < n - 1 && ++guard < 512) {
            int j = n - 1;
            for (; j > i + 1; j--) {
                if (lineClear(raw.get(i), raw.get(j), role, armor)) break;
            }
            out.add(raw.get(j));
            i = j;
        }
        return out;
    }

    /** 两格之间是否可直线通过（Bresenham + 通行性 + 高程差 + 防切角）。 */
    private boolean lineClear(int[] a, int[] b, String role, int armor) {
        int size = Model.MAP;
        int x0 = a[0], y0 = a[1], x1 = b[0], y1 = b[1];
        int dx = Math.abs(x1 - x0), dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1;
        int err = dx - dy, px = x0, py = y0, guard = 0;
        while (++guard < 512) {
            if (x0 != a[0] || y0 != a[1]) {
                if (!passable(x0, y0, role, armor)) return false;
                float e0 = Battlefield.elevation(terrain[py * size + px]);
                float e1 = Battlefield.elevation(terrain[y0 * size + x0]);
                if (Math.abs(e0 - e1) > .40f) return false;
                if (x0 != px && y0 != py
                        && (!passable(x0, py, role, armor) || !passable(px, y0, role, armor))) return false;
            }
            if (x0 == x1 && y0 == y1) return true;
            px = x0; py = y0;
            int e2 = 2 * err;
            if (e2 > -dy) { err -= dy; x0 += sx; }
            if (e2 < dx) { err += dx; y0 += sy; }
        }
        return false;
    }

    /** 由近及远的环形搜索，找最近可通行格（半径上限 maxR 格）。 */
    private int[] nearestPassable(int tx, int ty, String role, int armor, int maxR) {
        if (passable(tx, ty, role, armor)) return new int[]{tx, ty};
        for (int r = 1; r <= maxR; r++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    if (Math.abs(dx) != r && Math.abs(dy) != r) continue;
                    int x = tx + dx, y = ty + dy;
                    if (x < 0 || y < 0 || x >= Model.MAP || y >= Model.MAP) continue;
                    if (passable(x, y, role, armor)) return new int[]{x, y};
                }
            }
        }
        return null;
    }

    private static int heuristic(int x, int y, int tx, int ty) {
        int dx = Math.abs(x - tx), dy = Math.abs(y - ty);
        return 10 * Math.max(dx, dy) + 4 * Math.min(dx, dy);
    }

    /** 旧实现（FH_FASTPATH=0 时回退）。参数是格子坐标。 */
    private List<int[]> findPathLegacy(int sx, int sy, int tx, int ty, String role, int armor) {
        sx /= Model.TILE; sy /= Model.TILE; tx /= Model.TILE; ty /= Model.TILE;
        if (tx < 0 || ty < 0 || tx >= Model.MAP || ty >= Model.MAP || !passable(tx, ty, role, armor)) return null;
        int size = Model.MAP;
        if (sx < 0 || sy < 0 || sx >= size || sy >= size) return null;
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingInt((Node n) -> n.f)
            .thenComparingInt(n -> n.f - n.g).thenComparingInt(n -> n.y).thenComparingInt(n -> n.x));
        Node[] best = new Node[size * size];
        Node start = new Node(sx, sy, 0, heuristic(sx, sy, tx, ty), null);
        best[sy * size + sx] = start;
        open.add(start);
        while (!open.isEmpty()) {
            Node cur = open.remove();
            if (best[cur.y * size + cur.x] != cur) continue;
            if (cur.x == tx && cur.y == ty) {
                List<int[]> path = new ArrayList<>();
                for (Node n = cur; n.came != null; n = n.came) path.add(new int[]{n.x, n.y});
                Collections.reverse(path);
                return path;
            }
            for (int[] d : DIRS) {
                int nx = cur.x + d[0], ny = cur.y + d[1];
                if (!passable(nx, ny, role, armor)) continue;
                float here=Battlefield.elevation(terrain[cur.y*size+cur.x]);
                float there=Battlefield.elevation(terrain[ny*size+nx]);
                if (Math.abs(here-there)>.40f) continue;
                boolean diagonal = d[0] != 0 && d[1] != 0;
                if (diagonal && (!passable(nx, cur.y, role, armor)
                    || !passable(cur.x, ny, role, armor))) continue;
                int ng = cur.g + (diagonal ? 14 : 10);
                int i = ny * size + nx;
                if (best[i] == null || ng < best[i].g) {
                    best[i] = new Node(nx, ny, ng, ng + heuristic(nx, ny, tx, ty), cur);
                    open.add(best[i]);
                }
            }
        }
        return null;
    }


    /**
     * P0 群体层：从目标格反向 BFS 生成共享流场（8 邻接、同 A* 的通行性/坡度/防切角规则）。
     * 同 role+armor 且同目标点的 ≥5 个单位共享一次建场，避免每个人都跑一遍全图 A*。
     */
    private boolean buildFlowField(int gx, int gy, String role, int armor) {
        int size = Model.MAP;
        if (gx < 0 || gy < 0 || gx >= size || gy >= size) return false;
        if (!passable(gx, gy, role, armor)) {
            int[] np = nearestPassable(gx, gy, role, armor, 24);
            if (np == null) return false;
            gx = np[0]; gy = np[1];
        }
        flowGoalTx = gx; flowGoalTy = gy;
        // 预计算一遍通行性缓存，BFS 邻居检查不再反复调 passable（每次 passable 都会遍历建筑表）
        for (int i = 0; i < size * size; i++) {
            int x = i % size, y = i / size;
            flowPass[i] = (byte) (passable(x, y, role, armor) ? 1 : 0);
        }
        java.util.Arrays.fill(flowDist, -1);
        int head = 0, tail = 0;
        int gi = gy * size + gx;
        flowDist[gi] = 0;
        flowQueue[tail++] = gi;
        while (head < tail) {
            int cur = flowQueue[head++];
            int cx = cur % size, cy = cur / size;
            int cd = flowDist[cur];
            float here = field.hCell(cx, cy);
            for (int k = 0; k < DIRS.length; k++) {
                int nx = cx + DIRS[k][0], ny = cy + DIRS[k][1];
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue;
                int ni = ny * size + nx;
                if (flowDist[ni] != -1 || flowPass[ni] == 0) continue;
                float there = field.hCell(nx, ny);
                if (Math.abs(here - there) > 13f) continue;
                boolean diag = DIRS[k][0] != 0 && DIRS[k][1] != 0;
                if (diag && (flowPass[cy * size + nx] == 0 || flowPass[ny * size + cx] == 0)) continue;
                flowDist[ni] = cd + 1;
                if (tail < flowQueue.length) flowQueue[tail++] = ni;
            }
        }
        return true;
    }

    /**
     * 按当前流场给单个单位铺一条路径：沿距离梯度走到目标格，再精确收尾到自己的阵位。
     * 目标格到阵位不可直视时返回 false，由调用方回退普通 A*。
     */
    /** 流场路径专用直线检查：通行性直接读 flowPass 缓存，避免逐格 passable 遍历建筑表。 */
    private boolean lineClearFlow(int[] a, int[] b) {
        int size = Model.MAP;
        int x0 = a[0], y0 = a[1], x1 = b[0], y1 = b[1];
        int dx = Math.abs(x1 - x0), dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1;
        int err = dx - dy, px = x0, py = y0, guard = 0;
        while (++guard < 512) {
            if (x0 != a[0] || y0 != a[1]) {
                if (flowPass[y0 * size + x0] == 0) return false;
                float e0 = Battlefield.elevation(terrain[py * size + px]);
                float e1 = Battlefield.elevation(terrain[y0 * size + x0]);
                if (Math.abs(e0 - e1) > .40f) return false;
                if (x0 != px && y0 != py
                        && (flowPass[py * size + x0] == 0 || flowPass[y0 * size + px] == 0)) return false;
            }
            if (x0 == x1 && y0 == y1) return true;
            px = x0; py = y0;
            int e2 = 2 * err;
            if (e2 > -dy) { err -= dy; x0 += sx; }
            if (e2 < dx) { err += dx; y0 += sy; }
        }
        return false;
    }

    private List<int[]> smoothPathFlow(List<int[]> raw) {
        if (raw == null) return new ArrayList<>();
        int n = raw.size();
        if (n <= 1) return new ArrayList<>(raw);
        List<int[]> out = new ArrayList<>();
        int i = 0, guard = 0;
        while (i < n - 1 && ++guard < 512) {
            int j = n - 1;
            for (; j > i + 1; j--) {
                if (lineClearFlow(raw.get(i), raw.get(j))) break;
            }
            out.add(raw.get(j));
            i = j;
        }
        return out;
    }

    /**
     * 按当前流场给单个单位铺一条路径：沿距离梯度走到目标格，再精确收尾到自己的阵位。
     * 目标格到阵位不可直视时返回 false，由调用方回退普通 A*。
     */
    private boolean moveUnitWithFlow(Model.Unit u, double slotX, double slotY) {
        if (u == null || "bomber".equals(u.role) || u.returning || u.alt > 0 || artilleryMoveLocked(u)) return false;
        int size = Model.MAP;
        double[] spot = footprintFree(slotX, slotY, u) ? new double[]{slotX, slotY} : findFreeSpot(u, slotX, slotY);
        int stx = (int) (u.x / Model.TILE), sty = (int) (u.y / Model.TILE);
        int slx = (int) (spot[0] / Model.TILE), sly = (int) (spot[1] / Model.TILE);
        if (stx < 0 || sty < 0 || stx >= size || sty >= size || slx < 0 || sly < 0 || slx >= size || sly >= size) return false;
        if (!passable(slx, sly, u.role, u.armor)) return false;
        if (!lineClearFlow(new int[]{flowGoalTx, flowGoalTy}, new int[]{slx, sly})) return false;
        int startIdx = sty * size + stx;
        if (flowDist[startIdx] < 0) return false;
        List<int[]> raw = new ArrayList<>();
        int cx = stx, cy = sty, guard = 0;
        while ((cx != flowGoalTx || cy != flowGoalTy) && ++guard <= size * 2) {
            int curDist = flowDist[cy * size + cx];
            if (curDist <= 0) break;
            int bestX = -1, bestY = -1, bestD = curDist;
            for (int k = 0; k < DIRS.length; k++) {
                int nx = cx + DIRS[k][0], ny = cy + DIRS[k][1];
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue;
                int nd = flowDist[ny * size + nx];
                if (nd < 0 || nd >= bestD) continue;
                if (flowPass[ny * size + nx] == 0) continue;
                boolean diag = DIRS[k][0] != 0 && DIRS[k][1] != 0;
                if (diag && (flowPass[cy * size + nx] == 0 || flowPass[ny * size + cx] == 0)) continue;
                bestD = nd; bestX = nx; bestY = ny;
            }
            if (bestX < 0) break;
            raw.add(new int[]{bestX, bestY});
            cx = bestX; cy = bestY;
        }
        if (cx != flowGoalTx || cy != flowGoalTy) return false;
        u.firstSortie = false;
        clearCombatForOrder(u);
        u.march = false;
        u.landed = false; u.returning = false; u.airState = 0;
        u.padX = 0; u.padY = 0;
        u.patrolling = false; u.hold = false;
        resetNavProgress(u);
        u.path = raw.size() <= 1 ? raw : smoothPathFlow(raw);
        u.hasDest = true; u.destX = spot[0]; u.destY = spot[1];
        markMovingOrder(u);
        return true;
    }

    /** 玩家下达移动/巡逻/待命/停止令时，清掉自动接敌与交战状态，玩家指令永远优先。 */
    private void clearCombatForOrder(Model.Unit u) {
        if (u == null) return;
        if (u.target != null) setUnitTarget(u, null);
        u.orderedAttackTarget = null;
        u.movingOrder = false;
        u.aiState = Model.Unit.AI_IDLE;
        u.aiStateT = 0; u.aiDecideT = 0; u.aiPlanCd = 0;
        u.leashInit = false;
    }

    /** 玩家移动令期间，履带/装甲车保持“边开边打”资格：不清路径、不停车，只让炮塔独立索敌开火。 */
    private void markMovingOrder(Model.Unit u) {
        if (u == null) return;
        u.movingOrder = u.alt <= 0 && !u.hold && !u.support
                && ("tank".equals(u.role) || "afv".equals(u.role));
    }

    /** 炮兵展开中 / 已架炮 / 收起中 / 区域轰炸期间原地锁定：不响应任何移动、巡逻指令。 */
    public boolean artilleryMoveLocked(Model.Unit u) {
        return u != null && Model.isArtilleryUnit(u)
                && (u.artyDeployed || u.artyDeploying || u.artyUndeploying || u.artyBarrage);
    }

    public void moveUnitTo(Model.Unit u, double wx, double wy) {
        if (u == null) return;
        // 轰炸机不接受移动指令：起飞只能靠“区域轰炸”，空中只认返航。
        if ("bomber".equals(u.role)) return;
        // 返航途中不接受移动指令（设定）；要取消返航请点“停止”。
        if (u.returning) return;
        // sFH18 等重炮展开炮架后必须先在原地「收起」，收起完成前不移动（不再瞬移收起）。
        if (artilleryMoveLocked(u)) return;
        u.firstSortie = false;
        clearCombatForOrder(u);
        u.march = false;
        u.landed = false; u.returning = false; u.airState = 0;
        u.padX = 0; u.padY = 0;
        u.patrolling = false; u.hold = false;
        resetNavProgress(u);
        if (u.alt > 0) {
            // 空中单位不走地面 A*：记录直飞目标点，由 updateAir 直接转向飞往。
            u.hasDest = true; u.destX = wx; u.destY = wy;
            u.path = new ArrayList<>();
        } else {
            if (applyGroundDestination(u, wx, wy, true)) markMovingOrder(u);
        }
    }

    /**
     * 精确落点移动：阵位已经算好，不再做就近找空地——否则整队会被 findFreeSpot 又挤回一处。
     * 注意 hasDest 同时置 true：A* 只走到最后一个格子的中心，收尾这一段靠 hasDest
     * 做「细对准」，队形才不会退化成整齐的方格点。
     */
    // 编队命令分帧：一次下达几十台坦克时，A* 不能全塞进同一帧（一帧 60ms+ 就是"拉不动"）。
    private final java.util.ArrayDeque<Model.Unit> pendU = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<double[]> pendS = new java.util.ArrayDeque<>();
    public void moveUnitToExact(Model.Unit u, double wx, double wy) {
        if (u == null) return;
        if ("bomber".equals(u.role)) return;
        if (u.returning) return;
        if (artilleryMoveLocked(u)) return;
        u.firstSortie = false;
        clearCombatForOrder(u);
        u.march = false;
        u.landed = false; u.returning = false; u.airState = 0;
        u.padX = 0; u.padY = 0;
        u.patrolling = false; u.hold = false;
        resetNavProgress(u);
        if (u.alt > 0) {
            u.hasDest = true; u.destX = wx; u.destY = wy; u.path = new ArrayList<>();
            return;
        }
        if (applyGroundDestination(u, wx, wy, true)) markMovingOrder(u);
    }

    /**
     * 多选移动：给每个单位分配一个阵位，而不是全队扑向同一个像素。
     * 原来 MainApp.order 对每个单位都传同一个 gx、gy，而 findFreeSpot 对步兵/炮兵
     * 一律返回原点（unitBlocksTile 跳过 inf/arty），于是整队的目标就是同一个坐标，
     * 必然挤成一坨——这是「一起往那挤」的真正原因。
     */
    /** 阵型排位：0 前排（步兵/装甲），1 中排（侦察/通用），2 后排（炮兵/工程/支援输出，不前顶）。 */
    private static int formationRank(Model.Unit u) {
        if (u.support) return 2;
        String r = u.role == null ? "" : u.role;
        if ("arty".equals(r) || "spec".equals(r)) return 2;
        if ("recon".equals(r) || "heli".equals(r) || "fighter".equals(r) || "ship".equals(r)) return 1;
        return 0;
    }

    private static boolean frontlineUnit(Model.Unit u) {
        if (u == null || u.support || "bomber".equals(u.role) || "fighter".equals(u.role)) return false;
        String r = u.role == null ? "" : u.role;
        return "inf".equals(r) || "tank".equals(r) || "afv".equals(r);
    }

    private static boolean backlineUnit(Model.Unit u) {
        return formationRank(u) == 2;
    }

    /** 红警式排阵：能顶能打的步兵/坦克排最前，侦察居中，炮兵/工程/支援等后排输出排最后；
     *  前后方向取“队伍质心 → 目标点”，预览与真正下达移动令共用这一份结果。 */
    private void buildFormationSlots(java.util.List<Model.Unit> gs, double gx, double gy,
                                     java.util.List<Model.Unit> outUnits, java.util.List<double[]> outSlots) {
        java.util.List<Model.Unit> src = new ArrayList<>(gs);
        outUnits.clear(); outSlots.clear();
        int n = src.size();
        if (n == 0) return;
        if (n == 1) { outUnits.add(src.get(0)); outSlots.add(new double[]{gx, gy}); return; }
        double cr = 0;
        for (Model.Unit u : src) cr = Math.max(cr, collideRadius(u));
        double gap = Math.max(20, cr * 2 + 6);
        double cx = 0, cy = 0;
        for (Model.Unit u : src) { cx += u.x; cy += u.y; }
        cx /= n; cy /= n;
        double fx = gx - cx, fy = gy - cy, fl = Math.hypot(fx, fy);
        if (fl < 0.001) { fx = 0; fy = 1; fl = 1; }
        fx /= fl; fy /= fl;
        double rx = -fy, ry = fx;
        final double fcx = cx, fcy = cy, frx = rx, fry = ry;
        int cols = (int) Math.ceil(Math.sqrt(n));
        java.util.List<java.util.List<Model.Unit>> rows = new ArrayList<>();
        for (int rank = 0; rank <= 2; rank++) {
            java.util.List<Model.Unit> grp = new ArrayList<>();
            for (Model.Unit u : src) if (formationRank(u) == rank) grp.add(u);
            if (grp.isEmpty()) continue;
            grp.sort(Comparator.comparingDouble(u -> (u.x - fcx) * frx + (u.y - fcy) * fry));
            // 前排尽量三人成排：3 个前排单位不会被方阵列数拆成 2+1，保证小兵/坦克都站在最前列
            int rankCols = rank == 0 ? Math.max(cols, Math.min(grp.size(), 3)) : cols;
            for (int i = 0; i < grp.size(); i += rankCols) {
                rows.add(new ArrayList<>(grp.subList(i, Math.min(grp.size(), i + rankCols))));
            }
        }
        int totalRows = rows.size();
        for (int r = 0; r < totalRows; r++) {
            java.util.List<Model.Unit> row = rows.get(r);
            double forward = ((totalRows - 1) / 2.0 - r) * gap;
            int cnt = row.size();
            for (int i = 0; i < cnt; i++) {
                double lat = (i - (cnt - 1) / 2.0) * gap;
                outUnits.add(row.get(i));
                outSlots.add(new double[]{gx + fx * forward + rx * lat, gy + fy * forward + ry * lat});
            }
        }
    }

    public void orderMove(java.util.List<Model.Target> sel, double gx, double gy) {
        java.util.List<Model.Unit> gs = new ArrayList<>();
        for (Model.Target t : sel) {
            if (!(t instanceof Model.Unit)) continue;
            Model.Unit u = (Model.Unit) t;
            if (u.dead || u.side != P || "bomber".equals(u.role)) continue;
            if (artilleryMoveLocked(u)) continue; // 架炮/收起中的炮兵原地不动，不占编队槽位
            gs.add(u);
        }
        if (gs.isEmpty()) return;
        if (gs.size() == 1) { moveUnitTo(gs.get(0), gx, gy); return; }
        // 按兵种分工排阵：步兵/坦克顶前排，炮兵/工程/支援输出排后排（与预览共用同一套槽位）
        ArrayList<double[]> slots = new ArrayList<>();
        ArrayList<Model.Unit> ordered = new ArrayList<>();
        buildFormationSlots(gs, gx, gy, ordered, slots);
        gs = ordered;
        int pairs = Math.min(gs.size(), slots.size());
        boolean[] handled = new boolean[pairs];
        // 同 role+armor 且同目标点的 ≥5 个单位共享一份流场；其余仍走逐人 A* + 分帧队列
        java.util.Map<String, Integer> groupCounts = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs; i++) {
            Model.Unit u = gs.get(i);
            if (u.alt > 0) continue;
            String key = (u.role == null ? "" : u.role) + "|" + u.armor;
            groupCounts.put(key, groupCounts.getOrDefault(key, 0) + 1);
        }
        int goalTx = (int) (gx / Model.TILE), goalTy = (int) (gy / Model.TILE);
        for (java.util.Map.Entry<String, Integer> en : groupCounts.entrySet()) {
            if (en.getValue() < 5) continue;
            Model.Unit sample = null;
            for (int i = 0; i < pairs; i++) {
                Model.Unit u = gs.get(i);
                if (u.alt > 0) continue;
                String key = (u.role == null ? "" : u.role) + "|" + u.armor;
                if (key.equals(en.getKey())) { sample = u; break; }
            }
            if (sample == null) continue;
            if (!buildFlowField(goalTx, goalTy, sample.role, sample.armor)) continue;
            for (int i = 0; i < pairs; i++) {
                Model.Unit u = gs.get(i);
                if (u.alt > 0) continue;
                String key = (u.role == null ? "" : u.role) + "|" + u.armor;
                if (!key.equals(en.getKey())) continue;
                if (moveUnitWithFlow(u, slots.get(i)[0], slots.get(i)[1])) handled[i] = true;
            }
        }
        int budget = 2;
        for (int i = 0; i < pairs; i++) {
            if (handled[i]) continue;
            if (budget-- > 0) moveUnitToExact(gs.get(i), slots.get(i)[0], slots.get(i)[1]);
            else { pendU.add(gs.get(i)); pendS.add(new double[]{slots.get(i)[0], slots.get(i)[1]}); }
        }
    }

    /** 阵型预览：与 orderMove 使用同一套槽位间距与就近配对，供左键+右键预演落点。 */
    public void formationPreview(java.util.List<Model.Target> sel, double gx, double gy,
                                 java.util.List<Model.Unit> outUnits, java.util.List<double[]> outSlots) {
        outUnits.clear(); outSlots.clear();
        java.util.List<Model.Unit> gs = new ArrayList<>();
        for (Model.Target t : sel) {
            if (!(t instanceof Model.Unit)) continue;
            Model.Unit u = (Model.Unit) t;
            if (u.dead || u.side != P || "bomber".equals(u.role)) continue;
            gs.add(u);
        }
        if (gs.isEmpty()) return;
        buildFormationSlots(gs, gx, gy, outUnits, outSlots);
    }

    /** 站定的单位不该被顶走：返回 0 表示这一步不让位，1 表示正常让位。 */
    private double mobileWeight(Model.Unit u) {
        if (u.alt > 0) return 1.0;
        boolean moving = u.curSpeed > 1.0 || (u.path != null && !u.path.isEmpty()) || u.hasDest;
        return moving ? 1.0 : 0.0;
    }

    public void attackCommand(Model.Unit u, Model.Target t) {
        if (u == null) return;
        if (t instanceof Model.Building && Model.isCivilBuilding(((Model.Building) t).type)) return; // 平民建筑不可攻击
        // 轰炸机不因普通选敌而升空：只有“区域轰炸”才起飞。
        if ("bomber".equals(u.role)) return;
        if (u.support) return;
        if (u.returning) return;
        u.firstSortie = false;
        clearCombatForOrder(u);
        setUnitTarget(u, t);
        u.orderedAttackTarget = t;
        u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0; u.aiDecideT = 0; u.aiPlanCd = 0;
        u.leashInit = false;
        u.movingOrder = false;
        u.march = false; u.path = new ArrayList<>(); u.hasDest = false;
        u.landed = false; u.returning = false; u.airState = 0;
        u.padX = 0; u.padY = 0;
        u.patrolling = false; u.hold = false;
    }

    public void patrolCommand(Model.Unit u, double x1, double y1, double x2, double y2) {
        if (u == null || "bomber".equals(u.role)) return;
        if (u.returning) return;
        if (artilleryMoveLocked(u)) return;
        u.firstSortie = false;
        clearCombatForOrder(u);
        u.patrolling = true; u.hold = false; u.movingOrder = false; u.target = null; u.march = false; u.hasDest = false;
        if (u.alt > 0) {
            u.px1 = x1; u.py1 = y1; u.px2 = x2; u.py2 = y2; u.patrolLeg = 0;
            u.path = new ArrayList<>(); u.hasDest = true; u.destX = x1; u.destY = y1;
        } else {
            double[] p1 = passablePointNear(u, x1, y1, 24);
            double[] p2 = passablePointNear(u, x2, y2, 24);
            if (p1 == null || p2 == null) {
                u.patrolling = false;
                if (u.path == null) u.path = new ArrayList<>(); else u.path.clear();
                u.hasDest = false; u.curSpeed = 0;
                return;
            }
            u.px1 = p1[0]; u.py1 = p1[1]; u.px2 = p2[0]; u.py2 = p2[1]; u.patrolLeg = 0;
            applyGroundDestination(u, u.px1, u.py1, false);
        }
    }

    public void holdCommand(Model.Unit u) {
        if (u == null || "bomber".equals(u.role)) return;
        if (u.returning) return;
        u.firstSortie = false;
        clearCombatForOrder(u);
        u.hold = true; u.patrolling = false; u.movingOrder = false; u.target = null; u.path = new ArrayList<>(); u.hasDest = false;
        u.leashX = u.x; u.leashY = u.y; u.leashInit = true;
        if (u.alt <= 0) u.curSpeed = 0;
    }

    public void stopCommand(Model.Unit u) {
        if (u != null && "bomber".equals(u.role) && u.alt > 0) return;
        clearCombatForOrder(u);
        u.hold = false; u.patrolling = false; u.returning = false; u.movingOrder = false; u.target = null; u.path = new ArrayList<>(); u.hasDest = false;
        if (u.alt <= 0) u.curSpeed = 0;
    }

    /** 轰炸机手动投弹：飞抵目标区域投下整轮炸弹，随后立即返航。 */
    public void commandBombRun(Model.Unit u, double ax, double ay, double laneOffset) {
        commandBombRun(u, ax, ay, laneOffset, 0, 0);
    }

    /** fixDir 非零时按玩家拖出的方向铺投弹带，否则沿机身-落点方向。 */
    public void commandBombRun(Model.Unit u, double ax, double ay, double laneOffset,
                               double fixDirX, double fixDirY) {
        commandBombRun(u, ax, ay, laneOffset, fixDirX, fixDirY, 3.0);
    }

    /** laneLen 为投弹带长度（格，夹 2~6）：预览拖多长，实际就铺多长。 */
    public void commandBombRun(Model.Unit u, double ax, double ay, double laneOffset,
                               double fixDirX, double fixDirY, double laneLen) {
        if (u == null || !u.role.equals("bomber")) return;
        if (!Double.isInfinite(u.ammo) && u.ammo <= 0) return; // 弹仓空了：落地补弹后才能再次出动
        ax = clampMap(ax); ay = clampMap(ay);
        u.bombX = ax; u.bombY = ay; u.bombRun = true;
        int m = Math.max(1, Model.bombLoadOf(u));   // 跟机型载弹量走，换机型自动生效
        double dirx, diry;
        if (Math.hypot(fixDirX, fixDirY) > 0.01) {
            double L0 = Math.hypot(fixDirX, fixDirY);
            dirx = fixDirX / L0; diry = fixDirY / L0;
        } else {
            double dx = ax - u.x, dy = ay - u.y;
            double L = Math.hypot(dx, dy); if (L < 1) L = 1;
            dirx = dx / L; diry = dy / L;
        }
        double perx = -diry, pery = dirx;
        double lane = Math.max(2.0, Math.min(6.0, laneLen)) * Model.TILE;   // 带长跟预览一致，夹 2~6 格
        double half = lane / 2.0;
        u.bombDrops = new ArrayList<>();
        u.bombDropIdx = 0;
        for (int k = 0; k < m; k++) {
            double t = m == 1 ? 0.5 : k / (double) (m - 1);
            double along = -half + lane * t;
            u.bombDrops.add(new double[]{
                clampMap(ax + dirx * along + perx * laneOffset),
                clampMap(ay + diry * along + pery * laneOffset) });
        }
        // 投弹顺序按“离机身近的一端先投”排：反向拉带时不会先飞过头再掉头找最后一颗。
        if (u.bombDrops.size() > 1) {
            double[] f = u.bombDrops.get(0);
            double[] l = u.bombDrops.get(u.bombDrops.size() - 1);
            if (Math.hypot(u.x - l[0], u.y - l[1]) < Math.hypot(u.x - f[0], u.y - f[1]))
                java.util.Collections.reverse(u.bombDrops);
        }
        u.target = null; u.returning = false; u.patrolling = false; u.hold = false; u.movingOrder = false;
        u.landed = false; u.airState = 0; u.curSpeed = 0; u.landTarget = null; u.padX = 0; u.padY = 0; // 从停机坪起飞，保留 homePad 绑定
        u.hasDest = true; u.destX = ax; u.destY = ay; u.path = new ArrayList<>();
    }

    /** 起飞状态下指定己方停机坪降落；停满或非停机坪则忽略。 */
    public boolean commandLandAt(Model.Unit u, Model.Building ap) {
        if (u == null || ap == null || u.alt <= 0 || ap.dead) return false;
        if (ap.side != u.side || !ap.type.equals("apron")) return false;
        if (padSlot(ap, u) == null) return false;
        if ("bomber".equals(u.role) && u.bombRun) return false; // 投弹航线不可打断
        u.firstSortie = false;
        u.landTarget = ap;
        u.returning = true; u.target = null; u.movingOrder = false; u.path = new ArrayList<>(); u.hasDest = false;
        u.patrolling = false; u.hold = false;
        return true;
    }

    /** 战机手动返航：飞回己方停机坪落地待命；侦察/直升机不返航。 */
    public void returnCommand(Model.Unit u) {
        if (u.alt > 0 && (u.role.equals("fighter") || u.role.equals("bomber"))) {
            if ("bomber".equals(u.role)) u.bombRun = false;
            u.returning = true; u.target = null; u.movingOrder = false; u.path = new ArrayList<>(); u.hasDest = false;
            u.patrolling = false; u.hold = false;
        }
    }

    public boolean selectable(Model.Unit u) {
        if (u.side != P || u.dead) return false;
        if (excludePatrolHold && (u.patrolling || u.hold)) return false;
        return true;
    }

    public void storeGroup(int i) {
        while (groups.size() <= i) groups.add(new ArrayList<>());
        groups.get(i).clear();
        for (Model.Target t : selected) {
            if (t instanceof Model.Unit && t.side() == P) groups.get(i).add(((Model.Unit) t).id);
        }
    }

    public List<Model.Unit> recallGroup(int i) {
        List<Model.Unit> out = new ArrayList<>();
        if (i < 0 || i >= groups.size()) return out;
        for (int id : groups.get(i)) {
            for (Model.Unit u : units) if (u.id == id && !u.dead) out.add(u);
        }
        return out;
    }

    private static class Node {
        int x, y, g, f; Node came;
        Node(int x, int y, int g, int f, Node came) { this.x = x; this.y = y; this.g = g; this.f = f; this.came = came; }
    }

    // ================= 战斗 =================

    private double dist(Model.Target a, Model.Target b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    public Model.Target nearestEnemy(Model.Target e, double rangePx) {
        if (e.side() == Model.SIDE_NEUTRAL) return null;
        Model.Unit eu = e instanceof Model.Unit ? (Model.Unit) e : null;
        String weapon = eu != null ? eu.weapon
                : (((Model.Building) e).weapon != null ? ((Model.Building) e).weapon : "mg");
        double pref = eu != null ? eu.preferredRange : rangePx * 0.85;
        double minR = eu != null ? eu.minRange : 0;
        int baseDmg = eu != null ? Math.max(1, (int) (eu.dmg * eu.buffMul)) : 12;
        return findBestTarget(eu, e, weapon, rangePx, pref, minR, baseDmg, true,
                eu != null ? eu.target : null);
    }

    private static int targetKey(Model.Target t) {
        if (t instanceof Model.Unit) return ((Model.Unit) t).id;
        if (t instanceof Model.Building) return ((Model.Building) t).id;
        return -1;
    }

    private static double maxHpOf(Model.Target t) {
        if (t instanceof Model.Unit) return Math.max(1.0, ((Model.Unit) t).maxHp);
        if (t instanceof Model.Building) return Math.max(1.0, ((Model.Building) t).maxHp);
        return Math.max(1.0, t.hp());
    }

    private int expectedDamage(Model.Unit u, Model.Target t) {
        if (u == null || t == null || u.weapon == null || !Model.WEAPONS.containsKey(u.weapon)) return 0;
        int base = Math.max(1, (int) (u.dmg * Math.max(0.1, u.buffMul)));
        return computeDamage(u.weapon, t.armor(), base);
    }

    private float reservedFor(int id) {
        return id >= 0 && id < focusReserved.length ? focusReserved[id] : 0f;
    }

    private void addReserved(Model.Target t, float delta) {
        int id = targetKey(t);
        if (id < 0) return;
        if (id >= focusReserved.length) {
            focusReserved = java.util.Arrays.copyOf(focusReserved, Math.max(id + 32, focusReserved.length * 2));
        }
        focusReserved[id] = Math.max(0f, focusReserved[id] + delta);
    }

    /** 每 0.2s 重建一次全队集火预定量；稳态零分配。 */
    private void rebuildFocus() {
        if (focusReserved.length <= nextId + 16) {
            focusReserved = java.util.Arrays.copyOf(focusReserved, Math.max(nextId + 32, focusReserved.length * 2));
        }
        java.util.Arrays.fill(focusReserved, 0f);
        for (Model.Unit u : units) {
            if (u.dead || u.target == null || u.target.dead()) continue;
            int id = targetKey(u.target);
            if (id >= 0 && id < focusReserved.length) {
                focusReserved[id] += expectedDamage(u, u.target);
            }
        }
    }

    /** 统一选目标入口：硬条件过滤 + 综合评分 + 锁定滞回 + 防过量集火。 */
    private Model.Target findBestTarget(Model.Unit selfUnit, Model.Target self, String weapon,
                                        double maxDist, double prefDist, double minDist, int baseDamage,
                                        boolean buildingsToo, Model.Target lockTarget) {
        Model.Target best = null;
        double bestScore = -1e18;
        int selfSide = self.side();
        int selfAlt = selfUnit != null ? selfUnit.alt : 0;
        boolean eAnti = "aa".equals(weapon);
        Model.UnitDef sd = selfUnit != null ? Model.UNITS.get(selfUnit.type) : null;
        boolean noGround = sd != null && sd.noGround;
        boolean allowLanded = selfUnit != null && (selfUnit.type.equals("kmt_sherman")
                || "tank".equals(selfUnit.role) || "afv".equals(selfUnit.role));
        for (Model.Unit u : units) {
            if (u.side == selfSide || u.side == Model.SIDE_NEUTRAL || u.dead) continue;
            if (u.concealed && !u.revealed) continue;
            if (u.alt > selfAlt && !eAnti && !(allowLanded && u.landed)) continue;
            if (noGround && u.alt == 0) continue;
            double d = dist(self, u);
            if (d > maxDist) continue;
            double s = scoreTarget(selfUnit, lockTarget, u, weapon, d, prefDist, minDist, baseDamage);
            if (s > bestScore) { bestScore = s; best = u; }
        }
        if (buildingsToo) for (Model.Building b : buildings) {
            if (b.side == selfSide || b.side == Model.SIDE_NEUTRAL || Model.isCivilBuilding(b.type) || b.dead) continue;
            if (noGround) continue;
            double d = dist(self, b);
            if (d > maxDist) continue;
            double s = scoreTarget(selfUnit, lockTarget, b, weapon, d, prefDist, minDist, baseDamage);
            if (s > bestScore) { bestScore = s; best = b; }
        }
        return best;
    }

    private double scoreTarget(Model.Unit selfUnit, Model.Target lockTarget, Model.Target en,
                               String weapon, double d, double prefDist, double minDist, int baseDamage) {
        Model.WeaponDef w = Model.WEAPONS.get(weapon);
        if (w == null) return -1e18;
        int ai = Math.max(1, Math.min(4, en.armor()));
        int mul = w.mul[ai - 1];
        int dmg = Math.max(1, baseDamage * mul / 100);
        // 武器克制是主排序项；其余项在同类目标之间决定打谁/打哪里
        double score = mul * 10000.0 + dmg * 12.0;
        double pref = Math.max(1.0, prefDist);
        double distPen = Math.abs(d - pref) * 4.0;
        if (minDist > 0 && d < minDist) distPen += (minDist - d) * 20.0;
        score -= Math.min(distPen, 4000.0);
        double hpRatio = en.hp() / maxHpOf(en);
        if (hpRatio < 0.35) score += (0.35 - hpRatio) * 2200.0;
        if (selfUnit != null) {
            double edps = 0;
            if (en instanceof Model.Unit) {
                Model.Unit eu = (Model.Unit) en;
                if (eu.weapon != null && Model.WEAPONS.containsKey(eu.weapon)) {
                    int ed = computeDamage(eu.weapon, selfUnit.armor, Math.max(1, (int) (eu.dmg * eu.buffMul)));
                    edps = ed / Math.max(0.2, eu.interval);
                }
            } else if (en instanceof Model.Building) {
                Model.Building eb = (Model.Building) en;
                if (eb.weapon != null && Model.WEAPONS.containsKey(eb.weapon)) {
                    edps = computeDamage(eb.weapon, selfUnit.armor, 12) / 0.8;
                }
            }
            score += Math.min(900.0, edps * 6.0);
            int id = targetKey(en);
            double reserved = reservedFor(id);
            if (selfUnit.target == en) reserved -= expectedDamage(selfUnit, en);
            double threshold = Math.max(8.0, en.hp() * 0.95);
            if (reserved > threshold) {
                double ratio = reserved / Math.max(1.0, en.hp());
                score -= Math.min(9000.0, 2600.0 + (ratio - 0.95) * 3500.0);
            }
        }
        if (lockTarget == en) score += 750.0;
        return score;
    }

    /** 切换单位目标并同步集火预定量（避免重建前 0.2s 内重复预订）。 */
    private void setUnitTarget(Model.Unit u, Model.Target nt) {
        if (u == null) return;
        Model.Target old = u.target;
        if (old == nt) return;
        if (old != null && !old.dead()) addReserved(old, -expectedDamage(u, old));
        if (nt != null && !nt.dead()) addReserved(nt, expectedDamage(u, nt));
        u.target = nt;
        u.targetLockT = 0;
    }

    public static int computeDamage(String weapon, int armor, int base) {
        Model.WeaponDef w = Model.WEAPONS.get(weapon);
        if (w == null) return Math.max(1, base);
        int mul = w.mul[Math.min(Math.max(1, armor), 4) - 1];
        return Math.max(1, base * mul / 100);
    }

    private Model.Target evaluateTankTargets(Model.Unit tank, String weapon, int damage, double maxDist, boolean buildingsToo) {
        boolean mg = Model.isMachineGun(weapon);
        double pref = mg ? maxDist * 0.85 : (tank.preferredRange > 1 ? tank.preferredRange : maxDist * 0.85);
        Model.Target lock = "mg_heavy".equals(weapon) ? tank.machineGunTarget : tank.target;
        return findBestTarget(tank, tank, weapon, maxDist, pref, 0, damage, buildingsToo, lock);
    }

    private Model.Target evaluateShermanTargets(Model.Unit tank, String weapon, int damage, double range, boolean buildingsToo) {
        // 副武器/机枪保留一格预索敌缓冲；主炮初索敌请直接用 evaluateTankTargets，别把 8 格视野缩成 5 格。
        return evaluateTankTargets(tank, weapon, damage, range + Model.TILE, buildingsToo);
    }

    /** 车顶重机枪（.50 / DShK）：一轮短点射打完进冷却，穿甲优于轻机。 */
    private void updateSecondaryHeavyMG(Model.Unit tank,double dt) {
        Model.WeaponDef w=Model.WEAPONS.get("mg_heavy");
        tank.secCooldown=Math.max(0,tank.secCooldown-dt);
        tank.burstCd=Math.max(0,tank.burstCd-dt);
        tank.mgDecideT-=dt;
        double range=2.85*Model.TILE;
        Model.Target best=tank.machineGunTarget;
        if (tank.mgDecideT<=0 || best!=null && (best.dead() || dist(tank,best)>range+Model.TILE)) {
            best=evaluateShermanTargets(tank,"mg_heavy",10,range,false);
            tank.machineGunTarget=best;
            tank.mgDecideT=0.15;
        }
        if (best==null) { tank.burstLeft=0; return; }
        double heading=Math.atan2(best.y()-tank.y,best.x()-tank.x);
        tank.machineGunFacing+=wrapAngle(heading-tank.machineGunFacing)*Math.min(1,12*dt);
        if (dist(tank,best)>range || tank.secCooldown>0
                || Math.abs(wrapAngle(heading-tank.machineGunFacing))>.17) return;
        if (tank.burstLeft<=0) tank.burstLeft=w.burst;
        if (tank.burstCd>0) return;
        double reach=Math.min(Model.TILE*.86, dist(tank,best)*.55);
        double mx=tank.x+Math.cos(heading)*reach,my=tank.y+Math.sin(heading)*reach;
        Model.Projectile round=projectilePool.obtain().init(mx,my,best,"mg_heavy",10,0);
        round.side=tank.side; round.alt=tank.alt;
        projectiles.add(round);
        tank.burstLeft--;
        tank.burstCd=w.burstInterval;
        if (tank.burstLeft<=0) tank.secCooldown=w.burstCooldown;
        spawnGunFx(tank,heading,mx,my,"mg_heavy");
    }

    /** 纯对空索敌：AA 副炮只追空中目标，避免把高价值防空弹浪费在地面装甲上。 */
    private Model.Target findBestAirTarget(Model.Unit self, double maxDist) {
        Model.Target best = null;
        double bd = maxDist;
        for (Model.Unit e : units) {
            if (e.side == self.side || e.side == Model.SIDE_NEUTRAL || e.dead) continue;
            if (e.alt <= 0 || e.landed) continue;
            double d = dist(self, e);
            if (d <= bd) { bd = d; best = e; }
        }
        return best;
    }

    /**
     * 通用副武器槽（0/1）：同轴机枪、舰炮副炮、防空炮各自独立索敌、转向、冷却与开火，
     * 与主武器互不阻塞；全字段数组，运行期零分配。
     */
    private void updateAuxWeapons(Model.Unit u, double dt) {
        if (u.dead || u.auxWeapons == null || u.auxWeapons.length == 0) return;
        if (u.alt > 0 && !u.landed) return;
        for (int slot = 0; slot < u.auxWeapons.length; slot++) {
            String wn = u.auxWeapons[slot];
            if (wn == null) continue;
            if (u.auxCd[slot] > 0) u.auxCd[slot] = Math.max(0, u.auxCd[slot] - dt);
            u.auxDecideT[slot] -= dt;
            double range = u.auxRange[slot];
            Model.Target best = u.auxTargets[slot];
            if (u.auxDecideT[slot] <= 0 || (best != null && (best.dead() || dist(u, best) > range * 1.06))) {
                if ("aa".equals(wn)) {
                    best = findBestAirTarget(u, range + Model.TILE * 0.5);
                } else {
                    boolean buildingsToo = !"inf".equals(u.role);
                    best = findBestTarget(u, u, wn, range + Model.TILE, range * 0.85, 0,
                            Math.max(1, (int) u.auxDmg[slot]), buildingsToo, best);
                }
                u.auxTargets[slot] = best;
                u.auxDecideT[slot] = 0.22 + slot * 0.03;
            }
            if (best == null || best.dead()) continue;
            double heading = Math.atan2(best.y() - u.y, best.x() - u.x);
            u.auxFacing[slot] += wrapAngle(heading - u.auxFacing[slot]) * Math.min(1.0, 7.5 * dt);
            if (dist(u, best) > range + Model.TILE * 0.25 || u.auxCd[slot] > 0) continue;
            if (Math.abs(wrapAngle(heading - u.auxFacing[slot])) > 0.24) continue;
            fireAux(u, best, slot);
        }
    }

    private void fireAux(Model.Unit u, Model.Target t, int slot) {
        String wn = u.auxWeapons[slot];
        Model.WeaponDef w = Model.WEAPONS.get(wn);
        if (w == null) return;
        evShot++;
        evShotWeapon = wn; evShotRole = u.role; evShotX = u.x; evShotY = u.y;
        double heading = Math.atan2(t.y() - u.y, t.x() - u.x);
        double reach = Math.min(muzzleReach(u), dist(u, t) * 0.55);
        double mx = u.x + Math.cos(heading) * reach, my = u.y + Math.sin(heading) * reach;
        Model.Projectile p = projectilePool.obtain().init(mx, my, t, wn, (int) (u.auxDmg[slot] * u.buffMul), w.aoe);
        p.alt = u.alt; p.side = u.side;
        projectiles.add(p);
        if (u.recoil < 0.35) u.recoil = 0.35;
        if (u.fireHold < 0.55f) u.fireHold = 0.55f;
        u.auxCd[slot] = Math.max(0.12, u.auxInterval[slot]);
        spawnGunFx(u, heading, mx, my, wn);
    }

    // ==================== 武器特效发射端（池化粒子，全程零对象分配） ====================

    private Model.Particle fx(String kind, double x, double y, double vx, double vy,
                              float h3, float h3v, float gravity, float drag, double life,
                              int color, float size) {
        Model.Particle p = particlePool.obtain().init(x, y, color, kind);
        p.vx = vx; p.vy = vy;
        p.h3 = h3; p.h3v = h3v; p.gravity = gravity; p.drag = drag;
        p.life = p.maxLife = life;
        p.size = size;
        p.rot = 0f; p.spin = 0f; p.add = 0f; p.seed = (float) Math.random();
        particles.add(p);
        return p;
    }

    private float muzzleHeight(Model.Unit u) {
        if ("inf".equals(u.role)) return .50f;
        if ("tank".equals(u.role) || "afv".equals(u.role)) return .58f;
        if ("arty".equals(u.role) || "spec".equals(u.role)) return .62f;
        if ("ship".equals(u.role)) return .38f;
        return .48f;
    }

    private float airTargetLift(Model.Target t) {
        if (t instanceof Model.Unit) {
            Model.Unit u = (Model.Unit) t;
            if (u.alt > 0 && !u.landed) return groundHeight(u.x(), u.y()) + Model.altLift3d(u.alt);
        }
        return groundHeight(t.x(), t.y());
    }

    /** 炮口/枪口综合特效：星芒 + 炽核 + 前冲硝烟 + 枪口风尘 + 抛壳 + 火星。 */
    private void spawnGunFx(Model.Unit u, double heading, double mx, double my, String w) {
        boolean air = u.alt > 0 && !u.landed;
        float lift = (air ? groundHeight(u.x, u.y) + Model.altLift3d(u.alt) : groundHeight(u.x, u.y)) + muzzleHeight(u);
        double dx = Math.cos(heading), dy = Math.sin(heading);
        double px = -dy, py = dx;
        boolean mg = Model.isMachineGun(w);
        boolean aircraftGun = air && mg;
        boolean mortar = "mortar".equals(w);
        boolean bigGun = "cannon".equals(w) || "sherman_cannon".equals(w) || "heavy_arty".equals(w);
        boolean heavyArty = "heavy_arty".equals(w);
        if (aircraftGun) {
            // 飞机双翼交替出膛：翼根交替闪光
            double off = ((u.burstLeft & 1) == 0 ? 1.0 : -1.0) * .16 * Model.TILE;
            mx += px * off; my += py * off;
            lift += .02f;
        }

        if (!mortar) {
            float starLen, starW, coreR, flashLife;
            int starCol = 0xFFFFE2A0, coreCol = 0xFFFFF4D4;
            if ("rifle".equals(w)) { starLen = 8f; starW = 2.8f; coreR = 3.6f; flashLife = .045f; }
            else if ("mg_heavy".equals(w)) { starLen = 15f; starW = 5.0f; coreR = 6.4f; flashLife = .075f; }
            else if (aircraftGun) { starLen = 15f; starW = 4.0f; coreR = 5.2f; flashLife = .055f; }
            else if (mg) { starLen = 11f; starW = 3.6f; coreR = 4.4f; flashLife = .05f; }
            else if ("aa".equals(w)) { starLen = 13f; starW = 4.2f; coreR = 5.2f; flashLife = .055f; starCol = 0xFFD9F2FF; coreCol = 0xFFF2FBFF; }
            else if ("heavy_arty".equals(w)) { starLen = 36f; starW = 11f; coreR = 16f; flashLife = .16f; starCol = 0xFFFFA548; coreCol = 0xFFFFE9B8; }
            else if ("sherman_cannon".equals(w)) { starLen = 28f; starW = 9f; coreR = 12.5f; flashLife = .13f; starCol = 0xFFFFB052; coreCol = 0xFFFFE6B0; }
            else if ("cannon".equals(w)) { starLen = 24f; starW = 8f; coreR = 10.5f; flashLife = .11f; starCol = 0xFFFFB85E; coreCol = 0xFFFFE8B8; }
            else if ("rocket".equals(w)) { starLen = 18f; starW = 5.5f; coreR = 8f; flashLife = .085f; starCol = 0xFFFFD48A; }
            else if ("bomb".equals(w)) { starLen = 6f; starW = 2.4f; coreR = 3.2f; flashLife = .045f; }
            else { starLen = 9f; starW = 3.2f; coreR = 4.2f; flashLife = .05f; }

            Model.Particle st = fx("muzzle_star", mx, my, dx, dy, lift, 0, 0, 0, flashLife, starCol, starLen);
            st.rot = starW; st.add = 1f;
            Model.Particle core = fx("muzzle_core", mx + dx * 1.5, my + dy * 1.5, 0, 0, lift, 0, 0, 0, flashLife, coreCol, coreR);
            core.add = 1f;

            int smokeN = bigGun ? (heavyArty ? 5 : "sherman_cannon".equals(w) ? 4 : 3) : ("rocket".equals(w) ? 2 : 1);
            for (int i = 0; i < smokeN; i++) {
                if (particles.size() > FX_SOFT_CAP) break;
                double sp = (bigGun ? 32 : 14) + Math.random() * (bigGun ? 54 : 26);
                double side = (Math.random() - .5) * (bigGun ? 20 : 9);
                float sz = bigGun ? (heavyArty ? .95f + (float) Math.random() * .65f : .68f + (float) Math.random() * .45f)
                                  : .30f + (float) Math.random() * .20f;
                int sc = bigGun ? 0xFF8C8373 : 0xFFA9A396;
                fx("muzzle_smoke", mx + dx * 3, my + dy * 3, dx * sp + px * side, dy * sp + py * side,
                   lift + .02f, .15f + (float) Math.random() * .32f, 0f, 1.7f,
                   .42 + Math.random() * (bigGun ? .75 : .30), sc, sz);
            }
            if (bigGun) {
                // 炮口大烟团（慢速外扩）
                int plumeN = heavyArty ? 3 : 2;
                for (int i = 0; i < plumeN && particles.size() < FX_SOFT_CAP; i++) {
                    double sp = 22 + Math.random() * 36;
                    fx("smoke_puff", mx + dx * 5, my + dy * 5, dx * sp + px * (Math.random() - .5) * 16,
                       dy * sp + py * (Math.random() - .5) * 16 - 4,
                       lift + .06f, .34f + (float) Math.random() * .38f, 0f, 1.15f,
                       1.05 + Math.random() * .75, 0xFF7E7668,
                       (heavyArty ? 1.0f : .72f) + (float) Math.random() * .42f);
                }
                // 地面尘圈
                float gbase = groundHeight(u.x, u.y);
                double gx = u.x + dx * .42 * Model.TILE, gy = u.y + dy * .42 * Model.TILE;
                Model.Particle ring = fx("shockwave", gx, gy, 0, 0, gbase + .04f, 0, 0, 0,
                   heavyArty ? .44 : .34, 0xFFE2D0A8, (heavyArty ? .78f : .58f) * Model.TILE);
                ring.add = 0f;
                int dustN = heavyArty ? 9 : 6;
                for (int i = 0; i < dustN && particles.size() < FX_SOFT_CAP; i++) {
                    double a = heading + (Math.random() - .5) * 2.9;
                    double sp = 48 + Math.random() * 68;
                    fx("dust_puff", gx + (Math.random() - .5) * 12, gy + (Math.random() - .5) * 8,
                       Math.cos(a) * sp, Math.sin(a) * sp * .62, gbase + .05f,
                       .12f + (float) Math.random() * .24f, 0f, 2.35f,
                       .72 + Math.random() * .62, 0xFFB7A68E,
                       (heavyArty ? .85f : .62f) + (float) Math.random() * .42f);
                }
                int emberN = heavyArty ? 5 : 3;
                for (int i = 0; i < emberN && particles.size() < FX_SOFT_CAP; i++) {
                    double a = heading + (Math.random() - .5) * .52;
                    double sp = 120 + Math.random() * 170;
                    Model.Particle spk = fx("spark", mx, my, Math.cos(a) * sp, Math.sin(a) * sp,
                       lift, .25f + (float) Math.random() * .85f, 3.5f, 1.2f,
                       .24 + Math.random() * .28, 0xFFFFC06E, 1.0f + (float) Math.random() * .6f);
                    spk.add = 1f;
                }
            }
        } else {
            // 迫击炮：管口喷烟，无横向星芒
            for (int i = 0; i < 4 && particles.size() < FX_SOFT_CAP; i++) {
                fx("muzzle_smoke", mx + (Math.random() - .5) * 6, my + (Math.random() - .5) * 4,
                   dx * (10 + Math.random() * 22) + (Math.random() - .5) * 18,
                   dy * (10 + Math.random() * 22) - 12, lift - .12f,
                   .45f + (float) Math.random() * .4f, 0f, 1.35f,
                   .65 + Math.random() * .55, 0xFF9A9182, .46f + (float) Math.random() * .30f);
            }
            Model.Particle ring = fx("shockwave", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + .04f, 0, 0, 0,
               .34, 0xFFE2D0A8, .46f * Model.TILE);
            ring.add = 0f;
        }

        // 抛壳：不同口径走不同壳体大小 / 抛射速度
        if (!mortar && !"rocket".equals(w) && !"bomb".equals(w)) {
            if ("mg_heavy".equals(w) || "sherman_mg".equals(w)) spawnCasing(u, heading, lift, "case_heavy", 1.0f);
            else if ("cannon".equals(w) || "sherman_cannon".equals(w) || "heavy_arty".equals(w)) spawnCasing(u, heading, lift, "case_cannon", heavyArty ? 1.25f : 1.0f);
            else if (!"aa".equals(w)) spawnCasing(u, heading, lift, "case_small", 1.0f);
        }
    }

    private void spawnCasing(Model.Unit u, double heading, float muzzleLift, String kind, float scale) {
        if (particles.size() > FX_SOFT_CAP) return;
        double dx = Math.cos(heading), dy = Math.sin(heading);
        double px = -dy, py = dx;
        double side = (u.type.equals("kmt_sherman") || u.type.equals("su_t34")) ? -1.0 : ((Math.random() < .5) ? -1.0 : 1.0);
        double ox = u.x + px * side * .34 * Model.TILE - dx * .10 * Model.TILE;
        double oy = u.y + py * side * .34 * Model.TILE - dy * .10 * Model.TILE;
        double speed = "case_cannon".equals(kind) ? 42 + Math.random() * 24 : "case_heavy".equals(kind) ? 74 + Math.random() * 34 : 58 + Math.random() * 36;
        double vx = px * side * speed - dx * speed * .14 + (Math.random() - .5) * 12;
        double vy = py * side * speed - dy * speed * .14 + (Math.random() - .5) * 12;
        float hv = "case_cannon".equals(kind) ? 1.25f + (float) Math.random() * .55f : "case_heavy".equals(kind) ? 1.35f + (float) Math.random() * .65f : 1.0f + (float) Math.random() * .55f;
        float ch = groundHeight(u.x, u.y) + ("case_small".equals(kind) ? .48f : .58f);
        double life = "case_cannon".equals(kind) ? 1.75 + Math.random() * .5 : "case_heavy".equals(kind) ? 1.35 + Math.random() * .4 : 1.0 + Math.random() * .35;
        int col = "case_small".equals(kind) ? 0xFFD6A24A : 0xFFC9923E;
        Model.Particle p = fx(kind, ox, oy, vx, vy, ch, hv, 9.2f, .55f, life, col, scale);
        p.rot = (float) (Math.random() * FX_TAU);
        p.spin = ("case_cannon".equals(kind) ? 15f : 22f) * (side > 0 ? 1f : -1f) + (float) (Math.random() - .5) * 6f;
    }

    /** 建筑物炮塔（防空塔/岸防炮）炮口特效。 */
    private void spawnBuildingGunFx(Model.Building b) {
        float base = groundHeight(b.x(), b.y());
        double heading = b.turretFacing;
        double dx = Math.cos(heading), dy = Math.sin(heading);
        double mx = b.x() + dx * .38 * Model.TILE, my = b.y() + dy * .38 * Model.TILE;
        float lift = base + .62f;
        boolean cannon = "cannon".equals(b.weapon);
        Model.Particle st = fx("muzzle_star", mx, my, dx, dy, lift, 0, 0, 0, cannon ? .11 : .055,
           cannon ? 0xFFFFB85E : 0xFFD9F2FF, cannon ? 24f : 13f);
        st.rot = cannon ? 8f : 4f; st.add = 1f;
        Model.Particle core = fx("muzzle_core", mx + dx * 1.5, my + dy * 1.5, 0, 0, lift, 0, 0, 0, st.maxLife,
           cannon ? 0xFFFFE8B8 : 0xFFF2FBFF, cannon ? 10f : 5.2f);
        core.add = 1f;
        for (int i = 0; i < (cannon ? 2 : 1) && particles.size() < FX_SOFT_CAP; i++) {
            fx("muzzle_smoke", mx + dx * 3, my + dy * 3, dx * (26 + Math.random() * 38) + (Math.random() - .5) * 12,
               dy * (26 + Math.random() * 38) - 4, lift, .18f + (float) Math.random() * .28f, 0f, 1.7f,
               .45 + Math.random() * .55, 0xFF8C8373, cannon ? .60f : .30f);
        }
        // 防空塔快速抛壳
        Model.Particle c = fx("case_small", b.x() + dx * .2 * Model.TILE, b.y() + dy * .2 * Model.TILE,
           -dy * (50 + Math.random() * 25), dx * (50 + Math.random() * 25), lift - .05f,
           1.1f + (float) Math.random() * .4f, 9.2f, .55f, 1.1 + Math.random() * .3, 0xFFD6A24A, 1.0f);
        c.rot = (float) (Math.random() * FX_TAU); c.spin = -22f;
    }

    /** 地面爆炸：星芒闪爆 + 火球 + 黑烟柱 + 冲击波环 + 尘圈 + 破片/火星/土柱。 */
    private void spawnGroundExplosion(double x, double y, float scale, boolean dirt, boolean fire, boolean napalm) {
        float base = groundHeight(x, y);
        boolean low = particles.size() > FX_SOFT_CAP;
        Model.Particle st = fx("muzzle_star", x, y, Math.cos(Math.random() * FX_TAU), Math.sin(Math.random() * FX_TAU),
           base + .35f, 0, 0, 0, .12f + (float) Math.random() * .04f, fire ? 0xFFFFE0A0 : 0xFFFFE8C2, 34f * scale);
        st.rot = 10f * scale; st.add = 1f;
        Model.Particle core = fx("muzzle_core", x, y, 0, 0, base + .35f, 0, 0, 0, .15f + (float) Math.random() * .04f,
           fire ? 0xFFFFF2C8 : 0xFFFFF8E4, 17f * scale);
        core.add = 1f;
        Model.Particle glow = fx("blast_glow", x, y, 0, 0, base + .30f, 0, 0, 0, .36f + (float) Math.random() * .12f,
           fire ? 0xFFFF8A32 : 0xFFE8B77A, 56f * scale);
        glow.add = 1f; glow.seed = (float) Math.random();
        if (!low) {
            Model.Particle ring = fx("shockwave", x, y, 0, 0, base + .04f, 0, 0, 0, .50f + (float) Math.random() * .08f,
               0xFFE6D2A6, 44f * scale);
            ring.add = 0f;
            if (fire) {
                int fb = Math.round(4 * scale) + 2;
                for (int i = 0; i < fb; i++) {
                    double a = Math.random() * FX_TAU, sp = (20 + Math.random() * 40) * scale;
                    Model.Particle b = fx("fireball", x + Math.cos(a) * 9 * scale, y + Math.sin(a) * 7 * scale,
                       Math.cos(a) * sp, Math.sin(a) * sp * .58 - 11, base + .28f + (float) Math.random() * .20f,
                       .62f + (float) Math.random() * 1.10f, 2.0f, 2.2f, .42 + Math.random() * .30,
                       (i & 1) == 0 ? 0xFFFFC060 : 0xFFFF8A32, (.86f + (float) Math.random() * .72f) * scale);
                    b.add = 1f; b.rot = (float) (Math.random() * FX_TAU);
                }
            }
            int ns = Math.round(5 + 5 * scale);
            for (int i = 0; i < ns; i++) {
                fx("smoke_puff", x + (Math.random() - .5) * 24 * scale, y + (Math.random() - .5) * 14 * scale,
                   (Math.random() - .5) * 24, (Math.random() - .5) * 16 - 10,
                   base + .32f + (float) Math.random() * .24f, .75f + (float) Math.random() * .90f, 0f, 1.15f,
                   1.75 + Math.random() * 1.35, 0xFF2D2926, (.95f + (float) Math.random() * .68f) * scale);
            }
            int nd = Math.round(5 + 5 * scale);
            for (int i = 0; i < nd; i++) {
                double a = Math.random() * FX_TAU, sp = (44 + Math.random() * 64) * scale;
                fx("dust_puff", x + Math.cos(a) * 10 * scale, y + Math.sin(a) * 8 * scale,
                   Math.cos(a) * sp, Math.sin(a) * sp * .58, base + .05f, .10f + (float) Math.random() * .20f,
                   0f, 2.3f, .78 + Math.random() * .55, 0xFFB7A68E,
                   ((.62f + (float) Math.random() * .46f) * scale));
            }
            if (dirt) {
                for (int i = 0; i < 5; i++) {
                    fx("dust_puff", x + (Math.random() - .5) * 16, y + (Math.random() - .5) * 10,
                       (Math.random() - .5) * 24, (Math.random() - .5) * 16,
                       base + .18f, 1.4f + (float) Math.random() * 1.6f, 1.9f, 1.2f,
                       .82 + Math.random() * .55, 0xFF8A7456, .82f + (float) Math.random() * .58f);
                }
            }
            int nsp = Math.round(6 + 5 * scale);
            for (int i = 0; i < nsp; i++) {
                double a = Math.random() * FX_TAU, sp = (80 + Math.random() * 150) * (.8 + .3 * scale);
                Model.Particle sp2 = fx("spark", x, y, Math.cos(a) * sp, Math.sin(a) * sp * .68 - 26,
                   base + .22f, .95f + (float) Math.random() * 1.5f, 5.4f, 1.5f,
                   .32 + Math.random() * .40, 0xFFFFC878, .95f + (float) Math.random() * .75f);
                sp2.add = 1f;
            }
            int ndb = Math.round(3 + 3 * scale);
            for (int i = 0; i < ndb; i++) {
                double a = Math.random() * FX_TAU, sp = (52 + Math.random() * 86) * scale;
                Model.Particle db = fx("debris", x, y, Math.cos(a) * sp, Math.sin(a) * sp * .55 - 32,
                   base + .22f, 1.10f + (float) Math.random() * 1.35f, 7.2f, .8f,
                   1.0 + Math.random() * .8, 0xFF3D3428, .9f + (float) Math.random() * .78f);
                db.rot = (float) (Math.random() * FX_TAU); db.spin = 7f + (float) Math.random() * 11f;
            }
        }
        if (fire) spawnBlastGlowLow(x, y, base, 78f * scale, .90f, 0xFFFF6A24);
        if (napalm) spawnNapalmPool(x, y, Math.max(.7f, scale * .86f));
    }

    private void spawnBlastGlowLow(double x, double y, float base, float radius, double life, int color) {
        Model.Particle warm = fx("blast_glow", x, y, 0, 0, base + .10f, 0, 0, 0, life, color, radius);
        warm.add = 1f; warm.seed = (float) Math.random();
    }

    /** 凝固汽油 / 航空弹残焰：焦痕 + 铺展火池 + 黑烟柱 + 飞散余烬。 */
    private void spawnNapalmPool(double x, double y, float scale) {
        float base = groundHeight(x, y);
        Model.Particle patch = fx("fire_patch", x, y, 0, 0, base + .03f, 0, 0, 0, 3.0 + Math.random() * .4,
           0xFFFF8A32, 40f * scale);
        patch.seed = (float) Math.random();
        boolean low = particles.size() > FX_SOFT_CAP;
        if (low) return;
        int nf = Math.round(10 * Math.max(.72f, scale));
        float fs = Math.min(1.0f, .25f + scale * .62f);
        for (int i = 0; i < nf; i++) {
            double a = Math.random() * FX_TAU, d = Math.random() * 40 * scale;
            Model.Particle f = fx("fire_pool_flame", x + Math.cos(a) * d, y + Math.sin(a) * d * .72,
               (Math.random() - .5) * 8, (Math.random() - .5) * 6, base + .05f + (float) Math.random() * .42f,
               .28f + (float) Math.random() * .42f, 0f, 0f, .62 + Math.random() * 1.60,
               (i % 3 == 0) ? 0xFFFFB44A : 0xFFFF8A34, (.62f + (float) Math.random() * .62f) * fs);
            f.add = 1f; f.rot = (float) (Math.random() * FX_TAU); f.spin = (float) (Math.random() - .5) * 3f;
        }
        int nb = Math.round(6 * Math.max(.72f, scale));
        for (int i = 0; i < nb; i++) {
            double a = Math.random() * FX_TAU, d = Math.random() * 34 * scale;
            fx("black_smoke", x + Math.cos(a) * d, y + Math.sin(a) * d * .72,
               (Math.random() - .5) * 16, (Math.random() - .5) * 12 - 10,
               base + .24f, .75f + (float) Math.random() * .95f, 0f, .9f,
               1.75 + Math.random() * 1.5, 0xFF1F1B18, (.82f + (float) Math.random() * .62f) * scale);
        }
        int ne = Math.max(4, Math.round(6 * scale));
        for (int i = 0; i < ne; i++) {
            double a = Math.random() * FX_TAU, d = Math.random() * 32 * scale;
            Model.Particle e = fx("ember", x + Math.cos(a) * d, y + Math.sin(a) * d * .7,
               (Math.random() - .5) * 24, (Math.random() - .5) * 20 - 8, base + .10f + (float) Math.random() * .45f,
               .70f + (float) Math.random() * 1.4f, 1.5f, .8f, .60 + Math.random() * .78,
               0xFFFFB45A, .80f + (float) Math.random() * .62f);
            e.add = 1f;
        }
    }

    /** 空中爆炸 / 高射炮防空爆烟。 */
    private void spawnAirExplosion(double x, double y, float lift, float scale, boolean flak) {
        Model.Particle st = fx("muzzle_star", x, y, Math.cos(Math.random() * FX_TAU), Math.sin(Math.random() * FX_TAU),
           lift, 0, 0, 0, .11f + (float) Math.random() * .04f, flak ? 0xFFFFE2A0 : 0xFFFFE8B8, 25f * scale);
        st.rot = 8f * scale; st.add = 1f;
        Model.Particle core = fx("muzzle_core", x, y, 0, 0, lift, 0, 0, 0, .15f, 0xFFFFF4D4, 11f * scale);
        core.add = 1f;
        Model.Particle glow = fx("blast_glow", x, y, 0, 0, lift, 0, 0, 0, .32f, 0xFFFFB45A, 44f * scale);
        glow.add = 1f;
        if (particles.size() > FX_SOFT_CAP) return;
        int n = flak ? 4 : 6;
        for (int i = 0; i < n; i++) {
            double a = Math.random() * FX_TAU, sp = (14 + Math.random() * 24) * scale;
            fx(flak ? "flak_puff" : "smoke_puff", x + (Math.random() - .5) * 16 * scale, y + (Math.random() - .5) * 11 * scale,
               Math.cos(a) * sp, Math.sin(a) * sp * .7, lift + (float) (Math.random() - .5) * .35f,
               .25f + (float) Math.random() * .5f, 0f, 1.35f, 1.15 + Math.random() * 1.0,
               flak ? 0xFF3B3834 : 0xFF3A342F, (.62f + (float) Math.random() * .50f) * scale);
        }
        int ns = Math.round(4 + 3 * scale);
        for (int i = 0; i < ns; i++) {
            double a = Math.random() * FX_TAU, sp = 56 + Math.random() * 120 * scale;
            Model.Particle sp2 = fx("spark", x, y, Math.cos(a) * sp, Math.sin(a) * sp, lift,
               .3f + (float) Math.random() * .9f, 3.2f, 1.2f, .28 + Math.random() * .35,
               0xFFFFD08A, .8f + (float) Math.random() * .55f);
            sp2.add = 1f;
        }
        if (!flak) {
            for (int i = 0; i < 3; i++) {
                double a = Math.random() * FX_TAU;
                Model.Particle db = fx("debris", x, y, Math.cos(a) * (40 + Math.random() * 50), Math.sin(a) * 30 - 20,
                   lift, .6f + (float) Math.random() * .8f, 5.0f, .7f, 1.0 + Math.random() * .7,
                   0xFF3D3428, 1.0f + (float) Math.random() * .6f);
                db.rot = (float) (Math.random() * FX_TAU); db.spin = 8f + (float) Math.random() * 8f;
            }
        }
    }

    /** 鱼雷 / 深水爆炸：蓝白水柱 + 浪环。 */
    private void spawnWaterExplosion(double x, double y, float lift) {
        Model.Particle core = fx("muzzle_core", x, y, 0, 0, lift + .2f, 0, 0, 0, .2f, 0xFFE8FAFF, 12f);
        core.add = 1f;
        Model.Particle glow = fx("blast_glow", x, y, 0, 0, lift + .2f, 0, 0, 0, .36f, 0xFF8FD6FA, 44f);
        glow.add = 1f;
        Model.Particle ring = fx("shockwave", x, y, 0, 0, lift + .04f, 0, 0, 0, .7f, 0xFF9FD6EF, 58f);
        ring.add = 0f;
        if (particles.size() > FX_SOFT_CAP) return;
        for (int i = 0; i < 10; i++) {
            double a = Math.random() * FX_TAU, d = Math.random() * 22;
            fx("water_puff", x + Math.cos(a) * d, y + Math.sin(a) * d * .65,
               (Math.random() - .5) * 14 + Math.cos(a) * 8, (Math.random() - .5) * 10 + Math.sin(a) * 5,
               lift + .15f, 1.4f + (float) Math.random() * 1.9f, 4.5f, 1.0f,
               .7 + Math.random() * .6, 0xFFD8F2FF, .7f + (float) Math.random() * .65f);
        }
        for (int i = 0; i < 8; i++) {
            double a = Math.random() * FX_TAU, sp = 55 + Math.random() * 90;
            Model.Particle sp2 = fx("spark", x, y, Math.cos(a) * sp, Math.sin(a) * sp * .6, lift + .1f,
               1.2f + (float) Math.random() * 1.6f, 5f, .8f, .6 + Math.random() * .4, 0xFFB9E6FF, 1.0f + (float) Math.random() * .6f);
            sp2.add = 1f;
        }
    }

    /** 通用命中反馈：小星火 + 烟尘 + 碎屑。 */
    private void spawnImpact(double x, double y, float lift, float scale) {
        Model.Particle st = fx("muzzle_star", x, y, Math.cos(Math.random() * FX_TAU), Math.sin(Math.random() * FX_TAU),
           lift, 0, 0, 0, .07f, 0xFFFFE2A0, 11f * scale);
        st.rot = 3.6f * scale; st.add = 1f;
        Model.Particle core = fx("muzzle_core", x, y, 0, 0, lift, 0, 0, 0, .085f, 0xFFFFF4D4, 5.2f * scale);
        core.add = 1f;
        if (particles.size() > FX_SOFT_CAP) return;
        int nsp = Math.max(2, Math.round(3 * scale));
        for (int i = 0; i < nsp; i++) {
            double a = Math.random() * FX_TAU, sp = 50 + Math.random() * 78 * scale;
            Model.Particle sp2 = fx("spark", x, y, Math.cos(a) * sp, Math.sin(a) * sp * .7 - 10,
               lift, .35f + (float) Math.random() * .55f, 4.2f, 1.4f, .2 + Math.random() * .22,
               0xFFFFC878, .75f + (float) Math.random() * .45f);
            sp2.add = 1f;
        }
        for (int i = 0; i < 2; i++) {
            fx("impact_smoke", x + (Math.random() - .5) * 8, y + (Math.random() - .5) * 6,
               (Math.random() - .5) * 18, (Math.random() - .5) * 12 - 4,
               lift, .12f + (float) Math.random() * .16f, 0f, 1.9f, .35 + Math.random() * .3,
               0xFF9C917E, .34f + (float) Math.random() * .20f);
        }
        if (scale >= .58f) {
            int nd = Math.max(1, Math.round(2 * scale));
            for (int i = 0; i < nd; i++) {
                Model.Particle db = fx("debris", x, y, (Math.random() - .5) * 54, -22 - Math.random() * 44,
                   lift + .05f, .65f + (float) Math.random() * .55f, 6.5f, .8f, .7 + Math.random() * .4,
                   0xFF463A2C, .72f + (float) Math.random() * .5f);
                db.rot = (float) (Math.random() * FX_TAU); db.spin = 8f + (float) Math.random() * 7f;
            }
        }
    }

    /** 单位/建筑被击毁：地面目标走大爆炸，空中目标走空爆。 */
    private void spawnDeathFx(Model.Target en) {
        double x = en.x(), y = en.y();
        if (en instanceof Model.Unit) {
            Model.Unit eu = (Model.Unit) en;
            float scale = "bomber".equals(eu.role) ? 1.35f : "ship".equals(eu.role) ? 1.1f : "tank".equals(eu.role) ? .98f : "afv".equals(eu.role) ? .88f : "arty".equals(eu.role) ? .78f : .46f;
            if (eu.alt > 0 && !eu.landed) {
                spawnAirExplosion(x, y, groundHeight(x, y) + Model.altLift3d(eu.alt), scale + .15f, false);
            } else {
                spawnGroundExplosion(x, y, scale, "tank".equals(eu.role) || "afv".equals(eu.role), true, "tank".equals(eu.role) || "afv".equals(eu.role));
            }
        } else if (en instanceof Model.Building) {
            Model.Building eb = (Model.Building) en;
            float scale = "hq".equals(eb.type) ? 1.42f : "airfield".equals(eb.type) ? 1.25f : 1.08f;
            spawnGroundExplosion(x, y, scale, true, true, false);
        } else {
            spawnImpact(x, y, groundHeight(x, y) + .4f, .5f);
        }
    }

    /** 弹丸飞行高度（与 MainApp.projLift3d 保持同一公式：迫击炮/重炮走抛物线）。 */
    private float projectileLift(Model.Projectile p) {
        double total = Math.hypot(p.tx - p.sx, p.ty - p.sy);
        if (total < .001) return groundHeight(p.x, p.y) + .04f;
        double rem = Math.hypot(p.tx - p.x, p.ty - p.y);
        double prog = Math.max(0.0, Math.min(1.0, 1.0 - rem / total));
        float g = groundHeight(p.x, p.y);
        if ("aa".equals(p.weapon) && p.target instanceof Model.Unit && ((Model.Unit) p.target).alt > 0 && !((Model.Unit) p.target).landed) return g + Model.altLift3d(((Model.Unit) p.target).alt) * (float) prog;
        if (p.alt > 0) return g + Model.altLift3d(p.alt) * (float) (1.0 - prog);
        if ("mortar".equals(p.weapon)) return g + (float) (Math.sin(prog * Math.PI) * 2.15);
        if ("heavy_arty".equals(p.weapon)) return g + (float) (Math.sin(prog * Math.PI) * 2.65);
        return g + .05f;
    }

    private double trailInterval(String w) {
        if ("rocket".equals(w)) return .026;
        if ("bomb".equals(w)) return .055;
        if ("mortar".equals(w)) return .05;
        if ("heavy_arty".equals(w)) return .06;
        return 0;
    }

    private void emitProjectileTrail(Model.Projectile p) {
        if (particles.size() > FX_SOFT_CAP) return;
        float lift = projectileLift(p);
        String w = p.weapon;
        double ang = Math.atan2(p.ty - p.sy, p.tx - p.sx);
        double dx = Math.cos(ang), dy = Math.sin(ang);
        if ("rocket".equals(w)) {
            fx("smoke_puff", p.x - dx * 4, p.y - dy * 4, -dx * 16 + (Math.random() - .5) * 8,
               -dy * 16 + (Math.random() - .5) * 8, lift + .02f, .08f + (float) Math.random() * .16f,
               0f, 1.8f, .42 + Math.random() * .28, 0xFFCEC6B4, .38f + (float) Math.random() * .20f);
            Model.Particle ex = fx("exhaust_glow", p.x - dx * 4, p.y - dy * 4, 0, 0, lift, 0, 0, 0, .11,
               0xFFFFB04A, 5.6f);
            ex.add = 1f;
            if (Math.random() < .32) {
                Model.Particle em = fx("ember", p.x - dx * 5, p.y - dy * 5, -dx * 45 + (Math.random() - .5) * 30,
                   -dy * 45 + (Math.random() - .5) * 30, lift, .15f + (float) Math.random() * .3f, 1.8f, 1.2f,
                   .35 + Math.random() * .3, 0xFFFFB04A, .9f + (float) Math.random() * .4f);
                em.add = 1f;
            }
        } else if ("bomb".equals(w)) {
            fx("trail_smoke", p.x - dx * 3, p.y - dy * 3, -dx * 8 + (Math.random() - .5) * 4,
               -dy * 8 + (Math.random() - .5) * 4, lift + .03f, 0f, 0f, 1.2f, .42 + Math.random() * .25,
               0xFFC8C2B2, .30f + (float) Math.random() * .16f);
        } else if ("mortar".equals(w) || "heavy_arty".equals(w)) {
            fx("trail_smoke", p.x - dx * 3, p.y - dy * 3, -dx * 7, -dy * 7, lift,
               .04f + (float) Math.random() * .06f, 0f, 1.2f, .42 + Math.random() * .25,
               0xFFB0A998, "heavy_arty".equals(w) ? .48f : .36f);
        }
    }

    /** 炮口离车体中心的距离（像素），按各模型实测炮管长度取值。 */
    private static double muzzleReach(Model.Unit u) {
        switch (u.type) {
            case "kmt_sherman":   return 1.42 * Model.TILE;
            case "kmt_t26":       return .90 * Model.TILE;
            case "pla_chiha":     return 1.00 * Model.TILE;
            case "kmt_ba20":      return .71 * Model.TILE;
            case "pla_type94":    return .40 * Model.TILE;
            case "pla_type95":    return .41 * Model.TILE;
            case "kmt_panzer314": return .65 * Model.TILE;
            case "kmt_sfh18":     return 4.42 * (2.2 / 7.80) * Model.TILE;
            case "kmt_gunboat":   return 1.29 * Model.TILE;
            // 12-20 新实装 6 台坦克：按导出模型 turret_main 炮口顶点实测（世界单位 / 1.6 = 格）
            case "su_t34":        return .92 * Model.TILE;
            case "jp_type94":     return .40 * Model.TILE;
            case "aux_type94":    return .40 * Model.TILE;
            case "jp_type95":     return .46 * Model.TILE;
            default:
                if ("tank".equals(u.role) || "afv".equals(u.role)) return .80 * Model.TILE;
                if ("ship".equals(u.role)) return .55 * Model.TILE;
                return 8;
        }
    }

    private void fire(Model.Unit u, Model.Target t) {
        boolean shellWeapon = Model.isArtilleryWeapon(u.weapon);
        if (shellWeapon && u.ammo < 1.0) return;
        Model.WeaponDef w = Model.WEAPONS.get(u.weapon);
        if (w == null) return;
        evShot++;
        evShotWeapon = u.weapon;
        evShotRole = u.role;
        evShotX = u.x;
        evShotY = u.y;
        double muzzleHeading=Math.atan2(t.y()-u.y,t.x()-u.x);
        double reach=Math.min(muzzleReach(u),dist(u,t)*.55);
        double mx=u.x+Math.cos(muzzleHeading)*reach, my=u.y+Math.sin(muzzleHeading)*reach;
        if ("mg_twin".equals(u.weapon)) {
            // 双联机枪：左右枪管交替出膛
            double off=(u.burstLeft % 2 == 0 ? 1 : -1) * .10 * Model.TILE;
            mx += Math.cos(muzzleHeading+Math.PI/2)*off;
            my += Math.sin(muzzleHeading+Math.PI/2)*off;
        }
        Model.Projectile p = projectilePool.obtain().init(mx, my, t, u.weapon, (int)(u.dmg * u.buffMul), w.aoe);
        p.alt = u.alt; p.side = u.side;
        projectiles.add(p);
        if (shellWeapon && !Double.isInfinite(u.ammo)) {
            u.ammo = Math.max(0, u.ammo - 1);
            if (Model.isArtilleryUnit(u)) {
                // 炮兵打空后不再变机枪：停火，进入缓慢补给/回兵营快补。
                u.artyRechargeAcc = 0;
                u.artyResupplyDelay = 2.0;
            }
        }
        if (w.burst > 1) {
            // 点射武器：一轮内按 burstInterval 连发，打完再进整轮冷却
            if (u.burstLeft <= 0) u.burstLeft = w.burst;
            u.burstLeft--;
            u.cd = u.burstLeft > 0 ? w.burstInterval : u.interval;
        } else u.cd = u.interval;
        u.recoil = 1;
        u.fireHold = 1.5f;
        spawnGunFx(u, muzzleHeading, mx, my, u.weapon);
    }

    private void explode(Model.Projectile p) {
        Model.WeaponDef w = Model.WEAPONS.get(p.weapon);
        Model.Target t = p.target;
        if (w == null) {
            fx("impact_smoke", p.x, p.y, 0, 0, groundHeight(p.x, p.y) + .1f, .15f, 0f, 1.5f, .6, 0xFF9C917E, .6f);
            return;
        }
        if (w.aoe > 0) {
            for (Model.Unit u : units) if (u.side != p.side && !u.dead && Math.hypot(p.x - u.x(), p.y - u.y()) <= w.aoe * Model.TILE) hit(u, p);
            for (Model.Building b : buildings) if (b.side != p.side && b.side != Model.SIDE_NEUTRAL && !Model.isCivilBuilding(b.type) && !b.dead && Math.hypot(p.x - b.x(), p.y - b.y()) <= w.aoe * Model.TILE) hit(b, p);
        } else if (t != null && !t.dead()) {
            hit(t, p);
        }
        String k = p.weapon == null ? "" : p.weapon;
        float tl = t != null && t instanceof Model.Unit && ((Model.Unit) t).alt > 0 && !((Model.Unit) t).landed && w.aoe == 0
            ? airTargetLift(t) : groundHeight(p.tx, p.ty) + .15f;
        switch (k) {
            case "bomb":
                spawnGroundExplosion(p.tx, p.ty, 1.38f, true, true, true);
                break;
            case "heavy_arty":
                spawnGroundExplosion(p.tx, p.ty, 1.16f, true, true, false);
                break;
            case "mortar":
                spawnGroundExplosion(p.tx, p.ty, .86f, true, false, false);
                break;
            case "sherman_cannon":
                spawnGroundExplosion(p.tx, p.ty, .66f, false, true, false);
                break;
            case "cannon":
                spawnGroundExplosion(p.tx, p.ty, .72f, false, true, false);
                break;
            case "rocket":
                spawnGroundExplosion(p.tx, p.ty, .82f, false, true, true);
                break;
            case "torpedo":
                spawnWaterExplosion(p.tx, p.ty, groundHeight(p.tx, p.ty));
                break;
            case "aa":
                if (t instanceof Model.Unit && ((Model.Unit) t).alt > 0 && !((Model.Unit) t).landed) spawnAirExplosion(p.tx, p.ty, tl, .58f, true);
                else spawnGroundExplosion(p.tx, p.ty, .44f, false, false, false);
                break;
            case "mg_heavy": case "sherman_mg":
                spawnImpact(p.tx, p.ty, tl, .42f); break;
            case "mg": case "mg_light": case "mg_twin": case "rifle":
                spawnImpact(p.tx, p.ty, tl, .30f); break;
            default:
                spawnImpact(p.tx, p.ty, tl, .45f); break;
        }
    }

    /** 沿航线在指定落点投一枚炸弹。 */
    private void dropSingleBomb(Model.Unit u, double tx, double ty) {
        Model.Projectile p = projectilePool.obtain().init(u.x, u.y, null, "bomb", u.dmg, Model.WEAPONS.get("bomb").aoe);
        p.tx = tx; p.ty = ty; p.alt = u.alt; p.side = u.side;
        projectiles.add(p);
        if (!Double.isInfinite(u.ammo)) u.ammo = Math.max(0, u.ammo - 1);
    }

    private void hit(Model.Target en, Model.Projectile p) {
        if (en instanceof Model.Building) {
            Model.Building hb = (Model.Building) en;
            if (hb.side == Model.SIDE_NEUTRAL || Model.isCivilBuilding(hb.type)) return; // 中立平民建筑不受伤害
        }
        int baseDmg = (int) p.dmg;
        if ("heavy_arty".equals(p.weapon) && en instanceof Model.Building) {
            baseDmg = (int) (baseDmg * 1.30); // sFH18 攻坚：对工事/建筑额外 30% 伤害
        }
        int dmg = computeDamage(p.weapon, en.armor(), baseDmg);
        en.damage(dmg);
        if (en.hp() <= 0 && !en.dead()) {
            en.kill();
            spawnDeathFx(en);
            if (en instanceof Model.Unit && en.side() == P) pop -= Model.UNITS.get(((Model.Unit) en).type).pop;
        } else if (en instanceof Model.Unit && en.hp() > 0) {
            igniteCheck((Model.Unit) en, p.weapon);
        }
    }

    /** 人类步兵 / 炮兵炮组：残血不走损毁烟火，也不会被点燃满地打滚（12-20 修复不合理表现）。 */
    private static boolean isHumanCrew(Model.Unit u) {
        if (u == null) return false;
        return "inf".equals(u.role) || "arty".equals(u.role) || "kmt_sfh18".equals(u.type);
    }

    /** 是否会被火焰点燃：12-20 起步兵中弹不再进入"着火满地打滚"状态，爆炸对步兵直接结算伤害与阵亡表现。 */
    private static boolean canIgnite(Model.Unit u) {
        return false;
    }

    /** 火焰/汽油弹命中后按概率点燃：汽油弹必着，普通火炮爆燃小概率引燃。 */
    private void igniteCheck(Model.Unit u, String weapon) {
        if (!canIgnite(u) || u.burning) return;
        double chance;
        if ("bomb".equals(weapon) || "rocket".equals(weapon)) chance = 1.0;
        else if ("heavy_arty".equals(weapon) || "sherman_cannon".equals(weapon) || "cannon".equals(weapon)) chance = 0.22;
        else return;
        if (chance < 1.0 && Math.random() > chance) return;
        startBurning(u);
    }

    private void startBurning(Model.Unit u) {
        u.burning = true; u.burningStopped = false;
        u.burnT = 0; u.burnRolls = 0;
        u.burnNextRoll = 0.55 + Math.random() * 0.15;
        u.burnSpin = 0;
        u.burnAngle = Math.random() * Math.PI * 2.0;
        u.burnOriginX = u.x; u.burnOriginY = u.y;
        if (u.artyBarrage || u.artyDeployed || u.artyDeploying) cancelArtilleryBarrage(u);
        u.orderedAttackTarget = null; setUnitTarget(u, null);
        if (u.path != null) u.path.clear();
        u.hasDest = false; u.curSpeed = 0; u.movingOrder = false;
        u.patrolling = false; u.hold = false;
        u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        fx("muzzle_star", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + .25f, 0, 0, 0, .14f, 0xFFFFB050, 24f);
    }

    /** 点燃状态：满地打滚试图灭火；滚两下大概率烧死，极小概率扑灭存活。 */
    private void updateBurning(Model.Unit u, double dt) {
        u.burnT += dt;
        double r = 0.85 * Model.TILE * Math.min(1.0, 0.35 + u.burnT * 0.9);
        u.burnAngle += dt * (7.2 - u.burnRolls * 1.6) * (u.id % 2 == 0 ? 1 : -1);
        double nx = clampMap(u.burnOriginX + Math.cos(u.burnAngle) * r * 0.85);
        double ny = clampMap(u.burnOriginY + Math.sin(u.burnAngle) * r * 0.62);
        if (terrainPassableAt(u, nx, ny)) { u.x = nx; u.y = ny; }
        u.burnSpin += dt * 9.5;
        u.facing = u.burnAngle + u.burnSpin;
        u.curSpeed = 0;
        if (particles.size() < FX_SOFT_CAP && Math.random() < dt * 16.0) {
            Model.Particle flame = fx("damage_flame",
               u.x + (Math.random() - .5) * 8, u.y + (Math.random() - .5) * 6,
               (Math.random() - .5) * 10, -4 - Math.random() * 8,
               groundHeight(u.x, u.y) + 0.08f + (float) Math.random() * .22f,
               .22f + (float) Math.random() * .18f, 0f, 0f,
               .38 + Math.random() * .22, 0xFFE8833D, .95f + (float) Math.random() * .35f);
            flame.add = 1f; flame.rot = (float) (Math.random() * FX_TAU); flame.seed = (float) Math.random();
        }
        // 持续灼烧
        u.hp = Math.max(0.0, u.hp - u.maxHp * 0.055 * dt);
        if (u.hp <= 0.0) {
            u.dead = true; u.burning = false; u.selected = false;
            selected.remove(u);
            spawnDeathFx(u);
            if (u.side == P) { Model.UnitDef dd = Model.UNITS.get(u.type); if (dd != null) pop -= dd.pop; }
            return;
        }
        if (u.burnT >= u.burnNextRoll) {
            u.burnRolls++;
            if (u.burnRolls >= 2) {
                // 滚两下后结算：大概率被烧死，极小概率成功扑灭（12%）
                if (Math.random() < 0.12) {
                    u.burning = false; u.burningStopped = true; u.burnT = 0; u.burnRolls = 0;
                    u.hp = Math.max(6.0, Math.min(u.hp, u.maxHp * 0.20));
                    fx("impact_smoke", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + .18f, .35f, 0f, 1.2f, .7, 0xFF9A9388, .8f);
                } else {
                    u.dead = true; u.burning = false; u.selected = false;
                    selected.remove(u);
                    spawnDeathFx(u);
                    spawnGroundExplosion(u.x, u.y, 0.35f, false, true, false);
                    if (u.side == P) { Model.UnitDef dd = Model.UNITS.get(u.type); if (dd != null) pop -= dd.pop; }
                }
                return;
            }
            u.burnNextRoll = u.burnT + 0.62 + Math.random() * 0.15;
        }
    }

    // ================= 生产 =================

    /**
     * 原型/改装互斥链根：只有 parent 指向真实单位 ID（如 kmt_r4）时才算同型原型链；
     * "arty"/"tank"/"afv" 等分类标注不是互斥关系，否则同一兵种的所有型号会互相锁死
     * （曾导致造了 sFH18 后 31式60迫无法生产）。
     */
    private static String branchRoot(String type, Model.UnitDef def) {
        if (def == null) return "";
        String p = def.parent == null ? "" : def.parent;
        if (!p.isEmpty() && Model.UNITS.containsKey(p)) return p;
        for (Model.UnitDef d : Model.UNITS.values()) {
            if (d != null && type.equals(d.parent)) return type;
        }
        return "";
    }

    /** 原型/改装一局二选一：同一基类本局已出过另一型，则本型锁定（仅真实同型链生效）。 */
    private boolean branchLocked(int side, Model.UnitDef def, String type) {
        String root = branchRoot(type, def);
        if (root.isEmpty()) return false;
        for (Model.Unit u : units) {
            if (u.side != side || u.dead || u.type.equals(type)) continue;
            if (root.equals(branchRoot(u.type, Model.UNITS.get(u.type)))) return true;
        }
        for (Model.Building b : buildings) {
            if (b.side != side) continue;
            for (String q : b.queue) {
                if (q.equals(type)) continue;
                Model.UnitDef qd = Model.UNITS.get(q);
                if (qd != null && root.equals(branchRoot(q, qd))) return true;
            }
        }
        return false;
    }

    /** 玩家备战方案白名单：非空时只允许清单内型号。 */
    private boolean rosterAllows(int side, String type) {
        return side != P || playerRoster.isEmpty() || playerRoster.contains(type);
    }

    /** 生产前置原因：返回文案 key，null 表示可生产。UI 与下单共用同一套判定。 */
    public String productionBlockReason(int side, Model.Building fac, String type) {
        Model.UnitDef def = Model.UNITS.get(type);
        if (def == null) return "req.factorylevel";
        if (!rosterAllows(side, type)) return "req.roster";
        if (def.tier > hqLevel(side)) return "req.tier";
        if (fac != null && fac.level < def.fLevel) return "req.factorylevel";
        if (def.alt > 0 && (def.role.equals("fighter") || def.role.equals("bomber")) && !apronFree(side)) return "req.apron";
        int price = Commander.priceOf(side, def);
        if (funds[side] < price || grain[side] < price * 0.3) return "reason.funds";
        if (side == P && pop + def.pop > popCap) return "reason.pop";
        return null;
    }

    /** 下单前置：本部等级 + 厂内等级达标 + 资源/人口够 + 战轰有机位。 */
    private boolean canProduce(Model.Building factory, Model.UnitDef def, int side) {
        if (factory != null && factory.level < def.fLevel) return false;
        if (def.tier > hqLevel(side)) return false;
        int price = Commander.priceOf(side, def);
        if (funds[side] < price || grain[side] < price * 0.3 || (side == P && pop + def.pop > popCap)) return false;
        if (def.alt > 0 && (def.role.equals("fighter") || def.role.equals("bomber")) && !apronFree(side)) return false;
        return true;
    }

    public boolean queueProduction(int side, String type) {
        Model.UnitDef def = Model.UNITS.get(type);
        if (def == null || !factionAllowsUnit(side == P ? factionP : factionE, def)) return false;
        if (!rosterAllows(side, type)) return false;
        if (branchLocked(side, def, type)) return false;
        String factoryType = def.factory;
        Model.Building factory = null;
        int bestQ = Integer.MAX_VALUE;
        for (Model.Building b : buildings) {
            if (b.side != side || b.dead) continue;
            if (b.type.equals(factoryType) && b.level >= def.fLevel && b.queue.size() < bestQ) { factory = b; bestQ = b.queue.size(); }
        }
        if (factory == null || !canProduce(factory, def, side)) return false;
        deductAndEnqueue(factory, def, type);
        return true;
    }

    public boolean queueProductionTo(Model.Building factory, String type) {
        Model.UnitDef def = Model.UNITS.get(type);
        if (def == null || factory == null || factory.dead
            || !factory.type.equals(def.factory)
            || !factionAllowsUnit(factory.side == P ? factionP : factionE, def)) return false;
        if (branchLocked(factory.side, def, type)) return false;
        if (!rosterAllows(factory.side, type)) return false;
        if (!canProduce(factory, def, factory.side)) return false;
        deductAndEnqueue(factory, def, type);
        return true;
    }

    private void deductAndEnqueue(Model.Building factory, Model.UnitDef def, String type) {
        int side = factory.side;
        int price = Commander.priceOf(side, def);
        funds[side] -= price;
        grain[side] -= price * 0.3;
        if (side == P) pop += def.pop;
        factory.queue.add(type);
        factory.queueItems.add(new Model.QueueItem(type, def.prod, price, price * 0.3, def.pop));
        if (factory.queue.size() == 1) factory.prodTimer = def.prod;
    }

    /** 暂停 / 继续队列第 idx 项；返回切换后的暂停态。 */
    public boolean togglePauseQueue(Model.Building b, int idx) {
        if (b == null || b.dead || b.queueItems == null || idx < 0 || idx >= b.queueItems.size()) return false;
        Model.QueueItem qi = b.queueItems.get(idx);
        qi.paused = !qi.paused;
        return qi.paused;
    }

    /** 取消队列第 idx 项：全款返还资金 / 粮草 / 人口。 */
    public boolean cancelQueue(Model.Building b, int idx) {
        if (b == null || b.dead || b.queueItems == null || idx < 0 || idx >= b.queue.size()) return false;
        Model.QueueItem qi = b.queueItems.get(idx);
        funds[b.side] += qi.cost;
        grain[b.side] += qi.grain;
        if (b.side == P) pop -= qi.pop;
        b.queue.remove(idx);
        b.queueItems.remove(idx);
        if (!b.queue.isEmpty()) b.prodTimer = b.queueItems.get(0).total;
        return true;
    }

    // ---- 生产建筑内部升级：厂级不得高于指挥中心本级；升级期间停产 ----
    public static final int[] FACT_UPG_COST = {0, 150, 250};
    public static final double[] FACT_UPG_TIME = {0, 8, 12};

    /** 普通厂最高跟本部同级；机场比本部低一级（2本L1/3本L2/4本L3）。 */
    public int maxFactoryLevel(String type, int hq) {
        int cap = "airfield".equals(type) ? hq - 1 : hq;
        return Math.max(0, Math.min(3, cap));
    }

    public boolean canUpgradeFactory(Model.Building b) {
        if (b == null || b.dead || !isFactory(b.type)) return false;
        if (b.upgrading) return false;
        if (b.level >= maxFactoryLevel(b.type, hqLevel(b.side))) return false;
        return funds[b.side] >= FACT_UPG_COST[b.level];
    }

    public boolean upgradeFactory(Model.Building b) {
        if (!canUpgradeFactory(b)) return false;
        spend(b.side, FACT_UPG_COST[b.level]);
        b.upgrading = true;
        b.upgradeTimer = FACT_UPG_TIME[b.level];
          if (b.side == P) evUpgStart++;
        return true;
    }

    // ================= 主更新 =================

    /** FH_SIMPROF=1 时把单帧各段耗时打进 stdout，只在超 40ms 的帧打印，用来定位开局卡帧。 */
    private static final boolean PROF = System.getenv("FH_SIMPROF") != null;
    private long profLast;
    public void update(double dt) {
        long _pa = PROF ? System.nanoTime() : 0L, _pb = 0L, _pc = 0L, _pd = 0L, _pe = 0L, _p0 = PROF ? System.nanoTime() : 0L;
        if (gameOver) return;
        time += dt;
        focusTimer -= dt;
        if (focusTimer <= 0) { rebuildFocus(); focusTimer = 0.2; }
        for (int k = 0; k < 2 && !pendU.isEmpty(); k++) {
            Model.Unit pu = pendU.poll(); double[] ps = pendS.poll();
            if (pu != null && !pu.dead && pu.side == P) moveUnitToExact(pu, ps[0], ps[1]);
        }

        for (int bi = 0; bi < buildings.size(); bi++) {
            Model.Building b = buildings.get(bi);
            if (!b.dead && !b.constructionDone && time - b.constructionStarted >= 2.1) {
                b.constructionDone = true;
                if (b.side == P) { evBldReady++; evBldDoneType = b.type; }
            }
            updateBuilding(b,dt);
            if (!b.dead && b.hp/b.maxHp<Model.DAMAGE_SMOKE_HP && time >= b.damageSmokeAt) {
                double health=b.hp/b.maxHp;
                b.damageSmokeAt=time+damageEffects(b.x()+b.w*4,b.y()+b.h*3,
                    groundHeight(b.x(),b.y())+(b.type.equals("apron") ? .26f : 1.05f),health,b.type.equals("hq"));
            }
        }
        for (int s = 0; s < 2; s++) power[s] = powerAvailable(s);
        // 电力为负（用量 > 产能）就提示：不再只在"刚变负的那一帧"报一次，被炸电厂/临时超建每次都要提醒
        boolean evBo = powerAvailable(P) < 0;
        if (evBo && time - evPowerWarnAt > 10) { evLowPower++; evPowerWarnAt = time; }
        evPrevBlackout = evBo;
        if (time - evRaidAt > 20) {
            raidScan:
            for (Model.Unit eu : units) {
                if (eu.dead || eu.side == P) continue;
                for (Model.Building pb : buildings) {
                    if (pb.dead || pb.side != P || !pb.type.equals("hq")) continue;
                    if (Math.hypot(eu.x - pb.x(), eu.y - pb.y()) < 10 * Model.TILE) { evRaid++; evRaidAt = time; break raidScan; }
                }
            }
        }
        _pa = PROF ? System.nanoTime() : 0L;
        for (int ui = 0; ui < units.size(); ui++) {
            Model.Unit u = units.get(ui);
            double x=u.x, y=u.y;
            updateUnit(u,dt);
            if (!u.dead && (u.type.equals("kmt_sherman") || u.type.equals("su_t34"))) updateSecondaryHeavyMG(u,dt);
            if (u.role.equals("tank") || u.role.equals("afv")) {
                double moved=Math.hypot(u.x-x,u.y-y);
                // 只累计世界位移（像素）；转角与履带弧长统一在渲染层按轮半径换算，
                // 免得两个系数各算各的、轮子与履带对不上、板子还容易和帧率锁相
                u.trackTravel+=moved;
                int tx=(int)(u.x/Model.TILE), ty=(int)(u.y/Model.TILE);
                if (tx>=0 && ty>=0 && tx<Model.MAP && ty<Model.MAP) {
                    int tile=terrain[ty*Model.MAP+tx];
                    if (tile==1 || tile==3) u.mud=Math.min(1,u.mud+moved/190);
                    else u.mud=Math.max(0,u.mud-moved/1600);
                }
            }
            // 12-20 修复：步兵/炮组是血肉之躯，残血不再从身上"冒火/冒烟"（只有车辆、舰船、飞机与建筑才走损毁烟火）
            if (!u.dead && !isHumanCrew(u) && u.hp/u.maxHp<Model.DAMAGE_SMOKE_HP && time>=u.damageSmokeAt) {
                boolean heavy=u.role.equals("bomber");
                double offset=heavy ? 15 : 6;
                double heading=u.facing;
                float lift=groundHeight(u.x,u.y)+(u.alt>0 && !u.landed ? Model.altLift3d(u.alt) : .40f);
                u.damageSmokeAt=time+damageEffects(u.x-Math.cos(heading)*offset,
                    u.y-Math.sin(heading)*offset,lift,u.hp/u.maxHp,heavy);
            }
        }
        // ---- 林中潜行：步兵站在林地格里就隐蔽；开火、或敌人摸进 3 格内才暴露 ----
        boolean anyHidden = false;
        for (int ui = 0; ui < units.size(); ui++) {
            Model.Unit u = units.get(ui);
            boolean hidden = false;
            if (!u.dead && "inf".equals(u.role) && u.fireHold <= 0) {
                int hx = (int) (u.x / Model.TILE), hy = (int) (u.y / Model.TILE);
                if (hx >= 0 && hy >= 0 && hx < Model.MAP && hy < Model.MAP)
                    hidden = terrain[hy * Model.MAP + hx] == 3;
            }
            u.concealed = hidden;
            u.revealed = !hidden;
            if (hidden) anyHidden = true;
        }
        if (anyHidden) {
            double sight = 3.2 * Model.TILE;
            for (int ui = 0; ui < units.size(); ui++) {
                Model.Unit u = units.get(ui);
                if (!u.concealed || u.revealed) continue;
                for (int oi = 0; oi < units.size(); oi++) {
                    Model.Unit o = units.get(oi);
                    if (o.dead || o.side == u.side) continue;
                    if (Math.hypot(o.x - u.x, o.y - u.y) <= sight) { u.revealed = true; break; }
                }
            }
        }
        applySupportAura(dt);
        _pb = PROF ? System.nanoTime() : 0L;
        separate(dt);
        updateMineral(dt);
        updateGrainNodes(dt);
        updateSuper(dt);
        _pc = PROF ? System.nanoTime() : 0L;
        aiUpdate(dt);

        _pd = PROF ? System.nanoTime() : 0L;
        for (int pi = 0; pi < projectiles.size(); pi++) {
            Model.Projectile p = projectiles.get(pi);
            double dx = p.tx - p.x, dy = p.ty - p.y, d = Math.hypot(dx, dy), step = p.speed * dt;
            if (d <= step) { p.x = p.tx; p.y = p.ty; p.arrived = true; explode(p); }
            else {
                p.x += dx / d * step; p.y += dy / d * step;
                double ti = trailInterval(p.weapon);
                if (ti > 0) {
                    p.trailT += dt;
                    while (p.trailT >= ti) { p.trailT -= ti; emitProjectileTrail(p); }
                }
            }
            p.x = clampMap(p.x); p.y = clampMap(p.y);
        }
        for (int i = projectiles.size() - 1; i >= 0; i--)
            if (projectiles.get(i).arrived) projectilePool.recycle(projectiles.remove(i));

        for (int pti = 0; pti < particles.size(); pti++) {
            Model.Particle pt = particles.get(pti);
            pt.life -= dt; pt.x += pt.vx * dt; pt.y += pt.vy * dt;
            if (pt.drag > 0f) {
                float k = (float) Math.max(0.0, 1.0 - pt.drag * dt);
                pt.vx *= k; pt.vy *= k;
                if (pt.gravity <= 0f) pt.h3v *= k;
            }
            if (pt.spin != 0f) pt.rot += pt.spin * (float) dt;
            if ("power_smoke".equals(pt.kind)) {
                pt.h3 += 0.52F * (float) dt;
            } else if (pt.h3v != 0f || pt.gravity != 0f) {
                pt.h3 += pt.h3v * (float) dt;
                pt.h3v -= pt.gravity * (float) dt;
                float g = groundHeight(pt.x, pt.y) + .025f;
                if (pt.h3 < g) {
                    pt.h3 = g;
                    boolean solid = pt.kind.startsWith("case") || "debris".equals(pt.kind);
                    if (solid && pt.h3v < -1.0f) {
                        pt.h3v = -pt.h3v * .28f;
                        pt.vx *= .5; pt.vy *= .5; pt.spin *= .45f;
                    } else if (solid) {
                        pt.h3v = 0f; pt.gravity = 0f; pt.vx = 0; pt.vy = 0; pt.spin = 0f;
                    } else {
                        pt.h3v = 0f; pt.gravity = 0f;
                    }
                }
            }
            pt.x = clampMap(pt.x); pt.y = clampMap(pt.y);
        }
        for (int i = particles.size() - 1; i >= 0; i--)
            if (particles.get(i).life <= 0) particlePool.recycle(particles.remove(i));

        _pe = PROF ? System.nanoTime() : 0L;
        if (PROF) {
            long _p1 = System.nanoTime();
            double _tot = (_p1 - _p0) / 1e6;
            if (_tot > 40 && _p1 - profLast > 200000000L) {
                profLast = _p1;
                System.out.printf(java.util.Locale.ROOT,
                    "[SIMPROF] total=%.1f unitsHidden=%.1f sep=%.1f ai=%.1f proj=%.1f tail=%.1f n(u=%d b=%d pr=%d pa=%d)%n",
                    _tot, (_pa - _p0) / 1e6, (_pb - _pa) / 1e6, (_pc - _pb) / 1e6, (_pd - _pc) / 1e6, (_pe - _pd) / 1e6,
                    units.size(), buildings.size(), projectiles.size(), particles.size());
                System.out.flush();
            }
        }
        units.removeIf(u -> u.dead);
        buildings.removeIf(b -> b.dead);
        selected.removeIf(s -> s.dead());

        if (FX_TEST) {
            fxTick++;
            for (int i = 0; i < 8; i++) {
                particles.add(particlePool.obtain().init(
                    Math.random() * Model.MAP, Math.random() * Model.MAP, 0xE88A4A));
            }
            if (fxTick % 10 == 0) {
                projectiles.add(projectilePool.obtain().init(
                    Math.random() * Model.MAP, Math.random() * Model.MAP, null, "mg_heavy", 0, 0));
            }
        }

        checkEnd();
    }

    /** 支援机光环：范围内友方地面单位回血并提升攻击力；每帧先复位增益再叠加。 */
    private void applySupportAura(double dt) {
        for (int ui = 0; ui < units.size(); ui++) units.get(ui).buffMul = 1.0;
        for (int si = 0; si < units.size(); si++) {
            Model.Unit s = units.get(si);
            if (s.dead || !s.support) continue;
            Model.UnitDef sd = Model.UNITS.get(s.type);
            if (sd == null || sd.auraRadius <= 0) continue;
            double r = sd.auraRadius * Model.TILE;
            for (int ai = 0; ai < units.size(); ai++) {
                Model.Unit a = units.get(ai);
                if (a.dead || a.side != s.side) continue;
                if (a.role.equals("ship")) continue;
                if (a.alt > 0 && !a.landed) continue;
                if (Math.hypot(a.x - s.x, a.y - s.y) > r) continue;
                if (sd.healRate > 0) a.hp = Math.min(a.maxHp, a.hp + sd.healRate * dt);
                if (sd.buffMul > 0) a.buffMul = 1.0 + sd.buffMul;
            }
        }
    }

    private double damageEffects(double x,double y,float lift,double health,boolean heavy) {
        boolean burning=health<Model.DAMAGE_FIRE_HP;
        boolean severe=health<Model.DAMAGE_STRUCTURE_HP;
        int col = severe ? 0xFF2E2B28 : 0xFF6F675B;
        Model.Particle smoke = fx(heavy ? "damage_smoke_heavy" : "damage_smoke", x, y,
           (Math.random() - .5) * 10, -6 - Math.random() * 8, lift,
           (severe ? .55f : .38f) + (float) Math.random() * .30f, 0f, .65f,
           heavy ? 1.55 + Math.random() * .65 : severe ? 1.15 + Math.random() * .5 : .82 + Math.random() * .4,
           col, heavy ? 1.45f + (float) Math.random() * .35f : severe ? 1.0f : .72f);
        smoke.seed = (float) Math.random();
        if (burning) {
            int fn = heavy ? 2 : 1;
            for (int i = 0; i < fn && particles.size() < FX_SOFT_CAP; i++) {
                Model.Particle flame = fx(heavy ? "damage_flame_heavy" : "damage_flame",
                   x + (Math.random() - .5) * 10, y + (Math.random() - .5) * 6,
                   (Math.random() - .5) * 6, -2, lift + (float) Math.random() * .12f,
                   .20f + (float) Math.random() * .25f, 0f, 0f,
                   heavy ? .30 + Math.random() * .16 : .22 + Math.random() * .13,
                   0xFFE8833D, heavy ? 1.1f + (float) Math.random() * .35f : .75f + (float) Math.random() * .35f);
                flame.add = 1f; flame.rot = (float) (Math.random() * FX_TAU);
                flame.spin = (float) (Math.random() - .5) * 2f; flame.seed = (float) Math.random();
            }
            if (Math.random() < (heavy ? .58 : .34) && particles.size() < FX_SOFT_CAP) {
                Model.Particle em = fx("ember", x + (Math.random() - .5) * 16, y + (Math.random() - .5) * 8,
                   (Math.random() - .5) * 28, -18 - Math.random() * 18, lift + .05f,
                   .9f + (float) Math.random() * 1.3f, 2.4f, .7f, .55 + Math.random() * .55,
                   0xFFFFB45A, 1.0f + (float) Math.random() * .5f);
                em.add = 1f;
            }
            if (severe && Math.random() < .35 && particles.size() < FX_SOFT_CAP) {
                fx("black_smoke", x + (Math.random() - .5) * 10, y + (Math.random() - .5) * 6,
                   (Math.random() - .5) * 8, -8 - Math.random() * 8, lift + .1f,
                   .55f + (float) Math.random() * .5f, 0f, .8f, 1.4 + Math.random() * .9,
                   0xFF1F1B18, heavy ? 1.35f : .95f);
            }
        }
        return burning ? (heavy ? .16 : .19) : severe ? (heavy ? .21 : .25) : .42;
    }

    private static final double PROD_SLOW = 0.5;   // 缺电时生产速度倍率
    private static final double REPAIR_COST = 1.0; // 维修每秒消耗金币
    private static final double REPAIR_HP = 1.0;   // 维修每秒回血量（慢速）
    private static final double SELL_REFUND = 0.5; // 出售退款比例

    private void updateBuilding(Model.Building b, double dt) {
        if (b.dead || time < b.disabledUntil) return;
        if (b.side == Model.SIDE_NEUTRAL || Model.isCivilBuilding(b.type)) return; // 平民建筑不参与生产/维修/升级/反击
        boolean out = blackout(b.side);
        if (b.type.equals("resource")) { grain[b.side] += 6 * dt; funds[b.side] += 4 * dt; }
        if (b.repairing && b.hp < b.maxHp) {
            if (funds[b.side] >= REPAIR_COST) {
                funds[b.side] -= REPAIR_COST * dt;
                b.hp = Math.min(b.maxHp, b.hp + REPAIR_HP * dt);
            } else {
                b.repairing = false;
            }
            if (b.hp >= b.maxHp) b.repairing = false;
        }
        if (b.upgrading) {
            b.upgradeTimer -= dt;
            if (b.upgradeTimer <= 0) {
                b.upgrading = false;
                b.upgradeCompleted = time;
                if (b.type.equals("hq")) {
                    if (b.side == P) { hqLevelP++; evNewOptions++; evNewOptionsType = b.type; } else hqLevelE++;
                    b.level = hqLevel(b.side);
                    if (b.side == P) popCap = POP_CAP[Math.min(4, hqLevelP)];
                } else {
                    b.level = Math.min(3, b.level + 1);
                    if (b.side == P) { evNewUnits++; evNewUnitsType = b.type; }
                }
            }
        } else if (!b.queue.isEmpty()) {
            Model.QueueItem qi = b.queueItems.get(0);
            if (!qi.paused) {
                qi.progress += dt * (out ? PROD_SLOW : 1.0);
                b.prodTimer = Math.max(0, qi.total - qi.progress);
                if (qi.progress >= qi.total) {
                    String type = b.queue.remove(0);
                    b.queueItems.remove(0);
                    spawnAtDoor(b, type);
                    if (b.side == P) { evUnitReady++; evUnitReadyType = type; evUnitReadyX = b.x(); evUnitReadyY = b.y(); }
                    if (!b.queue.isEmpty()) b.prodTimer = b.queueItems.get(0).total;
                }
            } else {
                b.prodTimer = Math.max(0, qi.total - qi.progress);
            }
        }
        // 缺电时防御塔/防空瘫痪：不索敌、不开火，冷却冻结。
        if (b.weapon != null && !out) {
            b.cd -= dt;
            if (b.target == null || b.target.dead()) b.target = nearestEnemy(b, b.range * Model.TILE);
            if (b.target != null && b.cd <= 0 && dist(b, b.target) <= b.range * Model.TILE) {
                evShot++;
                evShotWeapon = b.weapon;
                evShotRole = "building";
                evShotX = b.x();
                evShotY = b.y();
                Model.Projectile bp = projectilePool.obtain().init(b.x(), b.y(), b.target, b.weapon, 12, 0);
                bp.side = b.side; bp.alt = 0;
                projectiles.add(bp);
                b.turretFacing = Math.atan2(b.target.y() - b.y(), b.target.x() - b.x());
                spawnBuildingGunFx(b);
                b.cd = 0.8;
            }
        }
    }

    private void updateMineral(double dt) {
        for (int side = 0; side < 2; side++) {
            boolean near = false;
            for (int ni = 0; ni < mineralNodes.length; ni++) {
                int[] n = mineralNodes[ni];
                for (int bi = 0; bi < buildings.size(); bi++) {
                    Model.Building b = buildings.get(bi);
                    if (b.side != side || b.dead) continue;
                    double bcx = b.tx + b.w / 2.0, bcy = b.ty + b.h / 2.0;
                    if (Math.hypot(bcx - n[0], bcy - n[1]) <= 5) { near = true; break; }
                }
                if (near) break;
            }
            if (near) mineral[side] += 2 * dt;
        }
    }

    /** 粮草争夺点：与矿产同规则，据点 5 格内每秒 +2 粮草（自定义地图的 grain 节点）。 */
    private void updateGrainNodes(double dt) {
        if (grainNodes == null || grainNodes.length == 0) return;
        for (int s = 0; s < 2; s++) {
            boolean near = false;
            for (int ni = 0; ni < grainNodes.length; ni++) {
                int[] n = grainNodes[ni];
                for (int bi = 0; bi < buildings.size(); bi++) {
                    Model.Building b = buildings.get(bi);
                    if (b.side != s || b.dead) continue;
                    double bcx = b.tx + b.w / 2.0, bcy = b.ty + b.h / 2.0;
                    if (Math.hypot(bcx - n[0], bcy - n[1]) <= 5) { near = true; break; }
                }
                if (near) break;
            }
            if (near) grain[s] += 2 * dt;
        }
    }

    private void updateSuper(double dt) {
        for (int side=0;side<2;side++) {
            Model.Building device=null;
            for (int bi = 0; bi < buildings.size(); bi++) {
                Model.Building b = buildings.get(bi);
                if (b.side==side && !b.dead && b.type.equals("superweapon")) { device=b; break; }
            }
            if (device==null) {
                superCharge[side]=0;
                superReady[side]=false;
            } else {
                for (int si = 0; si < units.size(); si++) {
                    Model.Unit scout = units.get(si);
                    if (!scout.dead && scout.side!=side && dist(scout,device)<=(scout.alt>0 ? 7 : 4)*Model.TILE) {
                        superSeen[1-side]=true;
                        break;
                    }
                }
                if (!superFired[side] && !blackout(side) && time-device.constructionStarted>=2.1) {
                    superCharge[side]=Math.min(SUPER_CHARGE,superCharge[side]+dt);
                    superReady[side]=superCharge[side]>=SUPER_CHARGE;
                }
            }
            if (remainingWaves[side]>0 && time>=impactTime[side]) {
                fireSuperAt(side,impactX[side],impactY[side]);
                remainingWaves[side]--;
                impactTime[side]=time+.85;
            }
        }
    }

    public boolean hasSuper(int side) { return hasBuilding(side,"superweapon"); }
    public double superRemain(int side) { return Math.max(0,SUPER_CHARGE-superCharge[side]); }
    public boolean canTriggerSuper(int side) {
        return hasSuper(side) && superReady[side] && !superFired[side] && grain[side]>=SUPER_GRAIN
            && mineral[side]>=SUPER_MINERAL && powerAvailable(side)>=SUPER_POWER;
    }

    public boolean triggerSuper(int side,double wx,double wy) {
        if (!canTriggerSuper(side) || !Double.isFinite(wx) || !Double.isFinite(wy)
            || wx<0 || wy<0 || wx>=Model.WORLD || wy>=Model.WORLD) return false;
        grain[side]-=SUPER_GRAIN;
        mineral[side]-=SUPER_MINERAL;
        impactX[side]=wx;
        impactY[side]=wy;
        impactTime[side]=time+SUPER_NOTICE;
        remainingWaves[side]=superType[side].equals("artillery") ? 3 : 1;
        superFired[side]=true;
        superReady[side]=false;
        return true;
    }

    private void fireSuperAt(int side,double ax,double ay) {
        int enemy=1-side;
        boolean sapper=superType[side].equals("sapper");
        double radius=(sapper ? 3 : 4)*Model.TILE;
        if (!sapper) for (Model.Unit u:units) {
            if (u.side==enemy && !u.dead && (u.alt==0 || u.landed)
                && Math.hypot(u.x-ax,u.y-ay)<=radius) {
                u.damage(computeDamage("bomb",u.armor(),u.armor>=3 ? 24 : 42));
            }
        }
        for (Model.Building b:buildings) {
            if (b.side!=enemy || b.dead || Math.hypot(b.x()-ax,b.y()-ay)>radius) continue;
            if (sapper) b.disabledUntil=Math.max(b.disabledUntil,time+8);
            b.damage(Math.min(b.maxHp*.12,sapper ? 72 : 36));
        }
        spawnGroundExplosion(ax, ay, 1.25f, true, true, false);
    }

    static final int PAD_CAPACITY = 4;
    /** 停机位距坪心的偏移（世界像素）：停机坪 4×4 格、模型视觉宽 6.34 世界单位（≈127px，半宽 63px），
     *  机位从 ±41 收到 ±25 让四架飞机整体向中心靠拢，机头仍朝坪心内八字且机翼不越出停机坪。 */
    static final int APRON_SLOT_OFFSET = 25;

    double[] parkingPosition(Model.Building b, int i) {
        if (b.type.equals("airfield")) return new double[]{b.x() + (i - 1.5) * 42, b.y() + 40};
        return new double[]{b.x() + (i % 2 == 0 ? -APRON_SLOT_OFFSET : APRON_SLOT_OFFSET),
            b.y() + (i / 2 == 0 ? -APRON_SLOT_OFFSET : APRON_SLOT_OFFSET)};
    }

    /** 为本机在目标建筑上找一个空机位：停机坪 2×2 排开；机场机位摆到建筑外侧，互不堆叠。 */
    /** 槽位是否被“真停在那里”的飞机占住：绑定但外出执行任务的不算占用，避免有空位却判满。 */
    private boolean slotOccupied(Model.Building b, double sx, double sy, Model.Unit self) {
        for (Model.Unit v : units) {
            if (v.dead || v == self || v.side != b.side) continue;
            if (!(v.landed || v.returning)) continue;
            if (Math.hypot(v.x - sx, v.y - sy) < 20
                || v.landTarget == b && Math.hypot(v.padX - sx, v.padY - sy) < 20) return true;
        }
        return false;
    }

    private double[] padSlot(Model.Building b, Model.Unit u) {
        // 1) 优先回自己的原机位；那格被别的飞机真占了才让位。
        if (u.homePad == b && u.homePadX != 0
                && !slotOccupied(b, u.homePadX, u.homePadY, u)) return new double[]{u.homePadX, u.homePadY};
        // 2) 本坪任意空槽。
        for (int i = 0; i < PAD_CAPACITY; i++) {
            double[] slot = parkingPosition(b, i);
            if (!slotOccupied(b, slot[0], slot[1], u)) return slot;
        }
        return null;
    }

    /** 落地：贴到分配好的槽位并记下机位；机头转向坪中心（内八字停放）。 */
    private void settlePad(Model.Unit u, Model.Building b, double[] slot) {
        u.x = slot[0]; u.y = slot[1]; u.padX = slot[0]; u.padY = slot[1];
        u.homePad = b; u.homePadX = slot[0]; u.homePadY = slot[1];
        u.firstSortie = false;
        u.facing = Math.atan2(b.y() - slot[1], b.x() - slot[0]); // 机头转向坪中心（内八字停放）
    }
    // ---- 电力容量池：单位不耗电，仅建筑耗电；电厂单座 +40 总容量 ----
    public int powerCapacity(int side) {
        int c = 0;
        for (int bi = 0; bi < buildings.size(); bi++) {
            Model.Building b = buildings.get(bi);
            if (b.side == side && !b.dead && b.type.equals("power")) c += 40;
        }
        return c;
    }

    public int powerUsage(int side) {
        int u = 0;
        for (int bi = 0; bi < buildings.size(); bi++) {
            Model.Building b = buildings.get(bi);
            if (b.side == side && !b.dead) u += Model.BUILDINGS.get(b.type).powerCost;
        }
        return u;
    }

    public int powerAvailable(int side) { return powerCapacity(side) - powerUsage(side); }

    /** 缺电（过载）：已建建筑耗电超过总容量。此时防御设施瘫痪、生产减速。 */
    public boolean blackout(int side) { return powerUsage(side) > powerCapacity(side); }

    public boolean apronAvailable(int side) { return apronFree(side); }

    private int warplaneCount(int side) {
        int n = 0;
        for (Model.Unit u : units)
            if (!u.dead && u.side == side && (u.role.equals("fighter") || u.role.equals("bomber"))) n++;
        return n;
    }

    private boolean apronFree(int side) {
        int cap = PAD_CAPACITY * countOf(side, "apron");
        int used = warplaneCount(side);
        // 排队待出厂的战轰同样预留机位：配额与坪位一一对应，避免队列超订后无位可停。
        for (Model.Building b : buildings) {
            if (b.side != side || b.dead) continue;
            for (Model.QueueItem qi : b.queueItems) {
                Model.UnitDef d = Model.UNITS.get(qi.type);
                if (d != null && d.alt > 0
                        && (d.role.equals("fighter") || d.role.equals("bomber"))) used++;
            }
        }
        return used < cap;
    }

    // 战斗机/轰炸机停己方停机坪；侦察机/直升机为会飞的陆战单位，不找坪、不回场。
    private Model.Building parkTarget(Model.Unit u) {
        if (!(u.role.equals("fighter") || u.role.equals("bomber"))) return null;
        // 优先返回持久绑定的原停机坪；该坪暂时满员则保留绑定，先落别处。
        if (u.homePad != null) {
            if (!u.homePad.dead && u.homePad.side == u.side && u.homePad.type.equals("apron")) {
                if (padSlot(u.homePad, u) != null) return u.homePad;
            } else {
                u.homePad = null;
                u.homePadX = 0; u.homePadY = 0;
            }
        }
        if (u.landTarget != null) {
            if (!u.landTarget.dead && u.landTarget.side == u.side
                    && u.landTarget.type.equals("apron") && padSlot(u.landTarget, u) != null) return u.landTarget;
            u.landTarget = null;
        }
        return nearestFreeApron(u.side, u);
    }

    /** 就近找有空位的停机坪（每座上限 4 架）；优先与同类战机同坪归集。 */
    private Model.Building nearestFreeApron(int side, Model.Unit u) {
        Model.Building best = null; double bd = 1e18;
        for (Model.Building b : buildings) {
            if (b.side != side || b.dead || !b.type.equals("apron")) continue;
            if (padSlot(b, u) == null) continue;
            boolean sameType = false;
            for (Model.Unit v : units) {
                if (v.dead || v.side != side || !v.role.equals(u.role)) continue;
                if (v.homePad == b || ((v.landed || v.returning) && Math.hypot(v.x - b.x(), v.y - b.y()) < 28)) { sameType = true; break; }
            }
            double d = Math.hypot(b.x() - u.x, b.y() - u.y) - (sameType ? 60 : 0);
            if (d < bd) { bd = d; best = b; }
        }
        return best;
    }
    /** 停机坪进近：直线逼近 + 末段减速；步长不超过剩余距离，保证一定能收进停靠圈。 */
    private void approachPad(Model.Unit u, double wx, double wy, double dt) {
        wx = clampMap(wx); wy = clampMap(wy);
        double dx = wx - u.x, dy = wy - u.y, d = Math.hypot(dx, dy);
        if (d < 2) return;
        double sp = Math.min(u.speed, Math.max(26, d * 2.4));
        double step = Math.min(d, sp * dt);
        u.x += dx / d * step;
        u.y += dy / d * step;
        u.facing = Math.atan2(dy, dx);
    }

    private void flyStraight(Model.Unit u, double wx, double wy, double dt) {
        double dx = wx - u.x, dy = wy - u.y, d = Math.hypot(dx, dy);
        if (d < 4) return;
        double step = u.speed * dt;
        u.x += dx / d * step; u.y += dy / d * step;
        u.facing = Math.atan2(dy, dx);
    }

    /** 油尽 / 无坪可降：空中坠毁。 */
    private void crashInAir(Model.Unit u) {
        selected.remove(u);
        u.hp = 0; u.dead = true; u.selected = false;
        spawnAirExplosion(u.x, u.y, groundHeight(u.x, u.y) + Model.altLift3d(u.alt), 1.22f, false);
    }

    private void updateUnit(Model.Unit u, double dt) {
        if (u.dead) return;
        if (u.burning) { updateBurning(u, dt); return; }
        if (u.dockExitDur > 0.0) {
            updateDockExit(u, dt);
            if (u.dockExitDur > 0.0) return;
        }
        u.cd -= dt;
        if (u.aiDecideT > 0) u.aiDecideT -= dt;
        if (u.aiPlanCd > 0) u.aiPlanCd -= dt;
        if (u.targetLockT < 60) u.targetLockT += dt;
        u.recoil = Math.max(0, u.recoil - dt * Model.recoilDecay(u.weapon));
        if (u.fireHold > 0f) u.fireHold = Math.max(0f, u.fireHold - (float)dt);
        if (u.target != null && !u.target.dead()) {
            double ta = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
            slewTurretToward(u, ta, dt);
        } else {
            clampTurretArc(u);
        }

        if (u.landed) {
            boolean padAlive = false;
            for (Model.Building b : buildings) {
                if (onPadOf(u, b)) { padAlive = true; break; }
            }
            if (!padAlive) {
                if ("bomber".equals(u.role)) { crashInAir(u); return; }
                launchFromPad(u);
                return;
            }
            u.fuel = Math.min(u.maxFuel, u.fuel + 20 * dt);
            Model.UnitDef ld = Model.UNITS.get(u.type);
            if (ld != null && !Double.isInfinite(ld.ammo) && u.ammo < ld.ammo) u.ammo = Math.min(ld.ammo, u.ammo + 2 * dt);
            return;
        }

        if (u.alt > 0 && !Double.isInfinite(u.maxFuel)) {
            u.fuel = Math.max(0, u.fuel - dt);
            if (u.fuel <= 0) {
                if (parkTarget(u) == null) { crashInAir(u); return; }
                u.returning = true; // 0 油才触发返航；返航途中不再二次判定坠毁
            }
        }
        if (u.returning) {
            Model.Building ap = parkTarget(u);
            if (ap == null) {
                // 返航时找不到可停靠的停机坪：空中自毁。
                crashInAir(u);
                return;
            }
            double[] slot = padSlot(ap, u);
            if (slot != null) {
                u.padWait = 0;
                approachPad(u, slot[0], slot[1], dt);
                clampUnit(u);
                if (Math.hypot(u.x - slot[0], u.y - slot[1]) < 12) {
                    settlePad(u, ap, slot);
                    u.landed = true; u.returning = false; u.target = null;
                    u.path = new ArrayList<>(); u.landTarget = null; u.padWait = 0;
                    if ("bomber".equals(u.role)) u.bombRun = false;
                }
            } else {
                // 四个机位都被真机占着：在坪上空盘旋等位；油尽撑不住宽限就坠毁。
                u.padWait += dt;
                approachPad(u, ap.x(), ap.y(), dt);
                clampUnit(u);
                if (u.fuel <= 0 && u.padWait > 3) { crashInAir(u); return; }
            }
            return;
        }

        if (u.target != null && u.target.dead()) {
            if (u.target == u.orderedAttackTarget) u.orderedAttackTarget = null;
            setUnitTarget(u, null);
            u.airState = 0; u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        }

        if (u.alt > 0) {
            // 有手动移动路径时不自动索敌，避免移动指令被就近接敌覆盖（拉不动）。
            if (u.target == null && !u.hasDest && (u.path == null || u.path.isEmpty())
                    && !"bomber".equals(u.role) && !u.firstSortie && !u.support && !u.hold
                    && u.aiDecideT <= 0) {
                u.aiDecideT = 0.22;
                Model.Target cand = nearestEnemy(u, Math.max(8 * Model.TILE, u.range + 2 * Model.TILE));
                if (cand != null) setUnitTarget(u, cand);
            }
            updateAir(u, dt);
            clampUnit(u);
        } else {
            boolean artyBusy = Model.isArtilleryUnit(u) && updateArtillery(u, dt);
            if (!artyBusy) updateGroundCombat(u, dt);
            if (!artyBusy && u.target == null && u.patrolling && (u.path == null || u.path.isEmpty())) {
                double wx = u.patrolLeg == 0 ? u.px1 : u.px2;
                double wy = u.patrolLeg == 0 ? u.py1 : u.py2;
                if (Math.hypot(wx - u.x, wy - u.y) < 12) u.patrolLeg = 1 - u.patrolLeg;
                else routeTo(u, wx, wy);
            }
            if (!artyBusy && u.path != null && !u.path.isEmpty()) {
                // 到位容差按单位半径算。原来收尾是 2.4px，比单位半径（步兵 7px）小得多，
                // 每个人都要钻到同一个点才肯停，于是互相顶着永远走不完——这是「顶人走」的第二个原因。
                double arriveR = Math.max(3.0, collideRadius(u) * 0.85);
                // 沿途按“通过半径”切段：中间路径点不收油，只有最后一段才刹车。
                while (!u.path.isEmpty()) {
                    int[] wp = u.path.get(0);
                    double wx = wp[0] * Model.TILE + Model.TILE / 2.0, wy = wp[1] * Model.TILE + Model.TILE / 2.0;
                    double d = Math.hypot(wx - u.x, wy - u.y);
                    boolean last = u.path.size() == 1;
                    if (d <= (last ? arriveR : passRadius(u))) {
                        u.path.remove(0);
                        // 还有精确落点要收尾时保留车速，避免在格心先刹停、再起步挪半格。
                        if (last && !u.hasDest) u.curSpeed = 0;
                        continue; // 同帧接上下一段，避免“停一帧再起步”
                    }
                    driveGround(u, wx, wy, dt, last);
                    break;
                }
            }
            else if (!artyBusy && u.hasDest) {
                double dd = Math.hypot(u.destX - u.x, u.destY - u.y);
                if (dd < Math.max(3.0, collideRadius(u) * 0.85)) { u.hasDest = false; u.curSpeed = 0; }
                else driveGround(u, u.destX, u.destY, dt, true);
            }
            if (!artyBusy) updateNavProgress(u, dt);
            if ((u.path == null || u.path.isEmpty()) && !u.hasDest) {
                u.movingOrder = false;
                if (u.aiState == Model.Unit.AI_RETREAT) {
                    u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
                }
                if (u.target == null || u.target.dead()) {
                    u.leashX = u.x; u.leashY = u.y; u.leashInit = true;
                    if (u.aiState != Model.Unit.AI_IDLE) { u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; }
                }
            }
        }
        // 多武器副槽独立更新（同轴机枪 / 舰炮副炮 / 防空炮）；舰船同时记录尾流采样环
        updateAuxWeapons(u, dt);
        if ("ship".equals(u.role)) updateShipWake(u, dt);
        // 尾气/尾迹：飞机留在尾部缓衰粒子；船舰尾流改为两侧推开式 V 形白沫带（见 updateShipWake / MainApp.drawShipWakes）
        u.exhaustT -= dt;
        if (u.exhaustT <= 0) {
            double rx = u.x - Math.cos(u.facing) * 12, ry = u.y - Math.sin(u.facing) * 12;
            if (u.alt > 0 && !u.landed) {
                Model.Particle tr = particlePool.obtain().init(rx, ry, u.role.equals("heli") ? 0xB8B0A0 : 0xC9C4B8, "trail");
                tr.h3 = Model.altLift3d(u.alt);
                tr.vx = -Math.cos(u.facing) * 8; tr.vy = -Math.sin(u.facing) * 8;
                particles.add(tr);
                u.exhaustT = 0.12;
            } else {
                u.exhaustT = 0.25;
            }
        }

        u.x = Math.max(Model.TILE / 2.0, Math.min(Model.WORLD - Model.TILE / 2.0, u.x));
        u.y = Math.max(Model.TILE / 2.0, Math.min(Model.WORLD - Model.TILE / 2.0, u.y));
    }

    /** 船尾位置（像素）：沿船身朝向向后偏移半个船身。 */
    public double shipSternOffset(Model.Unit u) {
        if (u == null) return 20.0;
        // 优先用渲染层按真实模型包围盒写回的半长，让尾流从船尾而不是船身中段开始
        if (u.wakeHL > 1.0) return Math.max(12.0, Math.min(95.0, u.wakeHL * 0.86));
        return Math.max(16.0, Math.min(34.0, 12.0 + u.size * 1.05));
    }

    /** 舰船尾流采样：每 ~0.065s 记录一个船尾点（固定环缓冲，零分配）；停船后旧样本由渲染层按时间淡出。 */
    private void updateShipWake(Model.Unit u, double dt) {
        if (u.wakeX == null) return;
        u.wakeAcc -= dt;
        if (u.wakeAcc > 0) return;
        u.wakeAcc = 0.035;
        if (u.curSpeed < 2.0) return;
        double hl = shipSternOffset(u);
        int i = u.wakeHead;
        u.wakeX[i] = u.x - Math.cos(u.facing) * hl;
        u.wakeY[i] = u.y - Math.sin(u.facing) * hl;
        u.wakeF[i] = u.facing;
        u.wakeT[i] = time;
        u.wakeS[i] = (float) Math.min(1.0, u.curSpeed / Math.max(1.0, u.speed));
        u.wakeHead = (i + 1) % u.wakeX.length;
        if (u.wakeN < u.wakeX.length) u.wakeN++;
    }

    /** 战斗 AI P0：清掉未走完的交战/横移路径，避免贴脸后还沿着旧路径冲过头。 */
    private void stopCombatMove(Model.Unit u) {
        if (u.path != null) u.path.clear();
        u.hasDest = false;
        u.curSpeed = 0;
        u.navStuckT = 0; u.navStuckCount = 0; u.navKickT = 0;
    }

    /** 残血脱离：向远离目标方向后撤 4 格，停火直到到达/超时。 */
    private void startRetreat(Model.Unit u, Model.Target t) {
        double dx = u.x - t.x(), dy = u.y - t.y();
        double L = Math.hypot(dx, dy);
        if (L < 0.01) {
            double en = u.orderedAttackTarget != null ? Math.atan2(u.orderedAttackTarget.y() - u.y, u.orderedAttackTarget.x() - u.x) : u.facing + Math.PI;
            dx = -Math.cos(en); dy = -Math.sin(en); L = 1.0;
        }
        double backTiles = backlineUnit(u) ? 3.5 : (frontlineUnit(u) ? 5.0 : 4.0);
        double rx = clampMap(u.x + dx / L * backTiles * Model.TILE);
        double ry = clampMap(u.y + dy / L * backTiles * Model.TILE);
        setUnitTarget(u, null);
        u.orderedAttackTarget = null;
        routeTo(u, rx, ry);
        u.aiState = Model.Unit.AI_RETREAT;
        u.aiStateT = 4.0;
        u.aiPlanCd = 0;
        u.leashInit = false;
    }

    // ================= 炮兵：单兵携行 / 原地部署 / 区域轰炸 / 弹药补给 =================
    /** 是否处于我方指挥中心或兵营的快速补给范围（兵营旁快补，野外慢补）。 */
    public boolean nearFriendlyHq(Model.Unit u) {
        if (u == null) return false;
        for (int i = 0; i < buildings.size(); i++) {
            Model.Building b = buildings.get(i);
            if (b.dead || b.side != u.side) continue;
            boolean barracks = "barracks".equals(b.type);
            if (!"hq".equals(b.type) && !barracks) continue;
            double r = (barracks ? 3.9 : 4.2) * Model.TILE;
            if (Math.hypot(u.x - b.x(), u.y - b.y()) <= r + Math.max(b.w, b.h) * Model.TILE * 0.15) return true;
        }
        return false;
    }

    /** 区域轰炸射程（像素）：基础射程 × 部署增强倍率。 */
    public double artilleryBarrageMaxRange(Model.Unit u) {
        Model.UnitDef d = Model.artilleryDef(u);
        if (d == null) return 0;
        return d.range * Model.TILE * Model.artilleryRangeMul(u);
    }

    /** 切换部署/收起：原地架炮（前摇）→ 射程增强；已部署再按一次收起背包。 */
    public boolean toggleArtilleryDeploy(Model.Unit u) {
        if (u == null || u.dead || !Model.isArtilleryUnit(u)) return false;
        if (u.artyBarrage || u.artyDeploying || u.artyUndeploying) return false;
        if (u.artyDeployed) {
            // 收起不再瞬移回携行态：播放耗时「收炮架」过渡，结束后才解除原地锁定
            u.artyUndeploying = true; u.artyUndeployT = 0;
            u.artyPendingResupply = false;
            stopCombatMove(u);
            u.patrolling = false; u.movingOrder = false;
            u.orderedAttackTarget = null; setUnitTarget(u, null);
            u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
            return true;
        }
        u.artyReturningSupply = false; u.artyBarrage = false; u.artyDeployed = false;
        u.artyUndeploying = false; u.artyUndeployT = 0; u.artyPendingResupply = false;
        u.artyDeploying = true; u.artyDeployT = 0; u.artySetupPuffed = false;
        u.orderedAttackTarget = null; setUnitTarget(u, null);
        stopCombatMove(u);
        u.patrolling = false; u.movingOrder = false;
        u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        u.artyResupplyDelay = 0;
        return true;
    }

    /** 下达区域轰炸：原地展开炮架（前摇）→ 射程增强 → 向目标落区逐发倾泻剩余炮弹。 */
    public boolean commandArtilleryBarrage(Model.Unit u, double tx, double ty) {
        if (u == null || u.dead || !Model.isArtilleryUnit(u) || u.artyBarrage) return false;
        if (u.artyDeploying && !u.artyBarrage) return false; // 手动架炮前摇中，先完成部署
        if (u.artyUndeploying) return false; // 正在收炮架，等收完再下达
        if (u.ammo < 1.0) return false;
        double cx = clampMap(tx), cy = clampMap(ty);
        double maxR = artilleryBarrageMaxRange(u);
        if (Math.hypot(cx - u.x, cy - u.y) > maxR + 1.0) return false;
        u.artyDeploying = !u.artyDeployed;
        u.artyDeployT = 0; u.artySetupPuffed = false;
        u.artyBarrage = true;
        u.artyBarrageX = cx; u.artyBarrageY = cy;
        u.artyBarrageShots = 0; u.artyBarrageCd = 0;
        u.artyReturningSupply = false; u.artyRechargeAcc = 0; u.artyResupplyDelay = 0;
        u.cd = 0; u.patrolling = false; u.movingOrder = false;
        u.orderedAttackTarget = null; setUnitTarget(u, null);
        stopCombatMove(u);
        u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        double ang = Math.atan2(cy - u.y, cx - u.x);
        u.turretFacing = ang;
        if (Model.fireArcHalfRad(u) <= 0) u.facing = ang;
        if (System.getenv("FH_DEBUG_ARTY") != null) {
            System.out.println("[ARTY] barrage id=" + u.id + " deployed=" + u.artyDeployed
                + " ammo=" + u.ammo + " maxRangeTiles=" + (maxR / Model.TILE));
        }
        return true;
    }

    /** 主动回指挥中心/兵营补给：走到最近补给点旁停下，进入快速补给；满弹后恢复待命。 */
    public boolean commandArtilleryResupply(Model.Unit u) {
        if (u == null || u.dead || !Model.isArtilleryUnit(u)) return false;
        Model.Building hq = null;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < buildings.size(); i++) {
            Model.Building b = buildings.get(i);
            if (b.dead || b.side != u.side) continue;
            if (!"hq".equals(b.type) && !"barracks".equals(b.type)) continue;
            double d = Math.hypot(u.x - b.x(), u.y - b.y());
            if (d < best) { best = d; hq = b; }
        }
        if (hq == null) return false;
        // 已架炮/轰炸中/展开中：先走「收炮架」过渡，收完自动继续回补给点，不再瞬移
        if (u.artyUndeploying) { u.artyPendingResupply = true; u.artyReturningSupply = true; return true; }
        if (u.artyDeployed || u.artyDeploying) {
            boolean wasDeployed = u.artyDeployed;
            u.artyBarrage = false; u.artyDeploying = false; u.artyDeployT = 0;
            u.artyBarrageShots = 0; u.artyBarrageCd = 0;
            if (wasDeployed) {
                Model.artilleryEnterDeployed(u);
                u.artyUndeploying = true; u.artyUndeployT = 0;
                u.artyPendingResupply = true; u.artyReturningSupply = true;
                stopCombatMove(u);
                u.orderedAttackTarget = null; setUnitTarget(u, null);
                u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
                return true;
            }
            Model.artilleryEnterCarry(u);
        }
        u.artyPendingResupply = false;
        u.artyReturningSupply = true;
        u.artyDeployT = 0;
        int cap = Model.artilleryCapacity(u);
        if (u.ammo >= cap) { u.artyReturningSupply = false; return true; }
        if (nearFriendlyHq(u)) {
            stopCombatMove(u);
            return true;
        }
        double side = hq.w >= hq.h ? hq.h * 0.5 + 2.1 : 0.0;
        double stand = 2.35 * Model.TILE + Math.max(hq.w, hq.h) * Model.TILE * 0.5;
        double sx = hq.x(), sy = hq.y();
        double dx = u.x - sx, dy = u.y - sy;
        double L = Math.hypot(dx, dy);
        if (L < 0.01) { dx = 1; dy = 0; L = 1; }
        double gx = clampMap(sx + dx / L * stand);
        double gy = clampMap(sy + dy / L * stand);
        routeTo(u, gx, gy);
        u.movingOrder = true; u.patrolling = false;
        u.orderedAttackTarget = null; setUnitTarget(u, null);
        u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        return true;
    }

    /** 打断区域轰炸/收起炮架：还原携行面板（背炮+手枪），已打出的炮弹不退回。 */
    public void cancelArtilleryBarrage(Model.Unit u) {
        if (u == null) return;
        boolean had = u.artyBarrage || u.artyDeployed || u.artyDeploying || u.artyUndeploying;
        u.artyBarrage = false; u.artyDeployed = false; u.artyDeploying = false; u.artyDeployT = 0;
        u.artyUndeploying = false; u.artyUndeployT = 0; u.artyPendingResupply = false;
        u.artyBarrageShots = 0; u.artyBarrageCd = 0;
        if (had && Model.isArtilleryUnit(u)) Model.artilleryEnterCarry(u);
        if (System.getenv("FH_DEBUG_ARTY") != null && had) {
            System.out.println("[ARTY] cancel id=" + u.id + " baseRangeTiles=" + (Model.artilleryDef(u) == null ? -1 : Model.artilleryDef(u).range));
        }
    }

    private void endArtilleryBarrage(Model.Unit u) {
        // 齐射打完：保持架炮状态，弹药缓慢补充；玩家可点「收起」或直接给移动令撤炮
        u.artyBarrage = false; u.artyDeploying = false; u.artyDeployT = 0;
        u.artyBarrageShots = 0; u.artyBarrageCd = 0; u.cd = 0;
        u.artyRechargeAcc = 0; u.artyResupplyDelay = 1.5;
        if (u.artyDeployed) Model.artilleryEnterDeployed(u);
        else Model.artilleryEnterCarry(u);
        if (System.getenv("FH_DEBUG_ARTY") != null) {
            System.out.println("[ARTY] barrage end id=" + u.id + " ammo=" + u.ammo + " deployed=" + u.artyDeployed);
        }
    }

    private void turnArtilleryToward(Model.Unit u, double want, double dt) {
        double diff = wrapAngle(want - u.facing);
        double rate = Model.fireArcHalfRad(u) > 0 ? 0.85 : 4.0;
        u.facing += Math.max(-rate * dt, Math.min(rate * dt, diff));
    }

    private boolean updateArtillery(Model.Unit u, double dt) {
        if (!Model.isArtilleryUnit(u)) return false;
        boolean deployedBusy = u.artyBarrage || u.artyDeployed || u.artyDeploying || u.artyUndeploying;
        if (deployedBusy) {
            // 架炮/展开/收起过渡期间原地锁定：丢弃任何残留移动路径（玩家移动令在入口已被拒绝）
            if ((u.path != null && !u.path.isEmpty()) || u.hasDest || u.movingOrder || u.curSpeed != 0) {
                if (u.path != null) u.path.clear();
                u.hasDest = false; u.movingOrder = false; u.curSpeed = 0;
            }
        }
        boolean nearHq = nearFriendlyHq(u);
        if (u.artyReturningSupply) {
            int cap = Model.artilleryCapacity(u);
            if (u.ammo >= cap) {
                u.artyReturningSupply = false;
            } else if (nearHq) {
                if (u.path != null) u.path.clear();
                u.hasDest = false; u.curSpeed = 0;
            }
        }
        if (u.artyBarrage) {
            u.curSpeed = 0;
            if (u.path != null) u.path.clear();
            u.hasDest = false;
            double ang = Math.atan2(u.artyBarrageY - u.y, u.artyBarrageX - u.x);
            u.turretFacing = ang;
            boolean arcLimited = Model.fireArcHalfRad(u) > 0;
            if (arcLimited) turnArtilleryToward(u, ang, dt);
            else u.facing += wrapAngle(ang - u.facing) * Math.min(1.0, 10.0 * dt);
            boolean aimed = !arcLimited || Math.abs(wrapAngle(ang - u.facing)) <= Math.max(0.07, Model.fireArcHalfRad(u) * 0.25);
            if (!u.artyDeployed) {
                u.artyDeploying = true;
                if (aimed) { u.artyDeployT += dt; maybeArtillerySetupPuff(u); }
                if (u.artyDeployT >= Model.artilleryDeployTime(u)) {
                    u.artyDeployed = true;
                    u.artyDeploying = false;
                    Model.artilleryEnterDeployed(u);
                    u.artyBarrageCd = 0.15;
                    u.artyBarrageShots = Math.max(0, (int) Math.floor(u.ammo + 1e-6));
                    fx("impact_smoke", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + 0.1f, 0.25f, 0f, 1.4f, .5, 0xFF9C917E, .6f);
                    if (System.getenv("FH_DEBUG_ARTY") != null) {
                        System.out.println("[ARTY] deploy done id=" + u.id + " rangeTiles=" + (u.range / Model.TILE) + " ammo=" + u.ammo);
                    }
                }
            } else if (aimed) {
                u.artyBarrageCd -= dt;
                if (u.artyBarrageCd <= 0) {
                    if (u.ammo >= 1.0) {
                        fireArtilleryBarrageShot(u);
                        u.artyBarrageShots = (int) Math.floor(u.ammo + 1e-6);
                        if (u.ammo < 1.0) { endArtilleryBarrage(u); return true; }
                        u.artyBarrageCd = Model.artilleryInterval(u);
                    } else {
                        endArtilleryBarrage(u);
                        return true;
                    }
                }
            }
            return true;
        }
        if (u.artyUndeploying) {
            // 收炮架过渡：炮手折起炮架、归位握把，期间不可移动/开火；到点才切回携行态
            u.curSpeed = 0;
            u.artyUndeployT += dt;
            double foldDur = Math.max(0.6, Model.artilleryDeployTime(u) * 0.85);
            if (u.artyUndeployT >= foldDur) {
                u.artyUndeploying = false; u.artyUndeployT = 0;
                Model.artilleryEnterCarry(u);
                u.artyRechargeAcc = 0; u.artyResupplyDelay = 0.8;
                boolean resup = u.artyPendingResupply;
                u.artyPendingResupply = false;
                if (System.getenv("FH_DEBUG_ARTY") != null) {
                    System.out.println("[ARTY] undeploy done id=" + u.id + " resup=" + resup);
                }
                if (resup) commandArtilleryResupply(u);
            }
            return true;
        }
        if (u.artyDeploying) {
            // 手动架炮前摇：原地蹲下架炮，期间不可移动/开火
            u.curSpeed = 0;
            if (u.path != null) u.path.clear();
            u.hasDest = false;
            u.artyDeployT += dt;
            maybeArtillerySetupPuff(u);
            if (u.artyDeployT >= Model.artilleryDeployTime(u)) {
                u.artyDeployed = true;
                u.artyDeploying = false;
                Model.artilleryEnterDeployed(u);
                u.artyResupplyDelay = 0;
                fx("impact_smoke", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + 0.1f, 0.25f, 0f, 1.4f, .5, 0xFF9C917E, .6f);
                if (System.getenv("FH_DEBUG_ARTY") != null) {
                    System.out.println("[ARTY] manual deploy done id=" + u.id + " rangeTiles=" + (u.range / Model.TILE));
                }
            }
            return true;
        }
        if (u.artyDeployed) {
            // 架炮状态：原地不动，自动炮击射程内目标并缓慢补弹
            u.curSpeed = 0;
            if (u.path != null) u.path.clear();
            u.hasDest = false;
            updateDeployedArtillery(u, dt);
            rechargeArtillery(u, dt);
            return true;
        }
        rechargeArtillery(u, dt);
        if (u.artyReturningSupply && nearHq) {
            if (u.path != null) u.path.clear();
            u.hasDest = false; u.curSpeed = 0;
            return true;
        }
        return false;
    }

    /** 架设到中段（携行模型弯身卸炮→部署模型落位换模）时扬一小团尘土，遮住换模跳变。 */
    private void maybeArtillerySetupPuff(Model.Unit u) {
        if (u == null || u.artySetupPuffed) return;
        double dpt = Model.artilleryDeployTime(u);
        if (u.artyDeployT >= dpt * 0.46) {
            u.artySetupPuffed = true;
            fx("impact_smoke", u.x, u.y, 0, 0, groundHeight(u.x, u.y) + 0.08f, 0.20f, 0f, 1.15f, .42, 0xFF9C917E, .55f);
        }
    }

    /** 部署态原地自动炮击：目标在射程内；受限单位必须先转向对准（sFH18 ±30° 射界）。 */
    private void updateDeployedArtillery(Model.Unit u, double dt) {
        double minR = Math.max(0.0, u.minRange);
        if (u.target != null && u.target.dead()) {
            if (u.target == u.orderedAttackTarget) u.orderedAttackTarget = null;
            setUnitTarget(u, null);
        }
        if (u.orderedAttackTarget != null && !u.orderedAttackTarget.dead()) {
            if (u.target != u.orderedAttackTarget) setUnitTarget(u, u.orderedAttackTarget);
        }
        if (u.target != null) {
            double d = dist(u, u.target);
            if (d > u.range * 1.03 || d < minR) {
                if (u.orderedAttackTarget != u.target) setUnitTarget(u, null);
            }
        }
        if (u.aiDecideT <= 0) {
            u.aiDecideT = 0.20;
            if (u.target == null && u.orderedAttackTarget == null) {
                Model.Target cand = nearestEnemy(u, u.range * 1.02);
                if (cand != null) setUnitTarget(u, cand);
            }
        }
        if (u.ammo < 1.0) return;
        if (u.target == null || u.target.dead()) return;
        double d = dist(u, u.target);
        if (d > u.range || d < minR) return;
        double bearing = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
        u.turretFacing = bearing;
        boolean arcLimited = Model.fireArcHalfRad(u) > 0;
        if (arcLimited) {
            turnArtilleryToward(u, bearing, dt);
            if (Math.abs(wrapAngle(bearing - u.facing)) > Model.fireArcHalfRad(u) * 0.92) return;
        } else {
            u.facing += wrapAngle(bearing - u.facing) * Math.min(1.0, 12.0 * dt);
        }
        if (u.cd <= 0 && u.ammo >= 1.0) fire(u, u.target);
    }

    /** 携行态自卫：背炮行军，只有敌人贴脸进手枪射程才掏枪射击；不追敌、不抢炮。 */
    private void updateCarryCombat(Model.Unit u, double dt) {
        if (u.orderedAttackTarget != null) {
            if (u.orderedAttackTarget.dead()) u.orderedAttackTarget = null;
            else if (u.target != u.orderedAttackTarget) setUnitTarget(u, u.orderedAttackTarget);
        }
        if (u.target != null && u.target.dead()) setUnitTarget(u, null);
        if (u.aiDecideT <= 0) {
            u.aiDecideT = 0.20;
            if (u.target == null) {
                Model.Target cand = nearestEnemy(u, u.range * 1.02);
                if (cand != null) setUnitTarget(u, cand);
            }
        }
        if (u.target == null) return;
        double d = dist(u, u.target);
        if (d > u.range) {
            if (u.orderedAttackTarget != u.target) setUnitTarget(u, null);
            return;
        }
        double bearing = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
        if ((u.path == null || u.path.isEmpty()) && !u.movingOrder) u.facing = bearing;
        if (u.cd <= 0) fire(u, u.target);
    }

    private void fireArtilleryBarrageShot(Model.Unit u) {
        Model.WeaponDef w = Model.WEAPONS.get(u.weapon);
        if (w == null) return;
        double heading = Math.atan2(u.artyBarrageY - u.y, u.artyBarrageX - u.x);
        evShot++; evShotWeapon = u.weapon; evShotRole = u.role;
        evShotX = u.x; evShotY = u.y;
        double reach = Math.min(muzzleReach(u), Math.hypot(u.artyBarrageX - u.x, u.artyBarrageY - u.y) * 0.55);
        double mx = u.x + Math.cos(heading) * reach;
        double my = u.y + Math.sin(heading) * reach;
        double spread = Model.artillerySpread(u) * Model.TILE;
        double a = Math.random() * Math.PI * 2.0;
        double rr = Math.sqrt(Math.random()) * spread;
        double tx = clampMap(u.artyBarrageX + Math.cos(a) * rr);
        double ty = clampMap(u.artyBarrageY + Math.sin(a) * rr);
        Model.Projectile p = projectilePool.obtain().init(mx, my, null, u.weapon, (int) (u.dmg * u.buffMul), w.aoe);
        p.tx = tx; p.ty = ty; p.alt = u.alt; p.side = u.side;
        projectiles.add(p);
        u.ammo = Math.max(0, u.ammo - 1.0);
        if (System.getenv("FH_DEBUG_ARTY") != null) {
            System.out.println("[ARTY] shot id=" + u.id + " ammoLeft=" + u.ammo + " target=(" + (int)tx + "," + (int)ty + ")");
        }
        u.cd = Model.artilleryInterval(u);
        u.recoil = 1.0;
        u.fireHold = 1.5f;
        spawnGunFx(u, heading, mx, my, u.weapon);
    }

    /** 炮兵自动补给：野外慢补（sFH18 比普通迫击炮快），进入我方指挥中心/兵营范围改为快补。 */
    private void rechargeArtillery(Model.Unit u, double dt) {
        int cap = Model.artilleryCapacity(u);
        if (u.ammo >= cap) {
            u.artyRechargeAcc = 0;
            u.artyReturningSupply = false;
            return;
        }
        boolean nearHq = nearFriendlyHq(u);
        if (!nearHq && u.artyResupplyDelay > 0) {
            u.artyResupplyDelay -= dt;
            return;
        }
        double step = Model.artilleryRechargeTime(u, nearHq);
        if (step <= 0) return;
        u.artyRechargeAcc += dt;
        // 大 dt 保护：最多一次补多发，但不绕过每发间隔
        int guard = 0;
        while (u.artyRechargeAcc >= step && u.ammo < cap && guard++ < 64) {
            u.artyRechargeAcc -= step;
            u.ammo = Math.min(cap, u.ammo + 1.0);
            if (System.getenv("FH_DEBUG_ARTY") != null) {
                System.out.println("[ARTY] recharge id=" + u.id + " ammo=" + u.ammo + "/" + cap + (nearHq ? " fast" : " slow"));
            }
        }
    }

    /**
     * 地面单位战斗状态机（P0）：
     * 目标选择（0.2s 错峰，自动目标 0.35s 复评 + 锁定滞回）→ 脱战半径 leash → 残血脱离
     * → 射程带 ADVANCE/ENGAGE/REPOSITION → 射界瞄准开火。
     */
    private void updateGroundCombat(Model.Unit u, double dt) {
        // 炮兵：部署态由 updateArtillery 接管（原地自动炮击）；携行态只掏手枪自卫，不追敌
        if (Model.isArtilleryUnit(u)) {
            if (u.artyDeployed || u.artyBarrage || u.artyDeploying) return;
            updateCarryCombat(u, dt);
            return;
        }
        // 玩家移动令：坦克/装甲车边走边打——不打断路径、不转向车体，只让炮塔独立索敌与对准开火
        boolean movingNow = u.hasDest || (u.path != null && !u.path.isEmpty());
        if (u.movingOrder && movingNow && !u.hold && !u.support
                && ("tank".equals(u.role) || "afv".equals(u.role))) {
            updateMoveFire(u, dt);
            return;
        }
        // 玩家指定攻击目标优先：只跟随、不自动更换
        if (u.orderedAttackTarget != null) {
            if (u.orderedAttackTarget.dead()) {
                Model.Target old = u.orderedAttackTarget;
                u.orderedAttackTarget = null;
                if (u.target == old) { setUnitTarget(u, null); u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; }
            } else if (u.target != u.orderedAttackTarget) {
                setUnitTarget(u, u.orderedAttackTarget);
                u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0; u.aiPlanCd = 0;
                u.leashInit = false;
            }
        }
        // 目标已阵亡：清目标并回到待命
        if (u.target != null && u.target.dead()) {
            if (u.target == u.orderedAttackTarget) u.orderedAttackTarget = null;
            setUnitTarget(u, null);
            u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
        }

        // 炮兵打空：停止自动接敌/追击，原地缓慢补给或按命令返回指挥中心。
        if (Model.isArtilleryUnit(u) && u.ammo < 1.0 && u.orderedAttackTarget == null) {
            if (u.target != null) setUnitTarget(u, null);
            if (u.aiState != Model.Unit.AI_IDLE) { u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; }
            return;
        }

        // 后撤状态：不索敌不开火，走完/超时后解除
        if (u.aiState == Model.Unit.AI_RETREAT) {
            u.aiStateT -= dt;
            boolean done = (u.path == null || u.path.isEmpty()) && !u.hasDest;
            if (u.aiStateT <= 0 || done) {
                if (!done) stopCombatMove(u);
                u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; u.leashInit = false;
            }
            return;
        }

        // 自动索敌 / 定期复评（玩家手动移动、首航、支援机、轰炸机不自动接敌）
        if (u.orderedAttackTarget == null) {
            boolean pathEmpty = u.path == null || u.path.isEmpty();
            boolean canAcquire = !u.hasDest && pathEmpty && !"bomber".equals(u.role)
                    && !u.firstSortie && !u.support && !u.artyBarrage && !u.artyReturningSupply
                    && (!Model.isArtilleryUnit(u) || u.ammo >= 1.0);
            if (u.target == null) {
                if (canAcquire && u.aiDecideT <= 0) {
                    u.aiDecideT = 0.20;
                    double acq = u.hold ? u.range * 1.05 : Math.max(8 * Model.TILE, u.range * 1.05);
                    Model.Target cand;
                    if ("tank".equals(u.role) || "afv".equals(u.role)) {
                        cand = evaluateTankTargets(u, u.weapon,
                                Math.max(1, (int) (u.dmg * u.buffMul)), acq, true);
                    } else {
                        cand = nearestEnemy(u, acq);
                    }
                    if (cand != null) {
                        setUnitTarget(u, cand);
                        u.leashX = u.x; u.leashY = u.y; u.leashInit = true;
                        u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0; u.aiPlanCd = 0;
                    }
                }
            } else if (u.aiDecideT <= 0) {
                u.aiDecideT = 0.35;
                double acq = u.hold ? u.range * 1.05 : Math.max(8 * Model.TILE, u.range * 1.05);
                Model.Target cand;
                if ("tank".equals(u.role) || "afv".equals(u.role)) {
                    cand = evaluateTankTargets(u, u.weapon,
                            Math.max(1, (int) (u.dmg * u.buffMul)), acq, true);
                } else {
                    cand = nearestEnemy(u, acq);
                }
                if (cand != null && cand != u.target) {
                    setUnitTarget(u, cand);
                    u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0; u.aiPlanCd = 0;
                } else if (cand == null && u.hold) {
                    setUnitTarget(u, null);
                    u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0;
                }
            }
        }

        if (u.target == null) {
            if (u.aiState != Model.Unit.AI_IDLE) { u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; }
            return;
        }

        // 脱战半径：自动追敌离开锚点/目标拉开太远 → 放弃并回位（玩家指定目标不受限）
        if (u.orderedAttackTarget == null && u.leashInit && u.leashRange > 0 && !u.hold) {
            double homeD = Math.hypot(u.x - u.leashX, u.y - u.leashY);
            double tether = Math.hypot(u.target.x() - u.leashX, u.target.y() - u.leashY);
            if (homeD > u.leashRange || tether > u.leashRange * 1.15) {
                double hx = u.leashX, hy = u.leashY;
                setUnitTarget(u, null);
                u.aiState = Model.Unit.AI_IDLE; u.aiStateT = 0; u.aiPlanCd = 0;
                if (Math.hypot(u.x - hx, u.y - hy) > 4) routeTo(u, hx, hy);
                return;
            }
        }

        // 残血脱离（自动接敌时；玩家指定攻击目标时优先服从玩家）：前排残血阈值更高，自己往后拉；工程/炮兵/支援留在后排
        double hpFrac = u.maxHp > 0 ? u.hp / u.maxHp : 1.0;
        double retreatAt = backlineUnit(u) ? 0.30 : (frontlineUnit(u) ? 0.40 : 0.35);
        if (u.orderedAttackTarget == null && !u.hold && u.aiState != Model.Unit.AI_RETREAT && hpFrac < retreatAt) {
            startRetreat(u, u.target);
            return;
        }

        double d = dist(u, u.target);
        double pref = u.preferredRange > 1 ? u.preferredRange : u.range * 0.85;
        double minR = Math.max(0, u.minRange);
        boolean bandRole = "tank".equals(u.role) || "afv".equals(u.role);
        double engageBand = bandRole ? Math.min(u.range, pref * 1.06) : u.range;
        double holdBand = bandRole ? Math.min(u.range, engageBand * 1.04 + 2.0) : u.range;
        // 满血前排主动往前顶：把停火带往敌人方向压近一截；工程/炮兵/支援属于后排输出，不参与前顶
        if (frontlineUnit(u) && hpFrac >= 0.85 && u.orderedAttackTarget == null && !u.hold) {
            double push = Math.max(minR + 4.0, Math.min(engageBand, pref * 0.72));
            engageBand = Math.min(engageBand, push);
            holdBand = Math.min(u.range, Math.max(engageBand * 1.12 + 4.0, engageBand + 6.0));
        }
        boolean inFireRange = d <= u.range && d >= minR;

        // ---- REPOSITION：炮兵最小射程 / 坦克与装甲车被贴脸，后撤到射程带 ----
        double closeT = minR;
        if ("tank".equals(u.role) || "afv".equals(u.role)) closeT = Math.max(closeT, u.range * 0.30);
        else if ("arty".equals(u.role)) closeT = Math.max(closeT, u.range * 0.36);
        if (u.aiState == Model.Unit.AI_REPOSITION) {
            u.aiStateT += dt;
            double exitD = Math.min(u.range * 0.92, Math.max(closeT * 1.25, pref * 0.80));
            if (u.hold || !(u.target instanceof Model.Unit) || d >= exitD || u.aiStateT > ("arty".equals(u.role) ? 4.2 : 2.4)) {
                stopCombatMove(u);
                u.aiState = inFireRange ? Model.Unit.AI_ENGAGE : Model.Unit.AI_ADVANCE;
                // 横移结束给 1.8s 冷却，避免贴脸目标还在近界内时 ENGAGE/REPOSITION 每帧互切导致永远不开火。
                u.aiStateT = 0; u.aiPlanCd = 1.8;
            } else if (!u.hasDest && (u.path == null || u.path.isEmpty()) && u.aiPlanCd <= 0) {
                u.aiPlanCd = 0.45;
                double tx = u.target.x(), ty = u.target.y();
                double ux = u.x - tx, uy = u.y - ty, ud = Math.hypot(ux, uy);
                if (ud < 0.01) { ux = 1; uy = 0; ud = 1; }
                double stand = Math.max(minR * 1.2, pref);
                double ax = clampMap(tx + ux / ud * stand), ay = clampMap(ty + uy / ud * stand);
                int atx = (int) (ax / Model.TILE), aty = (int) (ay / Model.TILE);
                if (passable(atx, aty, u.role, u.armor)) {
                    pursuePath(u, ax, ay);
                } else {
                    // 正后方被墙/水挡住：先横移一步找空位
                    double lx = -uy / ud, ly = ux / ud;
                    pursuePath(u, clampMap(u.x + lx * Model.TILE * 1.5), clampMap(u.y + ly * Model.TILE * 1.5));
                }
            }
        } else if (!u.hold && u.target instanceof Model.Unit && d < closeT && u.aiPlanCd <= 0
                && ("arty".equals(u.role) || "tank".equals(u.role) || "afv".equals(u.role))) {
            // 进入横移前先甩掉旧的追击路径，否则会沿旧路径先撞向目标
            stopCombatMove(u);
            u.aiState = Model.Unit.AI_REPOSITION; u.aiStateT = 0; u.aiPlanCd = 0;
        }

        // ---- 状态转换：ADVANCE 推进到射程带，ENGAGE 停下开火 ----
        if (u.aiState != Model.Unit.AI_REPOSITION) {
            if (u.aiState == Model.Unit.AI_ENGAGE) {
                if (d > holdBand) { u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0; u.aiPlanCd = 0; }
            } else if (inFireRange && d <= engageBand) {
                u.aiState = Model.Unit.AI_ENGAGE; u.aiStateT = 0; u.aiPlanCd = 0;
            } else {
                u.aiState = Model.Unit.AI_ADVANCE; u.aiStateT = 0;
            }
        }

        // ---- 推进：只在路径为空时规划一次，后续交给外层路径跟随 ----
        if (u.aiState == Model.Unit.AI_ADVANCE && !u.hold) {
            boolean pathEmpty = u.path == null || u.path.isEmpty();
            if (u.target instanceof Model.Building) {
                if (pathEmpty && !u.hasDest) {
                    double bx = u.target.x(), by = u.target.y();
                    double dx = bx - u.x, dy = by - u.y, dd = Math.hypot(dx, dy);
                    double stand = Math.max(Math.min(u.range * 0.92, pref * 1.06), collideRadius(u) + Model.TILE);
                    if (dd > stand + 2) {
                        double sx = bx - dx / dd * stand * 0.92, sy = by - dy / dd * stand * 0.92;
                        // 建筑可能隔河/隔墙：走寻路接近，不能直线 driveGround 冲进水里
                        pursuePath(u, sx, sy);
                    }
                }
            } else if (pathEmpty && !u.hasDest && d > engageBand * 0.95) {
                pursuePath(u, u.target.x(), u.target.y());
            }
        }
        // 进带即收油：清掉追击路径，别继续顶着目标冲脸
        if (u.aiState == Model.Unit.AI_ENGAGE) {
            if ((u.path != null && !u.path.isEmpty()) || u.hasDest) stopCombatMove(u);
        }

        // ---- 开火（推进途中与坦克横移脱离时都允许开火；炮塔独立瞄准，不因走位停火） ----
        boolean tracked = "tank".equals(u.role) || "afv".equals(u.role);
        boolean ship = "ship".equals(u.role);
        boolean repositioning = u.aiState == Model.Unit.AI_REPOSITION;
        if (inFireRange && (!repositioning || tracked)) {
            double bearing = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
            boolean mgArmed = Model.isMachineGun(u.weapon);
            boolean movingChase = (u.hasDest || (u.path != null && !u.path.isEmpty()));
            boolean keepMoving = (movingChase && (tracked || mgArmed)) || repositioning;
            if (!keepMoving) stopCombatMove(u);
            boolean limitedTurret = UnitRig.turretLimited(u.type);
            if ("kmt_sherman".equals(u.type)) {
                // 谢尔曼：车体保持原位，靠独立炮塔瞄准
            } else if (ship) {
                // 舰船沿用坦克分工：炮塔独立旋转跟踪，船身只按有限回转率慢慢转向目标方位，绝不瞬间调头
                turnToward(u, bearing, dt);
            } else if (tracked && !keepMoving && (!mgArmed || limitedTurret)) {
                // 主炮坦克站定才转车体对炮；边走边打时交给 driveGround 定朝向，避免两边抢 facing 原地打转
                // 12-20：有限射界单位（「314」双联机枪左右各 12°）枪塔够不到目标时同样要转车体把目标套进射界
                turnToward(u, bearing, dt);
            } else if (!tracked && !repositioning) {
                u.facing = bearing;
            }
            boolean aimed = ship ? Math.abs(wrapAngle(bearing - u.turretFacing)) < 0.16
                    : ((!"kmt_sherman".equals(u.type) && !tracked)
                        || Math.abs(wrapAngle(bearing - u.turretFacing)) < (mgArmed ? .34 : .13));
            if (u.cd <= 0 && aimed && (!Model.isArtilleryWeapon(u.weapon) || u.ammo >= 1.0)) fire(u, u.target);
        }
    }

    /** 移动开火：车体继续按玩家路径行驶，炮塔独立跟踪射程内目标，对准后即射击。 */
    private void updateMoveFire(Model.Unit u, double dt) {
        double reach = u.range;
        double minR = Math.max(0, u.minRange);
        if (u.target != null) {
            if (u.target.dead()) {
                setUnitTarget(u, null);
            } else {
                double d = dist(u, u.target);
                if (d > reach * 1.02 || d < minR) setUnitTarget(u, null);
            }
        }
        if (u.target == null && u.aiDecideT <= 0) {
            u.aiDecideT = 0.16;
            // 所有履带载具统一用主武器评分索敌（含建筑/落地机），不再只有谢尔曼走完整评分。
            Model.Target cand = evaluateTankTargets(u, u.weapon,
                    Math.max(1, (int) (u.dmg * u.buffMul)), reach + Model.TILE, true);
            if (cand != null) setUnitTarget(u, cand);
        }
        if (u.target != null) {
            double bearing = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
            boolean mgArmed = Model.isMachineGun(u.weapon);
            double tol = mgArmed ? .34 : .13;
            boolean aimed = Math.abs(wrapAngle(bearing - u.turretFacing)) < tol;

            double d = dist(u, u.target);
            if (u.cd <= 0 && aimed && d <= reach && d >= minR) fire(u, u.target);
        }
        u.aiState = Model.Unit.AI_IDLE;
    }

    /**
     * 2026-12-20 炮塔/枪塔按真实回转速度跟踪目标方位：
     * 有射界规格（UnitRig.TURRETS）的按 °/秒 线性限速并在有限射界内夹紧；未登记车型沿用旧 8 rad/s 指数平滑。
     */
    private void slewTurretToward(Model.Unit u, double targetAngle, double dt) {
        if ("ship".equals(u.role)) {
            // 舰炮塔独立回转：全向 360°，按 78°/s 限速，船身慢转不影响炮塔指向
            double diffS = wrapAngle(targetAngle - u.turretFacing);
            double limS = 1.36 * dt;
            if (Math.abs(diffS) <= limS) u.turretFacing = targetAngle;
            else u.turretFacing += Math.signum(diffS) * limS;
            return;
        }
        UnitRig.TurretSpec ts = UnitRig.turretSpec(u.type);
        if (ts == null) {
            u.turretFacing += wrapAngle(targetAngle - u.turretFacing) * Math.min(1, 8 * dt);
            return;
        }
        double diff = wrapAngle(targetAngle - u.turretFacing);
        double lim = Math.max(0.0, ts.slewRadPerSec() * dt);
        if (Math.abs(diff) <= lim) {
            u.turretFacing = targetAngle;
        } else {
            u.turretFacing += Math.signum(diff) * lim;
        }
        clampTurretArc(u);
    }

    /** 有限射界单位（如 CV-33「314」左右各 12°）：炮塔世界方位永远夹在 车体朝向 ± 半射界 之内；全周单位只做角度归一。 */
    private static void clampTurretArc(Model.Unit u) {
        UnitRig.TurretSpec ts = UnitRig.turretSpec(u.type);
        if (ts == null || ts.fullCircle()) {
            u.turretFacing = wrapAngle(u.turretFacing);
            return;
        }
        double half = ts.halfArcRad();
        double rel = wrapAngle(u.turretFacing - u.facing);
        if (rel > half) rel = half;
        else if (rel < -half) rel = -half;
        u.turretFacing = wrapAngle(u.facing + rel);
    }

    private static double wrapAngle(double a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a < -Math.PI) a += 2 * Math.PI;
        return a;
    }

    /** 路径点的“通过半径”：到这个距离就切下一段，不在中间点减速。 */
    /** 按车型限速把车体朝向转向 want，替代一帧瞬转。 */
    private void turnToward(Model.Unit u, double want, double dt) {
        double diff = wrapAngle(want - u.facing);
        double rate;
        switch (u.role == null ? "" : u.role) {
            case "ship": rate = 0.52; break;
            case "afv": case "tank": rate = 3.0; break;
            case "arty": rate = 7; break;
            default: rate = 11; break;
        }
        u.facing += Math.max(-rate * dt, Math.min(rate * dt, diff));
        if (UnitRig.turretLimited(u.type)) clampTurretArc(u);
    }

    private double passRadius(Model.Unit u) {
        switch (u.role == null ? "" : u.role) {
            case "ship": return 14;
            case "tank": return u.cells >= 2 ? 14 : 11;
            case "afv": return 11;
            default: return 6;
        }
    }

    /** 地面载具惯性驾驶：起步加速、巡航保速、末段快停；中间路径点不减速。 */
    private void driveGround(Model.Unit u, double wx, double wy, double dt, boolean finalLeg) {
        double dx = wx - u.x, dy = wy - u.y, d = Math.hypot(dx, dy);
        double accel, turnRate;
        switch (u.role == null ? "" : u.role) {
            case "ship": accel = 26; turnRate = 0.52; break;
            case "afv": case "tank": accel = 70; turnRate = 2.4; break;
            case "arty": accel = 120; turnRate = 7; break;
            default: accel = 190; turnRate = 11; break;
        }
        if (d < 0.6) { u.curSpeed = 0; return; }
        double want = Math.atan2(dy, dx);
        // 收尾段弱化避让：否则最后一两格一直在给别人让路，永远进不了阵位
        double avoid = computeAvoidance(u, want, dt);
        if (finalLeg) avoid *= 0.35;
        want += avoid;
        // 卡死脱困：短时叠加侧向偏置，绕开挡路的友军/残骸，而不是顶着原路打转。
        if (u.navKickT > 0) {
            want += u.navKickSign * 0.78 * Math.min(1.0, u.navKickT / 0.22);
        }
        double diff = wrapAngle(want - u.facing);
        double maxTurn = turnRate * dt;
        u.facing += Math.max(-maxTurn, Math.min(maxTurn, diff));
        double target = u.speed;
        // 大角度转向时收油并原地转向（舰船只降速缓转），避免转弯半径大于路径点容差时绕着点画圈。
        double ad = Math.abs(diff);
        if (ad > 0.55) {
            if ("ship".equals(u.role)) {
                target *= Math.max(0.3, 1.0 - (ad - 0.55) / 2.0);
            } else {
                target *= Math.max(0.0, 1.0 - (ad - 0.55) / 0.85);
            }
        }
        double brake = Math.max(accel * 4, 260);
        if (finalLeg) {
            // 末段按制动距离切油门：全速冲到跟前，再一脚刹停。
            double stopD = (u.curSpeed * u.curSpeed) / (2 * brake) + 2.0;
            if (d <= stopD) target = 0;
        }
        double rate = target > u.curSpeed ? accel : brake;
        double ns = u.curSpeed + Math.max(-rate * dt, Math.min(rate * dt, target - u.curSpeed));
        u.curSpeed = Math.max(0, ns);
        // 单帧步长不超过剩余距离，避免冲过目标点后回头找。
        double step = Math.min(u.curSpeed * dt, Math.max(0, d - 0.8));
        if (step <= 0.0) return;
        double px0 = u.x, py0 = u.y;
        double nx = u.x + Math.cos(u.facing) * step;
        double ny = u.y + Math.sin(u.facing) * step;
        boolean curOk = terrainPassableAt(u, u.x, u.y);
        if (!curOk) {
            // 兼容旧局面里已经在河里的单位：先允许它沿路径脱困，但进入可通行格后立刻恢复硬闸
            u.x = nx; u.y = ny;
        } else if (terrainPassableAt(u, nx, ny)) {
            u.x = nx; u.y = ny;
        } else if (terrainPassableAt(u, nx, u.y)) {
            // 贴岸滑动：只走可通行的单轴，不把车头怼进水面
            u.x = nx;
        } else if (terrainPassableAt(u, u.x, ny)) {
            u.y = ny;
        } else {
            u.curSpeed = 0;
        }
        // 步兵/炮兵按真实位移累计步相距离，驱动步态与推炮动作（避免原地滑步/僵硬）
        if ("inf".equals(u.role) || "arty".equals(u.role)) {
            u.trackTravel += Math.hypot(u.x - px0, u.y - py0);
        }
    }

    /**
     * 前向局部避让：正前方近距离有地面单位挡路时，返回叠加到期望航向的侧向偏置角（弧度）。
     * 同阵营弱避让（错开队形间距即可），敌方强避让；只作用于地面非舰船单位。
     * 偏置角做指数平滑滞回，避免左右来回甩；脱离阻挡后自动归零。
     */
    /** 双向让行优先级：重载具 > 轻载具 > 步兵；玩家手动移动命令优先于自动追击；同档按 id 定序，保证只有一方偏。 */
    private boolean yieldsTo(Model.Unit u, Model.Unit v) {
        double pu = massOf(u) * 10.0 + (u.hasDest ? 1.5 : 0.0) + (u.orderedAttackTarget != null ? 1.0 : 0.0);
        double pv = massOf(v) * 10.0 + (v.hasDest ? 1.5 : 0.0) + (v.orderedAttackTarget != null ? 1.0 : 0.0);
        if (Math.abs(pu - pv) > 0.5) return pu < pv;
        return u.id > v.id;
    }

    private double computeAvoidance(Model.Unit u, double want, double dt) {
        if (u.alt > 0 || "ship".equals(u.role)) { u.avoidBias = 0; return 0; }
        double fx = Math.cos(want), fy = Math.sin(want);
        // 载具看得近、偏得也小：坦克频繁大幅绕弯，观感就是"不朝车头走、横着飘"
        boolean trackedUnit = isTrackedRole(u);
        double look = trackedUnit ? 16 + u.speed * 0.18 : 24 + u.speed * 0.30;
        double maxBias = trackedUnit ? 0.40 : 0.62;
        double accum = 0;
        for (Model.Unit v : units) {
            if (v == u || v.dead || v.alt > 0) continue;
            if (v == u.target) continue;     // 正在交战的目标不绕开
            if ("ship".equals(v.role)) continue;
            double rx = v.x - u.x, ry = v.y - u.y;
            double d = Math.hypot(rx, ry);
            double ra = collideRadius(u), rb = collideRadius(v);
            double safe = ra + rb + 7.0;
            if (d <= 0.01 || d > safe + look) continue;
            double nx = rx / d, ny = ry / d;
            double fwd = nx * fx + ny * fy;  // 前方投影：>0 表示在前方
            if (fwd < 0.15) continue;         // 不在前方扇形
            // cross(forward, toV)：正=v 在左侧，负=右侧；避让朝反方向
            double side = fx * ny - fy * nx;
            boolean sameSide = u.side == v.side;
            // 载具不绕步兵：坦克/装甲车迎面遇敌兵直接压过去，绕道看着很诡异
            boolean tracked = "tank".equals(u.role) || "afv".equals(u.role);
            if (!sameSide && tracked && "inf".equals(v.role)) continue;
            boolean vMoving = mobileWeight(v) > 0.5;
            double strength;
            if (sameSide) {
                if (!vMoving) {
                    // 站定/交战中的友军不让路，移动方必须绕开
                    strength = 0.80;
                } else {
                    double vfx = Math.cos(v.facing), vfy = Math.sin(v.facing);
                    boolean oncoming = (vfx * (-nx) + vfy * (-ny)) > 0.15;
                    if (oncoming) strength = yieldsTo(u, v) ? 0.74 : 0.10; // 只让一方偏，另一方保持直线
                    else strength = 0.55;
                }
            } else {
                strength = tracked ? 0.45 : 1.0;
                if (vMoving) {
                    double vfx = Math.cos(v.facing), vfy = Math.sin(v.facing);
                    boolean oncoming = (vfx * (-nx) + vfy * (-ny)) > 0.15;
                    if (oncoming) strength *= yieldsTo(u, v) ? 0.90 : 0.35;
                }
            }
            double closeness = Math.max(0, 1 - Math.max(0, d - ra - rb) / look);
            double magnitude = maxBias * strength * closeness * fwd;
            accum -= Math.signum(side) * magnitude;
        }
        accum = Math.max(-maxBias, Math.min(maxBias, accum));
        double k = Math.min(1, dt * 6.0);    // 平滑系数
        u.avoidBias += (accum - u.avoidBias) * k;
        return u.avoidBias;
    }

    private void steerTo(Model.Unit u, double wx, double wy, double dt) {
        wx = clampMap(wx); wy = clampMap(wy);
        double dx = wx - u.x, dy = wy - u.y, d = Math.hypot(dx, dy);
        if (d < 4) return;
        double want = Math.atan2(dy, dx);
        double diff = wrapAngle(want - u.facing);
        double maxTurn = u.alt > 0 ? 1.6 : 10.0;
        u.facing += Math.max(-maxTurn * dt, Math.min(maxTurn * dt, diff));
        double step = u.speed * dt;
        u.x += Math.cos(u.facing) * step;
        u.y += Math.sin(u.facing) * step;
    }

    /** 把坐标钳制在地图范围内，防止战机/舰船飞出屏幕边缘。 */
    private void clampUnit(Model.Unit u) {
        u.x = clampMap(u.x);
        u.y = clampMap(u.y);
    }

    private double clampMap(double v) {
        return Math.max(Model.TILE / 2.0, Math.min(Model.WORLD - Model.TILE / 2.0, v));
    }

    private void updateAir(Model.Unit u, double dt) {
        // 旋翼机：悬停攻击，不做定翼机的滑翔突掠。
        if ("heli".equals(u.role)) { updateRotor(u, dt); return; }
        // 轰炸机手动投弹航线：飞抵目标区域投完整轮炸弹，随后返航。
        if (u.role.equals("bomber") && u.bombRun) {
            if (u.bombDrops == null || u.bombDropIdx >= u.bombDrops.size()) {
                u.bombRun = false; u.returning = true;
                return;
            }
            double[] wp = u.bombDrops.get(u.bombDropIdx);
            double dd = Math.hypot(wp[0] - u.x, wp[1] - u.y);
            if (dd > 0.9 * Model.TILE) { steerTo(u, wp[0], wp[1], dt); return; }
            dropSingleBomb(u, wp[0], wp[1]);
            u.bombDropIdx++;
            if (u.bombDropIdx >= u.bombDrops.size()) { u.bombRun = false; u.returning = true; }
            return;
        }
        // 手动直飞目标点优先级最高：收到拉回/转移指令后，飞机立即按自然最大转弯速率转向目的地。
        if (u.hasDest) {
            double dx = u.destX - u.x, dy = u.destY - u.y;
            double dd = Math.hypot(dx, dy);
            if (dd < 10) { u.hasDest = false; }
            else { steerTo(u, u.destX, u.destY, dt); return; }
        }
        if (u.path != null && !u.path.isEmpty()) {
            int[] wp = u.path.get(0);
            double wx = wp[0] * Model.TILE + Model.TILE / 2.0, wy = wp[1] * Model.TILE + Model.TILE / 2.0;
            double d = Math.hypot(wx - u.x, wy - u.y);
            if (d < 4) u.path.remove(0);
            else steerTo(u, wx, wy, dt);
            return;
        }
        if (u.patrolling && (u.target == null || u.target.dead())) {
            double pwx = u.patrolLeg == 0 ? u.px1 : u.px2;
            double pwy = u.patrolLeg == 0 ? u.py1 : u.py2;
            if (Math.hypot(pwx - u.x, pwy - u.y) < 12) u.patrolLeg = 1 - u.patrolLeg;
            else steerTo(u, pwx, pwy, dt);
            return;
        }

        if (u.target == null || u.target.dead()) {
            Model.Building ap = parkTarget(u);
            if (ap != null) {
                double[] slot = padSlot(ap, u);
                if (slot != null) {
                    approachPad(u, slot[0], slot[1], dt);
                    if (Math.hypot(u.x - slot[0], u.y - slot[1]) < 12) {
                        settlePad(u, ap, slot);
                        u.landed = true; u.returning = false; u.target = null;
                        u.path = new ArrayList<>(); u.airState = 0; u.padWait = 0;
                    }
                } else {
                    // 四个机位都被真机占着：绕坪上空盘旋等位；油尽后由 0 油返航/坠毁分支接管。
                    u.padWait += dt;
                    approachPad(u, ap.x(), ap.y(), dt);
                }
            } else {
                u.firstSortie = false; // 一架坪都没有：别在首航状态里干等
            }
            return;
        }

        double d = dist(u, u.target);
        double toT = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
        double rel = wrapAngle(toT - u.facing);

        if (u.airState == 0) {
            steerTo(u, u.target.x(), u.target.y(), dt);
            if (d <= u.range) u.airState = 1;
        } else if (u.airState == 1) {
            steerTo(u, u.x + Math.cos(u.facing) * 60, u.y + Math.sin(u.facing) * 60, dt);
            if (Math.abs(rel) > Math.PI * 0.55) {
                u.airState = 2;
                u.loopX = clampMap(u.x - Math.cos(toT) * 5 * Model.TILE);
                u.loopY = clampMap(u.y - Math.sin(toT) * 5 * Model.TILE);
            }
        } else {
            steerTo(u, u.loopX, u.loopY, dt);
            double ld = Math.hypot(u.loopX - u.x, u.loopY - u.y);
            if (ld < 2 * Model.TILE || Math.abs(rel) < Math.PI * 0.35) u.airState = 0;
        }

        // 战机仅前方约 30° 锥形射界内开火，不能朝身后射击。
        if (u.cd <= 0 && d <= u.range && Math.abs(rel) <= Math.PI / 6.0) fire(u, u.target);
    }

    /** 旋翼机：悬停攻击，加速度与角速度沿用陆军载具；无油量限制、不自动回场。 */
    private void updateRotor(Model.Unit u, double dt) {
        if (u.returning) {
            Model.Building ap = parkTarget(u);
            if (ap != null) {
                double[] slot = padSlot(ap, u);
                if (slot != null) {
                    rotorDrive(u, slot[0], slot[1], dt);
                    if (Math.hypot(u.x - slot[0], u.y - slot[1]) < 12) {
                        settlePad(u, ap, slot);
                        u.landed = true; u.returning = false; u.target = null;
                        u.path = new ArrayList<>(); u.hasDest = false; u.curSpeed = 0; u.landTarget = null;
                    }
                }
            }
            return;
        }
        if (u.hasDest) {
            double dd = Math.hypot(u.destX - u.x, u.destY - u.y);
            if (dd < 10) u.hasDest = false;
            else rotorDrive(u, u.destX, u.destY, dt);
        } else if (u.patrolling && (u.target == null || u.target.dead())) {
            double pwx = u.patrolLeg == 0 ? u.px1 : u.px2;
            double pwy = u.patrolLeg == 0 ? u.py1 : u.py2;
            if (Math.hypot(pwx - u.x, pwy - u.y) < 12) u.patrolLeg = 1 - u.patrolLeg;
            else rotorDrive(u, pwx, pwy, dt);
        } else if (!u.support && u.target != null && !u.target.dead()) {
            double d = dist(u, u.target);
            if (d > u.range * 0.9) rotorDrive(u, u.target.x(), u.target.y(), dt);
            else {
                u.curSpeed = Math.max(0, u.curSpeed - 55 * dt);
                u.facing = Math.atan2(u.target.y() - u.y, u.target.x() - u.x);
                if (u.cd <= 0) fire(u, u.target);
            }
        } else {
            u.curSpeed = Math.max(0, u.curSpeed - 55 * dt);
            if (u.curSpeed > 0.5) {
                u.x += Math.cos(u.facing) * u.curSpeed * dt;
                u.y += Math.sin(u.facing) * u.curSpeed * dt;
            }
        }
    }

    /** 与车厂载具同档：加速度 55、角速度 2.2。 */
    private void rotorDrive(Model.Unit u, double wx, double wy, double dt) {
        double dx = wx - u.x, dy = wy - u.y, d = Math.hypot(dx, dy);
        double accel = 55, turnRate = 2.2;
        if (d < 4) {
            u.curSpeed = Math.max(0, u.curSpeed - accel * dt);
            if (u.curSpeed < 1) u.curSpeed = 0;
            return;
        }
        double want = Math.atan2(dy, dx);
        double diff = wrapAngle(want - u.facing);
        double maxTurn = turnRate * dt;
        u.facing += Math.max(-maxTurn, Math.min(maxTurn, diff));
        double target = u.speed;
        if (d < 14) target *= d / 14.0;
        double ns = u.curSpeed + Math.max(-accel * dt, Math.min(accel * dt, target - u.curSpeed));
        u.curSpeed = Math.max(0, ns);
        u.x += Math.cos(u.facing) * u.curSpeed * dt;
        u.y += Math.sin(u.facing) * u.curSpeed * dt;
    }

    /**
     * 寻路进度监测：0.65 秒位移不足 2.5px 判定卡住，先重算路径并给一次侧向脱困偏置；
     * 连续卡住则加强侧向绕行，避免两车/人群对峙时原地转圈或互相顶死。
     */
    private void updateNavProgress(Model.Unit u, double dt) {
        if (u.navKickT > 0) u.navKickT = Math.max(0, u.navKickT - dt);
        boolean active = (u.path != null && !u.path.isEmpty()) || u.hasDest;
        if (!active) {
            u.navLastX = u.x; u.navLastY = u.y; u.navStuckT = 0; u.navStuckCount = 0; u.navKickT = 0;
            return;
        }
        // 大角度原地转向时位移本来就小（curSpeed≈0），不算卡死；否则会误触发侧向 kick 反而打转。
        if (u.curSpeed < 2.0) { u.navLastX = u.x; u.navLastY = u.y; u.navStuckT = 0; return; }
        u.navStuckT += dt;
        if (u.navStuckT < 0.65) return;
        double moved = Math.hypot(u.x - u.navLastX, u.y - u.navLastY);
        u.navStuckT = 0; u.navLastX = u.x; u.navLastY = u.y;
        if (moved > 2.5) { u.navStuckCount = 0; return; }
        if (u.navStuckCount == 0) {
            double gx, gy;
            if (u.path != null && !u.path.isEmpty()) {
                int[] last = u.path.get(u.path.size() - 1);
                gx = last[0] * Model.TILE + Model.TILE / 2.0;
                gy = last[1] * Model.TILE + Model.TILE / 2.0;
            } else {
                gx = u.destX; gy = u.destY;
            }
            List<int[]> np = findPath((int) u.x, (int) u.y, (int) gx, (int) gy, u.role, u.armor);
            if (np != null && !np.isEmpty()) {
                u.path = np;
            }
            u.avoidBias = 0;
            u.navStuckCount = 1;
        } else {
            u.navStuckCount++;
        }
        u.navKickT = Math.min(0.95, 0.42 + 0.10 * u.navStuckCount);
        u.navKickSign = ((u.id + u.navStuckCount) & 1) == 0 ? 1.0 : -1.0;
    }

    private void resetNavProgress(Model.Unit u) {
        u.navLastX = u.x; u.navLastY = u.y;
        u.navStuckT = 0; u.navStuckCount = 0; u.navKickT = 0;
        u.avoidBias = 0;
    }

    private void routeTo(Model.Unit u, double wx, double wy) {
        setUnitTarget(u, null);
        if (u.alt > 0) {
            u.hasDest = true; u.destX = wx; u.destY = wy; u.path = new ArrayList<>();
        } else {
            applyGroundDestination(u, wx, wy, false);
        }
    }

    /** 追击目标时规划路径，但保留当前攻击目标。不能调用 moveUnitTo/routeTo——二者会把 target 清空，导致单位中途脱战停步。 */
    private static class PursueMemo { long ms; int tx, ty; List<int[]> path; }
    private final java.util.HashMap<Integer, PursueMemo> pursueMemo = new java.util.HashMap<>();

    /**
     * 追击路径：加节流。目标 250ms 内没挪出 1 格以上，就沿用上一条路径，
     * 不再每帧重跑一次全图 A*（混战时这是最大的隐藏开销）。
     */
    private void pursuePath(Model.Unit u, double wx, double wy) {
        if (u.alt > 0) {
            u.hasDest = true; u.destX = wx; u.destY = wy; u.path = new ArrayList<>();
            return;
        }
        int gx = (int) (wx / Model.TILE), gy = (int) (wy / Model.TILE);
        long now = System.currentTimeMillis();
        PursueMemo m = pursueMemo.get(u.id);
        if (m != null && now - m.ms < 250 && Math.abs(gx - m.tx) <= 1 && Math.abs(gy - m.ty) <= 1) {
            // 复用 250ms 内的旧路径前先裁掉已经走过/贴身的路点，否则刚走完又拿到旧起点会掉头打转。
            if (m.path != null && !m.path.isEmpty()) {
                int from = -1;
                for (int i = 0; i < m.path.size(); i++) {
                    int[] w = m.path.get(i);
                    double wx0 = w[0] * Model.TILE + Model.TILE / 2.0, wy0 = w[1] * Model.TILE + Model.TILE / 2.0;
                    if (Math.hypot(wx0 - u.x, wy0 - u.y) > Model.TILE * 0.6) { from = i; break; }
                }
                if (from >= 0) {
                    List<int[]> trimmed = new ArrayList<>(m.path.size() - from);
                    for (int i = from; i < m.path.size(); i++) trimmed.add(m.path.get(i));
                    u.path = trimmed;
                    u.hasDest = false;
                    return;
                }
            }
            // 节流窗内没有可接续路点（已到岸边/目标未变）：原地等下一次重算，禁止每帧重跑 A*
            if (u.path == null) u.path = new ArrayList<>(); else u.path.clear();
            u.hasDest = false;
            u.curSpeed = 0;
            return;
        }
        List<int[]> p = findPath((int) u.x, (int) u.y, (int) wx, (int) wy, u.role, u.armor);
        if (p != null && !p.isEmpty()) {
            u.path = new ArrayList<>(p);
            u.hasDest = false;
        } else if (p != null) {
            // 空路径：仅当目标与当前同格且可通行时才精确逼近；隔河/被挡时 A* 也会给空路径，不能留直冲终点
            if (u.path == null) u.path = new ArrayList<>(); else u.path.clear();
            int sx = (int) Math.floor(u.x / Model.TILE), sy = (int) Math.floor(u.y / Model.TILE);
            if (terrainPassableAt(u, wx, wy) && sx == gx && sy == gy) {
                u.hasDest = true; u.destX = wx; u.destY = wy;
            } else {
                u.hasDest = false; u.curSpeed = 0;
            }
        } else {
            // 寻路被水/墙彻底堵死：不要直线冲向目标点，原地停住等下一次节流重算
            if (u.path == null) u.path = new ArrayList<>(); else u.path.clear();
            u.hasDest = false;
            u.curSpeed = 0;
        }
        if (m == null) { m = new PursueMemo(); pursueMemo.put(u.id, m); }
        m.ms = now; m.tx = gx; m.ty = gy;
        m.path = p == null ? new ArrayList<>() : new ArrayList<>(p);
    }

    private double collideRadius(Model.Unit u) {
        if (u.alt > 0) return 0; // 空中单位不参与地面推挤
        switch (u.role) {
            case "inf": case "arty": return 7;          // 步兵可两三挤在一格，半径小
            case "afv": return 14;
            case "tank": return u.cells >= 2 ? 24 : 15; // 重坦占 2×2 格
            case "ship": return 18;
            default: return 12;
        }
    }

    private static final double[] ZERO_SHIFT = new double[]{0, 0};
    private final double[] shiftA = new double[2];
    private final double[] shiftB = new double[2];

    /** 车重档位：决定被顶时谁让路。谢尔曼这类中型/重型坦克最不该被推走。 */
    private static double massOf(Model.Unit u) {
        if (u == null || u.role == null) return 1.0;
        switch (u.role) {
            case "ship": return 6.0;
            case "tank": return u.cells >= 2 ? 3.2 : 1.8;
            case "afv": return 1.6;
            case "arty": return 1.2;
            case "inf": return 0.5;
            default: return 1.0;
        }
    }

    private static boolean isTrackedRole(Model.Unit u) {
        return u != null && ("tank".equals(u.role) || "afv".equals(u.role) || "arty".equals(u.role));
    }

    /**
     * 载具推挤矢量：把两车连线方向的位移拆到车身纵/横轴上——纵向（倒车让路）全给，
     * 横向大幅削减；单帧位移不超过自身速度能力。步兵等非载具仍走原来的软推挤。
     */
    private void trackedShift(Model.Unit u, double nx, double ny, double amount, double dt, double[] out) {
        if (amount <= 0) { out[0] = 0; out[1] = 0; return; }
        if (!isTrackedRole(u)) { out[0] = nx * amount; out[1] = ny * amount; return; }
        double fx = Math.cos(u.facing), fy = Math.sin(u.facing);
        double fwd = nx * fx + ny * fy;                 // 沿车头的分量
        double side = -nx * fy + ny * fx;               // 侧向分量
        double allowedSide = u.curSpeed > 2 ? 0.35 : 0.10;
        double vx = fx * fwd + (-fy) * side * allowedSide;
        double vy = fy * fwd + fx * side * allowedSide;
        double len = Math.hypot(vx, vy);
        if (len < 1e-6) { out[0] = 0; out[1] = 0; return; }
        double cap = Math.max(0.35, u.curSpeed * dt * 1.6);
        double mag = Math.min(amount * len, cap);
        out[0] = vx / len * mag;
        out[1] = vy / len * mag;
    }

    private void separate(double dt) {
        for (int i = 0; i < units.size(); i++) {
            Model.Unit a = units.get(i); if (a.dead) continue;
            for (int j = i + 1; j < units.size(); j++) {
                Model.Unit b = units.get(j); if (b.dead) continue;
                boolean sameSide = a.side == b.side;
                double ra = collideRadius(a), rb = collideRadius(b);
                if (ra <= 0 || rb <= 0) continue;
                // 步兵之间允许轻微拥挤，只做弱推挤；载具/舰船/重坦不可叠堆
                boolean infantryPair = a.role.equals("inf") && b.role.equals("inf");
                double dx = b.x - a.x, dy = b.y - a.y, d = Math.hypot(dx, dy), min = ra + rb;
                if (d <= 0 || d >= min) continue;
                double need = (min - d) * (infantryPair ? 0.55 : 0.85);
                if (!sameSide) need *= 0.70;
                // 位移按「谁在动谁让路」分摊：站定的单位权重 0，会被推的是后来的那个。
                // 原来是两边各推一半，所以停着的单位会被走过来的顶开——就是「后面的推着前面的走」。
                // 质量加权：重车几乎不让路（谢尔曼 3.2 / 轻坦 1.8 / 步兵 0.5），
                // 再乘「谁在动」的权重；停着的重车被顶也不动 —— 这才是"一挤就走"的正解
                double wa = mobileWeight(a) * massOf(a), wb = mobileWeight(b) * massOf(b), sum = wa + wb;
                double ka = (sum <= 0.001) ? 0.5 : wa / sum;
                double kb = 1.0 - ka;
                // 载具的推挤矢量要拆到车体轴上：纵向（前后倒车）全给，横向只留一点，
                // 否则被顶时就变成横着平移，看着像滑冰
                trackedShift(a, -dx / d, -dy / d, need * ka, dt, this.shiftA);
                trackedShift(b, dx / d, dy / d, need * kb, dt, this.shiftB);
                double ax = a.x + this.shiftA[0], ay = a.y + this.shiftA[1];
                double bx = b.x + this.shiftB[0], by = b.y + this.shiftB[1];
                // 推挤不能把单位推进不可通行的地形（原来没有这道闸，会出现被挤进水里/悬崖里）
                if (passable((int) (ax / Model.TILE), (int) (ay / Model.TILE), a.role, a.armor)) { a.x = ax; a.y = ay; }
                if (passable((int) (bx / Model.TILE), (int) (by / Model.TILE), b.role, b.armor)) { b.x = bx; b.y = by; }
            }
        }
    }

    private void aiBuild(String type, List<Model.Building> bases) {
        Model.BuildingDef d = Model.BUILDINGS.get(type);
        for (Model.Building b : bases) {
            if (!b.type.equals("hq")) continue;
            for (int dist = 3; dist <= 6; dist++) {
                for (int[] dir : DIRS) {
                    int x = b.tx + dir[0] * dist, y = b.ty + dir[1] * dist;
                    if (canPlaceNear(E,x,y,d.w,d.h) && placeBuilding(E,type,x,y,false) != null) return;
                }
            }
        }
    }

    private String pickRole(String role, String fallback) {
        String id = aiUnit(role);
        if (id != null) return id;
        return (factionE == Model.SIDE_KMT || factionE == Model.SIDE_PLA) ? fallback : null;
    }

    private void aiUpdate(double dt) {
        aiTimer -= dt;
        if (aiTimer <= 0) {
            aiTimer = 8;
            List<Model.Building> eb = new ArrayList<>();
            for (int bi = 0; bi < buildings.size(); bi++) {
                Model.Building b = buildings.get(bi);
                if (b.side == E && !b.dead) eb.add(b);
            }
            // AI 也按同一套分级推进：先升本，再把厂级追平本部
            if (hqLevelE < 4 && wealth(E) >= 320) upgradeHq(E);
            for (Model.Building fb : eb) if (isFactory(fb.type) && canUpgradeFactory(fb)) upgradeFactory(fb);
            long res = eb.stream().filter(b -> b.type.equals("resource")).count();
            long bar = eb.stream().filter(b -> b.type.equals("barracks")).count();
            long fac = eb.stream().filter(b -> b.type.equals("warfactory")).count();
            if (res < 2 && funds[E] >= 100) {
                aiBuild("resource", eb);
            } else if (bar == 0 && funds[E] >= 120) {
                aiBuild("barracks", eb);
            } else if (fac == 0 && hqLevelE >= 2 && funds[E] >= 180) {
                aiBuild("warfactory", eb);
            }
            for (Model.Building b : eb) {
                if (b.queue.size() >= 4) continue;
                if (b.type.equals("barracks")) {
                    queueProduction(E, pickRole("inf", "kmt_infantry"));
                    if (rng.nextDouble() < 0.5) queueProduction(E, pickRole("arty", "kmt_mortar"));
                } else if (b.type.equals("warfactory")) {
                    queueProduction(E, pickRole(rng.nextDouble() < 0.5 ? "afv" : "tank", "kmt_t26"));
                } else if (b.type.equals("airfield")) {
                    queueProduction(E, pickRole("heli", "kmt_r4"));
                    if (hqLevelE >= 3) queueProduction(E, pickRole("fighter", "kmt_p40"));
                    if (hqLevelE >= 4) queueProduction(E, pickRole("bomber", "kmt_sb2"));
                } else if (b.type.equals("shipyard")) {
                    queueProduction(E, pickRole("ship", "kmt_gunboat"));
                }
            }
        }
        for (int ui = 0; ui < units.size(); ui++) {
            Model.Unit u = units.get(ui);
            if (u.side != E || u.dead || u.target != null || u.march || u.hold) continue;
            Model.Building pb = null;
            for (int bi = 0; bi < buildings.size(); bi++) {
                Model.Building b = buildings.get(bi);
                if (b.side == P && !b.dead) { pb = b; break; }
            }
            if (pb != null) { moveUnitTo(u, pb.x(), pb.y()); u.march = true; }
        }
    }

    public boolean hasBuilding(int side, String type) {
        for (Model.Building b : buildings) {
            if (b.side == side && !b.dead && b.type.equals(type)) return true;
        }
        return false;
    }

    public int hqLevel(int side) { return side == P ? hqLevelP : hqLevelE; }

    /** 停机坪数量上限：3 本 2 座，4 本 8 座；其余科技等级不可建。 */
    public int apronLimit(int side) {
        int lv = hqLevel(side);
        if (lv >= 4) return 6;
        if (lv >= 3) return 2;
        return 0;
    }

    public int countBuildings(int side, String type) { return countOf(side, type); }

    private int countOf(int side, String type) {
        int n = 0;
        for (Model.Building b : buildings) if (b.side == side && !b.dead && b.type.equals(type)) n++;
        return n;
    }

    public static final double[] HQ_UPG_TIME = {0, 10, 14, 18};

    public boolean canUpgradeHq(int side) {
        if (hqLevel(side) >= 4 || wealth(side) < 200) return false;
        for (Model.Building b : buildings)
            if (b.side == side && !b.dead && b.type.equals("hq")) return !b.upgrading;
        return false;
    }

    public boolean upgradeHq(int side) {
        Model.Building hq = null;
        for (Model.Building b : buildings)
            if (b.side == side && !b.dead && b.type.equals("hq")) { hq = b; break; }
        if (!canUpgradeHq(side) || hq == null) return false;
        spend(side, 200);
        hq.upgrading = true;
        hq.upgradeTimer = HQ_UPG_TIME[hqLevel(side)];
          if (side == P) evUpgStart++;
        return true;
    }

    public boolean canPlace(int tx, int ty, int w, int h) {
        if (tx < 0 || ty < 0 || tx + w > Model.MAP || ty + h > Model.MAP) return false;
        float elevation=Battlefield.elevation(terrain[ty*Model.MAP+tx]);
        for (int y = ty; y < ty + h; y++) for (int x = tx; x < tx + w; x++)
            if (tileBlocked(x,y) || Battlefield.elevation(terrain[y*Model.MAP+x]) != elevation) return false;
        return true;
    }

    public static final double BUILD_RADIUS = 7;

    /** 建筑基座范围内有没有活着的单位（含载具/步兵），有就不许落地，免得把车卡进房子。 */
    private boolean unitsInFootprint(int tx, int ty, int w, int h) {
        double x0 = tx * (double) Model.TILE, y0 = ty * (double) Model.TILE;
        double x1 = (tx + w) * (double) Model.TILE, y1 = (ty + h) * (double) Model.TILE;
        for (Model.Unit u : units) {
            if (u.dead || u.alt > 0) continue;
            double r = collideRadius(u);
            if (u.x + r > x0 && u.x - r < x1 && u.y + r > y0 && u.y - r < y1) return true;
        }
        return false;
    }

    public boolean canPlaceNear(int side, int tx, int ty, int w, int h) {
        if (!canPlace(tx, ty, w, h)) return false;
        if (unitsInFootprint(tx, ty, w, h)) return false;
        if (terrain[ty*Model.MAP+tx]==6) return true;
        double cx = tx + w / 2.0, cy = ty + h / 2.0;
        for (Model.Building b : buildings) {
            if (b.side != side || b.dead) continue;
            double bcx = b.tx + b.w / 2.0, bcy = b.ty + b.h / 2.0;
            if (Math.hypot(cx - bcx, cy - bcy) <= BUILD_RADIUS) return true;
        }
        return false;
    }

    private void checkEnd() {
        Model.Building pHq = null, eHq = null;
        for (Model.Building b : buildings) {
            if (b.type.equals("hq") && b.side == P) pHq = b;
            if (b.type.equals("hq") && b.side == E) eHq = b;
        }
        if (eHq == null) { gameOver = true; result = "win"; }
        else if (pHq == null) { gameOver = true; result = "lose"; }
    }
}
