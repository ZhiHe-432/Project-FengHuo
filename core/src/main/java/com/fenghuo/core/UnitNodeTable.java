package com.fenghuo.core;

import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import java.util.HashMap;
import java.util.Map;

/**
 * 每台模型只解析一次的「节点行为表」。
 *
 * 原来每帧、每单位、每节点都要做一遍：id.toLowerCase()、若干次 contains 扫描、
 * wheelGroup 再 toLowerCase、"+"/"###" 拼缓存键、m.getNode(id) 哈希查找、
 * 履带板 pointAt 还要 new double[2]。谢尔曼两侧 156 块履带板 = 每帧上千次小对象分配，
 * 20 个单位就是几万个，全压在 world.unit 那 4ms 里。
 *
 * 这里把这些全部前置到模型第一次上场时算一次：行为、板号、轮组、轮心/半径、履带静置弧长。
 * 主循环之后只按数组下标取值，不再碰任何字符串。
 */
public final class UnitNodeTable {

  /** 单个节点的预解析结果。下标与 model.nodes 一一对应。 */
  public static final class Item {
    public final int kind;
    public final int tail;          // 履带板序号，-1 表示没有
    public final String wheelAsm;   // 轮组名，非轮系为 null
    public final Vector3 center;    // 履带板板心 / 轮心，其余为 null
    public final float radius;      // 轮半径，非轮系为 0
    public final Node orig;         // 模型级节点（后坐、炮塔位移读它的静置值）
    public final boolean turretBarrel; // 314 的 turret_hp_Black
    public final boolean turretPivotNode; // 新导出模型的炮塔枢轴标记节点（只作参考点，不参与旋转）
    public double homeS = Double.NaN;

    Item(int kind, int tail, String wheelAsm, Vector3 center, float radius, Node orig, boolean turretBarrel, boolean turretPivotNode) {
      this.kind = kind; this.tail = tail; this.wheelAsm = wheelAsm;
      this.center = center; this.radius = radius; this.orig = orig;
      this.turretBarrel = turretBarrel;
      this.turretPivotNode = turretPivotNode;
    }
  }

  private static final Map<String, UnitNodeTable> CACHE = new HashMap<>();

  /** key 用「资产名_阵营」；模型换掉了（LOD 切换）就重建。 */
  public static UnitNodeTable of(String key, Model m, String asset) {
    UnitNodeTable t = CACHE.get(key);
    if (t != null && t.model == m) return t;
    t = new UnitNodeTable(key, m, asset);
    CACHE.put(key, t);
    return t;
  }

  /** 整局结束清一次，避免换图/换阵营后表无限增长。 */
  public static void clear() { CACHE.clear(); }

  public final Model model;
  public final Item[] items;
  public final UnitRig.Track track;
  public final float wheelSign;
  /** 新式导出模型（hull_main / turret_main / turret_pivot）：炮塔绕炮塔环中心的枢轴 (x,z)；旧模型为 null。 */
  public final Vector3 turretPivot;

  private UnitNodeTable(String key, Model m, String asset) {
    model = m;
    track = UnitRig.trackFor(asset);
    wheelSign = UnitRig.wheelSign(asset);
    int n = m.nodes.size;
    items = new Item[n];
    // 12-20 六车精模：每台车 300~500 个独立零件节点、上百个轮系节点。先单遍按轮组归并包围盒，
    // 避免旧 assemblyBounds 对每个轮系节点都全表扫一遍 + 重复算包围盒（O(n^2) 解析卡顿）。
    Map<String, BoundingBox> asmBounds = new HashMap<>();
    for (int bi = 0; bi < n; bi++) {
      Node bn = m.nodes.get(bi);
      String bid = bn.id == null ? "" : bn.id;
      String bg = UnitRig.wheelGroup(bid);
      if (bg == null) continue;
      int bk = UnitRig.kindOf(bid);
      if (bk != UnitRig.WHEEL && bk != UnitRig.ASSEMBLY) continue;
      BoundingBox wb = new BoundingBox();
      bn.calculateBoundingBox(wb, false);
      BoundingBox acc = asmBounds.get(bg);
      if (acc == null) asmBounds.put(bg, wb); else acc.ext(wb);
    }
    // 12-20 舰船炮组：先登记每个炮座（*_barbette 主/副炮塔、*mmN_base / *aaN_base 防空炮座）的枢轴，
    // 同组 rotating 零件（body / barrel* / muzzle* / face / boot* / cradle / shield）统一绕枢轴转动。
    Map<String, Vector3> shipPivots = new HashMap<>();
    for (int bi = 0; bi < n; bi++) {
      Node bn = m.nodes.get(bi);
      String bid = (bn.id == null ? "" : bn.id).toLowerCase();
      int cut = bid.lastIndexOf('_');
      if (cut <= 0) continue;
      String suf = bid.substring(cut + 1);
      boolean barb = "barbette".equals(suf);
      boolean aaBase = "base".equals(suf) && (bid.contains("mm") || bid.contains("_aa") || bid.contains("40mm") || bid.contains("20mm"));
      if (!barb && !aaBase) continue;
      String gk = bid.substring(0, cut);
      if (shipPivots.containsKey(gk)) continue;
      BoundingBox bb = new BoundingBox();
      bn.calculateBoundingBox(bb, false);
      shipPivots.put(gk, bb.getCenter(new Vector3()));
    }
    Vector3 pivot = null;
    for (int i = 0; i < n; i++) {
      Node node = m.nodes.get(i);
      String id = node.id == null ? "" : node.id;
      int kind = UnitRig.kindOf(id);
      int tail = -1;
      String asm = null;
      Vector3 center = null;
      float radius = 0f;
      switch (kind) {
        case UnitRig.SHOE:
        case UnitRig.TRACK: {
          tail = UnitRig.tailInt(id);
          BoundingBox bb = new BoundingBox();
          node.calculateBoundingBox(bb, false);
          center = bb.getCenter(new Vector3());
          break;
        }
        case UnitRig.WHEEL:
        case UnitRig.ASSEMBLY: {
          asm = UnitRig.wheelGroup(id);
          if (asm != null) {
            BoundingBox b = asmBounds.get(asm);
            if (b == null) { center = new Vector3(); radius = .08f; }
            else {
              center = b.getCenter(new Vector3());
              radius = Math.max(.02f, Math.max(b.getHeight(), b.getDepth()) * .5f);
            }
          }
          break;
        }
        case UnitRig.DECK_GUN: {
          // 甲板炮（如内河炮艇 deck_gun_bow / deck_gun_stern）：绕自身包围盒中心原地转动
          BoundingBox dbb = new BoundingBox();
          node.calculateBoundingBox(dbb, false);
          center = dbb.getCenter(new Vector3());
          break;
        }
        default: {
          // 舰船炮组旋转零件：命中已登记的炮座前缀且不是固定底座，则归入 SHIP_TURRET
          if (!shipPivots.isEmpty()) {
            String low = id.toLowerCase();
            for (Map.Entry<String, Vector3> e : shipPivots.entrySet()) {
              String gk = e.getKey();
              if (!low.startsWith(gk + "_")) continue;
              String rest = low.substring(gk.length() + 1);
              if (rest.startsWith("barbette") || rest.startsWith("base") || rest.startsWith("post") || rest.startsWith("plat")) break;
              kind = UnitRig.SHIP_TURRET;
              center = e.getValue();
              break;
            }
          }
          break;
        }
      }
      boolean turretBarrel = "turret_hp_black".equalsIgnoreCase(node.id == null ? "" : node.id);
      boolean pivotNode = "turret_pivot".equalsIgnoreCase(node.id == null ? "" : node.id);
      if (pivotNode) {
        BoundingBox pb = new BoundingBox();
        node.calculateBoundingBox(pb, false);
        pivot = pb.getCenter(new Vector3());
      }
      Item it = new Item(kind, tail, asm, center, radius, node, turretBarrel, pivotNode);
      if (center != null && track != null) it.homeS = track.homeOf(center.y, center.z);
      items[i] = it;
    }
    turretPivot = pivot;
  }
}