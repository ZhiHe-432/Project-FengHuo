package com.fenghuo.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 数值表与实体定义（纯 JDK，不依赖渲染框架，双端共用）。
 * 定稿口径：两阵营 国民革命军(0) / 人民武装(1)；护甲 1 步兵/侦察机、2 轻甲、3 重甲/战机/船只、4 建筑。
 * 武器：mg 机枪、mortar 迫击炮、cannon 坦克炮/舰炮、bomb 航空炸弹、aa 防空炮。
 */
public class Model {

    public static final int TILE = 32;
    /** 当前战区边长（格）。内置图固定 80；自定义地图开局前由 MainApp 调 setMapSize 切换（v1 仅正方形）。 */
    public static int MAP = 80;
    public static int WORLD = TILE * MAP;
    public static void setMapSize(int side) {
        if (side < 16 || side > 512) return;
        MAP = side;
        WORLD = TILE * side;
    }
    public static final int VW = 1280;
    public static final int VH = 720;

    public static final int SIDE_KMT = 0; // 国民革命军
    public static final int SIDE_PLA = 1; // 人民武装
    public static final int SIDE_NEUTRAL = -1; // 地图预置的中立平民建筑（不属于任一参战方）
    public static final int NEUTRAL_COLOR = 0x9C9788;

    // 队伍配色槽：同阵营多玩家可轮换套色；素模中性底色，队色只染标识件/描边。
    public static final int[] TEAM_COLORS = {0x7EA84A, 0xA8443A, 0x3A6AC0, 0xC9A43A, 0x7A4A8A, 0x3A8A8A};
    public static int teamColor(int side) {
        if (side == SIDE_NEUTRAL) return NEUTRAL_COLOR;
        return TEAM_COLORS[Math.abs(side) % TEAM_COLORS.length];
    }

    /** 多玩家 PVP 配色槽位：0..TEAM_COLORS.length-1；与 side 解耦，同阵营不同玩家可分到不同槽位。 */
    public static int teamColorForSlot(int slot) {
        return TEAM_COLORS[Math.floorMod(slot, TEAM_COLORS.length)];
    }

    /** side 作为默认槽位（KMT=0 绿 / PLA=1 红）；slot>=0 时优先使用显式玩家槽位（PVP 用）。 */
    public static int teamColor(int side, int slot) {
        if (side == SIDE_NEUTRAL) return NEUTRAL_COLOR;
        return slot >= 0 ? teamColorForSlot(slot) : teamColor(side);
    }

    /** 可被攻击目标的统一接口，单位与建筑都实现它。 */
    public static final double DAMAGE_SMOKE_HP=.72, DAMAGE_FIRE_HP=.48, DAMAGE_STRUCTURE_HP=.28;

    public interface Target {
        double x();
        double y();
        int side();
        int armor();
        double hp();
        boolean dead();
        void kill();
        void damage(double dmg);
    }

    // ---------------- 武器 ----------------
    public static class WeaponDef {
        public final int[] mul;      // 对 1/2/3/4 级护甲的伤害倍率（百分比）
        public final double aoe;     // AOE 半径（格），0 为单体
        public final int speed;      // 弹道速度 px/s
        public final int color;      // 弹道颜色（ARGB）
        public final int burst;             // 重机：一轮点射发数，1 为单发
        public final double burstInterval;  // 点射内每发间隔（秒）
        public final double burstCooldown;  // 一轮打完后的冷却（秒）

        public WeaponDef(int[] mul, double aoe, int speed, int color) {
            this(mul, aoe, speed, color, 1, 0, 0);
        }
        public WeaponDef(int[] mul, double aoe, int speed, int color,
                         int burst, double burstInterval, double burstCooldown) {
            this.mul = mul; this.aoe = aoe; this.speed = speed; this.color = color;
            this.burst = burst; this.burstInterval = burstInterval;
            this.burstCooldown = burstCooldown;
        }
    }

    public static final Map<String, WeaponDef> WEAPONS = new HashMap<>();

    public static int recoilTier(String w) {
        if (w == null) return 1;
        switch (w) {
            case "rifle": case "mg": case "mg_light": case "sherman_mg": case "mg_twin":
            case "aa": case "bomb": case "torpedo":
                return 0;
            case "mortar": case "heavy_arty":
                return 2;
            default:
                return 1;
        }
    }

    public static double recoilDecay(String w) {
        switch (recoilTier(w)) {
            case 0: return 3.0;
            case 2: return 1.6;
            default: return 2.4;
        }
    }
    /** 机枪类武器：靠炮塔/枪架瞄准，不要求车体先摆正。 */
    public static boolean isMachineGun(String w) {
        if (w == null) return false;
        switch (w) {
            case "rifle": case "mg": case "mg_light": case "mg_heavy": case "mg_twin": case "sherman_mg":
                return true;
            default:
                return false;
        }
    }

    static {
        WEAPONS.put("rifle",   new WeaponDef(new int[]{100, 22, 6, 3},   0,   360, 0xC9B98A));
        // 便携炮兵携行态自卫手枪（不消耗炮弹、短射程、低伤害）
        WEAPONS.put("pistol",  new WeaponDef(new int[]{115, 18, 5, 2},   0,   360, 0xD8C89A));
        WEAPONS.put("mg",      new WeaponDef(new int[]{120, 42, 12, 6},  0,   620, 0xF2E6C0));
        WEAPONS.put("mg_light", WEAPONS.get("mg"));
        WEAPONS.put("mg_heavy", new WeaponDef(new int[]{55, 78, 96, 72}, 0,   480, 0xE8B06A, 5, .12, 2.6));
        // 314 双联机枪：3 发点射、对步兵高倍率，专治散兵
        WEAPONS.put("mg_twin", new WeaponDef(new int[]{180, 34, 8, 4}, 0, 720, 0xFFF2B0, 3, .075, .95));
        WEAPONS.put("mortar",  new WeaponDef(new int[]{100, 80, 70, 60}, 1.2, 300, 0xFFB457));
        WEAPONS.put("cannon",  new WeaponDef(new int[]{70, 100, 110, 50}, 0.6, 340, 0xFFD27A));
        WEAPONS.put("bomb",    new WeaponDef(new int[]{60, 90, 120, 100}, 1.5, 260, 0xE88A4A));
        WEAPONS.put("aa",      new WeaponDef(new int[]{10, 20, 130, 10}, 0,   460, 0x9AD0E8));
        WEAPONS.put("sherman_cannon", new WeaponDef(new int[]{48,100,138,72},.45,365,0xFFCA80));
        WEAPONS.put("sherman_mg", new WeaponDef(new int[]{145,35,8,4},0,660,0xFFF0AD));
        WEAPONS.put("heavy_arty",new WeaponDef(new int[]{92,90,78,70},1.6,295,0xF0BB81));
        WEAPONS.put("torpedo", new WeaponDef(new int[]{10, 75, 125, 35}, 0, 280, 0xA1C7D1));
        // 日/美舰船线：驱逐舰速射舰炮 / 巡洋舰中口径炮 / 战列舰重炮 / 航母舰载机远程打击
        WEAPONS.put("naval_destroyer", new WeaponDef(new int[]{45, 85, 105, 55}, 0.35, 420, 0xFFD27A));
        WEAPONS.put("naval_cruiser", new WeaponDef(new int[]{55, 95, 120, 90}, 0.8, 380, 0xFFC47A));
        WEAPONS.put("naval_heavy", new WeaponDef(new int[]{65, 100, 130, 130}, 1.5, 340, 0xFFB060));
        WEAPONS.put("carrier_air", new WeaponDef(new int[]{70, 90, 110, 100}, 1.3, 260, 0xE88A4A));
        // 舰载副炮 / 高平两用副炮：口径小、射速快，可兼顾水面与低空（主炮之外的第二武器槽）
        WEAPONS.put("naval_secondary", new WeaponDef(new int[]{40, 55, 75, 35}, 0, 560, 0xFFE0A0));
        WEAPONS.put("rocket",  new WeaponDef(new int[]{100, 80, 70, 60}, 0.4, 420, 0xFFC26A));
    }

    // ---------------- 单位 ----------------
    public static class UnitDef {
        public final String nameKey, weapon, factory, role;
        public final int faction, tier, hp, armor, cost, pop, size, alt;
        public int cells = 1; // 占地格：步兵/轻中装 1，重型坦克 2×2
        public int fLevel = 1; // 生产建筑内部分级要求(1–3)

        public final double speed, range, dmg, interval, prod, ammo, maxFuel;
        // ---- 战斗射程带/脱战半径（单位：格 / 射程比例），由兵种与武器自动给默认值 ----
        public final double minRangeTiles, preferredFrac, leashTiles;
        // ---- 兵种线挂接：改装型通过 parent 指向其原型单位 ID ----
        public String parent = "";     // 原型单位 ID；空串表示该型即原型
        // ---- 游戏内分支（全球行动式原型/改装，参与本局生产锁定）----
        public String visualAsset = "";
        public int[] airProfile;
        public String branch = "proto"; // proto 原型 / mod 改装
        // ---- 背景标签：仅文案与设定，不参与生产锁定与平衡 ----
        public String variant = "stock"; // stock 常规 / captured 缴获 / aid 苏援
        public String tags = "";      // 派系/缴获等文案标签，逗号分隔，不参与平衡
        // ---- 纯空优战机：不索敌、不攻击地面目标（建筑/地面单位）----
        public boolean noGround = false;
        // ---- 支援机：不索敌不开火，光环范围内为友方回血并增攻 ----
        public boolean support = false;
        /** 仅在 PVP 可出：战役/PVE 建造与备战列表一律不出现，图鉴仍可见。 */
        public boolean pvpOnly = false;
        public double healRate = 0, buffMul = 0, auraRadius = 0;
        // ---- 炮兵区域轰炸 / 部署 / 补给参数（0 表示按武器默认值）----
        public double artyDeployTime = 0;      // 展开炮架前摇（秒）
        public double artyRecharge = 0;        // 野外缓慢补给：每发所需秒数
        public double artyHqRecharge = 0;      // 靠近我方指挥中心快速补给：每发所需秒数
        public double artyRangeMul = 1.25;     // 部署态区域轰炸射程倍率
        public double artySpread = 0;          // 区域轰炸落点散布半径（格）
        public double artyInterval = 0;        // 区域轰炸两发间隔（秒）
        public double fireArcDeg = 0;           // 正面射界总角度（度）；0 = 全向可射，>0 必须先转向对准
        // ---- 多武器挂载：主武器之外可再挂 1~2 个独立副武器槽（同轴机枪 / 舰炮副炮 / 防空炮等）----
        public String auxWeapon = "", aux2Weapon = "";
        public double auxRangeTiles = 0, auxDmg = 0, auxInterval = 0.6;
        public double aux2RangeTiles = 0, aux2Dmg = 0, aux2Interval = 0.8;

        public UnitDef(String nameKey, String weapon, String factory, String role,
                       int faction, int tier, int hp, int armor, int cost, int pop, int size,
                       double speed, double range, double dmg, double interval, double prod, double ammo,
                       int alt, double maxFuel) {
            this.nameKey = nameKey; this.weapon = weapon; this.factory = factory; this.role = role;
            this.faction = faction; this.tier = tier; this.hp = hp; this.armor = armor;
            this.cost = cost; this.pop = pop; this.size = size;
            this.speed = speed; this.range = range; this.dmg = dmg; this.interval = interval;
            this.prod = prod; this.ammo = ammo; this.alt = alt; this.maxFuel = maxFuel;
            double minR = 0, pref = 0.85, leash = 8.0;
            if ("mortar".equals(weapon)) { minR = 2.0; pref = 0.90; leash = 7.5; }
            else if ("heavy_arty".equals(weapon)) { minR = 2.5; pref = 0.90; leash = 8.5; }
            else if ("sherman_cannon".equals(weapon) || "cannon".equals(weapon)) { pref = 0.88; leash = 9.5; }
            else if ("aa".equals(weapon)) { pref = 0.90; leash = 8.0; }
            if ("inf".equals(role)) { pref = 0.80; leash = 8.0; }
            else if ("arty".equals(role)) { minR = Math.max(minR, 2.0); pref = 0.90; leash = 7.5; }
            else if ("tank".equals(role)) { pref = 0.88; leash = 9.5; }
            else if ("afv".equals(role)) { pref = 0.85; leash = 8.5; }
            else if ("ship".equals(role)) { pref = 0.85; leash = 20.0; }
            else if ("heli".equals(role)) { pref = 0.88; leash = 13.0; }
            else if ("recon".equals(role) || "fighter".equals(role) || "bomber".equals(role)) {
                pref = 0.90; leash = 14.0;
            }
            this.minRangeTiles = minR; this.preferredFrac = pref; this.leashTiles = leash;
        }

        /** 派生变体挂接基类链与标签，不改基类数值。 */
        public UnitDef decorate(String parent, String variant, String tags) {
            this.parent = parent; this.variant = variant; this.tags = tags;
            return this;
        }

        /** 标记为纯制空战机：不攻击地面。 */
        public UnitDef airSuperiority() { this.noGround = true; return this; }
        /** 标记为支援机：不索敌不开火，auraRadius 范围内为友方回血 healRate 点/秒、增攻 buffMul。 */
        public UnitDef support(double heal, double buff, double aura) {
            this.support = true; this.healRate = heal; this.buffMul = buff; this.auraRadius = aura; return this;
        }
        /** 指定生产建筑内部等级要求。 */
        public UnitDef factoryLevel(int lv) { this.fLevel = lv; return this; }
        /** 标记为 PVP 专用单位。 */
        public UnitDef pvpOnly() { this.pvpOnly = true; return this; }

        /** 挂载第一副武器（同轴机枪 / 副炮 / 近防炮）；独立索敌、独立冷却，可与主炮同时开火。 */
        public UnitDef aux(String weapon, double rangeTiles, double dmg, double interval) {
            this.auxWeapon = weapon; this.auxRangeTiles = rangeTiles; this.auxDmg = dmg; this.auxInterval = interval;
            return this;
        }
        /** 挂载第二副武器（大型舰艇的第二副炮 / 专用防空炮）。 */
        public UnitDef aux2(String weapon, double rangeTiles, double dmg, double interval) {
            this.aux2Weapon = weapon; this.aux2RangeTiles = rangeTiles; this.aux2Dmg = dmg; this.aux2Interval = interval;
            return this;
        }

        /** 炮兵专属参数：前摇、野外补给、指挥中心快补、部署射程倍率、落点散布、齐射间隔。 */
        public UnitDef artilleryTuning(double deploy, double recharge, double hqRecharge,
                                       double rangeMul, double spreadTiles, double volleyInterval) {
            this.artyDeployTime = deploy; this.artyRecharge = recharge; this.artyHqRecharge = hqRecharge;
            this.artyRangeMul = rangeMul; this.artySpread = spreadTiles; this.artyInterval = volleyInterval;
            return this;
        }

    }

    /** 该机型的设计载弹量：以后改 UnitDef.ammo 就够，预览与实投都读这里。 */
    public static int bombCapacity(String type) {
        UnitDef d = UNITS.get(type);
        if (d == null) return 4;
        if (Double.isInfinite(d.ammo) || d.ammo <= 0) return 4;
        return Math.max(1, (int) d.ammo);
    }

    /** 本次可投弹数：无限弹按设计载弹量显示，有限弹取剩余值并夹在设计值内。 */
    public static int bombLoadOf(Unit u) {
        if (u == null) return 0;
        int cap = bombCapacity(u.type);
        if (Double.isInfinite(u.ammo)) return cap;
        return Math.max(0, Math.min(cap, (int) u.ammo));
    }

    // ---------------- 炮兵统一参数（区域轰炸 / 部署 / 弹药补给） ----------------
    /** 属于炮兵回路：普通迫击炮、重炮 sFH18 以及战役里的九二式/M2 迫击炮。 */
    public static boolean isArtilleryUnit(Unit u) {
        if (u == null) return false;
        if ("arty".equals(u.role) || "kmt_sfh18".equals(u.type)) return true;
        if (u.artyStatsCached) return true;
        return "mortar".equals(u.weapon) || "heavy_arty".equals(u.weapon);
    }

    /** 真正的炮弹武器；携行态的手枪不属于炮兵武器，不消耗炮弹。 */
    public static boolean isArtilleryWeapon(String w) {
        return "mortar".equals(w) || "heavy_arty".equals(w);
    }

    /** 该单位正面射界半角（弧度）；0 表示全向可射。sFH18 受炮架射界限制。 */
    public static double fireArcHalfRad(Unit u) {
        UnitDef d = artilleryDef(u);
        if (d == null || d.fireArcDeg <= 0) return 0;
        return Math.toRadians(d.fireArcDeg) * 0.5;
    }
    /** 出生结算（含指挥官加成）后调用：缓存真实炮兵面板，先进入单兵携行态（背炮+手枪）。 */
    public static void artilleryInit(Unit u) {
        if (u == null || !isArtilleryUnit(u)) return;
        if (!u.artyStatsCached) {
            u.artyBaseWeapon = u.weapon;
            u.artyBaseDmg = u.dmg;
            u.artyBaseInterval = u.interval;
            u.artyBaseRange = u.range;
            u.artyStatsCached = true;
        }
        artilleryEnterCarry(u);
    }

    /** 切到携行态：背炮行军，遇敌只掏手枪自卫（不吃炮弹）。 */
    public static void artilleryEnterCarry(Unit u) {
        if (u == null || !u.artyStatsCached) return;
        boolean heavy = "kmt_sfh18".equals(u.type);
        u.weapon = "pistol";
        u.range = (heavy ? 2.8 : 2.4) * TILE;
        u.dmg = heavy ? 10.0 : 9.0;
        u.interval = heavy ? 0.95 : 0.85;
        u.minRange = 0;
        u.preferredRange = Math.max(1.0, u.range * 0.85);
        u.artyDeployed = false;
        u.artyDeploying = false;
        u.artyUndeploying = false;
        u.artyUndeployT = 0;
    }

    /** 切到部署态：架炮完成，恢复真实炮兵武器/伤害/射速，并放大射程。 */
    public static void artilleryEnterDeployed(Unit u) {
        if (u == null || !u.artyStatsCached) return;
        UnitDef d = artilleryDef(u);
        u.weapon = u.artyBaseWeapon;
        u.dmg = u.artyBaseDmg;
        u.interval = u.artyBaseInterval;
        double mul = artilleryRangeMul(u);
        u.range = u.artyBaseRange * mul;
        u.minRange = d != null ? d.minRangeTiles * TILE : 0;
        u.preferredRange = Math.max(1.0, u.range * (d != null ? d.preferredFrac : 0.9));
    }

    public static UnitDef artilleryDef(Unit u) {
        if (u == null) return null;
        return UNITS.get(u.type);
    }

    public static int artilleryCapacity(Unit u) {
        UnitDef d = artilleryDef(u);
        if (d == null || Double.isInfinite(d.ammo) || d.ammo <= 0) return 6;
        return Math.max(1, (int) Math.round(d.ammo));
    }

    public static double artilleryDeployTime(Unit u) {
        UnitDef d = artilleryDef(u);
        return d != null && d.artyDeployTime > 0 ? d.artyDeployTime : ("kmt_sfh18".equals(u != null ? u.type : "") ? 2.8 : 1.7);
    }

    /** 每秒恢复炮弹所需时间（秒/发）：sFH18 明显快于普通迫击炮，靠近指挥部再加速。 */
    public static double artilleryRechargeTime(Unit u, boolean nearHq) {
        UnitDef d = artilleryDef(u);
        if (d == null) return nearHq ? 4.5 : 16.0;
        double slow = d.artyRecharge > 0 ? d.artyRecharge : 16.0;
        double fast = d.artyHqRecharge > 0 ? d.artyHqRecharge : 4.5;
        return nearHq ? fast : slow;
    }

    public static double artilleryRangeMul(Unit u) {
        UnitDef d = artilleryDef(u);
        return d != null && d.artyRangeMul > 0 ? d.artyRangeMul : 1.25;
    }

    public static double artillerySpread(Unit u) {
        UnitDef d = artilleryDef(u);
        return d != null && d.artySpread > 0 ? d.artySpread : 1.6;
    }

    public static double artilleryInterval(Unit u) {
        UnitDef d = artilleryDef(u);
        return d != null && d.artyInterval > 0 ? d.artyInterval : 0.55;
    }

    /** 区域轰炸落点覆盖半径（格）：比散布再大一圈，便于 UI 画落区。 */
    public static double artilleryBarrageRadius(Unit u) {
        return artillerySpread(u) + 0.8;
    }

    // alt: 0 地面/水面, 1 低空, 2 高空
    public static final Map<String, UnitDef> UNITS = new HashMap<>();

    /** PVP 模式开关：为 true 时 pvpOnly 单位才进入建造与备战候选。 */
    public static boolean pvpMode = false;
    static {
        // ---- 国民革命军 · 兵营 ----
        UNITS.put("kmt_infantry", new UnitDef("unit.kmt_infantry", "mg", "barracks", "inf",
                SIDE_KMT, 1, 100, 1, 60, 1, 9, 1.55, 1.7, 8, 0.8, 6, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));
        UNITS.put("kmt_mortar",   new UnitDef("unit.kmt_mortar", "mortar", "barracks", "arty",
                SIDE_KMT, 1, 90, 1, 100, 2, 10, 1.15, 5.0, 60, 2.6, 8, 6, 0, Double.POSITIVE_INFINITY)
                .artilleryTuning(1.6, 16.0, 4.0, 1.25, 1.5, 0.50));
        // ---- 人民武装 · 兵营 ----
        UNITS.put("pla_militia",   new UnitDef("unit.pla_militia", "mg", "barracks", "inf",
                SIDE_PLA, 1, 90, 1, 50, 1, 9, 1.65, 1.7, 7, 0.9, 5, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));
        UNITS.put("pla_mortar",    new UnitDef("unit.pla_mortar", "mortar", "barracks", "arty",
                SIDE_PLA, 1, 85, 1, 90, 2, 10, 1.10, 4.6, 55, 2.8, 8, 5, 0, Double.POSITIVE_INFINITY)
                .artilleryTuning(1.8, 17.0, 4.2, 1.25, 1.4, 0.52));
        // ---- 川军（第二十二集团军出川抗战）：一个兵种，三套外观按实例轮换 ----
        UNITS.put("chuan_infantry", new UnitDef("unit.chuan_infantry", "mg", "barracks", "inf",
                SIDE_KMT, 1, 93, 1, 52, 1, 9, 1.58, 1.65, 8, 0.85, 6, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));

        // ---- 国民革命军 · 车厂 ----
        UNITS.put("kmt_ba20",   new UnitDef("unit.kmt_ba20", "mg", "warfactory", "afv",
                SIDE_KMT, 2, 200, 2, 140, 2, 12, 1.65, 2.8, 15, 1.4, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));
        UNITS.put("kmt_panzer314", new UnitDef("unit.kmt_panzer314", "mg_twin", "warfactory", "afv",
                SIDE_KMT, 1, 220, 2, 155, 3, 12, 1.55, 2.9, 11, 1.05, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));
        UNITS.get("kmt_panzer314").factoryLevel(1);
        UNITS.put("kmt_t26",    new UnitDef("unit.kmt_t26", "cannon", "warfactory", "tank",
                SIDE_KMT, 2, 260, 2, 160, 3, 13, 1.45, 5.2, 28, 1.6, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY)
                .aux("mg", 3.0, 9, 0.62));
        UNITS.put("kmt_sherman", new UnitDef("unit.kmt_sherman", "sherman_cannon", "warfactory", "tank",
                SIDE_KMT, 3, 420, 3, 260, 5, 14, 1.35, 6.0, 40, 2.0, 12, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));
        UNITS.get("kmt_sherman").cells = 2;
        UNITS.get("kmt_ba20").factoryLevel(1);
        UNITS.get("kmt_t26").factoryLevel(2);
        UNITS.get("kmt_sherman").factoryLevel(3);
        // ---- 人民武装 · 车厂 ----
        UNITS.put("pla_type95",  new UnitDef("unit.pla_type95", "mg", "warfactory", "afv",
                SIDE_PLA, 2, 170, 2, 120, 2, 12, 1.55, 3.2, 13, 1.5, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY)
                .aux("mg", 2.8, 6, 0.70));
        UNITS.put("pla_type94",  new UnitDef("unit.pla_type94", "mg", "warfactory", "afv",
                SIDE_PLA, 2, 150, 2, 110, 2, 11, 1.45, 3.0, 11, 1.6, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY)
                .aux("mg", 2.8, 6, 0.70));
        UNITS.put("pla_chiha",   new UnitDef("unit.pla_chiha", "cannon", "warfactory", "tank",
                SIDE_PLA, 3, 330, 3, 200, 4, 13, 1.30, 5.4, 32, 1.9, 11, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY)
                .aux("mg", 3.1, 9, 0.62));
        UNITS.get("pla_chiha").cells = 2;
        // 功臣号不是独立车型：它就是这一台缴获的九七式改，玩家侧直接叫功臣号（见 strings 与 annotate）。
        UNITS.get("pla_type95").factoryLevel(1);
        UNITS.get("pla_type94").factoryLevel(1);
        UNITS.get("pla_chiha").factoryLevel(3);

        // ---- 国民革命军 · 机场 · 侦察（二本低空）----
        UNITS.put("kmt_o2mc",  new UnitDef("unit.kmt_o2mc", "mg", "airfield", "recon",
                SIDE_KMT, 2, 120, 1, 120, 2, 11, 2.20, 1.8, 6, 1.2, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY));
        UNITS.put("kmt_o46",   new UnitDef("unit.kmt_o46", "mg", "airfield", "recon",
                SIDE_KMT, 2, 100, 1, 130, 2, 11, 2.40, 1.6, 5, 1.3, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY));
        // ---- 直升机（二本低空）----
        // 口径：抗战中国内没有自研旋翼机，只保留美援 R-4 一架；Fw 61 已剔除。
        UNITS.put("kmt_r4",    new UnitDef("unit.kmt_r4", "support", "airfield", "heli",
                SIDE_KMT, 2, 140, 2, 120, 2, 11, 1.80, 3.2, 0, Double.POSITIVE_INFINITY, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY)
                .support(4.0, 0.25, 3.2));
        UNITS.put("pla_r4",    new UnitDef("unit.pla_r4", "support", "airfield", "heli",
                SIDE_PLA, 2, 140, 2, 120, 2, 11, 1.80, 3.2, 0, Double.POSITIVE_INFINITY, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY)
                .support(4.0, 0.25, 3.2).decorate("kmt_r4", "aid", "美援支援"));
        // ---- 战斗机（三本高空）----
        UNITS.put("kmt_p40",   new UnitDef("unit.kmt_p40", "rocket", "airfield", "fighter",
                SIDE_KMT, 3, 170, 3, 180, 3, 12, 3.90, 2.75, 56, 1.7, 12, Double.POSITIVE_INFINITY, 2, 60));
        UNITS.put("kmt_p51",   new UnitDef("unit.kmt_p51", "mg", "airfield", "fighter",
                SIDE_KMT, 3, 230, 3, 220, 3, 12, 4.45, 2.85, 36, 1.8, 13, Double.POSITIVE_INFINITY, 2, 70));
        UNITS.get("kmt_p51").airSuperiority();
        // ---- 轰炸机（四本高空，载弹量限制，投完返航）----
        UNITS.put("kmt_sb2",   new UnitDef("unit.kmt_sb2", "bomb", "airfield", "bomber",
                SIDE_KMT, 4, 320, 3, 240, 4, 14, 2.10, 3.6, 90, 3.0, 14, 6, 2, 100));
        UNITS.put("kmt_b25",   new UnitDef("unit.kmt_b25", "bomb", "airfield", "bomber",
                SIDE_KMT, 4, 340, 3, 280, 4, 14, 2.10, 3.8, 260, 3.2, 15, 2, 2, 110));
        // ---- 人民武装 · 机场 · 侦察（二本低空）----
        UNITS.put("pla_k15",  new UnitDef("unit.pla_k15", "mg", "airfield", "recon",
                SIDE_PLA, 2, 100, 1, 110, 2, 11, 2.30, 1.7, 5, 1.3, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY));
        UNITS.put("pla_k76",  new UnitDef("unit.pla_k76", "mg", "airfield", "recon",
                SIDE_PLA, 2, 80, 1, 110, 2, 11, 2.50, 1.5, 4, 1.4, 10, Double.POSITIVE_INFINITY, 1, Double.POSITIVE_INFINITY));
        // ---- 直升机：人民武装序列没有旋翼机（史实），二本机场不出低空机 ----
        // ---- 战斗机（三本高空）----
        UNITS.put("pla_i16",  new UnitDef("unit.pla_i16", "rocket", "airfield", "fighter",
                SIDE_PLA, 3, 160, 3, 170, 3, 12, 3.80, 2.65, 50, 1.7, 12, Double.POSITIVE_INFINITY, 2, 60));
        UNITS.put("pla_k51",  new UnitDef("unit.pla_k51", "bomb", "airfield", "fighter",
                SIDE_PLA, 3, 140, 2, 160, 3, 12, 3.45, 3.20, 46, 2.4, 12, 8, 2, Double.POSITIVE_INFINITY));
        // ---- 轰炸机（四本高空）----
        UNITS.put("pla_b99",   new UnitDef("unit.pla_b99", "bomb", "airfield", "bomber",
                SIDE_PLA, 4, 280, 2, 200, 3, 13, 2.00, 3.4, 75, 3.0, 13, 6, 2, 90));
        UNITS.put("pla_k32",   new UnitDef("unit.pla_k32", "bomb", "airfield", "bomber",
                SIDE_PLA, 4, 270, 2, 210, 3, 13, 2.10, 3.3, 72, 2.9, 13, 6, 2, 90));

        // ---- 舰船 · 船坞 ----
        UNITS.put("kmt_gunboat", new UnitDef("unit.kmt_gunboat", "cannon", "shipyard", "ship",
                SIDE_KMT, 2, 300, 3, 220, 4, 15, 0.90, 6.8, 26, 2.2, 14, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY)
                .aux("naval_secondary", 4.4, 10, 0.45).aux2("aa", 3.6, 8, 0.50));
        UNITS.put("pla_skiff",   new UnitDef("unit.pla_skiff", "mg", "shipyard", "ship",
                SIDE_PLA, 1, 140, 1, 100, 2, 13, 1.30, 4.2, 10, 1.6, 10, Double.POSITIVE_INFINITY, 0, Double.POSITIVE_INFINITY));

        // ---- 缴获/援助变体标注：挂基类链，后续派生只覆写差异数值 ----
        UNITS.put("kmt_sfh18",new UnitDef("unit.kmt_sfh18","heavy_arty","barracks","spec",
            SIDE_KMT,3,160,1,245,4,12,.80,10.5,105,3.55,16,12,0,Double.POSITIVE_INFINITY)
            .factoryLevel(3).artilleryTuning(2.8, 6.0, 1.6, 1.25, 2.4, 0.78));
        annotate("kmt_mortar","arty","stock","基础炮兵");
        annotate("kmt_sfh18","arty","stock","德式重炮,三本");
        annotate("pla_mortar",   "arty",   "captured", "缴获改装,炮兵");
        annotate("pla_type95",   "afv",    "captured", "缴获改装");
        annotate("pla_type94",   "afv",    "captured", "缴获改装");
        annotate("pla_chiha",    "tank",   "captured", "功臣号,九七式改,缴获改装,三本,董来扶车组,锦州战役,开国大典受阅");
        annotate("pla_k15",      "recon",  "captured", "缴获改装");
        annotate("pla_k76",      "recon",  "captured", "缴获改装");
        annotate("pla_i16",      "fighter","stock",    "苏援");
        annotate("pla_k51",      "fighter","captured", "缴获改装,对地攻击");
        annotate("pla_b99",      "bomber", "captured", "缴获改装");
        annotate("pla_k32",      "bomber", "captured", "缴获改装");
        UNITS.get("kmt_o2mc").factoryLevel(1);
        UNITS.get("kmt_o46").factoryLevel(1);
        UNITS.get("pla_k15").factoryLevel(1);
        UNITS.get("pla_k76").factoryLevel(1);

        UNITS.get("kmt_r4").factoryLevel(1);
        UNITS.get("pla_r4").factoryLevel(1);
        UNITS.get("kmt_p40").factoryLevel(2);
        UNITS.get("kmt_p51").factoryLevel(2);
        UNITS.get("pla_i16").factoryLevel(2);
        UNITS.get("pla_k51").factoryLevel(2);
        UNITS.get("kmt_sb2").factoryLevel(3);
        UNITS.get("kmt_b25").factoryLevel(3);
        UNITS.get("pla_b99").factoryLevel(3);
        UNITS.get("pla_k32").factoryLevel(3);
        UNITS.get("pla_skiff").factoryLevel(1);
        UNITS.get("kmt_gunboat").factoryLevel(2);
        annotate("kmt_r4",      "",       "aid",      "美援支援");
        annotate("pla_r4",      "kmt_r4", "aid",      "美援支援");
        UNITS.get("pla_r4").visualAsset = "pla_r4"; // 人民军队 R-4 独立导出模型（pla_r4_high/_low.obj）
        annotate("pla_skiff",    "ship",   "captured", "缴获改装,游击");

    }

    private static void annotate(String id, String parent, String variant, String tags) {
        UnitDef d = UNITS.get(id);
        if (d != null) d.decorate(parent, variant, tags);
    }

    static { CampaignRoster.addTo(UNITS); }

    static {
        // 战役名册里的轻迫击炮 / 掷弹筒同样走“单兵携行 ↔ 原地架炮”部署回路
        UnitDef jd = UNITS.get("jp_type92");
        if (jd != null) jd.artilleryTuning(1.4, 15.0, 4.0, 1.22, 1.3, 0.55);
        UnitDef ud = UNITS.get("us_m2");
        if (ud != null) ud.artilleryTuning(1.5, 14.0, 3.8, 1.25, 1.35, 0.50);
        // sFH18：炮架有真实射界，目标在射界外必须先转向对准再开火（±30°，总 60°）
        UnitDef sfh = UNITS.get("kmt_sfh18");
        if (sfh != null) sfh.fireArcDeg = 60.0;
    }

    // ---------------- 建筑 ----------------
    public static class BuildingDef {
        public final String nameKey;
        public final int hp, w, h, cost, armor, range, tier;
        public final boolean civil; // 中立平民/景观建筑：仅由地图预置，不可建造、不可索敌、不参与胜负
        public int powerCost;
        public final String weapon;
        public final double income;

        public BuildingDef(String nameKey, int hp, int w, int h, int cost, int armor,
                           int range, String weapon, double income, int tier) {
            this(nameKey, hp, w, h, cost, armor, range, weapon, income, tier, false);
        }

        public BuildingDef(String nameKey, int hp, int w, int h, int cost, int armor,
                           int range, String weapon, double income, int tier, boolean civil) {
            this.nameKey = nameKey; this.hp = hp; this.w = w; this.h = h; this.cost = cost;
            this.armor = armor; this.range = range; this.weapon = weapon; this.income = income; this.tier = tier;
            this.civil = civil;
        }
    }

    /** 是否为地图编辑器导出的中立平民建筑类型。 */
    public static boolean isCivilBuilding(String type) {
        if (type == null) return false;
        BuildingDef d = BUILDINGS.get(type);
        return d != null && d.civil;
    }

    /** 建筑占地（w×h 格）：12-18 按模型实际视觉占地重新对齐（停机坪 6×6→4×4、车厂 3×3→2×2、机场 5×4→3×2 等），模型显示大小改由 MainApp.bldVisualSpan 独立控制，不再随占地缩放。 */
    public static final Map<String, BuildingDef> BUILDINGS = new HashMap<>();
    static {
        BUILDINGS.put("hq",         new BuildingDef("bld.hq",         1200, 3, 3, 0,   4, 0,    null,   0, 1));
        BUILDINGS.put("barracks",   new BuildingDef("bld.barracks",    600, 2, 2, 120, 4, 0,    null,   0, 1));
        BUILDINGS.put("warfactory", new BuildingDef("bld.warfactory",  700, 2, 2, 180, 4, 0,    null,   0, 1));
        BUILDINGS.put("shipyard",   new BuildingDef("bld.shipyard",    700, 2, 2, 160, 4, 0,    null,   0, 1));
        BUILDINGS.put("airfield",   new BuildingDef("bld.airfield",    800, 3, 2, 200, 4, 0,    null,   0, 2));
        BUILDINGS.put("apron",      new BuildingDef("bld.apron",        500, 4, 4, 100, 4, 0,    null,   0, 3));
        BUILDINGS.put("resource",    new BuildingDef("bld.resource",     400, 2, 2, 100, 4, 0,    null,   8, 1));
        BUILDINGS.put("power",       new BuildingDef("bld.power",       300, 2, 2, 80,  4, 0,    null,   0, 1));
        BUILDINGS.put("turret",     new BuildingDef("bld.turret",      400, 1, 1, 90,  4, 6,    "mg",   0, 1));
        BUILDINGS.put("aa",          new BuildingDef("bld.aa",         400, 1, 1, 120, 4, 7,    "aa",   0, 2));
        BUILDINGS.put("superweapon", new BuildingDef("bld.superweapon",500, 2, 2, 300, 4, 0,    null,   0, 4));
        // 1930s 沪上平民建筑：尺寸与地图编辑器 CIVIL_BUILDING_DEFS 对齐，仅作为中立地图景观预置
        BUILDINGS.put("bld_shikumen", new BuildingDef("bld.shikumen", 99999, 3, 2, 0, 4, 0, null, 0, 0, true));
        BUILDINGS.put("bld_arcade",   new BuildingDef("bld.arcade",   99999, 3, 2, 0, 4, 0, null, 0, 0, true));
        BUILDINGS.put("bld_dept",     new BuildingDef("bld.dept",     99999, 2, 2, 0, 4, 0, null, 0, 0, true));
        BUILDINGS.put("bld_warehouse",new BuildingDef("bld.warehouse",99999, 3, 2, 0, 4, 0, null, 0, 0, true));
        BUILDINGS.put("bld_hq_palace", new BuildingDef("bld.hq_palace", 99999, 3, 3, 0, 4, 0, null, 0, 0, true));
        BUILDINGS.put("bld_civil_ancestral", new BuildingDef("bld.civil_ancestral", 99999, 3, 2, 0, 4, 0, null, 0, 0, true));
        // 电力消耗定额（单位不耗电，仅建筑；默认值，后续可调）
        BUILDINGS.get("warfactory").powerCost = 8;
        BUILDINGS.get("shipyard").powerCost = 8;
        BUILDINGS.get("airfield").powerCost = 8;
        BUILDINGS.get("apron").powerCost = 4;
        BUILDINGS.get("turret").powerCost = 3;
        BUILDINGS.get("aa").powerCost = 3;
        BUILDINGS.get("superweapon").powerCost = 8;
    }

    // ---------------- 实体 ----------------
    public static class Unit implements Target {
        public int id, side, armor, size, alt, cells;
        public int teamSlot = -1;   // PVP 玩家配色槽位（-1 = 跟随 side 默认色）
        public String type, weapon, factory, role;
        public String skin;   // 外观变体覆盖（null = 按 id 自动轮换）
        public double x, y, hp, maxHp, speed, range, dmg, interval, cd, ammo, facing;
        public double fuel, maxFuel;
        public double destX, destY;
        public boolean hasDest;
        public double curSpeed = 0;      // 惯性模型：当前实际速度（像素/秒）
        public double exhaustT = 0;       // 尾气/尾迹粒子计时
        public double turretFacing = 0;  // 炮塔独立朝向（炮管/炮塔件相对车身）
        public double recoil = 0;        // 开火后坐位移，Sim 内回弹衰减
        public float fireHold = 0f;      // 开火后保持端枪计时（渲染摆姿用，秒）
        public double bombX, bombY;      // 轰炸机手动投弹目标点
        public double padX, padY;        // 分配到的停机坪/机场机位槽位（世界坐标，0 未分配）
        public boolean bombRun = false;  // 正在执行投弹航线
        public List<double[]> bombDrops;  // 本次航线逐点落点（世界坐标）
        public int bombDropIdx;
        // 炮兵区域轰炸：前摇展开炮架 → 部署态射程增强 → 依次向落区齐射 → 打空后缓慢补给/回指挥中心快补
        public boolean artyBarrage = false;
        public boolean artyDeployed = false;
        public boolean artyDeploying = false; // 单兵架炮前摇
        public double artyDeployT = 0;
        public boolean artyUndeploying = false; // 收起炮架过渡（耗时结束后才回到携行态，期间不可移动/开火/再展开）
        public double artyUndeployT = 0;
        public boolean artyPendingResupply = false; // 收起完成后自动执行回补给指令
        public int sfhVisStage = 0; // 渲染侧记录 sFH18 展开/收起阶段，用于阶段切换帧补一次尘土（零逐帧分配）
        public boolean artySetupPuffed = false; // 架设中段（携行→部署换模）扬尘只触发一次
        public boolean artyStatsCached = false;
        public String artyBaseWeapon = "";
        public double artyBaseDmg = 0, artyBaseInterval = 0, artyBaseRange = 0;
        public double artyBarrageX, artyBarrageY;
        public int artyBarrageShots = 0;
        public double artyBarrageCd = 0;
        public boolean artyReturningSupply = false;
        public double artyRechargeAcc = 0;
        public double artyResupplyDelay = 0;
        public boolean selected, dead, march, hold, returning, landed, patrolling;
        // 被汽油弹/火焰伤害点燃：满地翻滚试图灭火，滚两下大概率烧死，极小概率扑灭存活
        public boolean burning = false;
        public double burnT = 0, burnNextRoll = 0, burnSpin = 0, burnOriginX = 0, burnOriginY = 0, burnAngle = 0;
        public int burnRolls = 0;
        public boolean burningStopped = false;
        public boolean movingOrder;      // 玩家下达的移动命令：途中不清路径、允许射程内移动开火
        public int orbitDir;
        public double loiterAng;
        public double avoidBias;      // 前向避让的平滑偏置角（弧度），由 Sim 维护
        // 寻路进度监测/脱困：卡住时重算路径，连续卡死则短时侧向偏移绕开拥堵。
        public double navLastX, navLastY, navStuckT;
        public int navStuckCount;
        public double navKickT, navKickSign = 1.0;
        // 战斗智能化 P0：射程带（像素）/ 脱战半径 / 交战状态机与目标锁定
        public double minRange, preferredRange, leashRange;
        public static final int AI_IDLE = 0, AI_ADVANCE = 1, AI_ENGAGE = 2, AI_REPOSITION = 3, AI_RETREAT = 4;
        public int aiState = AI_IDLE;
        public double aiStateT, aiDecideT, aiPlanCd;
        public double targetLockT, targetBestScore;
        public double leashX, leashY;
        public boolean leashInit;
        public double mgDecideT;
        // 巡逻两点：(px1,py1) <-> (px2,py2)，patrolLeg 0 去 A、1 去 B
        public double px1, py1, px2, py2;
        public int patrolLeg;
        // 空战航线状态：0 接近接敌，1 突击掠过，2 脱离宽回转；loopX/loopY 为兜圈点
        public int airState;
        public double loopX, loopY;
        public List<int[]> path;
        public Model.Building landTarget; // 手动指定的降落停机坪（空中单位）
        public Model.Building homePad;    // 持久绑定的停机坪：出战/返航期间仍预留机位
        public double homePadX, homePadY;
        public double padWait;            // 有机位但被别人占住时的等位累计秒数
        public boolean firstSortie;       // 出厂首航：先归场停靠，不自动接敌
            // 有机位但被别人占住时的等位累计秒数
        public Target target;
        // 改装件槽：预留空列表，后续挂接班组强化/附加装备，不影响基类造型
        public final List<String> modSlots = new ArrayList<>();
        public String parent = "", variant = "stock", tags = "", branch = "proto";
        public boolean support = false;   // 支援机：光环回血增攻，不开火
        public double buffMul = 1.0;      // 当前攻击增益倍率，由支援机光环每帧刷新

        public Unit(int id, int side, String type, double x, double y) {
            this.id = id; this.side = side; this.type = type; this.x = x; this.y = y;
            UnitDef d = UNITS.get(type);
            this.hp = d.hp; this.maxHp = d.hp; this.armor = d.armor; this.size = d.size; this.cells = d.cells;
            this.speed = d.speed * TILE * (d.alt > 0 ? 1.35 : 1.0); this.range = d.range * TILE * (d.alt > 0 ? 2.9 : 1.0); this.dmg = d.dmg;
            this.minRange = d.minRangeTiles * TILE * (d.alt > 0 ? 2.9 : 1.0);
            this.preferredRange = Math.max(1.0, this.range * d.preferredFrac);
            this.leashRange = d.leashTiles * TILE * (d.alt > 0 ? 2.0 : 1.0);
            this.interval = d.interval; this.ammo = d.ammo; this.weapon = d.weapon;
            this.factory = d.factory; this.role = d.role;
            this.alt = d.alt; this.maxFuel = d.maxFuel; this.fuel = d.maxFuel;
            this.parent = d.parent; this.variant = d.variant; this.tags = d.tags; this.branch = d.branch;
            this.support = d.support;
            this.orbitDir = id % 2 == 0 ? 1 : -1;
            this.loiterAng = 0;
            this.facing = side == SIDE_KMT ? Math.PI * 0.75 : Math.PI * 1.25;
            // 多武器槽：主武器之外，按 UnitDef 挂载 0~2 个独立副武器（各自索敌/冷却/开火）
            int auxN = (!d.auxWeapon.isEmpty() ? 1 : 0) + (!d.aux2Weapon.isEmpty() ? 1 : 0);
            if (auxN > 0) {
                this.auxWeapons = new String[auxN];
                this.auxRange = new double[auxN]; this.auxDmg = new double[auxN]; this.auxInterval = new double[auxN];
                this.auxCd = new double[auxN]; this.auxFacing = new double[auxN]; this.auxDecideT = new double[auxN];
                this.auxBurstCd = new double[auxN]; this.auxBurstLeft = new int[auxN]; this.auxTargets = new Target[auxN];
                int ai = 0;
                if (!d.auxWeapon.isEmpty()) {
                    this.auxWeapons[ai] = d.auxWeapon; this.auxRange[ai] = d.auxRangeTiles * TILE;
                    this.auxDmg[ai] = d.auxDmg; this.auxInterval[ai] = d.auxInterval; ai++;
                }
                if (!d.aux2Weapon.isEmpty()) {
                    this.auxWeapons[ai] = d.aux2Weapon; this.auxRange[ai] = d.aux2RangeTiles * TILE;
                    this.auxDmg[ai] = d.aux2Dmg; this.auxInterval[ai] = d.aux2Interval;
                }
            }
            // 舰船尾流采样环：只给舰船分配，用于渲染船头两侧推开的 V 形白沫带（不逐帧 new）
            if ("ship".equals(d.role)) {
                int wn = 40;
                this.wakeX = new double[wn]; this.wakeY = new double[wn]; this.wakeF = new double[wn];
                this.wakeT = new double[wn]; this.wakeS = new float[wn];
            }
        }

        public double wheelAngle, trackTravel, mud, damageSmokeAt;
        /** 林中潜行：站在林地里、没开火 = 隐蔽；被敌方靠近或自己开火后 revealed=true */
        public boolean concealed, revealed = true;
        public double machineGunFacing, machineGunCooldown;
        public Target machineGunTarget;
        public int burstLeft = 0;          // 重机本轮点射剩余发数
        public double burstCd = 0;        // 点射内发间冷却
        public double secCooldown = 0;      // 重机整轮冷却
        // 多武器副槽（0=第一副武器，1=第二副武器）
        public String[] auxWeapons;
        public double[] auxRange, auxDmg, auxInterval, auxCd, auxFacing, auxDecideT, auxBurstCd;
        public int[] auxBurstLeft;
        public Target[] auxTargets;
        // 舰船 V 形尾流采样环（固定长度，Sim 写入、MainApp 渲染）
        public double[] wakeX, wakeY, wakeF, wakeT;
        public float[] wakeS;
        public int wakeHead = 0, wakeN = 0;
        public double wakeAcc = 0;
  // 舰船模型可见半长/半宽（世界像素，渲染层按真实包围盒写入，供尾流与船头推水对齐船体）
  public double wakeHL = 0, wakeHW = 0;
        public Target orderedAttackTarget;
        public double productionSpawned = Double.NEGATIVE_INFINITY;
        public float prodExit = 0.0F; // 出厂滑出距离（像素）：从厂房内滑到门口，0=无滑出动画
        // 舰船船坞出厂：从船厂水口内侧沿滑道驶出到口外，滑行期间锁定常规移动/交战（由 Sim 逐帧推进，零分配）
        public double dockExitDur = 0.0, dockExitX0 = 0.0, dockExitY0 = 0.0, dockExitX1 = 0.0, dockExitY1 = 0.0, dockExitFacing = Math.PI * 0.5;
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public int side() { return side; }
        @Override public int armor() { return armor; }
        @Override public double hp() { return hp; }
        @Override public boolean dead() { return dead; }
        @Override public void kill() { dead = true; }
        @Override public void damage(double dmg) { hp -= dmg; }
    }

    public static class Building implements Target {
        public int id, side, tx, ty, w, h, armor, range;
        public int teamSlot = -1;   // PVP 玩家配色槽位（-1 = 跟随 side 默认色）
        public String type, weapon;
        public double x, y, hp, maxHp, income, prodTimer, cd;
        public double turretFacing = 0;   // 工事炮塔独立朝向
        public List<String> queue;
        public List<QueueItem> queueItems;
        public Target target;
        public boolean dead;
        public int level = 1; // 生产建筑内部等级 1–3（不得高于指挥中心本级）
        public boolean upgrading = false;   // 建筑升级中（停产）
        public double upgradeTimer = 0;
        public double constructionStarted = Double.NEGATIVE_INFINITY;
        public boolean constructionDone = true;
        public double upgradeCompleted = Double.NEGATIVE_INFINITY;
        public double disabledUntil, damageSmokeAt;
        public double powerSmokeAt; // 电厂烟囱动态烟下一缕生成时间（渲染层按模型锚点投放）
        public double lastProduced = Double.NEGATIVE_INFINITY;
        public boolean repairing = false; // 是否正在手动维修
        public double rallyX, rallyY; // 集合点
        public boolean hasRally = false;

        public Building(int id, int side, String type, int tx, int ty) {
            this.id = id; this.side = side; this.type = type; this.tx = tx; this.ty = ty;
            BuildingDef d = BUILDINGS.get(type);
            this.w = d.w; this.h = d.h; this.hp = d.hp; this.maxHp = d.hp;
            this.armor = d.armor; this.range = d.range; this.weapon = d.weapon;
            this.income = d.income;
            this.x = tx * TILE; this.y = ty * TILE;
        }

        @Override public double x() { return x + w * TILE / 2.0; }
        @Override public double y() { return y + h * TILE / 2.0; }
        @Override public int side() { return side; }
        @Override public int armor() { return armor; }
        @Override public double hp() { return hp; }
        @Override public boolean dead() { return dead; }
        @Override public void kill() { dead = true; }
        @Override public void damage(double dmg) { hp -= dmg; }
    }

    /** 生产队列单项：进度 / 暂停 / 下单时扣下的全款（取消时全额返还）。 */
    public static class QueueItem {
        public final String type;
        public double progress;
        public final double total, cost, grain;
        public final int pop;
        public boolean paused = false;
        public QueueItem(String type, double total, double cost, double grain, int pop) {
            this.type = type; this.total = total; this.cost = cost; this.grain = grain; this.pop = pop;
        }
    }

    /** 空中单位的高度（3D 模型单位，1 单位 = 1/K 世界像素）：1=低空 2=高空。 */
    public static float altLift3d(int alt) { return alt <= 0 ? 0f : (alt == 1 ? 3.4f : 5.4f); }

    public static class Projectile extends PooledObject {
        private static int FX_SEQ = 1;
        public double x, y, tx, ty, sx, sy, speed, dmg, aoe;
        public int side, alt;
        public String weapon;
        public Target target;
        public boolean arrived;
        public double trailT;   // 弹道拖尾发射累计（秒）
        public int fxSeed;      // 曳光交替 / 视觉种子

        /** 池化专用：无参构造，所有字段由 init 重置，避免上一发的残留数据。 */
        public Projectile() { }

        public Projectile(double x, double y, Target t, String weapon, double dmg, double aoe) {
            init(x, y, t, weapon, dmg, aoe);
        }

        /** 初始化 / 复用重置：从池里取出后必须调用它，返回值方便链式写法。 */
        public Projectile init(double x, double y, Target t, String weapon, double dmg, double aoe) {
            this.x = x; this.y = y; this.sx = x; this.sy = y;
            this.tx = t == null ? x : t.x();
            this.ty = t == null ? y : t.y();
            this.target = t; this.weapon = weapon; this.dmg = dmg; this.aoe = aoe;
            this.speed = WEAPONS.get(weapon).speed;
            this.arrived = false;
            this.side = 0; this.alt = 0;
            this.trailT = 0;
            this.fxSeed = FX_SEQ++;
            return this;
        }

        /** 归还池前断开对目标与武器表的引用，防止旧单位被池子拴住。 */
        @Override protected void onRecycle() { target = null; weapon = null; }
    }

    public static class Particle extends PooledObject {
        public double x, y, vx, vy, life, maxLife;
        public int color;
        public float h3;       // 粒子高度（3D 模型单位）
        public float h3v;      // 垂直速度（3D 模型单位/秒）
        public float gravity;  // 垂直重力（3D 模型单位/秒²）
        public float drag;     // 水平阻尼（1/秒）
        public float size = 1f; // 视觉尺寸倍率
        public float rot;      // 朝向 / 旋转相位（弧度）
        public float spin;     // 旋转角速度（弧度/秒）
        public float add;      // 1=加色发光层，0=普通透明层
        public float seed;     // 0..1 视觉种子（避免每帧随机分配）
        public String kind = "burst"; // 见 Sim 发射端：muzzle_star / smoke_puff / fireball ...

        /** 池化专用：无参构造，字段由 init 重置。 */
        public Particle() { }

        public Particle(double x, double y, int color) { init(x, y, color, "burst"); }

        /** 三参数重载：默认 burst 爆散 */
        public Particle init(double x, double y, int color) { return init(x, y, color, "burst"); }

        public Particle(double x, double y, int color, String kind) { init(x, y, color, kind); }

        /** 初始化 / 复用重置：速度与寿命在这里重新掷骰子，保证每次爆发形态都不一样。 */
        public Particle init(double x, double y, int color, String kind) {
            this.x = x; this.y = y; this.color = color; this.kind = kind;
            this.h3 = 0f;
            this.h3v = 0f; this.gravity = 0f; this.drag = 0f;
            this.size = 1f; this.rot = 0f; this.spin = 0f; this.add = 0f;
            this.seed = (float) Math.random();
            this.maxLife = this.life = kind.equals("trail") || kind.equals("wake") ? 0.9 : 0.5 + Math.random() * 0.4;
            double a = Math.random() * Math.PI * 2, sp = 30 + Math.random() * 60;
            this.vx = Math.cos(a) * sp; this.vy = Math.sin(a) * sp;
            return this;
        }

        @Override protected void onRecycle() {
            kind = "burst"; h3 = 0f; h3v = 0f; gravity = 0f; drag = 0f;
            size = 1f; rot = 0f; spin = 0f; add = 0f; seed = 0f;
        }
    }
}
