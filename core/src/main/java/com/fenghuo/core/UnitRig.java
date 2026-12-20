package com.fenghuo.core;

import java.util.HashMap;
import java.util.Map;

/**
 * 模型节点行为表 —— 把「节点名 → 这一帧该干什么」从主循环里搬出来。
 *
 * 主循环不再做任何字符串判断：每台模型的每个节点在整个生命周期里只归类一次，
 * 归类规则、履带环路、轮系转向、后坐行程、材质色板全部集中在这里。
 * 新增一台车 = 往 models/obj 里放一份 obj + 用约定名给零件命名；
 * 只有履带几何特殊（半径/板数/弧心）时，才需要在 TRACKS 里补一条参数，主函数不用动。
 */
public final class UnitRig {
  private UnitRig() {}

  /* ---------------- 行为类型 ---------------- */
  public static final int NONE = 0, LEG_L = 1, LEG_R = 2, ARM_L = 3, ARM_R = 4, HEAD = 5, RIFLE = 6,
      TURRET = 7, WEAPON = 8, MG = 9, SHOE = 10, TRACK = 11, WHEEL = 12, ROTOR = 13,
      FENDER = 14, DAMAGE = 15, DECK_GUN = 16, BARREL = 17, ASSEMBLY = 18,
      // 12-18 步兵上半身刚体（腰为轴：前倾/扭腰/侧倾），随 TORSO 一起走的头、臂、枪靠父级四元数带过去
      TORSO = 19,
      // 12-18 sfh18 炮兵：驻停姿态 2 名炮手（body 含头臂/legs 整条下肢）+ 行军姿态 2 名炮手（leg1/leg2 左右腿分节点反相迈步）
      CREW_A_BODY = 20, CREW_A_LEGS = 21, CREW_B_BODY = 22, CREW_B_LEGS = 23,
      CREW_A_LEG1 = 24, CREW_A_LEG2 = 25, CREW_B_LEG1 = 26, CREW_B_LEG2 = 27,
      // 12-20 舰船主炮/副炮/防空炮组：同组旋转零件绕炮座枢轴随 turretFacing 独立转动
      SHIP_TURRET = 28;

  /** 节点命名约定 → 行为。顺序即优先级，判定越靠前越优先。 */
  public static int kindOf(String nodeId) {
    String n = nodeId == null ? "" : nodeId.toLowerCase();
    // 炮兵节点名先判（crew_a_leg1 这类名字不含 leg_l/leg_r，但顺序靠前更稳妥）
    if (n.equals("crew_a_body")) return CREW_A_BODY;
    if (n.equals("crew_a_legs")) return CREW_A_LEGS;
    if (n.equals("crew_a_leg1")) return CREW_A_LEG1;
    if (n.equals("crew_a_leg2")) return CREW_A_LEG2;
    if (n.equals("crew_b_body")) return CREW_B_BODY;
    if (n.equals("crew_b_legs")) return CREW_B_LEGS;
    if (n.equals("crew_b_leg1")) return CREW_B_LEG1;
    if (n.equals("crew_b_leg2")) return CREW_B_LEG2;
    if (n.equals("torso")) return TORSO;
    if (n.contains("leg_l")) return LEG_L;
    if (n.contains("leg_r")) return LEG_R;
    if (n.contains("arm_l")) return ARM_L;
    if (n.contains("arm_r")) return ARM_R;
    if (n.contains("helmet") || n.contains("hat") || n.contains("head")) return HEAD;
    if (n.contains("rifle")) return RIFLE;
    if (n.startsWith("shoe_")) return SHOE;
    if (n.startsWith("sherman_mg_mount")) return MG;
    if (n.equals("sherman_fender")) return FENDER;
    if (n.equals("sherman_damage")) return DAMAGE;
    if (n.startsWith("rotor_")) return ROTOR;
    if (n.startsWith("roadwheel_")) return WHEEL;
    // 12-20 六车精模：wh_<轮组>__<零件> 归 WHEEL；同组零件共用轮心绕轴自转（wharch_ 轮拱不匹配，保持静态）
    if (n.startsWith("wh_")) return WHEEL;
    if (n.startsWith("running_left_w") || n.startsWith("running_right_w")) return ASSEMBLY;
    if (n.startsWith("track_left_") || n.startsWith("track_right_")) return TRACK;
    if (n.startsWith("deck_gun_")) return DECK_GUN;
    if (n.contains("turret")) return TURRET;
    if (n.contains("weapon")) return WEAPON;
    if (n.contains("barrel")) return BARREL;
    return NONE;
  }

  /** 节点名尾部的零件序号：shoe_l_37 / track_left_12 都取最后一段的数字 */
  public static int tailInt(String nodeId) {
    String n = nodeId == null ? "" : nodeId;
    int cut = n.lastIndexOf('_');
    if (cut < 0 || cut + 1 >= n.length()) return -1;
    try {
      return Integer.parseInt(n.substring(cut + 1).trim());
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  /**
   * 一个「独立轮子」的组名：同一只轮子的多段材质（roadwheel_l_1__dark/edge/metal…）
   * 与拆件轮组（running_left_w03_steel…）都要并成一个刚体，绕同一个轴心自转，
   * 否则每段各绕自己的包围盒中心转，看上去就是「偏心甩」。
   */
  public static String wheelGroup(String nodeId) {
    String n = nodeId == null ? "" : nodeId.toLowerCase();
    if (n.startsWith("running_left_w")) return trimAt(n, "running_left_w");
    if (n.startsWith("running_right_w")) return trimAt(n, "running_right_w");
    if (n.startsWith("roadwheel_")) {
      int cut = n.indexOf("__");
      return cut < 0 ? n : n.substring(0, cut);
    }
    // 12-20 六车精模：wh_<轮组>__<零件> → 轮组名取 "__" 之前（wh_road_l_0_0 / wh_sprock_l / wh_f_l ...）
    if (n.startsWith("wh_")) {
      int cut = n.indexOf("__");
      return cut < 0 ? n : n.substring(0, cut);
    }
    return null;
  }

  private static String trimAt(String n, String prefix) {
    int cut = n.indexOf('_', prefix.length());
    return cut < 0 ? null : n.substring(0, cut);
  }

  /* ---------------- 履带环 ---------------- */
  /**
   * 「体育场」形履带环：上下两段直线 + 前后两个半圆，前后弧心分别落在主动轮 / 诱导轮中心。
   * 板心坐标 (y,z)，前进方向为 +Z；弧长 s 从后弧心正上方起、沿上直线段向前。
   */
  public static final class Track {
    public final float zF, zR, rad, cy;
    public final int count;
    private final double straight, arc, total;

    public Track(float zF, float zR, float rad, float cy, int count) {
      this.zF = zF;
      this.zR = zR;
      this.rad = rad;
      this.cy = cy;
      this.count = count;
      this.straight = zF - zR;
      this.arc = Math.PI * rad;
      this.total = 2.0 * (straight + arc);
    }

    public double total() { return total; }

    /** 弧长 s 处的板心 {y,z} */
    public double[] pointAt(double s) {
      s = mod(s);
      if (s < straight) return new double[]{cy + rad, zR + s};
      s -= straight;
      if (s < arc) {
        double a = s / rad;
        return new double[]{cy + rad * Math.cos(a), zF + rad * Math.sin(a)};
      }
      s -= arc;
      if (s < straight) return new double[]{cy - rad, zF - s};
      s -= straight;
      double a = s / rad;
      return new double[]{cy - rad * Math.cos(a), zR - rad * Math.sin(a)};
    }

    /** 同上，但写进调用方给的数组：履带板每帧上百块，不能再 new double[2]。 */
    public void pointAt(double s, float[] out) {
      s = mod(s);
      if (s < straight) { out[0] = cy + rad; out[1] = (float) (zR + s); return; }
      s -= straight;
      if (s < arc) {
        double a = s / rad;
        out[0] = (float) (cy + rad * Math.cos(a)); out[1] = (float) (zF + rad * Math.sin(a));
        return;
      }
      s -= arc;
      if (s < straight) { out[0] = cy - rad; out[1] = (float) (zF - s); return; }
      s -= straight;
      double a = s / rad;
      out[0] = (float) (cy - rad * Math.cos(a)); out[1] = (float) (zR - rad * Math.sin(a));
    }

    /** 弧长 s 处的切线角（度，绕 X 轴，模型 +Z 为 0 度） */
    public double angleDeg(double s) {
      s = mod(s);
      if (s < straight) return 0.0;
      s -= straight;
      if (s < arc) return Math.toDegrees(s / rad);
      s -= arc;
      if (s < straight) return 180.0;
      s -= straight;
      return 180.0 + Math.toDegrees(s / rad);
    }

    /** 由板心 (y,z) 反推它落在环路上的弧长。
     *  旧实现按"在不在弧段上"分支再 acos 反解：弧下半圈 (y-cy)<0 会被 clamp 成 0，
     *  前弧 5 块板全部落到同一个 s=π/2 处叠在一起，屏幕上就是"履带缺了两块"。
     *  改成最近点投影：直线段/弧段/交界处统一，模型手摆的板一律落到最近的环点上。 */
    public double homeOf(double y, double z) {
      return nearestS(y, z);
    }

    private final float[] hsTmp = new float[2];

    /** 环路最近点的弧长：粗扫 512 段再三分细化。每块板只算一次（调用方有缓存）。 */
    public double nearestS(double y, double z) {
      int n = 512;
      double step = total / n, best = 0, bd = Double.MAX_VALUE;
      for (int i = 0; i < n; i++) {
        double s = step * i;
        pointAt(s, hsTmp);
        double dy = hsTmp[0] - y, dz = hsTmp[1] - z, d = dy * dy + dz * dz;
        if (d < bd) { bd = d; best = s; }
      }
      double lo = best - step, hi = best + step;
      for (int it = 0; it < 30; it++) {
        double m1 = lo + (hi - lo) / 3, m2 = hi - (hi - lo) / 3;
        pointAt(m1, hsTmp);
        double d1 = (hsTmp[0] - y) * (hsTmp[0] - y) + (hsTmp[1] - z) * (hsTmp[1] - z);
        pointAt(m2, hsTmp);
        double d2 = (hsTmp[0] - y) * (hsTmp[0] - y) + (hsTmp[1] - z) * (hsTmp[1] - z);
        if (d1 < d2) hi = m2; else lo = m1;
      }
      return mod((lo + hi) * 0.5);
    }

    private double mod(double s) {
      s = s % total;
      return s < 0 ? s + total : s;
    }

    private static double clampUnit(double v) { return v < -1 ? -1 : (v > 1 ? 1 : v); }
  }

  /* ---------------- 各车型履带参数 ------------- */
  private static final Map<String, Track> TRACKS = new HashMap<>();

  static {
    // 314：板心 Y 中心 -0.112，半径 0.129，前后对称半长 0.685；每侧 80 块
    TRACKS.put("kmt_panzer314", new Track(.685f, -.685f, .129f, -.112f, 80));
    // 谢尔曼 23 号精模：R=0.532、前弧心 Z=2.120、后弧心 Z=-2.220（米），×0.348 后转引擎单位
    TRACKS.put("kmt_sherman_high", new Track(.7378f, -.7726f, .1851f, .2095f, 78));
    // 低模由高模量面而来（16.8k 面），环路与板序号完全一致，不能沿用旧 v7 的 30 块参数
    TRACKS.put("kmt_sherman_low", new Track(.7378f, -.7726f, .1851f, .2095f, 78));
    // 旧 v7 谢尔曼（low 仍在用）：两侧各 30 块
    TRACKS.put("kmt_sherman", new Track(.62f, -.62f, .188f, -.26f, 30));
    // 九四式超轻坦克（gen_type94.py：zF=1.14m zR=-1.14m rad=.30m cy=.32m ×0.5 → 引擎单位，每侧 60 块）
    Track type94Track = new Track(.57f, -.57f, .15f, .16f, 60);
    TRACKS.put("pla_type94", type94Track);
    TRACKS.put("jp_type94", type94Track);
    TRACKS.put("aux_type94", type94Track);
  }

  public static Track trackFor(String asset) {
    String a = asset == null ? "" : asset.toLowerCase();
    Track t = TRACKS.get(a);
    if (t != null) return t;
    String stem = a.endsWith("_high") ? a.substring(0, a.length() - 5)
        : a.endsWith("_low") ? a.substring(0, a.length() - 4) : a;
    t = TRACKS.get(stem);
    if (t != null) return t;
    for (Map.Entry<String, Track> e : TRACKS.entrySet()) {
      if (stem.startsWith(e.getKey())) return e.getValue();
    }
    return null;
  }

  /** 履带走一单位位移对应多少视觉推进量（314 早期调过手感，翻倍多） */
  public static float trackTravelScale(String asset) {
    return asset != null && asset.startsWith("kmt_panzer314") ? 2.38f : 1f;
  }

  /** 轮系自转符号：314 的车轮建模朝向相反 */
  public static float wheelSign(String asset) {
    return asset != null && asset.startsWith("kmt_panzer314") ? -1f : 1f;
  }

  /* ---------------- 炮塔/枪塔真实射界与回转 ---------------- */
  /**
   * 单车炮塔规格（2026-12-20 按战史资料整理，出处见 docs/炮塔射界资料-2026-12-20.md）：
   *   arcDeg      水平总射界（360 = 全周可转；<360 为固定射界，如 CV-33 双联机枪左右各 12°）
   *   slewDeg     方向机最大回转速度（度/秒；手摇取单人满摇代表值，电动/液压取额定值）
   *   elevUpDeg   最大仰角（度）
   *   elevDownDeg 最大俯角（度，正数表示向下）
   */
  public static final class TurretSpec {
    public final float arcDeg, slewDeg, elevUpDeg, elevDownDeg;
    public final String drive;
    public TurretSpec(float arcDeg, float slewDeg, float elevUpDeg, float elevDownDeg, String drive) {
      this.arcDeg = arcDeg; this.slewDeg = slewDeg; this.elevUpDeg = elevUpDeg; this.elevDownDeg = elevDownDeg; this.drive = drive;
    }
    public boolean fullCircle() { return arcDeg >= 359.5f; }
    /** 水平半射界（弧度） */
    public float halfArcRad() { return (float)Math.toRadians(Math.min(360f, arcDeg) * 0.5); }
    /** 回转角速度（弧度/秒） */
    public float slewRadPerSec() { return (float)Math.toRadians(slewDeg); }
  }

  private static final Map<String, TurretSpec> TURRETS = new HashMap<>();

  static {
    // —— 美军 ——
    // M3A3 斯图尔特：37mm M6 炮，360°（手动+液压），俯仰 -10°~+20°，最大 24°/s
    TURRETS.put("us_m3a3", new TurretSpec(360f, 24f, 20f, 10f, "hydraulic"));
    // M8 灰狗：37mm M6 炮，手动两速 360°，俯仰 -10°~+20°，取 20°/s
    TURRETS.put("us_m8", new TurretSpec(360f, 20f, 20f, 10f, "manual"));
    // M4A3 谢尔曼：75mm M3 炮，360°（电动/液压，360°约 15s），俯仰 -10°~+25°
    TURRETS.put("kmt_sherman", new TurretSpec(360f, 24f, 25f, 10f, "electric"));
    TURRETS.put("us_m4a3", new TurretSpec(360f, 24f, 25f, 10f, "electric"));
    // —— 苏联 ——
    // T-26 1933 年型：45mm 20-K 炮，手动全周 360°，俯仰 -6°~+22°；参考历史向 9.5~16°/s，取 10°/s
    TURRETS.put("su_t26", new TurretSpec(360f, 10f, 22f, 6f, "manual"));
    // BA-20 装甲车：7.62mm DT 机枪锥形枪塔，手转 360°，俯仰 -2°~+23°，回转取 12°/s
    TURRETS.put("su_ba20", new TurretSpec(360f, 12f, 23f, 2f, "manual"));
    // —— 中国（国民革命军，使用同型苏援装备） ——
    TURRETS.put("kmt_t26", new TurretSpec(360f, 10f, 22f, 6f, "manual"));
    TURRETS.put("kmt_ba20", new TurretSpec(360f, 12f, 23f, 2f, "manual"));
    // CV-33 超轻战车「314」：意制 L3/33 Serie II 双联 8mm 机枪，固定战斗室球座：左右各 12°（总 24°），俯仰 -12°~+15°
    TURRETS.put("kmt_panzer314", new TurretSpec(24f, 20f, 15f, 12f, "manual"));
    // —— 日本 ——
    // 九五式轻战车：37mm 九四式战车炮，手摇 360°，俯仰 -15°~+20°，取 12°/s
    TURRETS.put("jp_hago", new TurretSpec(360f, 12f, 20f, 15f, "manual"));
    // 九七式中战车：57mm 九七式战车炮，手摇 360°，俯仰 -15°~+20°，取 10°/s
    TURRETS.put("jp_chiha", new TurretSpec(360f, 10f, 20f, 15f, "manual"));
    TURRETS.put("pla_chiha", new TurretSpec(360f, 10f, 20f, 15f, "manual"));
    // —— 12-20 回炉实装的 6 台新坦克（历史资料见 docs/炮塔射界资料-2026-12-20.md） ——
    // T-34-85：85mm ZiS-S-53 炮，电动方向机最大 25~30°/s（1963 年苏军《Т-34-85 坦克构造与使用》手册），全周 360°，俯仰 -5°~+22°
    TURRETS.put("su_t34", new TurretSpec(360f, 25f, 22f, 5f, "electric"));
    // 九四式轻装甲车（小豆坦克）：7.7mm 九二式车载机枪，手动全周 360°（推枪托/握把回转），取 12°/s，俯仰 -10°~+20°
    TURRETS.put("jp_type94", new TurretSpec(360f, 12f, 20f, 10f, "manual"));
    TURRETS.put("pla_type94", new TurretSpec(360f, 12f, 20f, 10f, "manual"));
    TURRETS.put("aux_type94", new TurretSpec(360f, 12f, 20f, 10f, "manual"));
    // 九五式装甲轨道车（So-Ki）：7.7mm 九二式车载机枪顶置锥形枪塔，手动全周 360°，取 15°/s，俯仰 -10°~+20°
    TURRETS.put("jp_type95", new TurretSpec(360f, 15f, 20f, 10f, "manual"));
    TURRETS.put("pla_type95", new TurretSpec(360f, 15f, 20f, 10f, "manual"));
  }

  /** 按兵种 id 取炮塔规格；未登记返回 null（沿用旧 360° / 8 rad·s 手感）。热路径零分配：小写串直接命中。 */
  public static TurretSpec turretSpec(String type) {
    if (type == null) return null;
    TurretSpec t = TURRETS.get(type);
    if (t != null) return t;
    if (type.endsWith("_high")) {
      t = TURRETS.get(type.substring(0, type.length() - 5));
      if (t != null) return t;
    } else if (type.endsWith("_low")) {
      t = TURRETS.get(type.substring(0, type.length() - 4));
      if (t != null) return t;
    }
    String k = type.toLowerCase();
    return k.equals(type) ? null : TURRETS.get(k);
  }

  /** 是否有炮塔/枪塔射界数据（单车点选时显示射界环与俯仰/回转数值）。 */
  public static boolean hasTurretSpec(String type) { return turretSpec(type) != null; }

  /** 有限射界（<360°）才需要车体配合转向把目标套进射界。 */
  public static boolean turretLimited(String type) {
    TurretSpec t = turretSpec(type);
    return t != null && !t.fullCircle();
  }

  /* ---------------- 材质层色板 ---------------- */
  private static final Map<String, Integer> LAYERS = new HashMap<>();

  static {
    LAYERS.put("olive", 0x586047);
    LAYERS.put("edge", 0x6D7359);
    LAYERS.put("dark", 0x31392E);
    LAYERS.put("metal", 0x77796B);
    LAYERS.put("canvas", 0x81775A);
    LAYERS.put("white_mark", 0xCCCBB9);
    LAYERS.put("black", 0x222924);
    LAYERS.put("lamp_on", 0x9A9B8C);
    LAYERS.put("rubber", 0x2E2C26);
    LAYERS.put("rust", 0x6B4228);
    LAYERS.put("track", 0x937963);
    LAYERS.put("wood", 0x836247);
  }

  /** 材质层名 → RGB；未登记层落到中性坛褐，避免整块发白或发黑 */
  public static int layerColor(String layer) {
    Integer c = LAYERS.get(layer == null ? "" : layer.toLowerCase());
    return c == null ? 0x665A44 : c;
  }

  /** 阵营配色层：主体涂装层统一刷阵营色 */
  public static boolean isTeamLayer(String layer) {
    return "team".equalsIgnoreCase(layer);
  }
}
