package com.fenghuo.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型二进制缓存：用 ObjLoader 解析一次后，把顶点/索引/材质原样落盘（材质与贴图口径完全沿用官方解析结果），
 * 之后每次启动直接读缓存，外观不变，省掉 20 秒级解析。
 * 失效条件：obj 长度/修改时间变化，或版本号变化。
 */
public final class ModelCache {
  private ModelCache() {}

  private static final int MAGIC = 0x46484D43; // FHMC
  // v2: mtl 按 obj 里的 mtllib 解析. 旧版按 obj 同名推 mtl, kmt_panzer314_high.obj 共享 kmt_panzer314.mtl 时找不到贴图, 只剩 Kd 1 1 1, 整车炸白.
  private static final int VERSION = 2;
  private static final long MIN_SIZE = 2000000L;


  public static boolean eligible(FileHandle obj) {
    return obj != null && obj.exists() && obj.length() > MIN_SIZE;
  }

  public static File cacheFileFor(FileHandle obj) {
    try {
      File dir = new File(System.getProperty("user.home") + File.separator + ".fenghuo" + File.separator + "modelcache");
      if (!dir.exists() && !dir.mkdirs()) return null;
      String base = obj.nameWithoutExtension() + "_" + obj.length() + "_";
      File exact = new File(dir, base + obj.lastModified() + ".fhm");
      if (exact.exists()) return exact;
      // 兼容旧缓存：历史构建里 lastModified 曾为 0，写入过同长度的 *_0.fhm。
      // 找到可用旧档直接复用，避免每次冷启动重新解析几十 MB 的 obj；写新缓存仍落 exact。
      File legacy = new File(dir, base + "0.fhm");
      if (legacy.exists()) return legacy;
      return exact;
    } catch (Throwable t) {
      return null;
    }
  }

  /** 读 mtl：材质名 -> 贴图文件名（同时给出原名和 '.'->'_' 两种键） */
  private static Map<String, String> mtlTextures(FileHandle obj) {
    Map<String, String> out = new HashMap<String, String>();
    try {
      FileHandle mtl = mtlFile(obj);
      if (!mtl.exists()) return out;
      String txt = mtl.readString("UTF-8");
      String cur = null;
      for (String raw : txt.split("\n")) {
        String t = raw.trim();
        if (t.startsWith("newmtl ")) {
          cur = t.substring(7).trim();
        } else if (cur != null && t.startsWith("map_Kd ")) {
          String[] a = t.split("\\s+");
          String file = null;
          for (int i = 1; i < a.length; i++) {
            if (a[i].startsWith("-") || isNum(a[i])) continue;
            file = a[i];
          }
          if (file != null && !out.containsKey(cur)) {
            out.put(cur, file);
            out.put(cur.replace('.', '_'), file);
          }
        }
      }
    } catch (Throwable t) {
      Gdx.app.error("ModelCache", "mtl " + obj.name(), t);
    }
    return out;
  }

  /** obj 里 mtllib 指向的材质文件；314 高模共享 kmt_panzer314.mtl，不能按 obj 同名硬推。 */
  private static FileHandle mtlFile(FileHandle obj) {
    try {
      if (obj.exists()) {
        StringBuilder sb = new StringBuilder();
        java.io.InputStream is = obj.read();
        byte[] buf = new byte[8192];
        int rd = is.read(buf);
        is.close();
        if (rd > 0) sb.append(new String(buf, 0, rd, "UTF-8"));
        String txt = sb.toString();
        for (String raw : txt.split("\\n")) {
          String t = raw.trim();
          if (t.startsWith("mtllib ")) {
            String name = t.substring(7).trim();
            if (!name.isEmpty()) return obj.sibling(name);
          }
          if (t.startsWith("usemtl ")) break;
        }
      }
    } catch (Throwable ignored) { /* 读不到 mtllib 行时退化为同名 .mtl */ }
    return obj.sibling(obj.nameWithoutExtension() + ".mtl");
  }

  private static boolean isNum(String s) {
    if (s.isEmpty()) return false;
    char c = s.charAt(0);
    return (c >= '0' && c <= '9') || c == '-' || c == '.';
  }

  public static Model load(File f, FileHandle obj, AssetStore store) {
    if (f == null || !f.exists() || f.length() < 32) return null;
    Map<String, String> mtlTex = mtlTextures(obj);
    DataInputStream in = null;
    try {
      in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 16));
      if (in.readInt() != MAGIC || in.readInt() != VERSION) return null;

      Model model = new Model();
      int matCount = in.readInt();
      if (matCount < 0 || matCount > 4096) return null;
      List<Material> mats = new ArrayList<Material>(matCount);
      for (int i = 0; i < matCount; i++) {
        String id = in.readUTF();
        Material m = new Material(id.isEmpty() ? ("m" + i) : id);
        if (in.readBoolean()) m.set(ColorAttribute.createDiffuse(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        if (in.readBoolean()) m.set(new ColorAttribute(ColorAttribute.Specular, in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
        if (in.readBoolean()) m.set(new FloatAttribute(FloatAttribute.Shininess, in.readFloat()));
        if (in.readBoolean()) {
          String texFile = mtlTex.get(id);
          Texture tex = texFile == null ? null : texture(obj.sibling(texFile), store);
          if (tex != null) {
            m.set(TextureAttribute.createDiffuse(tex));
          } else {
            // 贴图丢了就宁可重解析，也不能拿 Kd 1 1 1 顶上去（整车会变成白板）
            Gdx.app.error("ModelCache", "tex missing for " + id + " in " + obj.name() + ", reparse");
            return null;
          }
        }
        mats.add(m);
        model.materials.add(m);
      }

      int nodeCount = in.readInt();
      if (nodeCount < 0 || nodeCount > 200000) return null;
      for (int n = 0; n < nodeCount; n++) {
        String nodeId = in.readUTF();
        int partCount = in.readInt();
        Node node = new Node();
        node.id = nodeId;
        for (int k = 0; k < partCount; k++) {
          String partId = in.readUTF();
          int prim = in.readInt();
          boolean hasNormals = in.readBoolean();
          boolean hasUV = in.readBoolean();
          int vcount = in.readInt();
          float[] verts = new float[vcount];
          for (int i = 0; i < vcount; i++) verts[i] = in.readFloat();
          int icount = in.readInt();
          short[] indices = null;
          if (icount > 0) {
            indices = new short[icount];
            for (int i = 0; i < icount; i++) indices[i] = in.readShort();
          }
          int matIndex = in.readInt();
          int stride = 3 + (hasNormals ? 3 : 0) + (hasUV ? 2 : 0);
          Mesh mesh = new Mesh(true, vcount / stride, icount, buildAttrs(hasNormals, hasUV));
          mesh.setVertices(verts);
          if (indices != null && icount > 0) mesh.setIndices(indices);
          model.manageDisposable(mesh);
          MeshPart mp = new MeshPart(partId, mesh, 0, vcount / stride, prim);
          mp.update();
          Material mat = (matIndex >= 0 && matIndex < mats.size()) ? mats.get(matIndex) : null;
          if (mat == null) {
            Gdx.app.error("ModelCache", "part without material " + partId + ", reparse");
            model.dispose();
            return null;
          }
          node.parts.add(new NodePart(mp, mat));
        }
        model.nodes.add(node);
      }
      if (model.nodes.size == 0) return null;
      return model;
    } catch (Throwable t) {
      Gdx.app.error("ModelCache", "load " + f.getName(), t);
      return null;
    } finally {
      if (in != null) try { in.close(); } catch (Throwable ignored) { /* 关闭失败无可补救动作 */ }
    }
  }

  public static void save(File f, Model model) {
    if (f == null || model == null) return;
    File tmp = new File(f.getAbsolutePath() + ".tmp");
    DataOutputStream out = null;
    try {
      out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16));
      out.writeInt(MAGIC);
      out.writeInt(VERSION);

      out.writeInt(model.materials.size);
      for (Material m : model.materials) {
        out.writeUTF(m.id == null ? "" : m.id);
        ColorAttribute diff = (ColorAttribute) m.get(ColorAttribute.Diffuse);
        out.writeBoolean(diff != null);
        if (diff != null) {
          out.writeFloat(diff.color.r); out.writeFloat(diff.color.g);
          out.writeFloat(diff.color.b); out.writeFloat(diff.color.a);
        }
        ColorAttribute spec = (ColorAttribute) m.get(ColorAttribute.Specular);
        out.writeBoolean(spec != null);
        if (spec != null) {
          out.writeFloat(spec.color.r); out.writeFloat(spec.color.g);
          out.writeFloat(spec.color.b); out.writeFloat(spec.color.a);
        }
        FloatAttribute shin = (FloatAttribute) m.get(FloatAttribute.Shininess);
        out.writeBoolean(shin != null);
        if (shin != null) out.writeFloat(shin.value);
        out.writeBoolean(m.get(TextureAttribute.Diffuse) != null);
      }

      out.writeInt(model.nodes.size);
      for (Node node : model.nodes) {
        out.writeUTF(node.id == null ? "" : node.id);
        out.writeInt(node.parts.size);
        for (NodePart part : node.parts) {
          MeshPart mp = part.meshPart;
          Mesh mesh = mp.mesh;
          VertexAttributes attrs = mesh.getVertexAttributes();
          int stride = attrs.vertexSize / 4;
          boolean hasNormals = attrs.findByUsage(VertexAttributes.Usage.Normal) != null;
          boolean hasUV = attrs.findByUsage(VertexAttributes.Usage.TextureCoordinates) != null;
          int vcount = mp.size * stride;
          float[] verts = new float[vcount];
          mesh.getVertices(mp.offset * stride, vcount, verts, 0);
          int icount = mesh.getNumIndices() > 0 ? mp.size : 0;
          short[] indices = icount > 0 ? new short[icount] : null;
          if (icount > 0) mesh.getIndices(mp.offset, icount, indices, 0);
          out.writeUTF(mp.id == null ? "" : mp.id);
          out.writeInt(mp.primitiveType);
          out.writeBoolean(hasNormals);
          out.writeBoolean(hasUV);
          out.writeInt(vcount);
          for (int i = 0; i < vcount; i++) out.writeFloat(verts[i]);
          out.writeInt(icount);
          for (int i = 0; i < icount; i++) out.writeShort(indices[i]);
          int mi = model.materials.indexOf(part.material, true);
          if (mi < 0) mi = model.materials.indexOf(part.material, false);
          out.writeInt(mi);
        }
      }
      out.flush();
      out.close();
      out = null;
      if (!tmp.renameTo(f)) {
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) tmp.delete();
      }
    } catch (Throwable t) {
      Gdx.app.error("ModelCache", "save " + f.getName(), t);
      try { if (tmp.exists()) tmp.delete(); } catch (Throwable ignored) { /* 临时文件删不掉不影响主流程 */ }
    } finally {
      if (out != null) try { out.close(); } catch (Throwable ignored) { /* 关闭失败无可补救动作 */ }
    }
  }

  private static VertexAttributes buildAttrs(boolean hasNormals, boolean hasUV) {
    if (hasNormals && hasUV) {
      return new VertexAttributes(
          new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
          new VertexAttribute(VertexAttributes.Usage.Normal, 3, "a_normal"),
          new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord0"));
    }
    if (hasNormals) {
      return new VertexAttributes(
          new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
          new VertexAttribute(VertexAttributes.Usage.Normal, 3, "a_normal"));
    }
    if (hasUV) {
      return new VertexAttributes(
          new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
          new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord0"));
    }
    return new VertexAttributes(new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"));
  }

  /** 贴图统一走 AssetStore，不再各自维护静态表。 */
  private static Texture texture(FileHandle f, AssetStore store) {
    if (f == null || !f.exists()) return null;
    if (store != null) return store.texture(f);
    try {
      return new Texture(f);
    } catch (Throwable e) {
      Gdx.app.error("ModelCache", "tex " + f.path(), e);
      return null;
    }
  }
}