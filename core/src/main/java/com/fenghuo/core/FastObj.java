package com.fenghuo.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.FloatArray;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 快速 OBJ 解析：只认本项目 Blender 导出的写法（v / vt / vn / o|g 分组 / usemtl / f v/vt/vn）。
 * LibGDX 自带 ObjLoader 解析 18MB、55 万行的谢尔曼要 20 秒，这里按行扫描 + 手写浮点解析，耗时降到亚秒级。
 * 必须与 ObjLoader(flipV=false) 行为一致：分组按 o 或 g、材质按 usemtl 逐个真实保留（314 有 17 种材质）、
 * 材质名里的 '.' 换成 '_'、贴图取 mtl 的 map_Kd、贴图件 diffuse 用白色基准。
 */
public final class FastObj {
  private FastObj() {}

  private static final class Bucket {
    final String group;
    final String mat;
    final FloatArray v = new FloatArray(4096);
    Bucket(String g, String m) { this.group = g; this.mat = m; }
  }

  public static Model load(FileHandle objFile, AssetStore store) {
    Map<String, Material> mats = readMtl(objFile, store);
    String text = objFile.readString("UTF-8");
    final char[] c = text.toCharArray();
    final int len = c.length;
    final FloatArray pos = new FloatArray(1 << 18);
    final FloatArray uv = new FloatArray(1 << 18);
    final FloatArray nrm = new FloatArray(1 << 18);

    Map<String, Bucket> map = new HashMap<String, Bucket>();
    List<Bucket> order = new ArrayList<Bucket>();

    String group = "default";
    String matName = "default";
    final int[] p = new int[1];
    final int[] tri = new int[24];
    final StringBuilder sb = new StringBuilder(64);

    int i = 0;
    while (i < len) {
      int s = i, e = i;
      while (e < len && c[e] != 10) e++;
      i = e + 1;
      if (s >= e) continue;
      char c0 = c[s];
      if (c0 == 'v') {
        if (s + 1 < e && c[s + 1] == ' ') {
          p[0] = s + 2;
          pos.add(num(c, p, e)); pos.add(num(c, p, e)); pos.add(num(c, p, e));
        } else if (s + 1 < e && c[s + 1] == 't') {
          p[0] = s + 3;
          uv.add(num(c, p, e)); uv.add(num(c, p, e));
        } else if (s + 1 < e && c[s + 1] == 'n') {
          p[0] = s + 3;
          nrm.add(num(c, p, e)); nrm.add(num(c, p, e)); nrm.add(num(c, p, e));
        }
      } else if ((c0 == 'o' || c0 == 'g') && s + 1 < e && c[s + 1] == ' ') {
        group = tok(c, s + 2, e, sb);
        if (group.length() == 0) group = "default";
      } else if (c0 == 'u' && startsWith(c, s, e, "usemtl")) {
        p[0] = s + 6;
        while (p[0] < e && c[p[0]] == ' ') p[0]++;
        matName = tok(c, p[0], e, sb);
        if (matName.length() == 0) matName = "default";
      } else if (c0 == 'f' && s + 1 < e && c[s + 1] == ' ') {
        Bucket b = map.get(group + '\u0001' + matName);
        if (b == null) { b = new Bucket(group, matName); map.put(group + '\u0001' + matName, b); order.add(b); }
        p[0] = s + 2;
        int n = 0;
        while (p[0] < e) {
          int vi = idx(c, p, e, pos.size / 3);
          int vti = 0, vni = 0;
          if (p[0] < e && c[p[0]] == '/') { p[0]++; vti = idx(c, p, e, uv.size / 2); }
          if (p[0] < e && c[p[0]] == '/') { p[0]++; vni = idx(c, p, e, nrm.size / 3); }
          if (n < 8) { tri[n * 3] = vi; tri[n * 3 + 1] = vti; tri[n * 3 + 2] = vni; n++; }
          while (p[0] < e && c[p[0]] == ' ') p[0]++;
        }
        for (int k = 2; k < n; k++) {
          emit(b.v, pos, uv, nrm, tri[0], tri[1], tri[2]);
          emit(b.v, pos, uv, nrm, tri[(k - 1) * 3], tri[(k - 1) * 3 + 1], tri[(k - 1) * 3 + 2]);
          emit(b.v, pos, uv, nrm, tri[k * 3], tri[k * 3 + 1], tri[k * 3 + 2]);
        }
      }
    }

    VertexAttributes attrs = new VertexAttributes(
        new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
        new VertexAttribute(VertexAttributes.Usage.Normal, 3, "a_normal"),
        new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord0"));

    Model model = new Model();
    Material fallback = new Material("default", ColorAttribute.createDiffuse(1f, 1f, 1f, 1f));
    model.materials.add(fallback);

    for (int g = 0; g < order.size(); g++) {
      Bucket b = order.get(g);
      int vcount = b.v.size / 8;
      if (vcount < 3) continue;
      Material m = mats.get(b.mat);
      if (m == null) m = mats.get(b.mat.replace('_', '.'));
      if (m == null) m = fallback;
      if (!model.materials.contains(m, true)) model.materials.add(m);

      Mesh mesh = new Mesh(true, vcount, 0, attrs);
      mesh.setVertices(b.v.items, 0, b.v.size);
      model.manageDisposable(mesh);
      MeshPart mp = new MeshPart(b.group, mesh, 0, vcount, GL20.GL_TRIANGLES);
      mp.update();
      Node node = new Node();
      node.id = b.group;
      node.parts.add(new NodePart(mp, m));
      model.nodes.add(node);
    }
    if (model.nodes.size == 0) throw new IllegalStateException("FastObj: no triangles in " + objFile.name());
    return model;
  }

  private static void emit(FloatArray out, FloatArray pos, FloatArray uv, FloatArray nrm, int vi, int vti, int vni) {
    int a = vi * 3, b = vni * 3, d = vti * 2;
    out.add(pos.get(a)); out.add(pos.get(a + 1)); out.add(pos.get(a + 2));
    out.add(nrm.get(b)); out.add(nrm.get(b + 1)); out.add(nrm.get(b + 2));
    out.add(uv.get(d)); out.add(uv.get(d + 1));
  }

  private static boolean startsWith(char[] c, int s, int e, String w) {
    if (s + w.length() > e) return false;
    for (int k = 0; k < w.length(); k++) if (c[s + k] != w.charAt(k)) return false;
    return true;
  }

  private static String tok(char[] c, int s, int e, StringBuilder sb) {
    sb.setLength(0);
    while (s < e) {
      char ch = c[s];
      if (ch != ' ' && ch != 9 && ch != 13) sb.append(ch);
      else if (sb.length() > 0) break;
      s++;
    }
    return sb.toString();
  }

  private static int idx(char[] c, int[] p, int e, int count) {
    int s = p[0];
    while (p[0] < e && (c[p[0]] == ' ' || c[p[0]] == '/')) p[0]++;
    boolean neg = false;
    if (p[0] < e && (c[p[0]] == '-' || c[p[0]] == '+')) { neg = c[p[0]] == '-'; p[0]++; }
    int v = 0;
    while (p[0] < e && c[p[0]] >= '0' && c[p[0]] <= '9') { v = v * 10 + (c[p[0]] - '0'); p[0]++; }
    if (neg) v = count + v;
    else v = v - 1;
    if (v < 0 || v >= count) v = 0;
    return v;
  }

  private static float num(char[] c, int[] p, int e) {
    while (p[0] < e && (c[p[0]] == ' ' || c[p[0]] == 9)) p[0]++;
    int s = p[0];
    boolean neg = false;
    if (p[0] < e && (c[p[0]] == '-' || c[p[0]] == '+')) { neg = c[p[0]] == '-'; p[0]++; }
    long ip = 0;
    int frac = 0, fd = 0;
    boolean dot = false, exp = false;
    while (p[0] < e) {
      char ch = c[p[0]];
      if (ch >= '0' && ch <= '9') {
        if (!dot) ip = ip * 10 + (ch - '0');
        else if (fd < 9) { frac = frac * 10 + (ch - '0'); fd++; }
        p[0]++;
      } else if (ch == '.') { dot = true; p[0]++; }
      else if (ch == 'e' || ch == 'E') { exp = true; break; }
      else break;
    }
    double v = ip;
    if (fd > 0) v += frac / POW10[fd];
    if (exp) {
      int bs = s;
      while (p[0] < e && c[p[0]] != ' ' && c[p[0]] != 9) p[0]++;
      try { v = Double.parseDouble(new String(c, bs, p[0] - bs)); } catch (Throwable ignored) { /* 容错：非法数字按 0 处理 */ }
    }
    return (float) (neg ? -v : v);
  }

  private static final double[] POW10 = new double[]{1, 10, 100, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9};

  private static Map<String, Material> readMtl(FileHandle objFile, AssetStore store) {
    Map<String, Material> out = new HashMap<String, Material>();
    try {
      FileHandle mtl = objFile.sibling(objFile.nameWithoutExtension() + ".mtl");
      if (!mtl.exists()) {
        String head = "";
        try {
          byte[] raw = new byte[(int) Math.min(4096, objFile.length())];
          java.io.InputStream in = objFile.read();
          int rd = in.read(raw);
          in.close();
          if (rd > 0) head = new String(raw, 0, rd, "UTF-8");
        } catch (Throwable ignored) { /* 容错：非法数字按 0 处理 */ }
        int k = head.indexOf("mtllib ");
        if (k < 0) return out;
        int es = head.indexOf('\n', k);
        String name = head.substring(k + 7, es < 0 ? head.length() : es).trim();
        int sp = name.indexOf(' ');
        if (sp > 0) name = name.substring(0, sp);
        mtl = objFile.sibling(name);
        if (!mtl.exists()) return out;
      }
      String txt = mtl.readString("UTF-8");
      String curName = null, tex = null;
      float[] kd = null, ks = null;
      float ns = -1f;
      String[] lines = txt.split("\n");
      for (int i = 0; i < lines.length; i++) {
        String t = lines[i].trim();
        if (t.length() == 0 || t.charAt(0) == '#') continue;
        String[] a = t.split("\\s+");
        if ("newmtl".equals(a[0])) {
          if (curName != null) put(out, curName, kd, ks, ns, tex, mtl, store);
          curName = a.length > 1 ? a[1] : "default";
          kd = null; ks = null; ns = -1f; tex = null;
        } else if ("Kd".equals(a[0])) { kd = rgb(a); }
        else if ("Ks".equals(a[0])) { ks = rgb(a); }
        else if ("Ns".equals(a[0])) { ns = f(a, 1, -1f); }
        else if ("map_Kd".equals(a[0])) {
          String last = null;
          for (int k = 1; k < a.length; k++) {
            if (a[k].startsWith("-")) continue;
            if (isNum(a[k])) continue;
            last = a[k];
          }
          tex = last;
        }
      }
      if (curName != null) put(out, curName, kd, ks, ns, tex, mtl, store);
    } catch (Throwable t) {
      Gdx.app.error("FastObj", "mtl " + objFile.name(), t);
    }
    return out;
  }

  private static boolean isNum(String s) {
    if (s.length() == 0) return false;
    char c0 = s.charAt(0);
    return (c0 >= '0' && c0 <= '9') || c0 == '-' || c0 == '.';
  }

  private static float f(String[] a, int i, float def) {
    if (a.length <= i) return def;
    try { return Float.parseFloat(a[i]); } catch (Throwable t) { return def; }
  }

  private static float[] rgb(String[] a) {
    return new float[]{f(a, 1, 1f), f(a, 2, 1f), f(a, 3, 1f)};
  }

  private static void put(Map<String, Material> out, String rawName, float[] kd, float[] ks, float ns, String texName, FileHandle mtl, AssetStore store) {
    String id = rawName.replace('.', '_');
    Material m = new Material(id);
    // 与 LibGDX ObjMaterial 默认值保持一致：未写 Ks 时 specular 为纯白、shininess 为 0，
    // 少给就会让 314 的轮履、金属件变成哑光（用户可见的"没以前有光泽"）
    m.set(new ColorAttribute(ColorAttribute.Specular,
        ks != null ? ks[0] : 1f, ks != null ? ks[1] : 1f, ks != null ? ks[2] : 1f, 1f));
    m.set(new FloatAttribute(FloatAttribute.Shininess, ns >= 0f ? ns : 0f));
    Texture tex = texName != null ? texture(mtl.parent().child(texName), store) : null;
    if (tex != null) {
      m.set(TextureAttribute.createDiffuse(tex));
      m.set(ColorAttribute.createDiffuse(1f, 1f, 1f, 1f));
    } else {
      m.set(ColorAttribute.createDiffuse(kd != null ? kd[0] : 1f, kd != null ? kd[1] : 1f, kd != null ? kd[2] : 1f, 1f));
    }
    out.put(id, m);
    out.put(rawName, m);
  }

  /** 贴图统一走 AssetStore（全局唯一纹理表，退出时一次释放干净）。 */
  private static Texture texture(FileHandle f, AssetStore store) {
    if (f == null || !f.exists()) return null;
    if (store != null) return store.texture(f);
    try {
      return new Texture(f);
    } catch (Throwable e) {
      Gdx.app.error("FastObj", "tex " + f.path(), e);
      return null;
    }
  }
}