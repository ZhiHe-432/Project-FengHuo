package com.fenghuo.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;

/**
 * 战区纸质等高线军图的「开局前一次性预烘焙」。
 * 每张地图在进入游戏加载期生成一张 2048×1280 的军图贴图，落盘到
 * ~/.fenghuo/mappaper/&lt;MAP&gt;_vN.png 并上传为 GPU Texture。
 * 局内展开军图时只做 SpriteBatch blit + 矢量点位/视野框，不重算高程、不生成几何。
 */
public final class MapPaperBaker {
   public static final int W = 2048;
   public static final int H = 1280;
   public static final int VER = 5;
   private static final Map<String, Texture> TEX = new HashMap<String, Texture>();
   private static final Map<String, Long> FAIL_AT = new HashMap<String, Long>();
   private static final long RETRY_MS = 1200L;

   private MapPaperBaker() {
   }

   /** 在 create()/对局加载前调用：把内置地图军图烘好并转成贴图常驻；自定义地图首次用到时按需烘焙。 */
   public static synchronized void preloadAll() {
      long t0 = System.nanoTime();
      Battlefield[] builtins = Battlefield.builtins();
      int ok = 0;
      for (int i = 0; i < builtins.length; i++) {
         if (ensure(builtins[i])) ok++;
      }
      Gdx.app.log("MapPaper", "preload " + ok + "/" + builtins.length + " maps in "
         + ((System.nanoTime() - t0) / 1000000L) + "ms");
   }

   /** 取当前地图的等高线军图。缓存损坏/贴图失效时自动重建；失败后短暂冷却重试，避免每帧卡顿。 */
   public static synchronized Texture texture(String mapName) {
      if (mapName == null) {
         return null;
      }
      Texture t = TEX.get(mapName);
      if (t != null) {
         if (alive(t)) return t;
         TEX.remove(mapName);
      }
      Battlefield bf = Battlefield.find(mapName);
      if (bf == null) return null;
      Long failAt = FAIL_AT.get(mapName);
      if (failAt != null && System.currentTimeMillis() - failAt < RETRY_MS) return null;
      ensure(bf);
      return TEX.get(mapName);
   }

   /** 进入对局前主动校验并预热当前战区军图（在 GL 线程调用）。 */
   public static synchronized void prewarm(Battlefield bf) {
      if (bf == null) return;
      String name = bf.name();
      Texture t = TEX.get(name);
      if (t != null && alive(t)) return;
      FAIL_AT.remove(name);
      ensure(bf);
   }

   public static synchronized void prewarm(String mapName) {
      if (mapName == null) return;
      Battlefield bf = Battlefield.find(mapName);
      if (bf != null) prewarm(bf);
   }

   public static int readyCount() {
      return TEX.size();
   }

   /** 内置地图数量（启动分帧预热 / 进度条用）。 */
   public static int builtinCount() {
      return Battlefield.builtins().length;
   }

   /** 分帧预热第 i 张内置地图军图：每帧最多烘一张，避免启动小窗黑屏。须在 GL 线程调用。 */
   public static synchronized void preloadOne(int i) {
      Battlefield[] builtins = Battlefield.builtins();
      if (i < 0 || i >= builtins.length) {
         return;
      }
      ensure(builtins[i]);
   }

   private static boolean alive(Texture t) {
      try {
         return t != null && t.getTextureObjectHandle() != 0;
      } catch (Throwable ig) {
         return false;
      }
   }

   private static File cacheDir() {
      String envDir = System.getenv("FH_MAPPAPER_DIR");
      return (envDir != null && !envDir.isEmpty()) ? new File(envDir)
         : new File("F:/烽火山河【rts项目开发】/_cache/mappaper");
   }

   private static boolean ensure(Battlefield bf) {
      if (bf == null) return false;
      String name = bf.name();
      Texture cur = TEX.get(name);
      if (cur != null) {
         if (alive(cur)) return true;
         TEX.remove(name);
      }
      long t0 = System.nanoTime();
      try {
         File dir = cacheDir();
         if (dir != null && !dir.exists()) dir.mkdirs();
         File file = dir == null ? null : new File(dir, name + "_v" + VER + ".png");
         boolean stale = bf.isCustom() && file != null && file.exists() && bf.sourceModified() > file.lastModified();
         BufferedImage img = null;
         boolean baked = false;
         if (file != null && !stale && file.exists() && file.length() >= 50000L) {
            try {
               img = ImageIO.read(file);
               if (img == null || img.getWidth() != W || img.getHeight() != H) img = null;
            } catch (Throwable badCache) {
               img = null;
            }
         }
         if (img == null) {
            img = bake(bf);
            baked = true;
            writeCacheAtomic(img, file);
         }
         Texture tex;
         try {
            tex = textureFromImage(img);
         } catch (Throwable firstFail) {
            if (!baked) {
               // 缓存图片能解码但 GPU 上传/像素异常：重烘一次并覆盖坏缓存
               img = bake(bf);
               baked = true;
               writeCacheAtomic(img, file);
               tex = textureFromImage(img);
            } else {
               throw firstFail;
            }
         }
         TEX.put(name, tex);
         FAIL_AT.remove(name);
         Gdx.app.log("MapPaper", (baked ? "baked " : "cached ") + name + " in "
            + ((System.nanoTime() - t0) / 1000000L) + "ms -> " + (file == null ? "memory" : file.getAbsolutePath()));
         return true;
      } catch (Throwable t) {
         FAIL_AT.put(name, System.currentTimeMillis());
         Gdx.app.error("MapPaper", "bake failed " + name + " : " + t);
         return false;
      }
   }

   /** 从内存像素直接建纹理，不再二次读盘（F 盘不可用/文件被占用也能正常画军图）。 */
   private static Texture textureFromImage(BufferedImage img) {
      int w = img.getWidth(), h = img.getHeight();
      Pixmap pm = new Pixmap(w, h, Pixmap.Format.RGBA8888);
      try {
         java.nio.ByteBuffer buf = pm.getPixels();
         int[] row = new int[w];
         for (int y = 0; y < h; y++) {
            img.getRGB(0, h - 1 - y, w, 1, row, 0, w);
            for (int x = 0; x < w; x++) {
               int argb = row[x];
               buf.put((byte) ((argb >> 16) & 255));
               buf.put((byte) ((argb >> 8) & 255));
               buf.put((byte) (argb & 255));
               buf.put((byte) 255);
            }
         }
         buf.flip();
         Texture tex = new Texture(pm);
         tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
         return tex;
      } finally {
         pm.dispose();
      }
   }

   /** 原子落盘：先写临时文件并校验，再原子替换，避免崩溃/中断留下半张损坏 PNG。 */
   private static void writeCacheAtomic(BufferedImage img, File file) {
      if (file == null) return;
      File tmp = null;
      try {
         File parent = file.getAbsoluteFile().getParentFile();
         if (parent != null && !parent.exists()) parent.mkdirs();
         tmp = new File(parent, file.getName() + ".tmp" + ProcessHandle.current().pid() + "_" + System.nanoTime());
         if (!ImageIO.write(img, "png", tmp)) throw new java.io.IOException("no png writer");
         if (tmp.length() < 50000L) throw new java.io.IOException("png too small: " + tmp.length());
         try {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(),
               java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
         } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
         }
         tmp = null;
      } catch (Throwable t) {
         Gdx.app.error("MapPaper", "cache write failed " + file.getName() + " : " + t);
      } finally {
         if (tmp != null && tmp.exists()) tmp.delete();
      }
   }

   private static BufferedImage bake(Battlefield bf) {
      int ord = bf.isCustom() ? (bf.name().hashCode() & 0x7fffffff) : bf.ordinal();
      String name = bf.name();
      String cnName = bf.cnTitle();
      String enName = bf.enTitle();
      String code = bf.code();

      int side = bf.width();
      int[] terrain = new int[side * side];
      bf.fill(terrain);

      BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = img.createGraphics();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

      // 1) 纸张底色 + 纸纹 + 边缘做旧
      g.setColor(new Color(231, 218, 191));
      g.fillRect(0, 0, W, H);
      Random paperRnd = new Random(20261216L + ord * 97L);
      for (int i = 0; i < 5200; i++) {
         int px = paperRnd.nextInt(W);
         int py = paperRnd.nextInt(H);
         int a = 10 + paperRnd.nextInt(22);
         int dark = paperRnd.nextBoolean() ? 110 : 255;
         g.setColor(new Color(dark, dark - 14, dark - 38, a));
         g.fillRect(px, py, 1 + paperRnd.nextInt(3), 1 + paperRnd.nextInt(2));
      }
      g.setColor(new Color(120, 92, 52, 26));
      for (int i = 0; i < 26; i++) {
         g.fillRect(0, i * 6, W, 1);
      }

      // 2) 图框与版式
      int outerX = 42;
      int outerY = 42;
      int outerW = W - 84;
      int outerH = H - 84;
      g.setColor(new Color(74, 54, 32, 220));
      g.setStroke(new BasicStroke(3.2F));
      g.drawRect(outerX, outerY, outerW, outerH);
      g.setStroke(new BasicStroke(1.3F));
      g.drawRect(outerX + 10, outerY + 10, outerW - 20, outerH - 20);

      int mx = 104;
      int my = 112;
      int ms = 1064;
      int rightX = 1214;

      // 3) 地形色块
      java.awt.Shape oldClip = g.getClip();
      g.setClip(mx, my, ms, ms);
      float ts = (float) ms / (float) side;
      for (int ty = 0; ty < side; ty++) {
         for (int tx = 0; tx < side; tx++) {
            int tile = terrain[ty * side + tx];
            Color c;
            switch (tile) {
               case 5:
                  c = new Color(104, 132, 137, 150);
                  break;
               case 4:
                  c = new Color(126, 96, 68, 140);
                  break;
               case 2:
                  c = new Color(154, 120, 80, 100);
                  break;
               case 3:
                  c = new Color(92, 122, 94, 155);
                  break;
               case 6:
               case 7:
               case 8:
               case 9:
                  c = new Color(154, 132, 96, 138);
                  break;
               default:
                  c = new Color(186, 174, 140, 120);
            }
            g.setColor(c);
            int px = mx + (int) (tx * ts);
            int py = my + (int) (ty * ts);
            int pw = (int) Math.ceil(ts) + 1;
            g.fillRect(px, py, pw, pw);
         }
      }
      g.setClip(oldClip);

      // 4) 高程场（确定性山丘 + 细噪声，水域压低）
      int n = 129;
      double[] elev = new double[n * n];
      Random rnd = new Random(7717L + ord * 1313L);
      int hillN = 6;
      double[] hx = new double[hillN];
      double[] hy = new double[hillN];
      double[] hr = new double[hillN];
      double[] ha = new double[hillN];
      double span = (double) side;
      for (int k = 0; k < hillN; k++) {
         hx[k] = span * (0.125 + rnd.nextDouble() * 0.75);
         hy[k] = span * (0.125 + rnd.nextDouble() * 0.75);
         hr[k] = span * (0.1125 + rnd.nextDouble() * 0.1875);
         ha[k] = 0.38 + rnd.nextDouble() * 0.55;
      }
      double[] tmp = new double[n * n];
      for (int gy = 0; gy < n; gy++) {
         double ty = gy * (span / (double) (n - 1));
         for (int gx = 0; gx < n; gx++) {
            double tx = gx * (span / (double) (n - 1));
            int ix = Math.min(side - 1, (int) tx);
            int iy = Math.min(side - 1, (int) ty);
            int tile = terrain[iy * side + ix];
            if (tile == 5) {
               elev[gy * n + gx] = 0.03 + 0.015 * Math.sin(tx * 0.9 + ty * 0.7);
               continue;
            }
            double h;
            switch (tile) {
               case 4:
                  h = 0.44;
                  break;
               case 2:
                  h = 0.16;
                  break;
               case 3:
                  h = 0.24;
                  break;
               case 6:
                  h = 0.32;
                  break;
               case 7:
                  h = 0.42;
                  break;
               case 8:
                  h = 0.52;
                  break;
               case 9:
                  h = 0.62;
                  break;
               default:
                  h = 0.20;
            }
            for (int k = 0; k < hillN; k++) {
               double dx = tx - hx[k];
               double dy = ty - hy[k];
               double q = (dx * dx + dy * dy) / (2.0 * hr[k] * hr[k]);
               h += ha[k] * Math.exp(-q);
            }
            h += 0.040 * Math.sin(tx * 0.41 + ord * 1.7) * Math.cos(ty * 0.33 - ord);
            h += 0.022 * Math.sin((tx + ty) * 0.62 + ord * 2.1);
            elev[gy * n + gx] = h;
         }
      }
      for (int pass = 0; pass < 2; pass++) {
         System.arraycopy(elev, 0, tmp, 0, elev.length);
         for (int gy = 1; gy < n - 1; gy++) {
            for (int gx = 1; gx < n - 1; gx++) {
               int idx = gy * n + gx;
               int tile = terrain[Math.min(side - 1, (int) (gy * (span / (n - 1)))) * side
                  + Math.min(side - 1, (int) (gx * (span / (n - 1))))];
               if (tile == 5) {
                  continue;
               }
               double sum = tmp[idx] * 4.0
                  + tmp[idx - 1] + tmp[idx + 1] + tmp[idx - n] + tmp[idx + n]
                  + tmp[idx - n - 1] + tmp[idx - n + 1] + tmp[idx + n - 1] + tmp[idx + n + 1];
               elev[idx] = sum / 12.0;
            }
         }
      }
      double min = Double.MAX_VALUE;
      double max = -Double.MAX_VALUE;
      for (int i = 0; i < elev.length; i++) {
         if (elev[i] < min) {
            min = elev[i];
         }
         if (elev[i] > max) {
            max = elev[i];
         }
      }
      if (max - min < 0.001) {
         max = min + 1.0;
      }

      // 5) 等高线（Marching Squares）：14 级，每 5 条加粗计曲线
      int levels = 14;
      double step = (max - min) / (double) (levels + 1);
      float cellW = (float) ms / (float) (n - 1);
      g.setClip(mx, my, ms, ms);
      for (int li = 1; li <= levels; li++) {
         double lvl = min + step * li;
         boolean bold = li % 5 == 0;
         Path2D.Double path = new Path2D.Double();
         for (int gy = 0; gy < n - 1; gy++) {
            float y0 = my + gy * cellW;
            float y1 = my + (gy + 1) * cellW;
            for (int gx = 0; gx < n - 1; gx++) {
               double v0 = elev[gy * n + gx];
               double v1 = elev[gy * n + gx + 1];
               double v2 = elev[(gy + 1) * n + gx + 1];
               double v3 = elev[(gy + 1) * n + gx];
               float x0 = mx + gx * cellW;
               float x1 = mx + (gx + 1) * cellW;
               float[] pts = new float[8];
               int cnt = 0;
               if ((v0 >= lvl) != (v1 >= lvl)) {
                  float t = (float) ((lvl - v0) / (v1 - v0));
                  pts[cnt * 2] = x0 + (x1 - x0) * t;
                  pts[cnt * 2 + 1] = y0;
                  cnt++;
               }
               if ((v1 >= lvl) != (v2 >= lvl)) {
                  float t = (float) ((lvl - v1) / (v2 - v1));
                  pts[cnt * 2] = x1;
                  pts[cnt * 2 + 1] = y0 + (y1 - y0) * t;
                  cnt++;
               }
               if ((v3 >= lvl) != (v2 >= lvl)) {
                  float t = (float) ((lvl - v3) / (v2 - v3));
                  pts[cnt * 2] = x0 + (x1 - x0) * t;
                  pts[cnt * 2 + 1] = y1;
                  cnt++;
               }
               if ((v0 >= lvl) != (v3 >= lvl)) {
                  float t = (float) ((lvl - v0) / (v3 - v0));
                  pts[cnt * 2] = x0;
                  pts[cnt * 2 + 1] = y0 + (y1 - y0) * t;
                  cnt++;
               }
               if (cnt == 2) {
                  path.moveTo(pts[0], pts[1]);
                  path.lineTo(pts[2], pts[3]);
               } else if (cnt == 4) {
                  path.moveTo(pts[0], pts[1]);
                  path.lineTo(pts[2], pts[3]);
                  path.moveTo(pts[4], pts[5]);
                  path.lineTo(pts[6], pts[7]);
               }
            }
         }
         if (bold) {
            g.setColor(new Color(70, 48, 26, 232));
            g.setStroke(new BasicStroke(3.2F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
         } else {
            g.setColor(new Color(112, 84, 52, 168));
            g.setStroke(new BasicStroke(1.45F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
         }
         g.draw(path);
      }
      g.setClip(oldClip);

      // 6) 坐标网格 A–E / 1–5
      g.setStroke(new BasicStroke(1.1F));
      Font gridFont = font(Font.BOLD, 22);
      g.setFont(gridFont);
      FontMetrics gfm = g.getFontMetrics();
      for (int i = 0; i <= 5; i++) {
         int gx = mx + i * ms / 5;
         int gy = my + i * ms / 5;
         if (i > 0 && i < 5) {
            g.setColor(new Color(82, 62, 38, 74));
            g.drawLine(gx, my, gx, my + ms);
            g.drawLine(mx, gy, mx + ms, gy);
         }
         if (i < 5) {
            String letter = String.valueOf((char) ('A' + i));
            g.setColor(new Color(62, 46, 28, 220));
            g.drawString(letter, mx + i * ms / 5 + ms / 10 - gfm.stringWidth(letter) / 2, my - 14);
            g.drawString(letter, mx + i * ms / 5 + ms / 10 - gfm.stringWidth(letter) / 2, my + ms + 28);
            String num = String.valueOf(i + 1);
            g.drawString(num, mx - 28, my + i * ms / 5 + ms / 10 + 8);
            g.drawString(num, mx + ms + 12, my + i * ms / 5 + ms / 10 + 8);
         }
      }
      g.setColor(new Color(74, 54, 32, 230));
      g.setStroke(new BasicStroke(2.4F));
      g.drawRect(mx, my, ms, ms);
      g.setStroke(new BasicStroke(1.0F));
      g.drawRect(mx - 5, my - 5, ms + 10, ms + 10);

      // 7) 右侧图名/图例/指北针/比例尺/绝密章
      g.setColor(new Color(78, 56, 32, 210));
      g.setStroke(new BasicStroke(1.4F));
      g.drawLine(rightX - 18, my, rightX - 18, my + ms);

      int rx = rightX;
      int ry = my + 8;
      g.setColor(new Color(120, 92, 54, 225));
      g.setFont(font(Font.BOLD, 26));
      g.drawString("战 区 军 图  ·  FIELD MAP", rx, ry + 26);
      g.setColor(new Color(74, 52, 28, 245));
      g.setFont(font(Font.BOLD, 78));
      g.drawString(cnName, rx - 4, ry + 112);
      g.setColor(new Color(132, 36, 26, 230));
      g.setFont(font(Font.BOLD, 34));
      g.drawString(enName, rx, ry + 158);
      g.setColor(new Color(88, 66, 40, 220));
      g.setStroke(new BasicStroke(1.6F));
      g.drawLine(rx, ry + 176, W - 70, ry + 176);
      g.drawLine(rx, ry + 181, W - 70, ry + 181);
      g.setFont(font(Font.PLAIN, 22));
      g.setColor(new Color(86, 64, 40, 235));
      g.drawString("图号 " + code + "     比例尺 1 : 25 000     等高距 10 米", rx, ry + 214);
      g.drawString("测制 1944.06.12     基准面：假定高程零点     密级：绝密", rx, ry + 246);

      // 图例
      int ly = ry + 286;
      g.setColor(new Color(54, 40, 24, 240));
      g.setFont(font(Font.BOLD, 28));
      g.drawString("图  例  /  LEGEND", rx, ly);
      g.setFont(font(Font.PLAIN, 24));
      int rowY = ly + 42;
      g.setColor(new Color(112, 84, 52, 220));
      g.setStroke(new BasicStroke(1.6F));
      g.drawLine(rx, rowY - 7, rx + 104, rowY - 7);
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("首曲线（每 1 级）", rx + 126, rowY);
      g.setColor(new Color(70, 48, 26, 240));
      g.setStroke(new BasicStroke(3.4F));
      g.drawLine(rx, rowY + 29, rx + 104, rowY + 29);
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("计曲线（每 5 级加粗）", rx + 126, rowY + 36);
      g.setColor(new Color(76, 112, 122, 230));
      g.setStroke(new BasicStroke(2.6F));
      g.drawLine(rx, rowY + 65, rx + 104, rowY + 65);
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("河流 / 湖沼（低洼水域）", rx + 126, rowY + 72);
      g.setColor(new Color(78, 110, 82, 235));
      g.fillRect(rx, rowY + 92, 104, 20);
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("林地 / 密林", rx + 126, rowY + 108);
      g.setColor(new Color(126, 96, 68, 220));
      g.fillRect(rx, rowY + 128, 104, 20);
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("陡崖 / 台地", rx + 126, rowY + 144);
      g.setColor(new Color(150, 114, 72, 220));
      g.setStroke(new BasicStroke(2.4F, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1.0F,
         new float[]{14.0F, 8.0F}, 0.0F));
      g.drawLine(rx, rowY + 180, rx + 104, rowY + 180);
      g.setStroke(new BasicStroke(1.0F));
      g.setColor(new Color(54, 40, 24, 240));
      g.drawString("道路 / 通路", rx + 126, rowY + 188);

      // 指北针
      int cx = rx + 150;
      int cy = ry + 660;
      g.setColor(new Color(68, 50, 30, 230));
      g.setStroke(new BasicStroke(2.0F));
      g.draw(new Ellipse2D.Float(cx - 72, cy - 72, 144, 144));
      g.draw(new Ellipse2D.Float(cx - 60, cy - 60, 120, 120));
      g.setStroke(new BasicStroke(1.2F));
      g.drawLine(cx - 88, cy, cx + 88, cy);
      g.drawLine(cx, cy - 88, cx, cy + 88);
      Path2D.Double north = new Path2D.Double();
      north.moveTo(cx, cy - 84);
      north.lineTo(cx + 24, cy + 18);
      north.lineTo(cx, cy - 2);
      north.lineTo(cx - 24, cy + 18);
      north.closePath();
      g.setColor(new Color(140, 42, 30, 235));
      g.fill(north);
      g.setColor(new Color(68, 50, 30, 230));
      g.setFont(font(Font.BOLD, 30));
      g.drawString("N", cx - g.getFontMetrics().stringWidth("N") / 2, cy - 96);
      g.drawString("S", cx - g.getFontMetrics().stringWidth("S") / 2, cy + 116);
      g.drawString("W", cx - 112, cy + 10);
      g.drawString("E", cx + 90, cy + 10);

      // 比例尺
      int sx = rx + 310;
      int sy = cy - 24;
      g.setStroke(new BasicStroke(1.6F));
      for (int i = 0; i < 6; i++) {
         g.setColor(i % 2 == 0 ? new Color(62, 46, 28, 235) : new Color(238, 228, 208));
         g.fillRect(sx + i * 44, sy, 44, 12);
         g.setColor(new Color(62, 46, 28, 235));
         g.drawRect(sx + i * 44, sy, 44, 12);
      }
      g.setFont(font(Font.PLAIN, 20));
      g.setColor(new Color(62, 46, 28, 235));
      g.drawString("0", sx - 6, sy + 38);
      g.drawString("500", sx + 116, sy + 38);
      g.drawString("1000 m", sx + 226, sy + 38);
      g.setFont(font(Font.PLAIN, 22));
      g.drawString("战区范围 " + (bf.width() * Model.TILE) + " × " + (bf.height() * Model.TILE) + " 米", rx, sy + 92);
      g.drawString("展开后：左键点击任意位置跳转视野", rx, sy + 124);
      g.drawString("双击我方据点可快速锁定该处", rx, sy + 154);

      // 绝密朱印（旋转）
      int stX = rx + 540;
      int stY = ry + 900;
      AffineTransform oldAt = g.getTransform();
      g.translate(stX, stY);
      g.rotate(Math.toRadians(-12.0));
      g.setColor(new Color(152, 44, 32, 205));
      g.setStroke(new BasicStroke(5.0F));
      g.drawRect(-96, -62, 192, 124);
      g.setStroke(new BasicStroke(1.8F));
      g.drawRect(-86, -52, 172, 104);
      g.setFont(font(Font.BOLD, 68));
      String stamp = "绝密";
      FontMetrics sfm = g.getFontMetrics();
      g.drawString(stamp, -sfm.stringWidth(stamp) / 2, 14);
      g.setFont(font(Font.BOLD, 20));
      String sub = "机密文件 · 不得遗失";
      FontMetrics sfm2 = g.getFontMetrics();
      g.drawString(sub, -sfm2.stringWidth(sub) / 2, 48);
      g.setTransform(oldAt);

      // 底部归档条码
      g.setColor(new Color(54, 40, 24, 235));
      g.setFont(font(Font.PLAIN, 20));
      g.drawString("ARCHIVE " + code + "   FILE COPY   SIGNED / 经手人 ______", rx, my + ms - 8);
      Random barRnd = new Random(1000L + ord);
      int bx = rx;
      int by = my + ms - 36;
      while (bx < rx + 260) {
         int bw = 1 + barRnd.nextInt(4);
         g.fillRect(bx, by - 24, bw, 24);
         bx += bw + 1 + barRnd.nextInt(3);
      }

      // 8) 折痕（横竖两道）
      int fx1 = W / 3;
      int fx2 = W * 2 / 3;
      int fy = H / 2;
      g.setColor(new Color(70, 52, 30, 42));
      g.setStroke(new BasicStroke(2.0F));
      g.drawLine(fx1, 0, fx1, H);
      g.drawLine(fx2, 0, fx2, H);
      g.drawLine(0, fy, W, fy);
      g.setColor(new Color(255, 250, 236, 70));
      g.setStroke(new BasicStroke(1.2F));
      g.drawLine(fx1 + 3, 0, fx1 + 3, H);
      g.drawLine(fx2 + 3, 0, fx2 + 3, H);
      g.drawLine(0, fy + 3, W, fy + 3);

      // 9) 图题行
      g.setColor(new Color(70, 50, 28, 235));
      g.setFont(font(Font.BOLD, 24));
      g.drawString("烽 火 山 河   ·   作 战 参 谋 部   制", outerX + 16, outerY - 14);

      // 10) 暗角
      for (int i = 0; i < 44; i++) {
         int a = (int) (i * 1.15F);
         g.setColor(new Color(56, 40, 22, a));
         g.drawRect(i, i, W - 2 * i, H - 2 * i);
      }

      g.dispose();
      return img;
   }

   private static Font font(int style, int size) {
      return new Font("Microsoft YaHei", style, size);
   }
}
