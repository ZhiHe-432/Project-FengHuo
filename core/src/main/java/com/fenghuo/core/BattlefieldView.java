package com.fenghuo.core;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.math.Vector3;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Cached, frustum-culled battlefield chunks.
 * Ground is baked once into a large splat texture (soft blends, grain, hillshade, shoreline foam)
 * instead of flat per-tile colors, which removes the grid/mosaic look.
 *
 * 地面细节层（v2）：烘焙大图只有 1600²，一张图铺满 80×80 格 = 每格 20 像素，本身无法承载草叶、
 * 碎石这种高频细节。所以另叠四层「可平铺材质」——草皮 / 干土 / 压实路面 / 岩面，各自用世界坐标
 * 高频重复采样，再按逐顶点的权重（来自地形类型，3×3 平滑）用普通 alpha 混合压暗地面。
 * 权重放在顶点色 alpha 里而不是贴图里，是为了让材质贴图能无限重复而不把权重也一起重复掉。
 */
final class BattlefieldView {
private static final int CHUNK = 20;   // 试过 16：块更大但每块顶点分区更多，native 从 622 涨到 953MB，已回退
    // 进对局分帧建块：一帧内建完 676 块会一次吃掉三百多 MB 堆，加载页也就形同虚设
    private int[] rbTerrain;
    private float[][] rbW;
    private int rbSize;
    private float rbTile;
    private int rbCursor = -1;
    private int rbTotal;
    private int rbCols;

    /** 细节层强度（画质档可调）。原来是一组 static final 常量，改一次要重编译。 */
    private final DetailLayerSettings detail = new DetailLayerSettings();

    /** 高程场由 Sim 建立后注入；这里留一个空场做退化，缺场时不会 NPE。 */
    private TerrainField field = new TerrainField();
    // 地面烘焙是一整张贴图、必须一帧传完：4096² 一次 64MB，实测进场直接掉到 6fps；2048² 上传量降到 1/4。
    private static final int TEX = 2048;   // 4096² 上传要 64MB，进场那一下必卡；2048² 每格仍 8 texel
    private static final float LX = -0.42f, LY = 0.86f, LZ = 0.30f;

    /** 四种地面材质的索引。 */
    private static final int L_GRASS = 0, L_DRY = 1, L_ROAD = 2, L_ROCK = 3, L_WATER = 4;
    /** 烘焙用的七种地面材质：草 / 枯草 / 压实土 / 石板 / 砾石 / 泥 / 岩。 */
    private static final int M_GRASS = 0, M_DRY = 1, M_ROAD = 2, M_STONE = 3, M_GRAVEL = 4, M_MUD = 5, M_ROCK = 6;
    private final float[] matW = new float[7];
    private final float[] matTmp = new float[7];

    private final List<ModelInstance> chunks = new ArrayList<>();
    /** 细节层按块建：与地面块一一对应、同顺序，才能跟地面一起剔除。 */
    private final List<ModelInstance> detailChunks = new ArrayList<>();
    /** 草丛密度 0..1：建块时按它缩放每格的草丛丛数，0 就是完全不种。 */
    public float grassDensity = 1f;
    // 烘焙草（画进地面贴图的那层）：底图 + 当前密度，改档时从底图重画再上传
    private Pixmap bakeBase;
    private float bakedDensity = 1f;
    /** 拉远时整体关掉草叶：草叶是独立 part，关掉等于连顶点都不提交。 */
    private boolean grassVisible = true;
    public void setGrassVisible(boolean v) { if (v == grassVisible) return; grassVisible = v; applyPartStates(); grassStateDirty = true; }
    /** 草丛按丛号分 4 组（c&3）：改密度只切组的 enabled，不重建几何 —— 不掉帧、不黑屏、不涨内存。 */
    static final int GRASS_GROUPS = 4;
    private final Material[] grassMats = new Material[GRASS_GROUPS];
    private final MeshPartBuilder[] grassParts = new MeshPartBuilder[GRASS_GROUPS];
    private final int[] grassCosts = new int[GRASS_GROUPS];
    private final int[] grassBases = new int[GRASS_GROUPS];
    private int grassGen, grassCost;
    private int grassLevel = GRASS_GROUPS;   // 可见组数 0..4：拉近全开，拉远逐组关掉
    /** 草卡：2 张交叉 quad + 4 格程序贴图。顶点量约为三角草的 1/50，风吹也不用加顶点。 */
    private Texture grassCardTex;
    private final Material[] cardMats = new Material[GRASS_GROUPS];
    private final MeshPartBuilder[] cardParts = new MeshPartBuilder[GRASS_GROUPS];
    private final int[] cardCosts = new int[GRASS_GROUPS];
    private int cardGen;
    /** 芦苇贴图卡：一张 4 格芦苇图集 + 2 张交叉 quad。几何量与草卡同量级，但能长到草卡的 3 倍高。 */
    private Texture reedTex;
    private Material reedMat;
    private MeshPartBuilder reedPart;
    private int reedCost, reedGen, reedLogged;
    /** 本帧真正提交的细节层块数。 */
    private int visibleDetail;
    /** 细节层最远可见距离（世界单位）：超出后只用烘焙地面，省掉整屏 5 层 alpha 叠绘。 */
    private float detailFar = 58f;   // 细节层的世界半径上限（不是 3D 距离）：拉远时视野变大，但这把尺子恒定，
    // 于是可见块可以到 40 块，细节层仍只保留近处十几块，远景退回烘焙地面（远处草叶本来也看不清）
    private float farZoom = 1.55f;
    private float detRadius = 0.5f;
    private int[] detLayerOf = new int[256];
    private static final boolean PARTS_STATS =
        System.getenv("FH_STATS") != null || System.getenv("FH_PROBE") != null;
    private final Vector3 tmpPos = new Vector3();
    /** 上一帧真正提交渲染的块数，性能自检用。 */
    private int visibleChunks;
 public int lastParts;   // 上一帧递交的 part 数（≈draw call），用来定位"拉远就卡"
    private boolean appliedFar, farHas, grassStateDirty = true;
    private ModelInstance rbChunkTmp, rbDetailTmp;   // 单块构建产物（重建草密度时用，详见 rebuildGrassInPlace）
    private boolean swapMode;                        // true=逐块替换现有块，而不是追加
    private boolean lastGrassVisible = true;
    /* ---- 草几何按相机附近生成 ----
     * 原来 64 块每块都建满 4 组草 part，靠 enabled 藏起来：看不见的块一样占顶点和显存。
     * 现在只有相机周围 R 圈内的块带草，出圈就重建一份无草的；每帧最多重建 2 块摊开销。 */
    private final boolean[] chunkHasGrass = new boolean[4096];
    private final int[] grassDirty = new int[4096];
    private int grassDirtyN, gcc = -9999, gcr = -9999, grassRadius = 1;
    private boolean buildGrassNow = true, buildDetailNow = true;
    private int[] keepTerrain; private float[][] keepW;
    private int keepSize, keepCols; private float keepTile = 1f;
    private ModelBuilder farBuilder;
    private MeshPartBuilder farPart;
    private int farGen, farBase;
    private Material farMat;
    private com.badlogic.gdx.graphics.g3d.Model farModel;
    private ModelInstance farInst;
    private com.badlogic.gdx.graphics.g3d.Model mapFarModel;   // 远景整图地面（1 次 draw 替代 64 块）
    private ModelInstance mapFarInst;
    private float farOffX, farOffZ;   // 上一帧递交的 part 数（≈draw call），用来定位

    /** 本帧通过视锥剔除的区块数，供 HUD 统计读取。 */
    public int visibleChunkCount() { return visibleChunks; }

    /** 本帧真正提交的细节层块数。 */
    public int visibleDetailCount() { return visibleDetail; }
    /** 预热用：全部地面块数。加载页要把每一块的材质都提交一次，否则第一次看到时驱动才编译。 */
    public int chunkTotal() { return chunks.size(); }

    /** 几何显存量表：所有已提交模型的顶点字节（Mesh 去重），用来确认内存到底压在几何还是贴图上。 */
    public String memReport() {
        java.util.IdentityHashMap<com.badlogic.gdx.graphics.Mesh, Boolean> seen = new java.util.IdentityHashMap<>();
        long bytes = 0, verts = 0, chunkB = 0;
        int meshes = 0;
        java.util.Map<String, long[]> tri = new java.util.HashMap<String, long[]>();
        java.util.ArrayList<com.badlogic.gdx.graphics.g3d.ModelInstance> all = new java.util.ArrayList<>();
        all.addAll(chunks);
        all.addAll(detailChunks);
        if (mapFarInst != null) all.add(mapFarInst);
        if (farInst != null) all.add(farInst);
        if (waterFxInst != null) all.add(waterFxInst);
        for (int i = 0; i < all.size(); i++) {
            com.badlogic.gdx.graphics.g3d.ModelInstance mi = all.get(i);
            if (mi == null || mi.model == null) continue;
            for (com.badlogic.gdx.graphics.Mesh me : mi.model.meshes) {
                if (seen.put(me, Boolean.TRUE) != null) continue;
                meshes++;
                long bb = (long) me.getVertexSize() * me.getNumVertices() + (long) me.getNumIndices() * 2L;
                bytes += bb;
                verts += me.getNumVertices();
                if (i < chunks.size()) chunkB += bb;
            }
            for (com.badlogic.gdx.graphics.g3d.model.Node n : mi.model.nodes) {
                for (com.badlogic.gdx.graphics.g3d.model.NodePart np : n.parts) {
                    com.badlogic.gdx.graphics.g3d.model.MeshPart mp = np.meshPart;
                    String id = mp.id == null ? "?" : mp.id;
                    String pre = id.replaceAll("[0-9_].*$", "");
                    long[] v = tri.get(pre);
                    if (v == null) { v = new long[2]; tri.put(pre, v); }
                    v[0] += Math.max(0, mp.size) / 3L;
                }
            }
        }
        StringBuilder sb = new StringBuilder("geom meshes=" + meshes + " verts=" + verts + " vram=" + (bytes / 1048576L)
            + "MB (chunk=" + (chunkB / 1048576L) + " detother=" + ((bytes - chunkB) / 1048576L)
            + "MB) chunkN=" + chunks.size() + " detN=" + detailChunks.size());
        for (java.util.Map.Entry<String, long[]> e : tri.entrySet())
            sb.append(" ").append(e.getKey()).append("=").append(e.getValue()[0]).append("tri");
        return sb.toString();
    }
    public ModelInstance chunkAt(int i) { return i < chunks.size() ? chunks.get(i) : null; }
    public ModelInstance detailAt(int i) { return i < detailChunks.size() ? detailChunks.get(i) : null; }

    /** 换装高程场：渲染、烘焙、单位落脚共用同一份。 */
    public void setField(TerrainField f) { if (f != null) field = f; }

    /** 细节层档位 0 关 / 1 低 / 2 中 / 3 高。改档需重建本局才生效。 */
    public void setDetailTier(int tier) { detail.setTier(tier); }

    public int detailTier() { return detail.tier(); }

    public boolean detailVisible() { return detail.anyVisible(); }
    private final Color tint = new Color();
    private final Color cTmp = new Color();
    private Texture ground;
    private Material groundMat;
    private Material propMat;
    private Material leafMat;
    private Material propMatShadow;
    /** 四层可平铺材质贴图（灰度，只做压暗，避免把烘焙好的色调再抬一遍）。 */
    private Texture[] layerTex;
    private Material[] layerMat;

    /** 每层材质在世界坐标里的重复频率（每 1 单位 UV 对应的世界像素的倒数）。 */
    // 细节层平铺密度：一格=1.6 世界单位，草叶周期定在 4~5 单位（约 3 格）才看得见；
    // 原来 0.0105 意味着一块纹理铺 95 单位（约 59 格），近景完全采样不到细节。
    private static final float[] LAYER_SCALE = {.115f, .095f, .085f, .100f, .085f};
    /** 每层的压暗强度上限：草最重（草叶阴影多），路面最轻。 */
    /** 每层略微抬高一点，避免与地面共面造成 z-fighting。 */
    private static final float[] LAYER_LIFT = {.030f, .034f, .038f, .042f, .062f};
    /** 逐顶点细节层 alpha 总预算：多层归一后恒等于它，避免叠加饱和糊白。 */
    private static final float DETAIL_TOTAL_ALPHA = 0.38f;
    // 七种材质的材料基色（RGB 0~255）：草 / 干土 / 土路 / 石板 / 砾石 / 泥 / 岩
    private static final float[] MAT_R = {104f, 152f, 146f, 143f, 138f,  86f, 134f};
    private static final float[] MAT_G = {118f, 134f, 122f, 139f, 126f,  72f, 128f};
    private static final float[] MAT_B = { 72f,  96f,  88f, 129f, 103f,  50f, 116f};

    static int color(int tile) {
        switch (tile) {
            case 1: return 0x877752;
            case 2: return 0x9C805C;
            case 3: return 0x4D6043;
            case 4: return 0x827A6D;
            case 6: return 0x887A60;
            case 7: case 8: case 9: return 0xA18965;
            case 5: return 0x3F7483;
            default: return 0x747B50;
        }
    }

    void rebuild(int[] terrain, float tile, TerrainField f) {
        setField(f);
        rebuild(terrain, tile);
    }

    /** 一次性建完（图鉴/快照等走这条）。进对局走 rebuildBegin + rebuildChunkStep 分帧。 */
    void rebuild(int[] terrain, float tile) {
        rebuildBegin(terrain, tile);
        while (!rebuildChunkStep(Integer.MAX_VALUE)) { /* 同步路径一直建到完 */ }
    }

    /** 只做建块前的准备：定格烘焙、材质、权重场。真正的块交给 rebuildChunkStep 逐帧建。 */
    /** 建至多 maxChunks 块；全部建完返回 true。进对局时每帧调一次，把建块摊到几十帧。 */
    boolean rebuildChunkStep(int maxChunks) {
        if (rbCursor < 0) return true;
        for (int n = 0; n < maxChunks && rbCursor < rbTotal; n++, rbCursor++) {
            int idx = rbCursor;
            rbChunkTmp = null; rbDetailTmp = null;
            buildGrassNow = false;   // 首趟不建草，进对局后按相机圈补，省进场时间和内存峰值
            buildOneChunk((idx % rbCols) * CHUNK, (idx / rbCols) * CHUNK, rbTerrain, rbW, rbSize, rbTile);
            if (swapMode) {
                // 逐块替换：新块就位的同时 dispose 旧块，画面始终有地面，显存也不翻倍
                if (idx < chunks.size()) {
                    ModelInstance o = chunks.get(idx);
                    if (o != null && o.model != null) o.model.dispose();
                    chunks.set(idx, rbChunkTmp);
                } else chunks.add(rbChunkTmp);
                if (idx < detailChunks.size()) {
                    ModelInstance d = detailChunks.get(idx);
                    if (d != null && d.model != null) d.model.dispose();
                    detailChunks.set(idx, rbDetailTmp);
                } else detailChunks.add(rbDetailTmp);
            } else {
                chunks.add(rbChunkTmp);
                detailChunks.add(rbDetailTmp);
            }
        }
        if (rbCursor >= rbTotal) {
            rbCursor = -1; rbTerrain = null; rbW = null; swapMode = false;
            if (farInst != null) farInst = null;
            if (farModel != null) { farModel.dispose(); farModel = null; }
            if (farBuilder != null) {
                if (farHas) { farModel = farBuilder.end(); farInst = new ModelInstance(farModel); farInst.transform.idt(); }
                if (System.getenv("FH_FARINFO") != null) { int vt = 0; for (int i = 0; i < farModel.nodes.size; i++) { com.badlogic.gdx.graphics.g3d.model.Node _n = farModel.nodes.get(i); for (int p = 0; p < _n.parts.size; p++) vt += _n.parts.get(p).meshPart.size; } System.out.println("[FAR] parts=" + farModel.nodes.size + " idx=" + vt); }
                farBuilder = null; farPart = null;
            }
            buildMapFar(rbTile);
            // 水面薄片在加载页最后一步就建好：540 格网格+顶点缓冲，别留到进局第一帧。
            if (!waterFxOff && waterFxInst == null) { try { buildWaterFx(); } catch (Throwable wb) { waterFxOff = true; if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.error("WaterFx", "prewarm failed", wb); } }
            grassStateDirty = true;
            return true;
        }
        return false;
    }

    /** 建块进度 0..100，加载页用来把进度条平滑推到 100%。 */
    /** 远景整图地面：一块粗网格顶掉 64 个地面块。
     *  拉远时 64 块全在画面内，逐块递交（dc 64，本机约 0.28ms/块）就是"一拉远就卡"的真凶；
     *  远景换成 1 次 draw 后，dc 从 64 掉到 1。粗网格按 4 格一顶点采样高程，法线跟坡度走。 */
    private void buildMapFar(float tile) {
        if (groundMat == null) return;
        int size = Model.MAP, stride = 4;
        int n = size / stride + 1;
        ModelBuilder mb = new ModelBuilder();
        mb.begin();
        long usage = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal
            | VertexAttributes.Usage.ColorPacked | VertexAttributes.Usage.TextureCoordinates;
        MeshPartBuilder mesh = mb.part("mapfar", GL20.GL_TRIANGLES, usage, groundMat);
        MeshPartBuilder.VertexInfo vi = new MeshPartBuilder.VertexInfo();
        for (int j = 0; j < n; j++) for (int i2 = 0; i2 < n; i2++) {
            int gx = Math.min(size, i2 * stride), gy = Math.min(size, j * stride);
            float topY = field.at(gx, gy) + .002f;
            float dhx = field.at(Math.min(size, gx + stride), gy) - field.at(Math.max(0, gx - stride), gy);
            float dhz = field.at(gx, Math.min(size, gy + stride)) - field.at(gx, Math.max(0, gy - stride));
            float step = tile * stride;
            float vlen = (float) Math.sqrt(dhx * dhx + step * step * 4f + dhz * dhz);
            vi.setPos(gx * tile, topY, gy * tile)
                .setNor(-dhx / vlen, 2f * step / vlen, -dhz / vlen)
                .setCol(1f, 1f, 1f, 1f).setUV(gx / (float) size, 1f - gy / (float) size);
            mesh.vertex(vi);
        }
        for (int j = 0; j < n - 1; j++) for (int i2 = 0; i2 < n - 1; i2++) {
            int i00 = j * n + i2, i10 = i00 + 1, i01 = i00 + n, i11 = i01 + 1;
            mesh.triangle((short) i00, (short) i01, (short) i11);
            mesh.triangle((short) i00, (short) i11, (short) i10);
        }
        com.badlogic.gdx.graphics.g3d.Model m = mb.end();
        if (mapFarModel != null) mapFarModel.dispose();
        mapFarModel = m;
        mapFarInst = new ModelInstance(m);
        mapFarInst.transform.idt();
    }
    /** 只重建几何、保留地面贴图与材质：对局中改草密度走这条。
     *  以前走 rebuildBegin → dispose() 会把 2048² 地面贴图和全部块一起释放，而 rebuildPending 又没人消费，
     *  结果就是“一改画质整个地面变黑”。这里不碰贴图，逐块替换，画面上始终有地面。 */
    void rebuildGrassInPlace(int[] terrain, float tile) {
        if (chunks.isEmpty() || groundMat == null || ground == null) { rebuild(terrain, tile); return; }
        swapMode = true;
        farBuilder = new ModelBuilder(); farBuilder.begin(); farGen = 0; farPart = null; farHas = false;
        int size = Model.MAP;
        float[][] w = new float[5][(size + 1) * (size + 1)];
        float[] tileW = new float[5];
        for (int vy = 0; vy <= size; vy++) for (int vx = 0; vx <= size; vx++) {
            java.util.Arrays.fill(tileW, 0f);
            int cnt = 0;
            for (int oy = -1; oy <= 0; oy++) for (int ox = -1; ox <= 0; ox++) {
                int tx = clamp(vx + ox, size), ty = clamp(vy + oy, size);
                weightsFor(terrain[ty * size + tx], tileW, 1f);
                cnt++;
            }
            int vi = vy * (size + 1) + vx;
            for (int k = 0; k < 5; k++) w[k][vi] = tileW[k] / cnt;
        }
        for (int gi = 0; gi < GRASS_GROUPS; gi++) grassMats[gi].id = "grass" + gi;
        // 草卡材质：同一张 4 格贴图，四组分开是为了沿用“切组即改密度”的开关
        if (grassCardTex == null) grassCardTex = buildGrassCardTexture();
        for (int gi = 0; gi < GRASS_GROUPS; gi++) {
            if (cardMats[gi] == null) {
                cardMats[gi] = new Material(TextureAttribute.createDiffuse(grassCardTex),
                        ColorAttribute.createDiffuse(Color.WHITE),
                        FloatAttribute.createAlphaTest(.35f),
                        new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            } else {
                cardMats[gi].set(TextureAttribute.createDiffuse(grassCardTex));
            }
            cardMats[gi].id = "grass" + gi + "c";
        }
        propMat.id = "props"; leafMat.id = "leaf"; propMatShadow.id = "shadow";
        rbTerrain = terrain; rbW = w; rbSize = size; rbTile = tile;
        rbCols = (size + CHUNK - 1) / CHUNK;
        rbTotal = rbCols * rbCols;
        keepTerrain = terrain; keepW = w; keepSize = size; keepTile = tile; keepCols = rbCols;
        java.util.Arrays.fill(chunkHasGrass, false); grassDirtyN = 0; gcc = -9999; gcr = -9999;
        rbCursor = 0;
    }
    /** 草密度档 → 可见组数：只切 part 开关，不重建几何。对局中调画质不再掉帧、不黑屏、不涨内存。 */
    void setGrassLevel(int lv) {
        lv = Math.max(0, Math.min(GRASS_GROUPS, lv));
        if (lv == grassLevel) return;
        grassLevel = lv;
        applyPartStates();
        grassStateDirty = true;
    }
    int grassLevelNow() { return grassLevel; }
    int rebuildPct() { return rbTotal <= 0 ? 100 : Math.min(100, rbCursor * 100 / rbTotal); }

    void rebuildBegin(int[] terrain, float tile) {
        String dfar = System.getenv("FH_DETAIL_FAR");
        if (dfar != null) { try { detailFar = Float.parseFloat(dfar.trim()); } catch (Exception ignored) { } }
        String fz = System.getenv("FH_FARZOOM");
        if (fz != null) { try { farZoom = Float.parseFloat(fz.trim()); } catch (Exception ignored) { } }
        String dr = System.getenv("FH_DETR");
        if (dr != null) { try { detRadius = Float.parseFloat(dr.trim()); } catch (Exception ignored) { } }
        dispose();
        farBuilder = new ModelBuilder(); farBuilder.begin(); farGen = 0; farPart = null; farHas = false;
        if (farMat == null) { farMat = new Material(ColorAttribute.createDiffuse(Color.WHITE), new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)); farMat.id = "fartree"; }
        int size = Model.MAP;
        ground = bPm != null ? prebakeFinish() : bakeNow(terrain);
        if (groundMat == null) {
            groundMat = new Material(TextureAttribute.createDiffuse(ground),
                ColorAttribute.createDiffuse(Color.WHITE));
        } else {
            groundMat.set(TextureAttribute.createDiffuse(ground));
        }
        // props 共用一张"叶簇"贴图：树冠每片叶贴它，草/石没有 UV，采到的是四角留白的纯白像素，
        // 乘上顶点色等于什么都没变 —— 所以不用给草和石头单独开材质。
        if (leafTex == null) leafTex = loadLeafTexture();
        // 草簇 / 石头 / 树干：纯顶点色，不挂贴图。贴图只给树叶那一套材质，
        // 不然没 UV 的顶点全采到图集角落，整片草地会被染上一层叶色。
        if (propMat == null) {
            // 白块治本：props 顶点色本身是暗的，但灰白石子在强日光下会过曝成近白（屏幕 2~4px 的硬白块，
            // 全图十几处、只跟 chunk 走）。把 props 漫反射上限压到 0.84，过曝白块回到浅灰，肉眼不再读到白点。
            propMat = new Material(ColorAttribute.createDiffuse(new Color(.60f, .62f, .58f, 1f)),
                    new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
        }
        // 草叶四组材质：参数与 propMat 一致，id 带组号，part 层面按组开关 = 密度档不重建
        for (int gi = 0; gi < GRASS_GROUPS; gi++) {
            if (grassMats[gi] == null) {
                grassMats[gi] = new Material(ColorAttribute.createDiffuse(Color.WHITE),
                        new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            }
            grassMats[gi].id = "grass" + gi;
        }
        // 草卡材质：同一张 4 格贴图，四组分开是为了沿用“切组即改密度”的开关
        if (grassCardTex == null) grassCardTex = buildGrassCardTexture();
        for (int gi = 0; gi < GRASS_GROUPS; gi++) {
            if (cardMats[gi] == null) {
                cardMats[gi] = new Material(TextureAttribute.createDiffuse(grassCardTex),
                        ColorAttribute.createDiffuse(Color.WHITE),
                        FloatAttribute.createAlphaTest(.35f),
                        new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            } else {
                cardMats[gi].set(TextureAttribute.createDiffuse(grassCardTex));
            }
            cardMats[gi].id = "grass" + gi + "c";
        }
        if (leafMat == null) {
            leafMat = new Material(TextureAttribute.createDiffuse(leafTex),
                ColorAttribute.createDiffuse(Color.WHITE),
            FloatAttribute.createAlphaTest(.52f),
                new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
        } else {
            leafMat.set(TextureAttribute.createDiffuse(leafTex));
        }
        if (propMatShadow == null) propMatShadow = new Material(ColorAttribute.createDiffuse(Color.WHITE),
            new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
        propMat.id = "props"; leafMat.id = "leaf"; propMatShadow.id = "shadow";   // part 级开关靠 id 认，草/树/影/冠各自一套
        buildLayers();

        // 顶点级权重：网格 (size+1)²，取周围四格的平均，得到跨格平滑的过渡
        float[][] w = new float[5][(size + 1) * (size + 1)];
        float[] tileW = new float[5];
        for (int vy = 0; vy <= size; vy++) for (int vx = 0; vx <= size; vx++) {
            java.util.Arrays.fill(tileW, 0f);
            int cnt = 0;
            for (int oy = -1; oy <= 0; oy++) for (int ox = -1; ox <= 0; ox++) {
                int tx = clamp(vx + ox, size), ty = clamp(vy + oy, size);
                weightsFor(terrain[ty * size + tx], tileW, 1f);
                cnt++;
            }
            int vi = vy * (size + 1) + vx;
            for (int k = 0; k < 5; k++) w[k][vi] = tileW[k] / cnt;
        }

        // 分帧游标：块在 rebuildChunkStep 里一块一块建，一帧只建 budget 块
        rbTerrain = terrain; rbW = w; rbSize = size; rbTile = tile;
        rbCols = (size + CHUNK - 1) / CHUNK;
        rbTotal = rbCols * rbCols;
        keepTerrain = terrain; keepW = w; keepSize = size; keepTile = tile; keepCols = rbCols;
        java.util.Arrays.fill(chunkHasGrass, false); grassDirtyN = 0; gcc = -9999; gcr = -9999;
        rbCursor = 0;
    }

    /** 建一块（CHUNK×CHUNK）地面与细节物：地面网格 + 5 层细节 + 草丛/树/石。
     *  抽成独立方法是为了让进对局时能一块一块地建，而不是一帧内把 676 块全建完（那会一次吃掉三百多 MB 堆）。 */
    private void buildOneChunk(int cx, int cy, int[] terrain, float[][] w, int size, float tile) {
        int x1 = Math.min(size, cx + CHUNK), y1 = Math.min(size, cy + CHUNK); farOffX = cx * tile; farOffZ = cy * tile;
        ModelBuilder builder = new ModelBuilder();
        builder.begin();
        long usage = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal
            | VertexAttributes.Usage.ColorPacked | VertexAttributes.Usage.TextureCoordinates;
        MeshPartBuilder mesh = builder.part("ground", GL20.GL_TRIANGLES, usage, groundMat);
        // 地面用一整片共享顶点的网格，而不是一格一个四边形：逐格 rect 的格缝在屏幕上
        // 会演成一条条横贯画面的亮/暗线（也就是"横向亮带"）。
        int vw = (x1 - cx) + 1, vh = (y1 - cy) + 1;
        MeshPartBuilder.VertexInfo vi = new MeshPartBuilder.VertexInfo();
        for (int vy = 0; vy < vh; vy++) {
            int y = cy + vy;
            for (int vx = 0; vx < vw; vx++) {
                int x = cx + vx;
                // 真高程：顶点 y 直接取连续高程场，法线按相邻顶点高差算，坡面才有明暗
                int gx0 = cx + vx, gy0 = cy + vy;
                float topY = field.at(gx0, gy0) + .002f;
                float dhx = field.at(Math.min(size, gx0 + 1), gy0)
                    - field.at(Math.max(0, gx0 - 1), gy0);
                float dhz = field.at(gx0, Math.min(size, gy0 + 1))
                    - field.at(gx0, Math.max(0, gy0 - 1));
                float vlen = (float) Math.sqrt(dhx * dhx + tile * tile * 4f + dhz * dhz);
                vi.setPos(vx * tile, topY, vy * tile)
                    .setNor(-dhx / vlen, 2f * tile / vlen, -dhz / vlen)
                    .setCol(1f, 1f, 1f, 1f).setUV(x / (float) size, 1f - y / (float) size);
                mesh.vertex(vi);
            }
        }
        for (int vy = 0; vy < vh - 1; vy++) for (int vx = 0; vx < vw - 1; vx++) {
            int i00 = vy * vw + vx, i10 = i00 + 1, i01 = i00 + vw, i11 = i01 + 1;
            mesh.triangle((short) i00, (short) i01, (short) i11);
            mesh.triangle((short) i00, (short) i11, (short) i10);
        }

        // 细节层按块建：权重取自全局场、UV 走世界坐标，与整图一份逐像素等价，不会再有 10 格斑驳；
        // 换来的是能跟地面块一起做视锥剔除和距离降级。
        if (detail.anyVisible()) {
            ModelBuilder db = new ModelBuilder();
            db.begin();
            String only = System.getenv("FH_LAYER_ONLY");
            for (int k = 0; k < 5; k++) {
                if (only != null && !only.isEmpty() && Integer.parseInt(only.trim()) != k) continue;
                MeshPartBuilder det = db.part("detail" + k, GL20.GL_TRIANGLES, usage, layerMat[k]);
                detailPatch(det, terrain, w[k], w, size, cx, cy, x1, y1, tile, k);
            }
            rbDetailTmp = new ModelInstance(db.end());
            if (cx == 0 && cy == 0 && System.getenv("FH_DBGDET") != null) {
                for (int ni = 0; ni < rbDetailTmp.model.nodes.size; ni++) {
                    com.badlogic.gdx.graphics.g3d.model.Node nd = rbDetailTmp.model.nodes.get(ni);
                    for (int pi = 0; pi < nd.parts.size; pi++) {
                        com.badlogic.gdx.graphics.g3d.model.NodePart npp = nd.parts.get(pi);
                        com.badlogic.gdx.graphics.g3d.Material mm = npp.material;
                        System.out.println("DETPART " + nd.id + " mat=" + (mm == null ? "NULL" : String.valueOf(mm.id))
                            + " tex=" + (mm != null && mm.has(com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute.Diffuse))
                            + " blend=" + (mm != null && mm.has(com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute.Type))
                            + " verts=" + npp.meshPart.size);
                    }
                }
            }
        } else {
            rbDetailTmp = null;
        }

        long propUsage = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal
            | VertexAttributes.Usage.ColorPacked | VertexAttributes.Usage.TextureCoordinates;
        beginProps(builder, propUsage);
        MeshPartBuilder rock = null;
        for (int y = cy; y < y1; y++) for (int x = cx; x < x1; x++) {
            int type = terrain[y * size + x];
            int seed = (x * 73856093) ^ (y * 19349663);
            float dx = (x - cx) * tile, dz = (y - cy) * tile;
            // 水边留出缓冲带：3 格内见水就不种树、不铺草，树干不会插在河里
            boolean wet = nearWater(terrain, size, x, y, 1);
            if (type >= 6) {
                float h = Battlefield.elevation(type);
                rgb(0x7E7768, 1f);
                rock = props(60);
                rock.setColor(tint);
                float bY = field.hWorld(dx + tile * .5f, dz + tile * .5f);
                rock.box(dx + tile / 2, bY + h / 2, dz + tile / 2, tile, h, tile);
            }
            if (type == 4) {
                float h = tile * (1.10f + .50f * (float) Math.sin(x * .49 + y * .17)
                    + .26f * (float) Math.cos(y * .63));
                ridge(props(140), dx, dz, tile, h, terrain, x, y);
            }
            // ---- 地面细节物件：草丛 / 碎石。草丛是"地面不空"的主力 ----
            float cluster = vnoise(x * .26f + 5f, y * .26f + 11f);
            if ((type == 0 || type == 3) && !wet) {
                // 草不再“每格铺满”：低频噪声分三档地表 —— 裸土 / 稀疏矮草 / 高草斑块
                int clumps = 1 + (int) ((seed >>> 21) & 2);
                if (cluster < .34f) clumps = 0;
                else if (cluster < .54f) clumps = 1;
                else if (cluster > .80f) clumps = 4;
                if (grassDensity <= 0f) clumps = 0;
                else {
                    // 密度按平方衰减：低档 0.40 → 0.16，别让"低草"看着还是草坪
                    float dd = grassCurve(grassDensity);
                    clumps = Math.round(clumps * dd);
                    if (grassDensity < .55f && cluster > .80f && clumps > 1) clumps = 1;
                }
                // 轻量草：一丛只出 1 片 3 叶草簇（9 个三角），原来的 3×8 叶要 96 个三角。
                // 草卡方案（贴图 quad）实测在该管线里贴图采样不出，先停用，留在 grassCard() 里待修。
                for (int c = 0; c < clumps; c++) {
                    int cs = seed ^ (c * 0x2F1B93 + 17);
                    float cxp = dx + tile * (.10f + (((cs >>> 3) & 255)) * .0032f);
                    float czp = dz + tile * (.10f + (((cs >>> 11) & 255)) * .0032f);
                    float chh = tile * (.200f + ((cs >>> 24) & 3) * .032f);
                    int grp = c & (GRASS_GROUPS - 1);
                    tuft(grass(grp, 60), cxp, czp, chh, cs, 3);
                    // 高草斑块里再补一小簇枯草，生态上更像杂草堆而不是均匀铺的草坪
                    if (cluster > .80f && ((cs >>> 22) & 3) == 0) {
                        tuft(grass(grp, 60), cxp + tile * .05f, czp - tile * .04f, chh * .55f, cs ^ 0x71, 2);
                    }
                }
            }
            // 水边芦苇：只在岸线稀疏露头（四处零星几丛），水面本身不长苇
            if (wet && (type == 0 || type == 1) && (seed & 15) == 5) {
                int rn = 2 + (int) ((seed >>> 9) & 1);
                for (int c = 0; c < rn; c++) {
                    int rs = seed ^ (c * 0x71F2B3 + 29);
                    float rxp = dx + tile * (.10f + (((rs >>> 4) & 255)) * .0032f);
                    float rzp = dz + tile * (.10f + (((rs >>> 12) & 255)) * .0032f);
                    // 芦苇改贴图卡：高度从原来的 .10 tile（约 3 个世界单位）抬到 .34~.50 tile，
                    // 站到草叶两倍以上才像芦苇荡；几何只有 8 个三角，比原来 5 叶三角草便宜。
                    float rh = tile * (.46f + ((rs >>> 20) & 3) * .075f);
                    reedCard(rxp, rzp, rh, rs);
                }
            }
            if (type == 0 && (seed & 63) == 7) {
                // 草地里零星露头的小石头，插在草簇之间
                float sx = dx + tile * (.2f + ((seed >>> 9) & 7) * .08f);
                float sz = dz + tile * (.2f + ((seed >>> 12) & 7) * .08f);
                float sw = tile * (.040f + ((seed >>> 16) & 3) * .014f);
                float sh = tile * (.030f + ((seed >>> 18) & 3) * .014f);
                rgb(0x8E8878, .82f + ((seed >>> 20) & 7) * .035f);
                rock = props(60);
                rock.setColor(tint);
                rock.box(sx, sh * .40f - .01f, sz, sw, sh, sw);
            }
            if ((type == 1 || type == 4) && (seed & 7) == 0) {

                float sx = dx + tile * (.2f + ((seed >>> 9) & 7) * .08f);
                float sz = dz + tile * (.2f + ((seed >>> 12) & 7) * .08f);
                float sw = tile * (.055f + ((seed >>> 16) & 3) * .018f);
                float sh = tile * (.045f + ((seed >>> 18) & 3) * .02f);
                rgb(0x9A9384, .86f + ((seed >>> 20) & 7) * .03f);
                rock = props(60);
                rock.setColor(tint);
                rock.box(sx, sh * .45f - .01f, sz, sw, sh, sw);
            }
            if (type == 3 && !wet) {
                // 林地：低频噪声决定成团密度，核心一格里挤 3 棵，边缘 1 棵，偶尔漏空格让树线不齐
                float dens = vnoise(x * .17f + 31f, y * .17f + 13f);
                int cnt = dens > .60f ? 3 : dens > .42f ? 2 : 1;
                if (dens < .34f && (seed & 15) == 3) cnt = 0;
                for (int t = 0; t < cnt; t++) {
                    int sd = seed ^ (t * 0x5F3A7C1);
                    float ox = .16f + (((sd >>> 8) & 15) + t * 5) * .045f;
                    float oz = .16f + (((sd >>> 13) & 15) + t * 3) * .045f;
                    tree(props(3000), dx + tile * Math.min(.90f, ox), dz + tile * Math.min(.90f, oz),
                         tile * (.95f + ((sd >>> 18) & 7) * .085f) * (.80f + dens * .50f), sd);
                }
                if ((seed & 3) == 0) {
                    float ubx = dx + tile * (.12f + ((seed >>> 21) & 15) * .05f);
                    float ubz = dz + tile * (.12f + ((seed >>> 26) & 15) * .05f);
                    bush(props(1800), ubx, ubz, tile * .30f, seed ^ 0x2C1);
                }
            } else if ((type == 0 || type == 1) && !wet && (seed & 31) == 9) {
                // 林缘溢出：紧贴林地的草格偶尔冒一棵，树线不会切在一条直线上
                int fx = 0, fy = 0; boolean near = false;
                for (int oy = -1; oy <= 1 && !near; oy++) for (int ox3 = -1; ox3 <= 1; ox3++) {
                    int tx3 = x + ox3, ty3 = y + oy;
                    if (tx3 < 0 || ty3 < 0 || tx3 >= size || ty3 >= size) continue;
                    if (terrain[ty3 * size + tx3] == 3) { fx = ox3; fy = oy; near = true; break; }
                }
                if (near) {
                    float ex = dx + tile * (.50f - fx * .40f) + ((seed >>> 9) & 7) * .035f;
                    float ez = dz + tile * (.50f - fy * .40f) + ((seed >>> 12) & 7) * .035f;
                    tree(props(3000), ex, ez, tile * (.72f + ((seed >>> 16) & 3) * .12f), seed ^ 0x11B);
                }
            }
        }
        ModelInstance instance = new ModelInstance(builder.end());
        instance.transform.setToTranslation(cx * tile, 0, cy * tile);
        rbChunkTmp = instance;
    }

    // ---------------------------------------------------------------- detail layers

    private void buildLayers() {
        if (layerTex == null) {
            layerTex = new Texture[5];
            layerTex[L_GRASS] = buildLayerTexture("grass", 11);
            layerTex[L_DRY] = buildLayerTexture("dry", 23);
            layerTex[L_ROAD] = buildLayerTexture("road", 37);
            layerTex[L_ROCK] = buildLayerTexture("rock", 53);
            layerTex[L_WATER] = buildLayerTexture("water", 71);
        }
        if (layerMat == null) {
            layerMat = new Material[5];
            for (int k = 0; k < 5; k++) {
                layerMat[k] = new Material(
                    TextureAttribute.createDiffuse(layerTex[k]),
                    ColorAttribute.createDiffuse(1f, 1f, 1f, 1f),
                    new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            }
        }
    }

    /** 地形类型 -> 四层权重。权重只在顶点上体现，贴图本身是纯灰度的。 */
    private static void weightsFor(int tile, float[] out, float scale) {
        switch (tile) {
            case 0: out[L_GRASS] += 1.00f; out[L_DRY] += .22f; break;              // 草地
            case 1: out[L_DRY] += 1.00f; out[L_GRASS] += .30f; break;             // 干草 / 荒地
            case 2: out[L_ROAD] += 1.00f; out[L_DRY] += .45f; out[L_GRASS] += .12f; break;
            case 3: out[L_GRASS] += 1.35f; out[L_DRY] += .18f; break;             // 林地（更密的草叶）
            case 4: out[L_ROCK] += 1.00f; out[L_DRY] += .16f; break;              // 崖壁
            case 5: out[L_WATER] += 1.00f; break;                                // 水面：走水纹层
            case 6: out[L_DRY] += .90f; out[L_ROCK] += .40f; out[L_ROAD] += .35f; break;
            case 7: case 8: case 9:
                out[L_ROCK] += .85f; out[L_DRY] += .40f; out[L_ROAD] += .30f; break;
            default: out[L_GRASS] += 1.00f; break;
        }
        for (int k = 0; k < 5; k++) out[k] *= scale;
    }

    /**
     * 一片细节网格：以顶点为单位铺满 (cx..x1, cy..y1)，每个顶点带 (世界UV, 权重 alpha)。
     * 用顶点网格而不是逐格四边形，是为了让权重在地形交界处线性过渡，不出现方块状接缝。
     */
    private void detailPatch(MeshPartBuilder mesh, int[] terrain, float[] w, float[][] wAll, int size,
                             int cx, int cy, int x1, int y1, float tile, int layer) {
        // 调试开关只在方法入口读一次：放进逐顶点循环会让 getenv 被调用几十万次，直接卡死。
        boolean noDetailLayer = System.getenv("FH_NODETAIL") != null;
        // FH_NODETAIL=1：把细节层 alpha 整体归零，用来二分定位块边界那条缝到底出在地面还是细节层
        float sc = LAYER_SCALE[layer], str = noDetailLayer ? 0f : detail.strength(layer), lift = LAYER_LIFT[layer];
        // The water surface is drawn by WaterShader on its own mesh; this alpha layer only
        // re-paints the same cells with alpha .88 and sits almost coplanar with it, which is
        // both a heavy fill cost and a z-fighting source (the pale square patches on water).
        if (layer == L_WATER && System.getenv("FH_WATERLAYER") == null) return;
        int vw = (x1 - cx) + 1, vh = (y1 - cy) + 1;
        int n = vw * vh;
        float[] uu = new float[n], vv = new float[n], al = new float[n], yl = new float[n];
        // 水面层需要逐顶点色调（岸线白沫 / 深水偏冷），其余层保持纯白
        float[] vcr = new float[n], vcg = new float[n], vcb = new float[n];
        for (int j = 0; j < vh; j++) for (int i = 0; i < vw; i++) {
            int idx = j * vw + i;
            int vx = cx + i, vy = cy + j;
            float wx = vx * tile, wz = vy * tile;
            uu[idx] = wx * sc;
            vv[idx] = wz * sc;
            int vi = vy * (size + 1) + vx;
            // 权重在全局场（不是本 patch）上做 3×3 平均后再乘强度：相邻 patch 共享同一边界值，
            // 否则每块各按自己的邻域抹一次，块边会露出一条笔直的亮暗缝。
            float wsum = 0f, wtot = 0f;
            for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) {
                int gi = clamp(vy + dj, size + 1) * (size + 1) + clamp(vx + di, size + 1);
                wsum += w[gi];
                for (int q = 0; q < 5; q++) wtot += wAll[q][gi] * detail.strength(q);
            }
            // FH_FLATALPHA=1：alpha 取常量，绕开权重场。若缝随之中断，说明问题在 w 场取样而不是几何。
            // 上限 0.45：细节层是"给地面加细微纹理"的，不是覆盖层。以前这里夹到 1f，
            // 一旦强度档位拉满（林地/草地权重 1.35 × str），整块 patch 的 alpha 直接饱和到 1，
            // 亮灰(pm 值 0.46~0.84)整片糊上去 → 画面上就是一大块"白色大理石"方块，且只跟块走。
                        // 五层 alpha 各自相加会把地表糊成"白色大理石"方块(每层 0.45，四层叠加 ~0.9 直接盖白)，
            // 而且只跟块走。这里按本顶点各层加权占比归一，逐顶点总 alpha 恒为 DETAIL_TOTAL_ALPHA。
            al[idx] = wtot > 1e-5f ? Math.min(DETAIL_TOTAL_ALPHA, (wsum / 9f) * str / (wtot / 9f) * DETAIL_TOTAL_ALPHA) : 0f;
            vcr[idx] = 1f; vcg[idx] = 1f; vcb[idx] = 1f;
            if (layer == L_WATER) {
                // 岸线白沫：水面权重处在过渡带时提亮到近白，读起来就是浪打上滩的一圈沫
                float foam = clamp01((al[idx] - .34f) / .26f) * clamp01((1.05f - al[idx]) / .22f);
                vcr[idx] = 1f + 1.10f * foam;
                vcg[idx] = 1f + 1.18f * foam;
                vcb[idx] = 1f + 1.26f * foam;
                // 深水偏天蓝：开阔水面把色温压冷，避免整片一个蓝
                float deep = clamp01((al[idx] - .72f) / .28f);
                vcr[idx] *= 1f - .12f * deep;
                vcg[idx] *= 1f - .04f * deep;
                vcb[idx] *= 1f + .08f * deep;
            }
            int tx = clamp(vx - 1, size), ty = clamp(vy - 1, size);
            yl[idx] = field.at(vx, vy) + lift;
        }
        if (layer == 0 && cx == 0 && cy == 0 && System.getenv("FH_DEBUG_LAYER") != null) {
            float mn = 9f, mx = -9f;
            for (float a : al) { mn = Math.min(mn, a); mx = Math.max(mx, a); }
            float umn = 9f, umx = -9f, vmn = 9f, vmx = -9f;
            for (int q = 0; q < n; q++) { umn = Math.min(umn, uu[q]); umx = Math.max(umx, uu[q]); vmn = Math.min(vmn, vv[q]); vmx = Math.max(vmx, vv[q]); }
            System.out.println("DBG alpha grass min=" + mn + " max=" + mx + " y=" + yl[0]
                + " u=[" + umn + "," + umx + "] v=[" + vmn + "," + vmx + "]");
        }
        for (int j = 0; j < vh - 1; j++) for (int i = 0; i < vw - 1; i++) {
            int a = j * vw + i, b = a + 1, c = a + vw + 1, d = a + vw;
            if (al[a] <= .004f && al[b] <= .004f && al[c] <= .004f && al[d] <= .004f) continue;
            float x0 = i * tile, z0 = j * tile, xf = (i + 1) * tile, zf = (j + 1) * tile;
            MeshPartBuilder.VertexInfo v00 = new MeshPartBuilder.VertexInfo()
                .setPos(x0, yl[a], z0).setNor(0, 1, 0).setUV(uu[a], vv[a]);
            MeshPartBuilder.VertexInfo v10 = new MeshPartBuilder.VertexInfo()
                .setPos(xf, yl[b], z0).setNor(0, 1, 0).setUV(uu[b], vv[b]);
            MeshPartBuilder.VertexInfo v11 = new MeshPartBuilder.VertexInfo()
                .setPos(xf, yl[c], zf).setNor(0, 1, 0).setUV(uu[c], vv[c]);
            MeshPartBuilder.VertexInfo v01 = new MeshPartBuilder.VertexInfo()
                .setPos(x0, yl[d], zf).setNor(0, 1, 0).setUV(uu[d], vv[d]);
            v00.setCol(vcr[a], vcg[a], vcb[a], al[a]);
            v10.setCol(vcr[b], vcg[b], vcb[b], al[b]);
            v11.setCol(vcr[c], vcg[c], vcb[c], al[c]);
            v01.setCol(vcr[d], vcg[d], vcb[d], al[d]);
            mesh.rect(v00, v01, v11, v10);
        }
    }
    /** 512² 可平铺灰度材质：只压暗（0.70~1.00），让烘焙图的光照与色调继续主导。 */
    /** 512² 可平铺材质：值域压暗 + 各层自己的色相，让交界处不只是明暗变化还有颜色变化。 */
    /** 512² 可平铺材质贴图：底色取烘焙图的实测色值，噪声只做 ±22% 的亮度与轻微冷暖抖动。 */

    private Texture buildLayerTexture(String kind, int seed) {
        int n = 512;
        float br, bg, bb;
        if ("grass".equals(kind))      { br = .345f; bg = .370f; bb = .240f; }
        else if ("dry".equals(kind))   { br = .430f; bg = .390f; bb = .275f; }
        else if ("road".equals(kind))  { br = .530f; bg = .455f; bb = .325f; }
        else if ("water".equals(kind)) { br = .54f; bg = .64f; bb = .74f; }
        else                           { br = .420f; bg = .415f; bb = .375f; }
        Pixmap pm = new Pixmap(n, n, Pixmap.Format.RGBA8888);
        for (int y = 0; y < n; y++) {
            float v = y / (float) n;
            for (int x = 0; x < n; x++) {
                float u = x / (float) n;
                float k; float aa = 1f; float kr = br, kg = bg, kb = bb;
                if ("grass".equals(kind)) {
                    // 草：中频丛块 + 高频草叶，暗处是草根阴影
                    float f = .50f * pnoise(u * 12, v * 12, 12, seed)
                        + .32f * pnoise(u * 24, v * 24, 24, seed + 7)
                        + .18f * pnoise(u * 48, v * 48, 48, seed + 13);
                    k = smooth(.22f, .84f, f);
                    k = (float) Math.pow(k, 1.35f);
                    if (pnoise(u * 96, v * 96, 96, seed + 21) > .82f) k *= .72f;
                } else if ("dry".equals(kind)) {
                    // 干土：低频斑块 + 碎石点
                    float f = .72f * pnoise(u * 6, v * 6, 6, seed) + .28f * pnoise(u * 17, v * 17, 17, seed + 3);
                    k = .45f + .55f * f;
                    if (pnoise(u * 24, v * 24, 24, seed + 11) > .76f) k *= .72f;
                } else if ("road".equals(kind)) {
                    // 压实土路：车辙条纹 + 颗粒
                    // 去掉单向 sin 车辙：整块路面会被读成条纹地毯。改各向异性颗粒 + 不规则磨痕
                    float g1 = pnoise(u * 18, v * 18, 18, seed + 5);
                    float g2 = pnoise(u * 26, v * 26, 26, seed + 9);
                    float wear = smooth(.30f, .78f, pnoise(u * 7, v * 7, 7, seed + 3));
                    k = .58f + .26f * g1 + .14f * (g2 - .5f) + .10f * wear;
                } else if ("water".equals(kind)) {
                    // 水面碎波：各向同性多尺度噪声（不做单方向条纹，否则读成拉丝/瓦楞）。
                    // 关键是贴图自带 alpha：底色几乎全透明，只有波峰与零星碎点露头，
                    // 所以水色仍由烘焙图决定，这一层只负责"细碎的粼光"。
                    float q1 = pnoise(u * 12f + 5f, v * 12f + 3f, 12, seed);
                    float q2 = pnoise(u * 24f - 7f, v * 24f - 9f, 24, seed + 9);
                    float q3 = pnoise(u * 48f + 11f, v * 48f + 13f, 48, seed + 23);
                    float q4 = pnoise(u * 96f - 3f, v * 96f + 31f, 96, seed + 37);
                    // 只留高频：低频大团会让水面读成"蓝云雾"。这里全部用细尺度的露头亮点，
                    // 也就是真实小比例水面看到的粼光碎点。
                    float s = q2 * .26f + q3 * .40f + q4 * .34f;
                    // 波峰露头（亮）+ 波谷压下去（暗），两头都靠高频噪声定位，
                    // 才既有粼光又不糊成一片均匀色
                    // 波峰阈值抬到 .68、斜率放缓：碎点变稀，避免近景读成一水面白碴/浮冰
                    float sp = clamp01((s - .68f) / .26f);
                    float dk = clamp01((.44f - s) / .26f);
                    kr = .58f - .22f * dk + .05f * sp;
                    kg = .68f - .20f * dk + .07f * sp;
                    kb = .80f - .16f * dk + .08f * sp;
                    aa = .03f + .20f * dk + .22f * sp;
                    k = .70f + .04f * sp - .06f * dk;
                    if (aa > .58f) aa = .58f;
                    k = .70f + .30f * sp;
                } else {
                    // 岩面：块状分层 + 裂缝
                    float f = .66f * pnoise(u * 8, v * 8, 8, seed) + .34f * pnoise(u * 21, v * 21, 21, seed + 9);
                    k = .55f + .45f * f;
                    if (Math.abs(pnoise(u * 13, v * 13, 13, seed + 17) - .5f) * 2f > .78f) k *= .60f;
                }
                if (k < .15f) k = .15f;
                if (k > 1f) k = 1f;
                // 非水层只输出明暗、不输出色相：细节层若带自己的色相，会在整片地面上
                // 叠出一层统一黄白的膜，烘焙图的色斑全被冲掉。要保持底色只能改亮度。
                float r, g, b2;
                if ("water".equals(kind)) {
                    float mw = .80f + .26f * k;
                    r = clamp01(kr * mw); g = clamp01(kg * mw); b2 = clamp01(kb * mw);
                } else {
                    r = g = b2 = clamp01(.46f + .38f * k);
                }
                pm.setColor(r, g, b2, aa);
                pm.drawPixel(x, y);
            }
        }
        Texture t = new Texture(pm, true);
        t.setFilter(TextureFilter.Linear, TextureFilter.Linear);
        t.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
        pm.dispose();
        return t;
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }
    /** 可平铺的周期性 value noise：格点索引按 period 取模，保证左右上下无缝。 */
    private static float pnoise(float x, float y, int period, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float xf = x - xi, yf = y - yi;
        float u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf);
        int x0 = mod(xi, period), x1 = mod(xi + 1, period);
        int y0 = mod(yi, period), y1 = mod(yi + 1, period);
        float a = hash(x0 + seed, y0), b = hash(x1 + seed, y0);
        float c = hash(x0 + seed, y1), d = hash(x1 + seed, y1);
        return (a * (1 - u) + b * u) * (1 - v) + (c * (1 - u) + d * u) * v;
    }

    private static int mod(int v, int m) {
        int r = v % m;
        return r < 0 ? r + m : r;
    }

    // ---------------------------------------------------------------- ground bake

    /* ================= 地面材质图案 =================
     * 每种地形不再是一个纯色，而是一套自己的"图案"：草有草丛块和顺风的草叶纹，
     * 土路有车辙和干裂，石板是错缝铺的石块（有石缝、有每块自己的明度、缝里长苔），
     * 砾石是撒开的碎石子，泥是湿暗斑。图案直接烘进地面贴图，所以一格地面
     * 能有 30 像素的真实纹理，而不是靠一层半透明噪声盖上去。 */

    /** 地形 -> 材质权重。路会按低频噪声分段落：一段石板、一段土路，像年久失修的古道。 */
    private static void matFor(int tile, int tx, int ty, float[] out) {
        for (int i = 0; i < 7; i++) out[i] = 0f;
        float pBare = vnoise(tx * .135f + 5f, ty * .135f + 71f);   // 裸土斑
        float pGrav = vnoise(tx * .215f + 37f, ty * .215f + 3f);   // 砾石斑
        float pMud  = vnoise(tx * .175f + 91f, ty * .175f + 29f);  // 湿泥斑
        float pRock = vnoise(tx * .105f + 13f, ty * .105f + 57f);  // 露石斑
        switch (tile) {
            case 0: // 草地：主体草，内部混裸土/砾石/泥/露石，避免一整片纯草坪
                out[M_GRASS] = 1.00f;
                out[M_DRY] = .14f + .70f * smooth(.54f, .80f, pBare);
                out[M_GRAVEL] = .08f + .46f * smooth(.66f, .88f, pGrav);
                out[M_MUD] = .05f + .40f * smooth(.70f, .92f, pMud);
                out[M_ROCK] = .30f * smooth(.78f, .94f, pRock);
                break;
            case 1: // 干草 / 荒地：土为主，混砾石与零星草
                out[M_DRY] = 1.00f;
                out[M_GRASS] = .22f;
                out[M_GRAVEL] = .16f + .55f * smooth(.58f, .84f, pGrav);
                out[M_ROCK] = .35f * smooth(.76f, .93f, pRock);
                break;
            case 2: { // 路：土路与石板段交替，路肩带砾石
                float stoneMix = smooth(.34f, .56f, vnoise(tx * .075f + 3f, ty * .075f + 11f));
                out[M_ROAD] = 1f - stoneMix;
                out[M_STONE] = stoneMix * 1.10f;
                out[M_GRAVEL] = .34f;
                out[M_DRY] = .20f;
                break;
            }
            case 3: // 林下：草 + 落叶烂泥 + 碎石
                out[M_GRASS] = 1.15f;
                out[M_MUD] = .30f + .30f * smooth(.60f, .86f, pMud);
                out[M_DRY] = .18f;
                out[M_GRAVEL] = .10f;
                break;
            case 4: // 崖壁 / 岩
                out[M_ROCK] = 1.00f;
                out[M_GRAVEL] = .30f;
                out[M_DRY] = .16f;
                break;
            case 5: break;
            case 6: // 台地 / 建筑基座
                out[M_STONE] = .92f; out[M_GRAVEL] = .34f; out[M_ROCK] = .30f; break;
            case 7: case 8: case 9:
                out[M_STONE] = .86f; out[M_ROCK] = .34f; out[M_GRAVEL] = .22f; break;
            default:
                out[M_GRASS] = 1.00f; break;
        }
    }

    /** 某材质在世界坐标 (wx, wy)（单位=格）处的明暗系数，约 0.66~1.36。 */
    private static float patternOf(int m, float wx, float wy) {
        switch (m) {
            case M_GRASS: {
                // 草：草皮明暗大块 + 斜向拉长的草叶纹 + 深色草根点
                float clump = fbm(wx * 1.9f + 5f, wy * 1.9f + 13f);
                float leaf = vnoise(wx * 7.6f + 3f, wy * 7.6f + 41f);
                float leaf2 = vnoise(wx * 14f + 61f, wy * 14f + 9f);
                float k = .82f + .30f * clump + .18f * (leaf - .5f) + .12f * (leaf2 - .5f);
                if (vnoise(wx * 17f + 7f, wy * 17f + 3f) > .90f) k *= .80f;
                return k;
            }
            case M_DRY: {
                // 枯草 / 裸土：土块 + 顺风草茬 + 干裂纹
                float clump = fbm(wx * 2.4f + 19f, wy * 2.4f + 7f);
                float streak = vnoise(wx * 9f + 9f, wy * 9f + 33f);
                float k = .86f + .30f * clump + .15f * (streak - .5f);
                if (Math.abs(vnoise(wx * 3.1f + 5f, wy * 3.1f + 17f) - .5f) < .016f) k *= .86f;
                return k;
            }
            case M_ROAD: {
                // 土路：两道车辙 + 板结土面 + 碎石点
                float rut = (float) Math.sin((wy * .55f + .35f * fbm(wx * .28f, wy * .28f)) * 6.283f);
                float rutK = .5f + .5f * rut;
                float bed = fbm(wx * 5.5f + 3f, wy * 5.5f + 27f);
                float k = .90f + .13f * rutK + .13f * (bed - .5f);
                float st = vnoise(wx * 18f + 11f, wy * 18f + 23f);
                if (st > .80f) k *= 1.12f;
                else if (st < .22f) k *= .84f;
                return k;
            }
            case M_STONE: {
                // 石板：错缝铺砌，缝宽约 3px 能看清；每块自带明度，块面左上亮右下暗
                float bx = 1.62f, by = .92f;
                float rowF = wy / by;
                int row = (int) Math.floor(rowF);
                float offX = (row & 1) * .5f * bx + hash(row, 7) * .22f;
                float colF = (wx + offX) / bx;
                int col = (int) Math.floor(colF);
                float fx = colF - col, fy = rowF - row;
                float gapX = Math.min(fx, 1f - fx) * bx, gapY = Math.min(fy, 1f - fy) * by;
                float gap = Math.min(gapX, gapY);
                float h = hash(col * 71 + row * 131, row * 37 + 5);
                float k = .78f + .38f * h;
                k *= .95f + .13f * (1f - fy) * (1f - fx * .5f);
                k *= .95f + .11f * vnoise(wx * 15f + 7f, wy * 15f + 3f);
                if (gap < .045f) k *= .46f;
                else if (gap < .085f) k *= .78f;
                else if (gap < .135f) k *= .94f;
                return k;
            }
            case M_GRAVEL: {
                // 砾石：成堆小石子，亮石 / 普通 / 暗坑三档
                float p1 = vnoise(wx * 19f + 11f, wy * 19f + 23f);
                float p2 = vnoise(wx * 9f + 51f, wy * 9f + 7f);
                float k = .90f + .16f * (p2 - .5f);
                if (p1 > .70f) k *= 1.20f;
                else if (p1 > .56f) k *= 1.06f;
                else if (p1 < .26f) k *= .74f;
                return k;
            }
            case M_MUD: {
                // 泥：湿暗斑 + 干裂细缝
                float clump = fbm(wx * 1.5f + 23f, wy * 1.5f + 9f);
                float k = .76f + .30f * clump;
                if (Math.abs(vnoise(wx * 4.4f + 5f, wy * 4.4f + 19f) - .5f) < .022f) k *= .82f;
                return k;
            }
            default: {
                // 岩：层理 + 竖向裂隙
                float strata = vnoise(wx * 2.2f + 13f, wy * 8.5f + 7f);
                float k = .82f + .32f * strata;
                if (Math.abs(vnoise(wx * 3.4f + 3f, wy * 3.4f + 29f) - .5f) < .020f) k *= .70f;
                return k;
            }
        }
    }
    /* ================= 实拍材质贴图（CC0 / ambientCG） =================
     * 之前地面是「基色 × 程序化噪声」，放大看是一粒粒色斑，缩到屏幕上就是一片平面。
     * 现在直接采样实拍材质照片：离线降采样成 256（主色）与 128（细纹）两档，
     * 采样时按世界坐标平铺 + 双线性 + 环绕，主色层定颜色，细纹层只调明暗。
     * 七种材质各自的贴图与染色都在 MAT_TX / MAT_TXW / MAT_TINT 里配。 */
    private static final int NTEX = 9;
    private static final String[] TX_NAME = {
        "grass_a", "grass_b", "dirt_b", "dirt_c", "gravel_a", "gravel_b", "mud_a", "rock_a", "stone_a"
    };
    private static final int[][] TXR0 = new int[NTEX][], TXG0 = new int[NTEX][], TXB0 = new int[NTEX][];
    private static final int[][] TXR1 = new int[NTEX][], TXG1 = new int[NTEX][], TXB1 = new int[NTEX][];
    private static boolean texReady;

    /** 每种材质的实拍贴图层：贴图索引（0~8）+ 权重。 */
    private static final int[][] MAT_TX = {
        {3, 0},   // M_GRASS  : dirt_c（杂草 + 裸土斑）
        {3, 5},   // M_DRY    : dirt_c + gravel_b（黄褐碎石土）
        {5, 6},   // M_ROAD   : gravel_b + mud_a
        {8, 0},   // M_STONE  : stone_a（铺装石）
        {2, 4},   // M_GRAVEL : dirt_b + gravel_a
        {6, 0},   // M_MUD    : mud_a
        {7, 0}    // M_ROCK   : rock_a
    };
    private static final float[][] MAT_TXW = {
        {1f, 0f}, {.62f, .38f}, {.58f, .42f}, {1f, 0f}, {.55f, .45f}, {1f, 0f}, {1f, 0f}
    };
    /** 材质染色：把七张照片的色温拉进同一套季节色调，1 = 不改。 */
    private static final float[][] MAT_TINT = {
        {.56f, .74f, .44f},
        {.86f, .84f, .64f},
        {1.04f, .98f, .88f},
        {1.00f, .99f, .97f},
        {.98f, .99f, 1.00f},
        {.84f, .82f, .78f},
        {.94f, .96f, 1.02f}
    };
    private static final float[] PX0 = {0, 91, 173, 37, 211, 149, 61, 127, 199};
    private static final float[] PY0 = {0, 47, 101, 239, 83, 167, 23, 191, 113};
    private static final float[] PX1 = {0, 31, 79, 19, 37, 107, 53, 17, 97};
    private static final float[] PY1 = {0, 61, 19, 89, 43, 151, 71, 131, 29};

    /** 一次性加载并降采样所有地面材质照片。 */
    private static void ensureTex() {
        if (texReady) return;
        texReady = true;
        for (int i = 0; i < NTEX; i++) {
            int[] r0 = new int[256 * 256], g0 = new int[256 * 256], b0 = new int[256 * 256];
            Pixmap src = null;
            try {
                src = new Pixmap(com.badlogic.gdx.Gdx.files.internal("images/terrain/" + TX_NAME[i] + ".jpg"));
                int sw = src.getWidth(), sh = src.getHeight();
                int bx = Math.max(1, sw / 256), by = Math.max(1, sh / 256);
                for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) {
                    int ar = 0, ag = 0, ab = 0, c = 0;
                    for (int yy = 0; yy < by; yy++) for (int xx = 0; xx < bx; xx++) {
                        int px = src.getPixel(Math.min(sw - 1, x * bx + xx), Math.min(sh - 1, y * by + yy));
                        int pr = (px >>> 24) & 255, pg = (px >>> 16) & 255, pb = (px >>> 8) & 255;
                        int lum = (pr * 77 + pg * 151 + pb * 28) >> 8;
                        // 往灰靠 45%：七张照片色温差很大，硬拼会显得像贴纸拼盘
                        ar += pr + (lum - pr) * 32 / 100;
                        ag += pg + (lum - pg) * 32 / 100;
                        ab += pb + (lum - pb) * 32 / 100;
                        c++;
                    }
                    r0[y * 256 + x] = ar / c;
                    g0[y * 256 + x] = ag / c;
                    b0[y * 256 + x] = ab / c;
                }
            } catch (Throwable t) {
                // 素材缺失时退回中性灰，不让整张地图烘不出来
                java.util.Arrays.fill(r0, 112);
                java.util.Arrays.fill(g0, 110);
                java.util.Arrays.fill(b0, 100);
            } finally {
                if (src != null) src.dispose();
            }
            int[] r1 = new int[128 * 128], g1 = new int[128 * 128], b1 = new int[128 * 128];
            for (int y = 0; y < 128; y++) for (int x = 0; x < 128; x++) {
                int i0 = (y * 2) * 256 + x * 2, i1 = i0 + 1, i2 = i0 + 256, i3 = i2 + 1;
                r1[y * 128 + x] = (r0[i0] + r0[i1] + r0[i2] + r0[i3]) >> 2;
                g1[y * 128 + x] = (g0[i0] + g0[i1] + g0[i2] + g0[i3]) >> 2;
                b1[y * 128 + x] = (b0[i0] + b0[i1] + b0[i2] + b0[i3]) >> 2;
            }
            TXR0[i] = r0; TXG0[i] = g0; TXB0[i] = b0;
            TXR1[i] = r1; TXG1[i] = g1; TXB1[i] = b1;
        }
    }

    /** 256 档双线性采样，返回 0xRRGGBB。 */
    private static int tx0(int id, float u, float v) {
        int[] R = TXR0[id], G = TXG0[id], B = TXB0[id];
        int xi = (int) u; float fx = u - xi; if (fx < 0f) { fx += 1f; xi--; }
        int yi = (int) v; float fy = v - yi; if (fy < 0f) { fy += 1f; yi--; }
        int y0 = (yi & 255) << 8, y1 = ((yi + 1) & 255) << 8;
        int x0 = xi & 255, x1 = (xi + 1) & 255;
        int i00 = y0 | x0, i10 = y0 | x1, i01 = y1 | x0, i11 = y1 | x1;
        float w00 = (1 - fx) * (1 - fy), w10 = fx * (1 - fy), w01 = (1 - fx) * fy, w11 = fx * fy;
        int r = (int) (R[i00] * w00 + R[i10] * w10 + R[i01] * w01 + R[i11] * w11);
        int g = (int) (G[i00] * w00 + G[i10] * w10 + G[i01] * w01 + G[i11] * w11);
        int b = (int) (B[i00] * w00 + B[i10] * w10 + B[i01] * w01 + B[i11] * w11);
        return (r << 16) | (g << 8) | b;
    }

    /** 128 档双线性采样（细纹层）。
     *  注意 ARGB 通道不一致的 Y 轴：这里按 128 尺寸寻址。 */
    private static int txS(int id, float u, float v) {
        int[] R = TXR1[id], G = TXG1[id], B = TXB1[id];
        int xi = (int) u; float fx = u - xi; if (fx < 0f) { fx += 1f; xi--; }
        int yi = (int) v; float fy = v - yi; if (fy < 0f) { fy += 1f; yi--; }
        int y0 = (yi & 127) << 7, y1 = ((yi + 1) & 127) << 7;
        int x0 = xi & 127, x1 = (xi + 1) & 127;
        int i00 = y0 | x0, i10 = y0 | x1, i01 = y1 | x0, i11 = y1 | x1;
        float w00 = (1 - fx) * (1 - fy), w10 = fx * (1 - fy), w01 = (1 - fx) * fy, w11 = fx * fy;
        int r = (int) (R[i00] * w00 + R[i10] * w10 + R[i01] * w01 + R[i11] * w11);
        int g = (int) (G[i00] * w00 + G[i10] * w10 + G[i01] * w01 + G[i11] * w11);
        int b = (int) (B[i00] * w00 + B[i10] * w10 + B[i01] * w01 + B[i11] * w11);
        return (r << 16) | (g << 8) | b;
    }

    /* ===================== 分帧烘焙 =====================
     * bake 是 4096² 的逐像素循环（1677 万像素），以前一次跑完：进场加载页会死死停在
     * 「正在烘焙地面材质与光照」的 75% 上十几秒，然后猛跳 100%。现在切成按行的
     * 状态机，加载页每帧喂一批行，进度条真实推进，画面也不会冻住。
     */
    private int[] bkTerrain;
    private int bkN, bkRow;
    private float bkScale;
    private float[] bSm, bWf;
    private float[][] bTmat;
    private Pixmap bPm;
    private java.nio.ByteBuffer bBuf;

    /** 预热准备：高程场、材质权重、水面场先算好，开 Pixmap。 */
    void prebakeBegin(int[] terrain) {
        bkTerrain = terrain;
        bkRow = 0;
        ensureTex();
        int n = Model.MAP;
        float scale = TEX / (float) n;
        // 5×5 平滑高程场：山脊光照在平滑场上算梯度，避免按单格高程算出逐格明暗块
        float[] sm = new float[n * n];
        for (int sy = 0; sy < n; sy++) for (int sx = 0; sx < n; sx++) {
            float s = 0; int c = 0;
            for (int oy = -2; oy <= 2; oy++) for (int ox = -2; ox <= 2; ox++) {
                int tx = clamp(sx + ox, n), ty = clamp(sy + oy, n);
                s += field.hCell(tx, ty); c++;
            }
            sm[sy * n + sx] = s / c;
        }
        // 每格材质权重先算好（matFor 内含噪声，不能放进逐像素邻域里反复求值）
        float[][] tmat = new float[n * n][];
        for (int ty = 0; ty < n; ty++) for (int tx = 0; tx < n; tx++) {
            float[] mm = new float[7];
            matFor(terrain[ty * n + tx], tx, ty, mm);
            tmat[ty * n + tx] = mm;
        }
        // 水面场：先把水/陆栅格模糊两遍，逐像素再双线性取，避免一格一格的方块马赛克
        float[] wf = new float[n * n];
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) wf[y * n + x] = terrain[y * n + x] == 5 ? 1f : 0f;
        for (int pass = 0; pass < 2; pass++) {
            float[] tmpW = new float[n * n];
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                float sw = 0; int cw = 0;
                for (int oy = -1; oy <= 1; oy++) for (int ox = -1; ox <= 1; ox++) {
                    sw += wf[clamp(y + oy, n) * n + clamp(x + ox, n)]; cw++;
                }
                tmpW[y * n + x] = sw / cw;
            }
            wf = tmpW;
        }
        Pixmap pm = new Pixmap(TEX, TEX, Pixmap.Format.RGBA8888);
        ByteBuffer buf = pm.getPixels();
        bSm = sm; bWf = wf; bTmat = tmat; bPm = pm; bBuf = buf; bkN = n; bkScale = scale;
    }

    /** 烘 rows 行；返回 true 表示 4096 行全部烘完。 */
    boolean prebakeStep(int rows) {
        if (bPm == null) return true;
        final int n = bkN;
        final float scale = bkScale;
        final float[] sm = bSm, wf = bWf;
        final float[][] tmat = bTmat;
        final java.nio.ByteBuffer buf = bBuf;
        final int[] terrain = bkTerrain;
        int end = Math.min(TEX, bkRow + rows);
        for (int r = bkRow; r < end; r++) {
            float wy = (TEX - 1 - r + 0.5f) / scale;
            for (int c = 0; c < TEX; c++) {
                float wx = (c + 0.5f) / scale;
                int ix = (int) wx, iy = (int) wy;
                float rr = 0, gg = 0, bb = 0, wsum = 0, water = 0, forest = 0;
                for (int mi = 0; mi < 7; mi++) matW[mi] = 0f;
                for (int oy = -2; oy <= 2; oy++) for (int ox = -2; ox <= 2; ox++) {
                    int tx = clamp(ix + ox, n), ty = clamp(iy + oy, n);
                    int tp = terrain[ty * n + tx];
                    float ddx = tx + .5f - wx, ddy = ty + .5f - wy;
                    float w = (float) Math.exp(-(ddx * ddx + ddy * ddy) / 6.5f);
                    int rgb = color(tp);
                    float[] tm = tmat[ty * n + tx];
                    for (int mi = 0; mi < 7; mi++) matW[mi] += tm[mi] * w;
                    rr += ((rgb >> 16) & 255) * w;
                    gg += ((rgb >> 8) & 255) * w;
                    bb += (rgb & 255) * w;
                    wsum += w;
                    if (tp == 5) water += w;
                    else if (tp == 3) forest += w;
                }
                rr /= wsum; gg /= wsum; bb /= wsum;

                // 高程梯度做双线性插值：直接按格取样会把光照烧成一条条横向亮带
                float fxx = wx - ix, fyy = wy - iy;
                float gx = 0, gz = 0;
                for (int qy = 0; qy < 2; qy++) for (int qx = 0; qx < 2; qx++) {
                    int qxx = clamp(ix + qx, n), qyy = clamp(iy + qy, n);
                    float bw = (qx == 0 ? 1f - fxx : fxx) * (qy == 0 ? 1f - fyy : fyy);
                    gx += bw * (sm[qyy * n + clamp(qxx + 1, n)] - sm[qyy * n + clamp(qxx - 1, n)]) * .5f;
                    gz += bw * (sm[clamp(qyy + 1, n) * n + qxx] - sm[clamp(qyy - 1, n) * n + qxx]) * .5f;
                }
                float nx = -gx * .075f, nz = -gz * .075f, ny = 1f;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                float light = (nx * LX + ny * LY + nz * LZ) / len;
                float shade = 0.78f + 0.34f * clampf(light, 0f, 1.3f);

                // ---- 材质层 3.0：直接采实拍材质（CC0 / ambientCG），按权重混合 ----
                // 原来这里是「基色 × 程序化噪声图案」，放大看是一粒粒色斑；现在换成照片：
                // 主色层每格 80 texel（周期 3.2 格），细纹层每格 111 texel 只调明暗。
                // 采样坐标做低频域扭曲，打散实拍贴图的平铺重复
                float wpx = wx + (fbm(wx * .17f + 5f, wy * .17f + 9f) - .5f) * .13f;
                float wpy = wy + (fbm(wx * .17f + 15f, wy * .17f + 19f) - .5f) * .13f;
                float mr = 0, mg = 0, mb = 0, msum = 0;
                for (int mi = 0; mi < 7; mi++) {
                    float mwv = matW[mi] / wsum;
                    if (mwv < .012f) continue;
                    float tr = 0, tg = 0, tb = 0;
                    int id0 = MAT_TX[mi][0], id1 = MAT_TX[mi][1];
                    float w0 = MAT_TXW[mi][0], w1 = MAT_TXW[mi][1];
                    if (w0 > 0f) {
                        int c0 = tx0(id0, wpx * 74f + PX0[id0], wpy * 74f + PY0[id0]);
                        // 石板/土路：再采一次第二个频率（约 46.7，与 116 不成整数比）按 42% 相混。
                        // 两个周期相拍，视觉上的重复周期被拉长很多，光靠域扭曲治不了这件事。
                        if (mi == M_STONE || mi == M_ROAD) {
                            // 第二个频率只做"整块明暗差"，不掺图案：直接混色会把错缝铺砌搅成乱纹。
                            // 拿两频的亮度比去调制主采样，石板缝保持原样，大尺度重复被打破。
                            int c0b = tx0(id0, wpx * 31.3f + PX0[id0] + 131f, wpy * 31.3f + PY0[id0] + 57f);
                            int r0 = (c0 >> 16) & 255, g0 = (c0 >> 8) & 255, b0 = c0 & 255;
                            int r1 = (c0b >> 16) & 255, g1 = (c0b >> 8) & 255, b1 = c0b & 255;
                            float l0 = r0 * .299f + g0 * .587f + b0 * .114f + 12f;
                            float l1 = r1 * .299f + g1 * .587f + b1 * .114f + 12f;
                            float rt = 1f + (l1 / l0 - 1f) * .60f;
                            if (rt < .76f) rt = .76f;
                            if (rt > 1.26f) rt = 1.26f;
                            r0 = (int) Math.min(255f, r0 * rt);
                            g0 = (int) Math.min(255f, g0 * rt);
                            b0 = (int) Math.min(255f, b0 * rt);
                            c0 = (r0 << 16) | (g0 << 8) | b0;
                        }
                        tr += ((c0 >> 16) & 255) * w0; tg += ((c0 >> 8) & 255) * w0; tb += (c0 & 255) * w0;
                    }
                    if (w1 > 0f) {
                        int c1 = tx0(id1, wpx * 83f + PX0[id1], wpy * 83f + PY0[id1]);
                        tr += ((c1 >> 16) & 255) * w1; tg += ((c1 >> 8) & 255) * w1; tb += (c1 & 255) * w1;
                    }
                    // 细纹只改明暗：1:9 降采样若掺颜色会变成彩色雪花
                    int cd = txS(id0, wpx * 160f + PX1[id0], wpy * 160f + PY1[id0]);
                    float dl = (((cd >> 16) & 255) * .299f + ((cd >> 8) & 255) * .587f + (cd & 255) * .114f) / 128f;
                    float dk = .86f + .30f * dl;
                    float[] tn = MAT_TINT[mi];
                    mr += mwv * tr * tn[0] * dk;
                    mg += mwv * tg * tn[1] * dk;
                    mb += mwv * tb * tn[2] * dk;
                    msum += mwv;
                }
                if (msum > 1e-4f) {
                    mr /= msum; mg /= msum; mb /= msum;
                    rr = lerp(rr, mr, .88f);
                    gg = lerp(gg, mg, .88f);
                    bb = lerp(bb, mb, .88f);
                }
                // 草地不再是一色平铺：枯黄斑（大块、低频）+ 踩秃裸土（中小块、偏密），
                // 都按草的权重加权，只在草心明显、到路边自动淡出，形成土路过渡带
                float grassW2 = (matW[M_GRASS] / wsum - .42f) / .38f;
                if (grassW2 > .01f) {
                    if (grassW2 > 1f) grassW2 = 1f;
                    float dryN = smooth(.48f, .82f, fbm(wx * .055f + 131f, wy * .055f + 29f));
                    float bareN = smooth(.76f, .94f, fbm(wx * .34f + 211f, wy * .34f + 83f));
                    float kk = dryN * .38f * grassW2;
                    float bk = bareN * .62f * grassW2;
                    rr = lerp(rr, 134f, kk); gg = lerp(gg, 126f, kk); bb = lerp(bb, 88f, kk);
                    rr = lerp(rr, 104f, bk); gg = lerp(gg, 92f, bk); bb = lerp(bb, 68f, bk);
                }
                // ---- 荒地/土路：碎石阴影与碾压痕，压掉整块发亮的黄布感 ----
                float dryW = matW[M_DRY] / wsum;
                if (dryW > .03f) {
                    float st = smooth(.54f, .88f, fbm(wx * 1.6f + 37f, wy * 1.6f + 91f));
                    float cl2 = .96f - .16f * st * dryW;
                    float pe = (vnoise(wx * 2.7f + 13f, wy * 2.7f + 57f) - .5f) * .18f * dryW;
                    rr *= (cl2 + pe); gg *= (cl2 + pe); bb *= (cl2 + pe);
                }
                // ---- 路面脏化：水渍油污、尘土干斑、车辙磨光、石板缝苔草 ----
                float roadW = (matW[M_STONE] + matW[M_ROAD] * .55f) / wsum;
                if (roadW > .03f) {
                    float fl = smooth(.42f, .86f, fbm(wx * .34f + 113f, wy * .34f + 7f));
                    float du = smooth(.55f, .92f, fbm(wx * .75f + 61f, wy * .75f + 43f));
                    float k2 = (1f - .26f * fl * roadW) * (1f + .12f * du * roadW);
                    rr *= k2; gg *= k2; bb *= k2;
                    float warm = .10f * du * roadW;
                    rr += 12f * warm; gg += 9f * warm; bb += 3f * warm;
                    float rut = smooth(.66f, .90f, fbm(wx * .10f + 31f, wy * .42f + 3f)) * roadW;
                    rr *= 1f + .10f * rut; gg *= 1f + .10f * rut; bb *= 1f + .10f * rut;
                    if (matW[M_STONE] > .03f) {
                        // 石板从每格一块、整齐对齐，改成跨格错缝 + 强抖动，打断短周期重复感
                        float bx2 = 2.35f, by2 = 1.28f;
                        float rowF2 = wy / by2;
                        int row2 = (int) Math.floor(rowF2);
                        float offX2 = (row2 & 1) * .5f * bx2 + hash(row2, 7) * .46f;
                        float colF2 = (wx + offX2) / bx2;
                        int col2 = (int) Math.floor(colF2);
                        float fx2 = colF2 - col2, fy2 = rowF2 - row2;
                        float gap2 = Math.min(Math.min(fx2, 1f - fx2) * bx2, Math.min(fy2, 1f - fy2) * by2);
                        float mossN = smooth(.34f, .72f, fbm(wx * 1.7f + 71f, wy * 1.7f + 19f));
                        float moss = (1f - smooth(.025f, .105f, gap2)) * mossN * .60f * (matW[M_STONE] / wsum);
                        rr = lerp(rr, 76f, moss); gg = lerp(gg, 98f, moss); bb = lerp(bb, 54f, moss);
                    }
                }


                // 大尺度色斑（地块脏净）+ 中频明暗，避免整片一个色
                float m1 = fbm(wx * .17f + 3f, wy * .17f + 9f);
                float g1 = fbm(wx * 3.1f + 11f, wy * 3.1f + 23f);
                float patch = 0.90f + 0.16f * m1;
                rr *= patch; gg *= patch; bb *= patch;
                float tone = 0.93f + 0.18f * (g1 - .5f);
                rr *= tone; gg *= tone; bb *= tone;
                // 云影：大尺度低频暗斑，几块天的影子压在地上，画面才有远近层次
                float cld = smooth(.52f, .80f, fbm(wx * .022f + 51f, wy * .022f + 7f));
                float clk = 1f - .10f * cld;
                rr *= clk; gg *= clk; bb *= clk;

                // 地面起伏：三档尺度叠加（30 格 / 11 格 / 4 格），这才是这个机位能看清的频段
                float n1 = fbm(wx * .035f + 11f, wy * .035f + 7f);
                float n2 = fbm(wx * .09f + 61f, wy * .09f + 17f);
                float n3 = vnoise(wx * .22f, wy * .22f);
                float grain = (vnoise(wx * .55f + 71f, wy * .55f + 29f) - .5f) * .22f
                    + (vnoise(wx * 1.7f + 13f, wy * 1.7f + 47f) - .5f) * .12f;
                float relief = (n1 - .5f) * .28f + (n2 - .5f) * .32f + (n3 - .5f) * .20f + grain;
                float tuft = clampf(1f + relief, .74f, 1.24f);
                rr *= tuft; gg *= tuft; bb *= tuft;

                int ex0 = clamp(ix, n), ey0 = clamp(iy, n);
                int ex1 = clamp(ix + 1, n), ey1 = clamp(iy + 1, n);
                float ffx = wx - ix, ffy = wy - iy;
                float w00 = wf[ey0 * n + ex0], w10 = wf[ey0 * n + ex1];
                float w01 = wf[ey1 * n + ex0], w11 = wf[ey1 * n + ex1];
                float wA = w00 + (w10 - w00) * ffx, wB = w01 + (w11 - w01) * ffx;
                float wv = wA + (wB - wA) * ffy + (vnoise(wx * 1.3f + 3f, wy * 1.3f + 9f) - .5f) * .05f;
                if (wv > .34f) {
                    // 水面：近岸→河心只做轻微色阶，主要靠顺水波纹与稀疏反光，避免横向色带
                    float shallow = smooth(.34f, .70f, wv);
                    float wr = lerp(92, 30, shallow * .90f);
                    float wg = lerp(116, 62, shallow * .90f);
                    float wb = lerp(110, 84, shallow * .90f);
                    // 波纹：顺水方向（x）拉长，避免满屏碎白斑像冰碴
                    float rip = fbm(wx * .42f + 5f, wy * .95f + 31f);
                    float rip2 = fbm(wx * 1.35f + 17f, wy * 3.6f + 43f);
                    float rip3 = fbm(wx * .55f + 7f, wy * 2.0f + 61f);
                    // 再叠一层更高频的碎波：远景靠低频起伏，近景靠它破色块
                    float rip4 = vnoise(wx * 4.2f + 29f, wy * 7.5f + 83f) - .5f;
                    float wk = .94f + .340f * (rip - .5f) + .220f * (rip2 - .5f) + .160f * (rip3 - .5f) + .130f * rip4;
                    wr *= wk; wg *= wk; wb *= wk;
                    // 反光：低频断续、横向拉长、强度很低，只在少数几处闪一下
                    float gl = smooth(.72f, .94f, fbm(wx * .70f + 41f, wy * 2.1f + 13f));
                    gl *= smooth(.34f, .78f, fbm(wx * .40f + 91f, wy * .40f + 5f));
                    // 高光不再烘进地面贴图：4096 的每格只有 51 texel，烘进来会在缩放后糊成大块云絮，
                    // 水面的粼光统一交给独立水纹层（buildLayerTexture(\"water\")）
                    // 水色起伏：只用各向同性低频噪声做明暗块。正弦横纹会被读成瓦楞/斑马纹，已废弃不用
                    float wv2 = 1f + .030f * (fbm(wx * .085f + 3f, wy * .085f + 19f) - .5f)
                                   + .028f * (fbm(wx * .205f + 41f, wy * .205f + 7f) - .5f)
                                   + .016f * (fbm(wx * .46f + 71f, wy * .46f + 23f) - .5f);
                    wr *= wv2; wg *= wv2; wb *= wv2;
                    float wd = smooth(.44f, .72f, fbm(wx * .30f + 17f, wy * .30f + 53f));
                    wr -= 15f * wd; wg -= 17f * wd; wb -= 13f * wd;
                    // 岸线泡沫：窄、断续、只在内侧渐隐，不再是整圈均匀白带
                    float foamN = smooth(.40f, .78f, fbm(wx * 1.1f + 23f, wy * 1.1f + 71f));
                    float foam = smooth(.328f, .342f, wv) * (1f - smooth(.346f, .372f, wv));
                    foam *= foamN;
                    wr = lerp(wr, 205, foam * .42f);
                    wg = lerp(wg, 212, foam * .42f);
                    wb = lerp(wb, 208, foam * .42f);
                    float edgeD = smooth(.318f, .344f, wv) * (1f - smooth(.350f, .400f, wv));
                    float ek = 1f - .22f * edgeD;
                    wr *= ek; wg *= ek; wb *= ek;
                    float wm = smooth(.31f, .38f, wv);
                    rr = lerp(rr, wr, wm); gg = lerp(gg, wg, wm); bb = lerp(bb, wb, wm);
                } else if (wv > .06f) {
                    // 湿岸：水边地表压暗偏冷，岸线不像贴纸
                    float wet = smooth(.06f, .30f, wv);
                    rr = lerp(rr, rr * .76f, wet * .85f);
                    gg = lerp(gg, gg * .79f, wet * .85f);
                    bb = lerp(bb, bb * .88f, wet * .85f);
                }
                float ao = 1f - .14f * (forest / wsum);
                float ex = .76f * shade * ao;
                rr *= ex; gg *= ex; bb *= ex;
                // 斜射阳光分色：亮部加暖、暗部偏冷。烘进贴图的明暗没有方向，
                // 补这一层才像有太阳，而不是均匀环境光下的平面。
                float lit = clampf((shade - .90f) * 1.6f, 0f, 1f) * ao;
                rr += 14f * lit; gg += 9f * lit; bb += 1f * lit;
                float csh = clampf((.94f - shade) * 2.2f, 0f, 1f);
                rr -= 7f * csh; gg -= 2f * csh; bb += 9f * csh;

                int idx = (r * TEX + c) * 4;
                buf.put(idx, (byte) clampf(rr, 0f, 255f));
                buf.put(idx + 1, (byte) clampf(gg, 0f, 255f));
                buf.put(idx + 2, (byte) clampf(bb, 0f, 255f));
                buf.put(idx + 3, (byte) 255);
            }
        }
        bkRow = end;
        return bkRow >= TEX;
    }
    /**
     * 按时间预算烘：每帧最多花 budgetNanos，至少烘 1 行。
     * 原先固定每帧 96 行，单帧耗时随机器差异涨到几百毫秒，进度条看上去就是停在 75% 再猛跳 100%；
     * 改成时间预算后每帧开销稳定在预算内，进度连续爬升，加载页也保持响应。
     */
    boolean prebakeStepBudget(long budgetNanos) {
        if (bPm == null) return true;
        long t0 = System.nanoTime();
        do {
            if (prebakeStep(1)) return true;
        } while (System.nanoTime() - t0 < budgetNanos);
        return false;
    }


    /** 已烘比例，加载页进度条用。 */
    float prebakeProgress() { return bkRow / (float) TEX; }

    /** 同步烘一版（快照出图、或没走预热时用）。 */
    private Texture bakeNow(int[] terrain) { prebakeBegin(terrain); prebakeStep(TEX); return prebakeFinish(); }

    /** 收尾：Pixmap → Texture，并释放中间场。 */
    /* ---- 草卡 v2：把草画进地面贴图 ----
     * 独立贴图 quad 那条路在这条材质管线里采样失效（出来是纯白方块），换一条稳的：
     * 草直接按 texel 画进 2048² 地面贴图。零 draw call、零顶点、零额外显存，
     * 而且天然跟着同一张图的地形光照走。立体草叶仍由 tuft 负责近景那一层。
     * 2048²/64 格 = 每格 32 texel，所以这里不贴图集，直接画 1 texel 宽的短线，不糊。
     * 密度按低频噪声分档，跟立体草用的是同一个噪声，两层的分布是对齐的。 */
    /** 密度曲线：低档（0.40）锐减到 16%，中档 0.70 回到 75%，高档不变。
     *  低草要"偶尔一两片"，中草要有草，两个档位不能是一条直线。 */
    private static float grassCurve(float d) {
        if (d <= 0f) return 0f;
        if (d <= .45f) return d * d;
        return .55f + (d - .45f) * .80f;
    }
    private void stampGrassIntoGround(Pixmap pm, int[] terrain, float density) {
        if (terrain == null || density <= .01f) return;
        final int n = Model.MAP;
        final float scale = TEX / (float) n;
        pm.setBlending(Pixmap.Blending.SourceOver);
        java.util.Random rnd = new java.util.Random(20261212L);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int tp = terrain[y * n + x];
                if (tp != 0 && tp != 3) continue;
                if (nearWater(terrain, n, x, y, 1)) continue;
                float cluster = vnoise(x * .26f + 5f, y * .26f + 11f);
                if (cluster < .34f) continue;                       // 裸土斑不长草
                int blades = cluster < .54f ? 22 : (cluster > .80f ? 76 : 46);
                // 烘焙层也按密度衰减（平方再平方）：低档只剩零星几根，不是一层薄草皮
                float bd = grassCurve(density);
                blades = Math.round(blades * bd * bd);
                if (blades < 1) continue;
                float aoK = blades >= 6 ? 1f : blades / 6f;          // 草少了就别压影，否则只剩一块块脏斑
                float dry = cluster > .80f ? .55f : 0f;             // 高草斑掺一点枯黄
                // 草斑 AO：先在土上压一团柔和暗影，草簇才有贴地的重量感
                if (cluster > .50f) {
                    int pcx = (int) ((x + .5f) * scale), pcy = TEX - 1 - (int) ((y + .5f) * scale);
                    int rr = (int) (scale * (.42f + cluster * .18f));
                    float kb = (cluster - .50f) / .50f;
                    for (int ring = 0; ring < 3; ring++) {
                        pm.setColor(.10f, .13f, .075f, .075f * kb * aoK * (1f - ring * .28f));
                        pm.fillCircle(pcx, pcy, Math.max(2, rr - ring * (rr / 3 + 1)));
                    }
                }                for (int b = 0; b < blades; b++) {
                    float bx = x + .04f + rnd.nextFloat() * .92f;
                    float by = y + .04f + rnd.nextFloat() * .92f;
                    float len = .045f + rnd.nextFloat() * .075f;
                    float lean = (rnd.nextFloat() - .5f) * 1.2f;    // 左右倒一点，不要一片立正
                    float tipx = bx + lean * len * .42f, tipy = by + len;
                    float sh = .70f + rnd.nextFloat() * .62f;       // 明暗抖动，去复制感
                    float dr = dry * (.4f + rnd.nextFloat() * .6f);
                    // 比地面暗一档的绿：草是压在土上的，颜色比土亮就成了一地尖刺
                    int cr = (int) (56 * sh * (1f + dr * .75f));
                    int cg = (int) (78 * sh);
                    int cb = (int) (34 * sh * (1f - dr * .30f));
                    pm.setColor(Math.min(1f, cr / 255f), Math.min(1f, cg / 255f), Math.min(1f, cb / 255f),
                        .22f + rnd.nextFloat() * .26f);
                    int x0 = (int) (bx * scale), y0 = TEX - 1 - (int) (by * scale);
                    int x1 = (int) (tipx * scale), y1 = TEX - 1 - (int) (tipy * scale);
                    pm.drawLine(x0, y0, x1, y1);
                    pm.drawLine(x0 + 1, y0, x1 + 1, y1);            // 两像素宽才顶得住线性采样
                }
            }
        }
        pm.setColor(1f, 1f, 1f, 1f);
    }

    /** 改烘焙草密度：从干净底图重画草再上传整张地面贴图。
     *  不走 rebuildBegin（那会 dispose 地面贴图 → 黑屏），也不重建任何几何。 */
    void setBakedGrassDensity(float d) {
        d = Math.max(0f, Math.min(1f, d));
        if (Math.abs(d - bakedDensity) < .002f) return;
        bakedDensity = d;
        int[] terr = bkTerrain != null ? bkTerrain : keepTerrain;
        if (bakeBase == null || ground == null || terr == null) { if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.log("GrassBake", "skip null base=" + (bakeBase == null) + " ground=" + (ground == null) + " terr=" + (terr == null)); return; }
        Pixmap work = new Pixmap(TEX, TEX, Pixmap.Format.RGBA8888);
        work.setBlending(Pixmap.Blending.None);
        work.drawPixmap(bakeBase, 0, 0);
        stampGrassIntoGround(work, terr, d);
        if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.log("GrassBake", "repaint d=" + d);
        ground.draw(work, 0, 0);
        work.dispose();
        if (com.badlogic.gdx.Gdx.app != null) {
            com.badlogic.gdx.Gdx.app.log("Grass", "baked density=" + d);
        }
    }

    private Texture prebakeFinish() {
        Pixmap pm = bPm;
        if (pm == null) return null;
        bPm = null; bBuf = null; bSm = null; bWf = null; bTmat = null;
        String dump = System.getenv("FH_BAKE_DUMP");
        if (dump != null && !dump.isEmpty()) {
            PixmapIO.writePNG(com.badlogic.gdx.Gdx.files.absolute(dump), pm);
        }
        // 不用 mipmap：贴图每格 51 texel 与屏幕每格 ~40px 接近，mip 层级在 0/1 之间来回切换
        // 会在地面上烧出宽横带；直接线性采样更均匀。
        if (bakeBase == null) {
            bakeBase = new Pixmap(TEX, TEX, Pixmap.Format.RGBA8888);
            bakeBase.setBlending(Pixmap.Blending.None);
            bakeBase.drawPixmap(pm, 0, 0);
        }
        stampGrassIntoGround(pm, bkTerrain, bakedDensity);
        // 白块自检：整图 4M 像素里若出现成片近白像素（典型症状是"某台机器编译出来才有"的白方块），
        // 直接打日志并落一张 dump。排除"没复现就等于没问题"的糊涂账。
        {
            java.nio.ByteBuffer bb = pm.getPixels();
            int wh = 0, wx = -1, wy = -1;
            for (int yy = 0; yy < TEX; yy += 2) {
                for (int xx = 0; xx < TEX; xx += 2) {
                    int p = (yy * TEX + xx) * 4;
                    int rr = bb.get(p) & 255, gg = bb.get(p + 1) & 255, bl = bb.get(p + 2) & 255, aa = bb.get(p + 3) & 255;
                    if (aa > 200 && rr > 225 && gg > 225 && bl > 212) {
                        if (wx < 0) { wx = xx; wy = yy; }
                        wh++;
                    }
                }
            }
            if (wh > 400 && com.badlogic.gdx.Gdx.app != null) {
                com.badlogic.gdx.Gdx.app.error("Bake", "白块告警 near-white=" + wh
                    + " first=(" + wx + "," + wy + ") tex=" + TEX + " terrain=" + (bkTerrain == null ? "null" : "ok"));
                try {
                    PixmapIO.writePNG(com.badlogic.gdx.Gdx.files.absolute(
                        "F:/烽火山河【rts项目开发】/10_工程/烽火山河-rts/perf_probe_20261213/bake_white.png"), pm);
                } catch (Throwable ignored) { }
            }
        }
        Texture t = new Texture(pm, false);
        t.setFilter(TextureFilter.Linear, TextureFilter.Linear);
        pm.dispose();
        return t;
    }

    private static float vnoise(float x, float y) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float xf = x - xi, yf = y - yi;
        float u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf);
        float a = hash(xi, yi), b = hash(xi + 1, yi), c = hash(xi, yi + 1), d = hash(xi + 1, yi + 1);
        return (a * (1 - u) + b * u) * (1 - v) + (c * (1 - u) + d * u) * v;
    }

    private static float fbm(float x, float y) {
        return .60f * vnoise(x, y) + .28f * vnoise(x * 2.07f + 13.1f, y * 2.07f + 7.7f)
            + .12f * vnoise(x * 4.11f + 31.7f, y * 4.11f + 19.3f);
    }

    private static float hash(int x, int y) {
        int h = x * 374761393 + y * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 0x7fffffff) / 2147483647f;
    }

    private static int clamp(int v, int n) {
        return v < 0 ? 0 : v >= n ? n - 1 : v;
    }

    private static float clampf(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float smooth(float e0, float e1, float x) {
        float t = clampf((x - e0) / (e1 - e0), 0f, 1f);
        return t * t * (3 - 2 * t);
    }

    // ---------------------------------------------------------------- geometry helpers

    /* ---- props 网格分配 ----
     * libGDX 单个 MeshPart 的顶点上限是 65536，树改成碎叶后一棵就上千顶点，
     * 一个 chunk 的 props 一定爆。这里按"预计顶点数"预分 part：快满就换一个。 */
    private ModelBuilder propsBuilder;
    private MeshPartBuilder propsPart;
    private long propsUsageAttr;
    private int propsGen, propsCost;

    private void beginProps(ModelBuilder builder, long usage) {
        propsBuilder = builder; propsUsageAttr = usage;
        propsGen = 0; propsCost = 0; propsPart = null;
        grassGen = 0; grassCost = 0;
        for (int gi = 0; gi < GRASS_GROUPS; gi++) grassParts[gi] = null;
        for (int gi = 0; gi < GRASS_GROUPS; gi++) { cardParts[gi] = null; cardCosts[gi] = 0; }
        shadowGen = 0; shadowCost = 0; shadowPart = null;
        leafGen = 0; leafCost = 0; leafPart = null;
    }

    private int propsBase, grassBase, shadowBase, leafBase;
    private static int usedVerts(MeshPartBuilder part, int base) {
        return part instanceof MeshBuilder ? ((MeshBuilder) part).getNumVertices() - base : 0;
    }
    private static int baseOf(MeshPartBuilder part) {
        return part instanceof MeshBuilder ? ((MeshBuilder) part).getNumVertices() : 0;
    }
    // 20000：合批按真实顶点数切，但树/叶团这类单体一次能写几百上千顶点，
    // 留 40000 上限时偶尔会顶到 65535 的 unsigned short 上限直接崩（"Too many vertices used"）。
    private static final int PART_VERTS = 20000;

    private MeshPartBuilder props(int cost) {
        // Batching: split by REAL vertex count, not by a rough cost guess.
        // Used to cut a part every ~3000 cost units, which turned one chunk into
        // a dozen props parts = a dozen draw calls. All props share propMat, so a
        // bigger part costs nothing extra in memory but removes draw calls.
        if (propsPart == null || usedVerts(propsPart, propsBase) >= PART_VERTS) {
            propsPart = propsBuilder.part("props" + (propsGen++),
                GL20.GL_TRIANGLES, propsUsageAttr, propMat);
            propsCost = 0; propsBase = baseOf(propsPart);
        }
        propsCost += cost;
        return propsPart;
    }

    /** 草丛专用 part：拉远或密度为 0 时整块 enabled=false，直接省掉顶点提交和混合。 */
    private MeshPartBuilder grass(int group, int cost) {
        if (grassParts[group] == null || usedVerts(grassParts[group], grassBases[group]) >= PART_VERTS) {
            grassParts[group] = propsBuilder.part("grass" + group + "_" + (grassGen++),
                GL20.GL_TRIANGLES, propsUsageAttr, grassMats[group]);
            grassCosts[group] = 0; grassBases[group] = baseOf(grassParts[group]);
        }
        grassCosts[group] += cost;
        return grassParts[group];
    }
    private MeshPartBuilder shadowPart;
    private int shadowGen, shadowCost;

    /** 投影单独一个 part：半透明混合，跟不透明的草/树分开画。 */
    private MeshPartBuilder shadows(int cost) {
        if (shadowPart == null || usedVerts(shadowPart, shadowBase) >= PART_VERTS) {
            shadowPart = propsBuilder.part("shadow" + (shadowGen++ + propsGen * 1000),
                GL20.GL_TRIANGLES, propsUsageAttr, propMatShadow);
            shadowGen++; shadowCost = 0; shadowBase = baseOf(shadowPart);
        }
        shadowCost += cost;
        return shadowPart;
    }
    private MeshPartBuilder leafPart;
    private int leafGen, leafCost;

    /** 树叶专用 part：挂叶团贴图、开 alpha 裁边，和纯顶点色的草/石/树干分开画。 */
    private MeshPartBuilder leaves(int cost) {
        if (leafPart == null || usedVerts(leafPart, leafBase) >= PART_VERTS) {
            leafPart = propsBuilder.part("leaf" + (leafGen++ + propsGen * 1000),
                GL20.GL_TRIANGLES, propsUsageAttr, leafMat);
            leafCost = 0; leafBase = baseOf(leafPart);
        }
        leafCost += cost;
        return leafPart;
    }

    private void ridge(MeshPartBuilder mesh, float x, float z, float tile, float height, int[] terrain, int tx, int ty) {
        float[] xx = {x, x, x + tile, x + tile}, zz = {z, z, z + tile, z + tile};
        float[] yy = new float[4];
        int[] vx = {tx, tx, tx + 1, tx + 1}, vy = {ty, ty + 1, ty + 1, ty};
        for (int i = 0; i < 4; i++) {
            int v = vx[i], w = vy[i];
            int rock = 0;
            for (int j = -1; j <= 0; j++) for (int k = -1; k <= 0; k++) {
                if (v + j >= 0 && w + k >= 0 && v + j < Model.MAP && w + k < Model.MAP
                    && terrain[(w + k) * Model.MAP + v + j] == 4) rock++;
            }
            float scale = .95f + .38f * (float) Math.sin(v * .49 + w * .17) + .24f * (float) Math.cos(w * .63);
            yy[i] = tile * scale * (rock >= 3 ? 2.1f : .24f);
        }
        int adjRock = 0;
        if (tx > 0 && terrain[ty * Model.MAP + tx - 1] == 4) adjRock++;
        if (tx + 1 < Model.MAP && terrain[ty * Model.MAP + tx + 1] == 4) adjRock++;
        if (ty > 0 && terrain[(ty - 1) * Model.MAP + tx] == 4) adjRock++;
        if (ty + 1 < Model.MAP && terrain[(ty + 1) * Model.MAP + tx] == 4) adjRock++;
        // 孤立崖格（如小岛中心单格 type4）不再生成巨型黑锥：降为低矮灰岩墩，避免水域图出现大块黑色三角
        boolean isolated = adjRock <= 1;
        Vector3 peak = new Vector3(x + tile * .5f, height * (isolated ? 0.48f : 1.65f), z + tile * .5f);
        rgb(isolated ? 0xB7AE9A : 0x827A6D, isolated ? 1.16f : 1.01f);
        mesh.setColor(tint);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            Vector3 a = new Vector3(xx[i], yy[i], zz[i]), b = new Vector3(xx[j], yy[j], zz[j]);
            Vector3 n = new Vector3(b).sub(a).crs(new Vector3(peak).sub(a)).nor();
            mesh.triangle(vertex(a, n), vertex(b, n), vertex(peak, n));
            Vector3 outward = new Vector3(b.z - a.z, 0, a.x - b.x).nor().scl(-1);
            Vector3 floorA = new Vector3(a.x, -.035f, a.z), floorB = new Vector3(b.x, -.035f, b.z);
            mesh.rect(vertex(a, outward), vertex(floorA, outward), vertex(floorB, outward), vertex(b, outward));
        }
    }

    /** 草簇：一块不规则暗绿簇底（读作草团阴影）+ 3 片交叉短叶，正反两面都生成避免被剔除。 */
    /** 草簇：5 片窄长草叶，叶根压暗、叶尖受光，双面生成避免逆光穿透。
     *  没有簇底圆盘——地面贴图已经带了草团的暗斑，再加一层反而糊成一坨。 */
    /** 邻域内是否有陆地格（非水面），用来判定"浅水岸边"，芦苇只长在这一圈水里。 */
    private static boolean nearLand(int[] terrain, int size, int x, int y, int rad) {
        for (int oy = -rad; oy <= rad; oy++) for (int ox = -rad; ox <= rad; ox++) {
            int xx = x + ox, yy = y + oy;
            if (xx < 0 || yy < 0 || xx >= size || yy >= size) continue;
            if (terrain[yy * size + xx] != 5) return true;
        }
        return false;
    }
    /** 邻域内是否有水面格（地形 5 号），用于给岸边留出裸滩缓冲带。 */
    private static boolean nearWater(int[] terrain, int size, int x, int y, int rad) {
        for (int oy = -rad; oy <= rad; oy++) for (int ox = -rad; ox <= rad; ox++) {
            int xx = x + ox, yy = y + oy;
            if (xx < 0 || yy < 0 || xx >= size || yy >= size) continue;
            if (terrain[yy * size + xx] == 5) return true;
        }
        return false;
    }

    /** 丛草。kind: 0 普通草叶 / 1 水边芦苇（细高偏黄） / 2 旱地矮草（贴地偏枯）。 */
    /** 远景树冠：整片林地合并成一两个 draw call。
     *  单张冠盘在俯视下像贴纸，所以一棵树给三片：脚下暗色接地影子、中层暗冠、上层亮冠，摊开就成片。 */
    private void canopy(float x, float z, float h, int seed) {
        if (farBuilder == null) return;
        if (farPart == null || usedVerts(farPart, farBase) > 40000) {
            farPart = farBuilder.part("far" + (farGen++), GL20.GL_TRIANGLES, propsUsageAttr, farMat);
            farGen++; farBase = baseOf(farPart); farHas = true;
        }
        float wx = x + farOffX, wz = z + farOffZ;
        float y = field.hWorld(wx, wz);
        float r = h * .52f;
        float t = ((seed >>> 11) & 7) * .014f - .030f;   // 每棵树明暗抖一档，成片才有深浅
        float cr = .075f + t, cg = .108f + t * 1.30f, cb = .046f + t * .55f;
        disc(wx, wz, y + .004f, r * 1.06f, .020f, .026f, .016f, seed, .42f);        // 接地影
        disc(wx, wz, y + h * .26f, r, cr * .80f, cg * .80f, cb * .80f, seed, 1f);    // 暗冠
        disc(wx, wz, y + h * .52f, r * .62f, cr * 1.30f, cg * 1.24f, cb * 1.22f, seed ^ 0x9E37, 1f); // 亮冠
    }

    private void disc(float wx, float wz, float y, float r, float cr, float cg, float cb, int seed, float a) {
        int seg = 6;
        double ph = ((seed >>> 17) & 15) * (Math.PI / 30);
        for (int i = 0; i < seg; i++) {
            double a0 = ph + i * Math.PI * 2 / seg, a1 = ph + (i + 1) * Math.PI * 2 / seg;
            MeshPartBuilder.VertexInfo v0 = new MeshPartBuilder.VertexInfo().setPos(wx, y + r * .18f, wz).setNor(0, 1, 0).setCol(cr * .90f, cg * .90f, cb * .90f, a).setUV(0, 0);
            MeshPartBuilder.VertexInfo v1 = new MeshPartBuilder.VertexInfo().setPos(wx + (float) Math.cos(a0) * r, y, wz + (float) Math.sin(a0) * r).setNor(0, 1, 0).setCol(cr, cg, cb, a).setUV(0, 0);
            MeshPartBuilder.VertexInfo v2 = new MeshPartBuilder.VertexInfo().setPos(wx + (float) Math.cos(a1) * r, y, wz + (float) Math.sin(a1) * r).setNor(0, 1, 0).setCol(cr, cg, cb, a).setUV(0, 0);
            farPart.triangle(v0, v2, v1);   // 从上方看顺时针才不被背面剔除吃掉
        }
    }

    /** 拉远后：只留地面 + 树冠 part，其余零件全关。只在状态变化时遍历一次。 */
    private static void setDetailLayers(ModelInstance det, int keep) {
        if (det == null || det.model == null) return;
        for (int ni = 0; ni < det.model.nodes.size; ni++) {
            Node node = det.model.nodes.get(ni);
            for (int p = 0; p < node.parts.size; p++) node.parts.get(p).enabled = p < keep;
        }
    }

    private boolean envNoProps, envNoLeaf, envNoShadow, envNoGround, partsDumped, tinted, testApplied;
    private int renderFrames;
    private void applyPartStates() {
        boolean grassOn = grassVisible && !appliedFar && grassLevel > 0;
        // 定位用：分别掐掉 props / leaf / shadow 部件，判断画面上的白色小方块由谁产生
        envNoProps = System.getenv("FH_NOPROPS") != null;
        envNoLeaf = System.getenv("FH_NOLEAF") != null;
        envNoShadow = System.getenv("FH_NOSHADOW") != null;
        envNoGround = System.getenv("FH_NOGROUND") != null;
        int on = 0, off = 0, chunksWithGrass = 0;
        for (int i = 0; i < chunks.size(); i++) setPartStates(chunks.get(i), grassOn);
        // 自检：数一遍真正被打开/关闭的草 part，确认"关草丛/密度档"确实落到几何上，而不是只改了字段
        for (int i = 0; i < chunks.size(); i++) {
            ModelInstance mi = chunks.get(i);
            if (mi == null || mi.model == null) continue;
            boolean any = false;
            for (int n2 = 0; n2 < mi.model.nodes.size; n2++) {
                com.badlogic.gdx.graphics.g3d.model.Node nd = mi.model.nodes.get(n2);
                for (int q = 0; q < nd.parts.size; q++) {
                    com.badlogic.gdx.graphics.g3d.model.NodePart pt = nd.parts.get(q);
                    if (pt.material == null || pt.material.id == null || !pt.material.id.startsWith("grass")) continue;
                    if (pt.enabled) { on++; any = true; } else off++;
                }
            }
            if (any) chunksWithGrass++;
        }
        if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.log("Grass",
            "level=" + grassLevel + " vis=" + grassVisible + " far=" + appliedFar
            + " on=" + on + " off=" + off + " chunks=" + chunksWithGrass + "/" + chunks.size());

    }

    private void setPartStates(ModelInstance inst, boolean grassOn) {
        if (inst == null || inst.model == null) return;
        for (int i = 0; i < inst.model.nodes.size; i++) {
            Node node = inst.model.nodes.get(i);
            for (int p = 0; p < node.parts.size; p++) {
                NodePart part = node.parts.get(p);
                if (part.material == null || part.material.id == null) continue;
                String id = part.material.id;
                // 注意：part 的真实 id 是 props0 / leaf123_456 / shadow77 / grass0_3 / card1_0，
                // 以前这里用 equals("props") 判断，永远不成立 -> 远场裁剪和部件消融全部失效。
                if (id.startsWith("grass") || id.startsWith("card")) {
                    int g = 0;
                    for (int ci = 0; ci < id.length(); ci++) { char ch = id.charAt(ci); if (ch >= '0' && ch <= '9') { g = ch - 48; break; } }
                    part.enabled = grassOn && g < grassLevel;
                }
                else if (id.startsWith("grassreed")) part.enabled = grassOn && !appliedFar;
                else if (id.startsWith("props")) part.enabled = !appliedFar && !envNoProps;
                else if (id.startsWith("leaf")) part.enabled = !appliedFar && !envNoLeaf;
                else if (id.startsWith("shadow")) part.enabled = !appliedFar && !envNoShadow;
                else if (id.startsWith("mtl")) part.enabled = !envNoGround;
            }
        }
    }
    /** 草卡专用 part：和三角草一样按组开关，但网格便宜得多。 */
    private MeshPartBuilder cards(int group, int cost) {
        if (cardParts[group] == null || cardCosts[group] + cost > 3000) {
            cardParts[group] = propsBuilder.part("card" + group + "_" + (cardGen++),
                GL20.GL_TRIANGLES, propsUsageAttr, cardMats[group]);

            cardCosts[group] = 0;
        }
        cardCosts[group] += cost;
        return cardParts[group];
    }

    /** 一丛草 = 两张互相垂直的 quad（正反各一遍），UV 在 4 格里挑一格。 */
    private void grassCard(int group, float cx, float cz, float h, int seed) {
        MeshPartBuilder m = cards(group, 48);
        float w = h * (1.15f + ((seed >>> 7) & 7) * .04f);
        int cell = (seed >>> 3) & 3;
        float ins = 2f / GRASS_CARD_TEX;
        float cu = (cell & 1) * .5f, cv = (cell >> 1) * .5f;
        float u0 = cu + ins, v0 = cv + ins, u1 = cu + .5f - ins, v1 = cv + .5f - ins;

        float y0 = .012f, y1 = y0 + h;
        float sh = .92f + ((seed >>> 19) & 7) * .022f;
        for (int a = 0; a < 2; a++) {
            float dx = a == 0 ? w * .5f : 0f, dz = a == 0 ? 0f : w * .5f;
            cardQuad(m, cx - dx, cz - dz, cx + dx, cz + dz, y0, y1, u0, v0, u1, v1, sh);
            cardQuad(m, cx + dx, cz + dz, cx - dx, cz - dz, y0, y1, u0, v0, u1, v1, sh);
        }
    }

    /** 一张卡：底边压暗、顶边提亮，配贴图自带的上亮下暗，出层次。 */
    private void cardQuad(MeshPartBuilder m, float ax, float az, float bx, float bz,
                          float y0, float y1, float u0, float v0, float u1, float v1, float sh) {
        MeshPartBuilder.VertexInfo p0 = new MeshPartBuilder.VertexInfo()
            .setPos(ax, y0, az).setNor(0f, 1f, 0f)
            .setCol(.620f * sh, .660f * sh, .520f * sh, 1f).setUV(u0, v0);
        MeshPartBuilder.VertexInfo p1 = new MeshPartBuilder.VertexInfo()
            .setPos(bx, y0, bz).setNor(0f, 1f, 0f)
            .setCol(.620f * sh, .660f * sh, .520f * sh, 1f).setUV(u1, v0);
        MeshPartBuilder.VertexInfo p2 = new MeshPartBuilder.VertexInfo()
            .setPos(bx, y1, bz).setNor(0f, 1f, 0f)
            .setCol(.960f * sh, .990f * sh, .780f * sh, 1f).setUV(u1, v1);
        MeshPartBuilder.VertexInfo p3 = new MeshPartBuilder.VertexInfo()
            .setPos(ax, y1, az).setNor(0f, 1f, 0f)
            .setCol(.960f * sh, .990f * sh, .780f * sh, 1f).setUV(u0, v1);
        m.triangle(p0, p1, p2);
        m.triangle(p0, p2, p3);
    }

    private static final int GRASS_CARD_TEX = 512;

    /** 4 格草簇贴图集：程序画，叶根压暗、叶梢提亮，四周留 2px 防采样串色。 */
    private Texture buildGrassCardTexture() {
        Pixmap pm = new Pixmap(GRASS_CARD_TEX, GRASS_CARD_TEX, Pixmap.Format.RGBA8888);
        pm.setBlending(Pixmap.Blending.None);
        pm.setColor(0f, 0f, 0f, 0f);
        pm.fill();
        pm.setBlending(Pixmap.Blending.SourceOver);
        int cell = GRASS_CARD_TEX / 2;
        java.util.Random rnd = new java.util.Random(20261212L);
        for (int k = 0; k < 4; k++) {
            int ox = (k & 1) * cell, oy = (k >> 1) * cell;
            float baseX = ox + cell * .5f, baseY = oy + cell - 8f;
            float hueR = k == 1 ? 1.20f : (k == 2 ? .86f : 1f);
            float hueG = k == 1 ? 1.08f : (k == 2 ? 1.02f : 1f);
            float hueB = k == 1 ? .66f : (k == 2 ? .76f : .84f);
            int blades = 26 + k * 5;
            for (int b = 0; b < blades; b++) {
                float ang = (float) ((rnd.nextFloat() - .5) * 2.4);
                float len = cell * (.40f + rnd.nextFloat() * .48f);
                float wdt = cell * (.014f + rnd.nextFloat() * .014f);
                float bx = baseX + (rnd.nextFloat() - .5f) * cell * .36f;
                float tipX = bx + (float) Math.sin(ang) * len;
                float tipY = baseY - (float) Math.cos(ang) * len;
                float kk = .55f + rnd.nextFloat() * .45f;
                int seg = 3;
                float px = bx, py = baseY;
                for (int sg = 1; sg <= seg; sg++) {
                    float t = sg / (float) seg;
                    float nx = bx + (tipX - bx) * t, ny = baseY + (tipY - baseY) * t;
                    float w2 = wdt * (1f - t * .92f);
                    float lit = .55f + .55f * t;
                    pm.setColor(Math.min(1f, .30f * lit * hueR * kk), Math.min(1f, .37f * lit * hueG * kk),
                                Math.min(1f, .16f * lit * hueB * kk), .96f);
                    pm.fillTriangle(Math.round(px - w2), Math.round(py), Math.round(px + w2), Math.round(py),
                                    Math.round(nx), Math.round(ny));
                    px = nx; py = ny;
                }
            }
        }
        Texture t = new Texture(pm);
        t.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pm.dispose();
        return t;
    }

    /* ================= 芦苇贴图卡 =================
     * 之前的芦苇是“画出来的”5 片三角叶，高度只有 .10 tile（约 3 个世界单位），
     * 站在草里根本看不出是芦苇。现在改成贴图卡：一张 4 格芦苇图集 + 两张交叉 quad，
     * 高度 .34~.50 tile、窄条竖版 UV，8 个三角就出一丛，比三角草还便宜。 */
    private MeshPartBuilder reeds(int cost) {
        ensureReed();
        if (reedPart == null || reedCost + cost > 2500) {
            reedPart = propsBuilder.part("reed" + (reedGen++), GL20.GL_TRIANGLES, propsUsageAttr, reedMat);
            reedCost = 0;
        }
        reedCost += cost;
        return reedPart;
    }

    private void ensureReed() {
        if (reedTex == null) {
            // 2026-12-14 prefer drawn atlas images/terrain/reed_card.png, fallback to procedural atlas
            try {
                com.badlogic.gdx.files.FileHandle fh = com.badlogic.gdx.Gdx.files.internal("images/terrain/reed_card.png");
                if (fh.exists()) {
                    reedTex = new Texture(fh);
                    reedTex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                    com.badlogic.gdx.Gdx.app.log("REED", "atlas " + reedTex.getWidth() + "x" + reedTex.getHeight() + " from png");
                }
            } catch (Exception e) {
                com.badlogic.gdx.Gdx.app.log("REED", "atlas png load failed: " + e.getMessage());
            }
            if (reedTex == null) reedTex = buildReedCardTexture();
        }
        if (reedMat == null) {
            if (System.getenv("FH_REEDNT") != null) {   // 诊断：纯顶点色材质，用来区分「几何没画」和「贴图/alphaTest 没画」
                reedMat = new Material(ColorAttribute.createDiffuse(Color.WHITE),
                    new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
                reedMat.id = "grassreed";
                return;
            }
            reedMat = new Material(TextureAttribute.createDiffuse(reedTex),
                ColorAttribute.createDiffuse(Color.WHITE),
                FloatAttribute.createAlphaTest(.30f),
                new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            // id 必须以 grass 开头：跟草共用那套带贴图的风摆 shader（DefaultShader 在这条管线里画不出这张卡）
            reedMat.id = "grassreed";
        } else {
            reedMat.set(TextureAttribute.createDiffuse(reedTex));
        }
    }

    /** 一丛芦苇 = 两张互相垂直的 quad（正反各一遍），UV 在 4 格里挑一格。 */
    private void reedCard(float cx, float cz, float h, int seed) {
        MeshPartBuilder m = reeds(16);
        if (System.getenv("FH_REEDDBG") != null) h = h * 3f;   // 诊断：放大到 3 倍，肉眼一眼能认出来
        if (System.getenv("FH_REEDLOG") != null && (reedLogged++ % 200) == 0) com.badlogic.gdx.Gdx.app.log("REED", "card h=" + h + " at " + cx + "," + cz);

        float w = h * (.30f + ((seed >>> 9) & 7) * .012f);   // 芦苇是竖条，卡要窄
        int cell = (seed >>> 5) & 3;
        float ins = 2f / GRASS_CARD_TEX;
        float cu = (cell & 1) * .5f, cv = (cell >> 1) * .5f;
        float u0 = cu + ins, v0 = cv + ins, u1 = cu + .5f - ins, v1 = cv + .5f - ins;
        float sh = .92f + ((seed >>> 19) & 7) * .022f;
        for (int a = 0; a < 2; a++) {
            float dx = a == 0 ? w * .5f : 0f, dz = a == 0 ? 0f : w * .5f;
            reedQuad(m, cx - dx, cz - dz, cx + dx, cz + dz, h, u0, v0, u1, v1, sh, false);
            reedQuad(m, cx + dx, cz + dz, cx - dx, cz - dz, h, u0, v0, u1, v1, sh, false);
        }
    }

    /** 芦苇卡的一片：根压暗（湿泥色）、梢提亮（枯黄偏白），正反各画一遍避免背面剔除。 */
    private void reedQuad(MeshPartBuilder m, float ax, float az, float bx, float bz, float h,
                          float u0, float v0, float u1, float v1, float sh, boolean dbg) {
        float y0 = .012f, y1 = y0 + h;
        boolean dbgOn = System.getenv("FH_REEDDBG") != null;
        float c0r = dbgOn ? 1f : .300f, c0g = dbgOn ? .10f : .320f, c0b = dbgOn ? .10f : .190f;
        float c1r = dbgOn ? 1f : .960f, c1g = dbgOn ? .30f : .930f, c1b = dbgOn ? .30f : .640f;
        MeshPartBuilder.VertexInfo p0 = new MeshPartBuilder.VertexInfo()
            .setPos(ax, y0, az).setNor(0f, 1f, 0f)
            .setCol(c0r * sh, c0g * sh, c0b * sh, 1f).setUV(u0, v0);
        MeshPartBuilder.VertexInfo p1 = new MeshPartBuilder.VertexInfo()
            .setPos(bx, y0, bz).setNor(0f, 1f, 0f)
            .setCol(c0r * sh, c0g * sh, c0b * sh, 1f).setUV(u1, v0);
        MeshPartBuilder.VertexInfo p2 = new MeshPartBuilder.VertexInfo()
            .setPos(bx, y1, bz).setNor(0f, 1f, 0f)
            .setCol(c1r * sh, c1g * sh, c1b * sh, 1f).setUV(u1, v1);
        MeshPartBuilder.VertexInfo p3 = new MeshPartBuilder.VertexInfo()
            .setPos(ax, y1, az).setNor(0f, 1f, 0f)
            .setCol(c1r * sh, c1g * sh, c1b * sh, 1f).setUV(u0, v1);
        m.triangle(p0, p1, p2);
        m.triangle(p0, p2, p3);
        // 背面
        MeshPartBuilder.VertexInfo q0 = new MeshPartBuilder.VertexInfo().setPos(ax, y0, az).setNor(0f, -1f, 0f).setCol(c0r * sh, c0g * sh, c0b * sh, 1f).setUV(u0, v0);
        MeshPartBuilder.VertexInfo q1 = new MeshPartBuilder.VertexInfo().setPos(bx, y0, bz).setNor(0f, -1f, 0f).setCol(c0r * sh, c0g * sh, c0b * sh, 1f).setUV(u1, v0);
        MeshPartBuilder.VertexInfo q2 = new MeshPartBuilder.VertexInfo().setPos(bx, y1, bz).setNor(0f, -1f, 0f).setCol(c1r * sh, c1g * sh, c1b * sh, 1f).setUV(u1, v1);
        MeshPartBuilder.VertexInfo q3 = new MeshPartBuilder.VertexInfo().setPos(ax, y1, az).setNor(0f, -1f, 0f).setCol(c1r * sh, c1g * sh, c1b * sh, 1f).setUV(u0, v1);
        m.triangle(q0, q2, q1);
        m.triangle(q0, q3, q2);
    }

    /** 4 格芦苇图集：程序画细长苇秆 + 穗子，根深梢浅。四周留 2px 防采样串色。 */
    private Texture buildReedCardTexture() {
        Pixmap pm = new Pixmap(GRASS_CARD_TEX, GRASS_CARD_TEX, Pixmap.Format.RGBA8888);
        pm.setBlending(Pixmap.Blending.None);
        pm.setColor(0f, 0f, 0f, 0f);
        pm.fill();
        pm.setBlending(Pixmap.Blending.SourceOver);
        int cell = GRASS_CARD_TEX / 2;
        java.util.Random rnd = new java.util.Random(20261213L);
        for (int k = 0; k < 4; k++) {
            int ox = (k & 1) * cell, oy = (k >> 1) * cell;
            float baseX = ox + cell * .5f, baseY = oy + cell - 6f;
            // 第 0 格偏绿、第 1 格偏黄（成熟芦苇）、第 2 格矮一点、第 3 格穗最多
            int stalks = 16 + k * 3;
            for (int s2 = 0; s2 < stalks; s2++) {
                float lean = (rnd.nextFloat() - .5f) * .55f;
                float len = cell * ((k == 2 ? .56f : .74f) + rnd.nextFloat() * .22f);
                float bx = baseX + (rnd.nextFloat() - .5f) * cell * .52f;
                float tipX = bx + lean * len * .35f;
                float wdt = 1.4f + rnd.nextFloat() * 1.7f;
                float kk = .72f + rnd.nextFloat() * .28f;
                int seg = 4;
                float px = bx, py = baseY;
                for (int sg = 1; sg <= seg; sg++) {
                    float t = sg / (float) seg;
                    float nx = bx + (tipX - bx) * t, ny = baseY - len * t;
                    float lit = .68f + .40f * t;
                    float rr = .34f * lit * kk, gg = .35f * lit * kk, bb = .20f * lit * kk;
                    if (k == 1 || k == 3) { rr = .52f * lit * kk; gg = .50f * lit * kk; bb = .26f * lit * kk; }
                    pm.setColor(Math.min(1f, rr), Math.min(1f, gg), Math.min(1f, bb), .97f);
                    pm.fillTriangle(Math.round(px - wdt * (1f - t * .55f)), Math.round(py),
                                    Math.round(px + wdt * (1f - t * .55f)), Math.round(py),
                                    Math.round(nx), Math.round(ny));
                    px = nx; py = ny;
                }
                // 穗子（香蒲棒）：顶部一小段深褐，只有两格有，免得每丛都顶一根
                if ((k == 1 || k == 3) && (s2 % 3 == 0)) {
                    pm.setColor(.30f, .22f, .12f, .96f);
                    pm.fillRectangle(Math.round(tipX - wdt * .9f), Math.round(baseY - len - cell * .115f),
                                     Math.round(wdt * 1.8f), Math.round(cell * .115f));
                }
            }
        }
        if (System.getenv("FH_REEDDUMP") != null) PixmapIO.writePNG(com.badlogic.gdx.Gdx.files.absolute(System.getenv("FH_REEDDUMP")), pm);
        Texture t = new Texture(pm);
        t.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        pm.dispose();
        return t;
    }
    private void tuft(MeshPartBuilder mesh, float cx, float cz, float h, int seed, int kind) {
        float y0 = .012f;
        int leaves = kind == 1 ? 5 : (kind == 2 ? 6 : (kind == 3 ? 4 : 8));
        float hMul = kind == 1 ? 1.85f : (kind == 2 ? .62f : (kind == 3 ? 1.15f : 1f));
        float wMul = kind == 1 ? .52f : (kind == 2 ? 1.35f : (kind == 3 ? 1.34f : 1f));
        float cr = 1f, cg = 1f, cb = 1f;
        if (kind == 1) { cr = 1.18f; cg = 1.12f; cb = .68f; }
        else if (kind == 2) { cr = 1.24f; cg = 1.04f; cb = .60f; }
        else if (kind == 2) { cr = 1.24f; cg = 1.04f; cb = .60f; }
        else if (kind == 3) { float tv = .90f + ((seed >>> 27) & 7) * .028f; cr = 1.06f * tv; cg = 1.00f * tv; cb = .92f * tv; }
        else if (kind == 3) { cr = 1.06f; cg = 1.00f; cb = .92f; }
        for (int b = 0; b < leaves; b++) {
            float ang = (b / (float) leaves) * 6.2832f + ((seed >>> (b * 3)) & 7) * .13f;
            float ca = (float) Math.cos(ang), sa = (float) Math.sin(ang);
            float halfW = h * (.075f + ((seed >>> (b + 2)) & 3) * .028f) * wMul;
            float lb = h * (.18f + ((seed >>> (b + 5)) & 3) * .10f);
            float ht = h * (.62f + ((seed >>> (b + 7)) & 7) * .095f);
            float px = -sa * halfW, pz = ca * halfW;
            float tx = cx + ca * lb, tz = cz + sa * lb;
            float sh = .92f + ((seed >>> (b * 5)) & 7) * .032f;
            float nx = ca * .22f, nz = sa * .22f;
            MeshPartBuilder.VertexInfo v0 = new MeshPartBuilder.VertexInfo().setPos(cx + px, y0, cz + pz)
                .setNor(nx, .95f, nz).setCol(.130f * sh * cr, .175f * sh * cg, .072f * sh * cb, 1f);
            MeshPartBuilder.VertexInfo v1 = new MeshPartBuilder.VertexInfo().setPos(cx - px, y0, cz - pz)
                .setNor(nx, .95f, nz).setCol(.130f * sh * cr, .175f * sh * cg, .072f * sh * cb, 1f);
            MeshPartBuilder.VertexInfo v2 = new MeshPartBuilder.VertexInfo().setPos(tx + px * .34f, y0 + ht, tz + pz * .34f)
                .setNor(nx, .95f, nz).setCol(.330f * sh * cr, .420f * sh * cg, .180f * sh * cb, 1f);
            MeshPartBuilder.VertexInfo v3 = new MeshPartBuilder.VertexInfo().setPos(tx - px * .34f, y0 + ht, tz - pz * .34f)
                .setNor(nx, .95f, nz).setCol(.330f * sh * cr, .420f * sh * cg, .180f * sh * cb, 1f);
            mesh.triangle(v0, v1, v2);
            mesh.triangle(v0, v2, v3);
            mesh.triangle(v0, v2, v1);
            mesh.triangle(v0, v3, v2);
        }
    }
    /* ================= 树 =================
     * 一种树 = 一套自己的轮廓、分层与配色。林地按低频噪声成团，团里混着
     * 阔叶大树 / 阔叶中树 / 针叶 / 疏树 / 灌木五种模型，每棵再按自己的 seed 抖
     * 高度、胖瘦、冠团数量与偏移，所以不会出现「复制粘贴一片一模一样的树」。 */

    private final Vector3 tfa = new Vector3(), tfb = new Vector3(), tfc = new Vector3(),
        tfn = new Vector3(), tft = new Vector3();
    private final MeshPartBuilder.VertexInfo tvi0 = new MeshPartBuilder.VertexInfo();
    private final MeshPartBuilder.VertexInfo tvi1 = new MeshPartBuilder.VertexInfo();
    private final MeshPartBuilder.VertexInfo tvi2 = new MeshPartBuilder.VertexInfo();
    private final MeshPartBuilder.VertexInfo tvi3 = new MeshPartBuilder.VertexInfo().setCol(1f, 1f, 1f, 1f);
    /** 叶簇贴图（程序生成，四边留白）。 */
    private Texture leafTex;
    private static final int LEAF_TEX = 1024, LEAF_PAD = 10;   // 原 0：UV 顶到格边，把图集里的白边也采了进来，远看就是一层奶白雾，叶子糊成一坨
    /** 叶面 UV：只取贴图中央的叶簇区域，四周留白留给没有 UV 的草/石。 */
    private static final float LUV0 = LEAF_PAD / (float) LEAF_TEX, LUV1 = 1f - LUV0, LUVH = .5f - (LEAF_PAD - 2) / (float) LEAF_TEX, LUVH1 = .5f + (LEAF_PAD - 2) / (float) LEAF_TEX;
    /** 四格的 UV 范围（0 左上 / 1 右上 / 2 左下 / 3 右下）；格子之间互相贴边，没有留白。 */
    private static final float[] LCU0 = {LUV0, LUVH1, LUV0, LUVH1}, LCU1 = {LUVH, LUV1, LUVH, LUV1};
    private static final float[] LCV0 = {LUVH1, LUVH1, LUV0, LUV0}, LCV1 = {LUV1, LUV1, LUVH, LUVH};
    private float tr_, tg_, tb_, tTint = 1f, tHueR = 1f, tHueG = 1f, tHueB = 1f;

    /** 两个 RGB 之间按 t 取色，写进 tr_/tg_/tb_。 */
    /** 给当前这棵树设定色相乘子（只在 tree 分派时用，绘制完即被下一棵覆盖）。 */
    private void hue(float r, float g, float b) { tHueR = r; tHueG = g; tHueB = b; }

    private void mixCol(int lo, int hi, float t) {
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        tr_ = (((lo >> 16) & 255) * (1f - t) + ((hi >> 16) & 255) * t) / 255f;
        tg_ = (((lo >> 8) & 255) * (1f - t) + ((hi >> 8) & 255) * t) / 255f;
        tb_ = ((lo & 255) * (1f - t) + (hi & 255) * t) / 255f;
    }

    /** 叶团贴图：直接读离线拼好的真实叶片图集（素材 CC0 / ambientCG LeafSet001 重排）。
     *  1024² 分四格，每格一团约 300 片真叶；外圈 6px 纯白留给没有 UV 的草/石。
     *  读不到就退回一张灰绿占位图，没素材也不至于整片林子崩掉。 */
    private Texture loadLeafTexture() {
        Texture t = null;
        try {
            t = new Texture(com.badlogic.gdx.Gdx.files.internal("images/terrain/leaf_cluster.png"), false);
            t.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            return t;
        } catch (Throwable e) {
            if (t != null) t.dispose();
        }
        Pixmap pm = new Pixmap(LEAF_TEX, LEAF_TEX, Pixmap.Format.RGBA8888);
        pm.setColor(.30f, .36f, .20f, 1f);
        pm.fill();
        Texture fb = new Texture(pm, true);
        fb.setFilter(TextureFilter.MipMapLinearLinear, TextureFilter.Linear);
        pm.dispose();
        return fb;
    }

    /** 三角面：法线按面算（低面数也有硬朗体积），颜色取当前 tr_/tg_/tb_。 */
    private void face(MeshPartBuilder mesh, float ax, float ay, float az,
                      float bx, float by, float bz, float cx2, float cy2, float cz2, boolean both) {
        tfa.set(ax, ay, az); tfb.set(bx, by, bz); tfc.set(cx2, cy2, cz2);
        tfn.set(tfb).sub(tfa).crs(tft.set(tfc).sub(tfa));
        if (tfn.len2() < 1e-10f) return;
        tfn.nor();
            tvi0.setPos(tfa).setNor(tfn).setCol(tr_ * tTint * tHueR, tg_ * tTint * tHueG, tb_ * tTint * tHueB, 1f);
            tvi1.setPos(tfb).setNor(tfn).setCol(tr_ * tTint * tHueR, tg_ * tTint * tHueG, tb_ * tTint * tHueB, 1f);
            tvi2.setPos(tfc).setNor(tfn).setCol(tr_ * tTint * tHueR, tg_ * tTint * tHueG, tb_ * tTint * tHueB, 1f);
        mesh.triangle(tvi0, tvi1, tvi2);
        if (both) {
            tvi0.setNor(-tfn.x, -tfn.y, -tfn.z);
            tvi1.setNor(-tfn.x, -tfn.y, -tfn.z);
            tvi2.setNor(-tfn.x, -tfn.y, -tfn.z);
            mesh.triangle(tvi0, tvi2, tvi1);
        }
    }

    /** 四边形拆两三角，颜色按三角平均高度在 shade→lit 之间插值（底部暗、顶部亮）。 */
    private void quad4(MeshPartBuilder mesh, float ax, float ay, float az,
                       float bx, float by, float bz, float cx2, float cy2, float cz2,
                       float dx, float dy, float dz, int lit, int shade, float y0, float y1, boolean both) {
        float span = Math.max(.0001f, y1 - y0);
        mixCol(shade, lit, ((ay + by + cy2) / 3f - y0) / span);
        face(mesh, ax, ay, az, bx, by, bz, cx2, cy2, cz2, both);
        mixCol(shade, lit, ((ay + cy2 + dy) / 3f - y0) / span);
        face(mesh, ax, ay, az, cx2, cy2, cz2, dx, dy, dz, both);
    }

    /** 树型分发：同一片林子里六种轮廓混着长（阔叶大/阔叶中/针叶/尖冠/疏树/灌木）。 */
    private void tree(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        canopy(x, z, h, seed);
        tTint = .84f + ((seed >>> 24) & 7) * .028f;   // 每棵树整体明暗抖一档，成片树冠才有深浅
        int r = ((seed >>> 13) ^ (seed >>> 21) ^ (seed >>> 7)) & 31;
        // 每个树种一套色相：阔叶偏暖黄绿、针叶偏冷暗青、杨偏金黄、疏树枯褐、灌木深绿。
        // 俯视角下轮廓会被压扁成圆，色相差异才是成片林地读出层次的主因。
        if (r < 7)       { hue(.88f, .96f, .84f); broadleaf(mesh, x, z, h * 1.16f, seed, 3); }
        else if (r < 13) { hue(.90f, 1.01f, .85f); broadleaf(mesh, x, z, h * .86f, seed, 2); }
        else if (r < 20) { hue(.78f, .95f, .96f); conifer(mesh, x, z, h * 1.02f, seed); }
        else if (r < 25) { hue(1.04f, 1.03f, .76f); poplar(mesh, x, z, h * 1.10f, seed); }
        else if (r < 29) { hue(1.12f, 1.01f, .72f); sparseTree(mesh, x, z, h * .95f, seed); }
        else             { hue(.84f, .97f, .80f); bush(mesh, x, z, h * .52f, seed); }
        treeShadow(mesh, x, z, h, seed);
    }

    /* ================= 树冠：碎叶，不再是团块 =================
     * 上一版树冠是一个闭合椭球，画面上直接读成"绿色的坨"。这一版把树冠拆成
     * 几十片菱形小叶：叶片铺在椭球壳层上，外轮廓由叶尖啃出来，叶与叶之间留缝，
     * 缝里透出更暗的里层，才有厚度和纵深。propMat 不带光照，所以每片叶子必须
     * 自己算明暗——叶片法线跟虚拟光（左上前方）点积，再叠上按高度的顶亮底暗
     * 和逐片色斑，避免整片色块平铺。 */

    private static final float LT_X = -.42f, LT_Y = .76f, LT_Z = -.50f;
    private final float[] lvx = new float[4], lvy = new float[4], lvz = new float[4];

    /** 一片叶：一张叶团卡（宽 s、高 1.32s），随机摆一点角度，双面生成。
     *  叶缘由贴图 alpha 咬出来，不再是一格一格的硬多边形。 */
    private void leaf(MeshPartBuilder mesh, float px, float py, float pz,
                      float nx, float ny, float nz, float s, int cell, int seed,
                      int lit, int shade, float y0, float y1, float dim) {
        float hx, hy, hz;
        if (Math.abs(ny) < .86f) { hx = 0f; hy = 1f; hz = 0f; }
        else { hx = 1f; hy = 0f; hz = 0f; }
        float ax = hy * nz - hz * ny, ay = hz * nx - hx * nz, az = hx * ny - hy * nx;
        float al = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (al < 1e-5f) return;
        ax /= al; ay /= al; az /= al;
        float bx = ny * az - nz * ay, by = nz * ax - nx * az, bz = nx * ay - ny * ax;

        mixCol(shade, lit, (py - y0) / Math.max(.0001f, y1 - y0));
        float ldot = nx * LT_X + ny * LT_Y + nz * LT_Z;
        float lightK = .92f + (ldot * .5f + .5f) * .18f;
        float jit = .82f + ((seed >>> 11) & 15) * .021f;
        float k = lightK * jit * dim;
        tr_ = Math.min(1.06f, tr_ * k);
        tg_ = Math.min(1.06f, tg_ * k);
        tb_ = Math.min(1.06f, tb_ * k);

        float ang = ((seed >>> 3) & 31) * .098f;
        float ca = (float) Math.cos(ang), sa = (float) Math.sin(ang);
        float ux = ax * ca + bx * sa, uy = ay * ca + by * sa, uz = az * ca + bz * sa;
        float wx = -ax * sa + bx * ca, wy = -ay * sa + by * ca, wz = -az * sa + bz * ca;
        float sub = 1f;   // 整格采样：卡片边界保持透明，避免方形硬切边
        float uo = 0f;
        float vo = 0f;
        boolean mir = ((seed >>> 24) & 1) == 1;
        leafQuad(mesh, px, py, pz, ux, uy, uz, wx, wy, wz, s, s * 1.15f, cell, nx, ny, nz, uo, vo, sub, mir);
    }

    /** 一块贴图叶面：以 (p ± u·hw ± v·hh) 围出的四边面，正反两面都出，逆光不会透。 */
    private void leafQuad(MeshPartBuilder mesh, float px, float py, float pz,
                          float ux, float uy, float uz, float vx, float vy, float vz,
                          float hw, float hh, int cell, float nx, float ny, float nz,
                          float uo, float vo, float sub, boolean mir) {
        float ua = ux * hw, ub = uy * hw, uc = uz * hw;
        float va = vx * hh, vb = vy * hh, vc = vz * hh;
        float cu0 = LCU0[cell], cu1 = LCU1[cell], cv0 = LCV0[cell], cv1 = LCV1[cell];
        float du = cu1 - cu0, dv = cv1 - cv0;
        float u0 = cu0 + du * uo, u1 = u0 + du * sub;
        float v0 = cv0 + dv * vo, v1 = v0 + dv * sub;
        if (mir) { float tu = u0; u0 = u1; u1 = tu; }
        tvi0.setPos(px - ua - va, py - ub - vb, pz - uc - vc).setNor(nx, ny, nz).setUV(u0, v1);
        tvi1.setPos(px + ua - va, py + ub - vb, pz + uc - vc).setNor(nx, ny, nz).setUV(u1, v1);
        tvi2.setPos(px + ua + va, py + ub + vb, pz + uc + vc).setNor(nx, ny, nz).setUV(u1, v0);
        tvi3.setPos(px - ua + va, py - ub + vb, pz - uc + vc).setNor(nx, ny, nz).setUV(u0, v0);
        tvi0.setCol(tr_, tg_, tb_, 1f); tvi1.setCol(tr_, tg_, tb_, 1f);
        tvi2.setCol(tr_, tg_, tb_, 1f); tvi3.setCol(tr_, tg_, tb_, 1f);
        mesh.triangle(tvi0, tvi1, tvi2);
        mesh.triangle(tvi0, tvi2, tvi3);
    }

    /** 一个叶团：外层十几张叶团卡铺在壳层、法线朝外略抬；里层几张更小更暗的卡撑出纵深。
     *  每张卡是"一团约三百片真叶"的贴图，互相咬边之后冠面不再露底。 */
    private void leafHull(float bx, float by, float bz,
                          float rx, float ry, float rz, int seed, int lit, int shade,
                          int count, int inner) {
        float y0 = by - ry, y1 = by + ry;
        MeshPartBuilder mesh = leaves(100000);
        for (int pass = 0; pass < 2; pass++) {
            int n = pass == 0 ? count : inner;
            if (n <= 0) continue;
            for (int i = 0; i < n; i++) {
                float cy = 1f - 2f * (i + .5f) / n;
                float rr = (float) Math.sqrt(Math.max(0f, 1f - cy * cy));
                float th = i * 2.39996f + ((seed >>> 5) & 63) * .12f + pass * 1.7f;
                float sh = pass == 0
                    ? .94f + ((seed >>> ((i % 13) * 3)) & 15) * .0055f
                    : .62f + ((seed >>> ((i % 11) * 3)) & 15) * .010f;
                float ux = (float) Math.cos(th) * rr, uz = (float) Math.sin(th) * rr;
                float px = bx + ux * rx * sh, py = by + cy * ry * sh, pz = bz + uz * rz * sh;
                float nx = ux / Math.max(.001f, rx), ny = cy / Math.max(.001f, ry), nz = uz / Math.max(.001f, rz);
                float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (nl < 1e-5f) continue;
                nx /= nl; ny /= nl; nz /= nl;
                nx += (((seed >>> ((i % 9) * 3 + 1)) & 15) - 7.5f) * .030f;
                nz += (((seed >>> ((i % 7) * 3 + 2)) & 15) - 7.5f) * .030f;
                ny += .30f;
                nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                nx /= nl; ny /= nl; nz /= nl;
                float s = pass == 0
                    ? rx * (.100f + ((seed >>> ((i % 11) * 2)) & 7) * .0120f)
                    : rx * (.082f + ((seed >>> ((i % 5) * 2)) & 7) * .0090f);
                int cell = ((seed >>> ((i % 17) * 2)) + i * 7) & 3;
                leaf(mesh, px, py, pz, nx, ny, nz, s, cell, seed + i * 977 + pass * 131,
                    lit, shade, y0, y1, pass == 0 ? 1.00f : .66f);
            }
        }
    }

    /** 树底投影：一块不规则暗斑，朝背光方向偏出去，树才"坐"在地上而不是浮着。 */
    /** 树底投影：斜射阳光下的长椭圆投影，沿背光方向拉出去、朝外渐隐，
     *  这样树才"坐"在地上，而不是浮在草皮上贴一块硬黑饼。 */
    private void treeShadow(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        MeshPartBuilder sm = shadows(420);
        float along = h * (.64f + ((seed >>> 9) & 3) * .06f);
        float across = h * (.195f + ((seed >>> 11) & 3) * .028f);
        float dx = -LX, dz = -LZ;
        float dl = (float) Math.sqrt(dx * dx + dz * dz);
        dx /= dl; dz /= dl;
        float ca = dx, sa = dz;
        float ox = dx * h * .34f, oz = dz * h * .34f;
        float y = .006f;
        MeshPartBuilder.VertexInfo c = new MeshPartBuilder.VertexInfo()
            .setPos(x + ox, y, z + oz).setNor(0, 1, 0).setCol(.060f, .078f, .045f, .60f);
        MeshPartBuilder.VertexInfo prev = null;
        int seg = 12;
        for (int i = 0; i <= seg; i++) {
            float a = i * (6.2832f / seg);
            float rr = .82f + ((seed >>> ((i % 5) * 4 + 3)) & 7) * .052f;
            float px = (float) Math.cos(a) * along * rr, pz = (float) Math.sin(a) * across * rr;
            MeshPartBuilder.VertexInfo vi = new MeshPartBuilder.VertexInfo()
                .setPos(x + ox + px * ca - pz * sa, y, z + oz + px * sa + pz * ca)
                .setNor(0, 1, 0).setCol(.060f, .078f, .045f, 0f);
            if (prev != null) { sm.triangle(c, prev, vi); sm.triangle(c, vi, prev); }
            prev = vi;
        }
    }

    /** 尖冠阔叶（杨、榆一类）：细高树干 + 竖着叠的窄冠，专门打散圆球轮廓。 */
    private void poplar(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        trunk(mesh, x, z, h * .55f, h * .068f, seed, 0x332A1C);
        int n = 4;
        for (int i = 0; i < n; i++) {
            float f = i / (float) (n - 1);
            float cy = h * (.52f + f * .32f);
            float rr = h * (.165f - f * .042f) * (.88f + ((seed >>> (i * 3)) & 3) * .11f);
            float ox = ((seed >>> (i * 4)) & 3) * h * .012f - h * .018f;
            leafBlob(mesh, x + ox, cy, z + ox * .6f, rr * .56f, rr * .78f, rr * .56f,
                seed + i * 37, 0x475329, 0x1B2412);
            leafHull(x + ox, cy, z + ox * .6f, rr, rr * 1.26f, rr,
                seed + i * 419, 0x86974F, 0x384426, 130, 40);
        }
    }

    /** 阔叶树：短粗干 + 暗芯叶团 + 外圈碎叶。远看是有体积的冠，近看边缘是叶子，
     *  不再是一整块绿色。 */
    private void broadleaf(MeshPartBuilder mesh, float x, float z, float h, int seed, int blobs) {
        trunk(mesh, x, z, h * .40f, h * .135f, seed, 0x342A1B);
        float canopyY = h * .60f;
        float rr0 = h * .40f;
        for (int i = 0; i < blobs; i++) {
            float a = i * 2.4f + (seed & 15) * .12f;
            float off = i == 0 ? 0f : rr0 * (.50f + ((seed >>> (i * 3)) & 3) * .16f);
            float bx = x + (float) Math.cos(a) * off;
            float bz = z + (float) Math.sin(a) * off;
            float by = canopyY + (i == 0 ? rr0 * .40f : (((seed >>> (i * 4)) & 3) * .22f - .10f) * rr0);
            float rx = rr0 * (.90f + ((seed >>> (i * 2)) & 3) * .10f);
            float ry = rx * (.50f + ((seed >>> (i * 5)) & 3) * .07f);
            float rz = rx * (.86f + ((seed >>> (i * 6)) & 3) * .08f);
            leafBlob(mesh, bx, by - ry * .12f, bz, rx * .50f, ry * .58f, rz * .50f,
                seed + i * 37, 0x3A4320, 0x121809);
            leafHull(bx, by, bz, rx, ry, rz, seed + i * 733, 0x667A33, 0x2A3418, 168, 52);
        }
    }

    /** 针叶树：五层扁叶团逐层收小，每层带一块暗芯，顶上一小簇梢。 */
    private void conifer(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        trunk(mesh, x, z, h * .30f, h * .090f, seed, 0x2F2719);
        int tiers = 6;
        float baseR = h * .285f;
        for (int t = 0; t < tiers; t++) {
            float f = t / (float) (tiers - 1);
            float y = h * (.09f + f * .60f);
            float r = baseR * (1f - f * .82f) * (.84f + ((seed >>> (t * 3)) & 7) * .050f);
            leafBlob(mesh, x, y + r * .34f, z, r * .64f, r * .30f, r * .64f,
                seed + t * 41, 0x2F3A1E, 0x10160A);
            leafHull(x, y + r * .34f, z, r, r * .40f, r,
                seed + t * 613, 0x55663A, 0x26301C, 96, 28);
        }
        leafHull(x, z, h * .78f, h * .075f, h * .10f, h * .075f, seed + 91, 0x59693F, 0x161E0F, 5, 0);
    }

    /** 疏树：细高树干 + 几根零星枝条 + 一小团发黄的稀冠，用来打破树线的整齐感。 */
    private void sparseTree(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        trunk(mesh, x, z, h * .78f, h * .062f, seed, 0x322C20);
        for (int b = 0; b < 3; b++) {
            float a = b * 2.1f + (seed & 7) * .3f;
            float len = h * (.22f + ((seed >>> (b * 3)) & 3) * .05f);
            float y = h * (.44f + b * .13f);
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            mixCol(0x413726, 0x5C5238, .38f);
            face(mesh, x, y, z, x + ca * len, y + len * .32f, z + sa * len,
                x + ca * len * .55f, y + len * .08f, z + sa * len * .55f, true);
        }
        leafBlob(mesh, x, h * .80f, z, h * .15f, h * .085f, h * .15f, seed + 31, 0x4A4028, 0x201C12);
        leafHull(x, h * .82f, z, h * .19f, h * .10f, h * .19f, seed + 77, 0x848248, 0x3A3822, 90, 26);
    }

    /** 灌木丛：贴地的两三团矮球，填树根与林地边缘。 */
    private void bush(MeshPartBuilder mesh, float x, float z, float h, int seed) {
        int n = 2 + ((seed >>> 4) & 1);
        for (int i = 0; i < n; i++) {
            float a = i * 2.3f + (seed & 7) * .2f;
            float off = h * (.30f + ((seed >>> (i * 3)) & 3) * .16f);
            float bx = x + (float) Math.cos(a) * off, bz = z + (float) Math.sin(a) * off;
            float rx = h * (.62f + ((seed >>> (i * 2)) & 3) * .10f);
            float ry = h * (.40f + ((seed >>> (i * 5)) & 3) * .08f);
            float rz = h * (.62f + ((seed >>> (i * 4)) & 3) * .10f);
            leafBlob(mesh, bx, h * .48f, bz, rx * .56f, ry * .62f, rz * .56f, seed + i * 23, 0x4A5730, 0x232C18);
            leafHull(bx, h * .48f, bz, rx, ry, rz, seed + i * 271, 0x78884A, 0x303C22, 84, 24);
        }
    }
    /** 树干：四棱台（下粗上细）+ 顶截面，双面生成避免任何角度漏面。 */
    private void trunk(MeshPartBuilder mesh, float x, float z, float h, float w, int seed, int col) {
        final int seg = 10;
        float b = w * .5f, tp = w * .36f;
        float lx = ((seed >>> 11) & 7) * .004f - .012f;
        float lz = ((seed >>> 15) & 7) * .004f - .012f;
        float yM = h * .18f;
        float[] ry = {0f, yM, h};
        float[] rr = {b * 1.34f, b, tp};
        float[][] cx = new float[3][seg], cz = new float[3][seg];
        for (int k = 0; k < 3; k++) {
            float ox = k == 2 ? lx : 0f, oz = k == 2 ? lz : 0f;
            for (int i = 0; i < seg; i++) {
                double a = i * Math.PI * 2 / seg + (seed & 15) * .07;
                float jr = .92f + ((seed >>> ((i * 3 + k) % 29)) & 7) * .024f;
                cx[k][i] = x + ox + (float) Math.cos(a) * rr[k] * jr;
                cz[k][i] = z + oz + (float) Math.sin(a) * rr[k] * jr;
            }
        }
        for (int k = 0; k < 2; k++) {
            for (int i = 0; i < seg; i++) {
                int j = (i + 1) % seg;
                double a = (i + .5) * Math.PI * 2 / seg;
                float nd = (float) (Math.cos(a) * LT_X + Math.sin(a) * LT_Z);
                float sh = .62f + (nd * .5f + .5f) * .46f;
                sh *= .94f + ((seed >>> ((i * 5 + k) % 31)) & 7) * .016f;
                mixCol(col, col, .30f);
                tr_ = Math.min(1.4f, tr_ * sh);
                tg_ = Math.min(1.4f, tg_ * sh);
                tb_ = Math.min(1.4f, tb_ * sh);
                face(mesh, cx[k][i], ry[k], cz[k][i], cx[k][j], ry[k], cz[k][j],
                    cx[k + 1][j], ry[k + 1], cz[k + 1][j], true);
                face(mesh, cx[k][i], ry[k], cz[k][i], cx[k + 1][j], ry[k + 1], cz[k + 1][j],
                    cx[k + 1][i], ry[k + 1], cz[k + 1][i], true);
            }
        }
        mixCol(col, 0x8A7C5E, .34f);
        for (int i = 1; i < seg - 1; i++) {
            face(mesh, cx[2][0], h, cz[2][0], cx[2][i], h, cz[2][i], cx[2][i + 1], h, cz[2][i + 1], true);
            face(mesh, cx[2][0], h, cz[2][0], cx[2][i + 1], h, cz[2][i + 1], cx[2][i], h, cz[2][i], true);
        }
    }

    /** 叶团：三圈六边的不规则椭球，顶亮底暗；双面生成，任何角度都是实体。 */
    /** 叶团壳：球面网格 + 叶贴图密区 UV，当实体叶底用，任何角度都是枝叶而不是灰石头。 */
    private void leafBlob(MeshPartBuilder mesh, float bx, float by, float bz,
                          float rx, float ry, float rz, int seed, int lit, int shade) {
        MeshPartBuilder lm = leaves(100000);
        final int LON = 16, LAT = 7;
        float y0 = by - ry, y1 = by + ry;
        float[][][] vs = new float[LAT + 1][LON][3];
        for (int la = 0; la <= LAT; la++) {
            double phi = ((la + .5) / (double) LAT - .5) * Math.PI;
            float cr = (float) Math.cos(phi), sy = (float) Math.sin(phi);
            for (int lo = 0; lo < LON; lo++) {
                double th = lo * Math.PI * 2 / LON + la * .17;
                float jr = .93f + ((seed >>> ((la * 7 + lo) % 31)) & 7) * .012f;
                vs[la][lo][0] = bx + (float) Math.cos(th) * cr * rx * jr * .86f;
                vs[la][lo][1] = by + sy * ry * jr * .86f;
                vs[la][lo][2] = bz + (float) Math.sin(th) * cr * rz * jr * .86f;
            }
        }
        for (int la = 0; la < LAT; la++) {
            for (int lo = 0; lo < LON; lo++) {
                int lo2 = (lo + 1) % LON;
                float[] p0 = vs[la][lo], p1 = vs[la][lo2], p2 = vs[la + 1][lo2], p3 = vs[la + 1][lo];
                float fy = (p0[1] + p2[1]) * .5f;
                tr_ = ((lit >> 16) & 255) / 255f; tg_ = ((lit >> 8) & 255) / 255f; tb_ = (lit & 255) / 255f;
                float bk = .60f + .38f * (fy - y0) / Math.max(.0001f, y1 - y0);
                tr_ *= bk; tg_ *= bk; tb_ *= bk;
                float jj = .92f + ((seed >>> ((la * 11 + lo * 5) % 31)) & 7) * .020f;
                tr_ = Math.min(1.30f, tr_ * jj);
                tg_ = Math.min(1.30f, tg_ * jj);
                tb_ = Math.min(1.30f, tb_ * jj);
                int cell = (seed + la * 3 + lo) & 3;
                float du = LCU1[cell] - LCU0[cell], dv = LCV1[cell] - LCV0[cell];
                float ju = (((seed >>> ((la * 5 + lo * 3) % 29)) & 15) - 7.5f) * .004f;
                float jv = (((seed >>> ((la * 7 + lo * 2) % 29)) & 15) - 7.5f) * .004f;
                float u0 = LCU0[cell] + du * (.40f + ju), v0 = LCV0[cell] + dv * (.36f + jv);
                float u1 = u0 + du * .20f, v1 = v0 + dv * .22f;
                float nx0 = p0[0] - bx, ny0 = p0[1] - by, nz0 = p0[2] - bz;
                float nl0 = (float) Math.sqrt(nx0 * nx0 + ny0 * ny0 + nz0 * nz0) + 1e-5f;
                nx0 /= nl0; ny0 /= nl0; nz0 /= nl0;
                tvi0.setPos(p0[0], p0[1], p0[2]).setNor(nx0, ny0, nz0).setUV(u0, v0).setCol(tr_, tg_, tb_, 1f);
                tvi1.setPos(p1[0], p1[1], p1[2]).setNor(nx0, ny0, nz0).setUV(u1, v0).setCol(tr_, tg_, tb_, 1f);
                tvi2.setPos(p2[0], p2[1], p2[2]).setNor(nx0, ny0, nz0).setUV(u1, v1).setCol(tr_, tg_, tb_, 1f);
                tvi3.setPos(p3[0], p3[1], p3[2]).setNor(nx0, ny0, nz0).setUV(u0, v1).setCol(tr_, tg_, tb_, 1f);
                lm.triangle(tvi0, tvi1, tvi2);
                lm.triangle(tvi0, tvi2, tvi3);
                lm.triangle(tvi0, tvi2, tvi1);
                lm.triangle(tvi0, tvi3, tvi2);
            }
        }
    }

    /** 针叶层：一圈半径抖动的裙边收到尖顶，下面再折一圈内裙，避免看成薄纸片。 */
    private void cone(MeshPartBuilder mesh, float x, float z, float y0, float y1, float r,
                      int n, int seed, int lit, int shade) {
        float[] vx = new float[n], vy = new float[n], vz = new float[n];
        for (int i = 0; i < n; i++) {
            double a = i * Math.PI * 2 / n + ((seed >>> (i * 3)) & 7) * .045;
            float jr = .80f + ((seed >>> (i * 2 + 5)) & 7) * .055f;
            vx[i] = x + (float) Math.cos(a) * r * jr;
            vy[i] = y0 + ((seed >>> (i * 2 + 1)) & 3) * (y1 - y0) * .06f;
            vz[i] = z + (float) Math.sin(a) * r * jr;
        }
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            mixCol(shade, lit, .30f + ((seed >>> (i * 3)) & 7) * .035f);
            face(mesh, vx[i], vy[i], vz[i], x, y1, z, vx[j], vy[j], vz[j], true);
            mixCol(shade, lit, .10f);
            face(mesh, vx[i], vy[i], vz[i], vx[j], vy[j], vz[j],
                x, y0 - (y1 - y0) * .20f, z, true);
        }
    }
    private static MeshPartBuilder.VertexInfo vertex(Vector3 p, Vector3 n) {
        return new MeshPartBuilder.VertexInfo().setPos(p).setNor(n);
    }

    private void rgb(int rgb, float shade) {
        tint.set(((rgb >> 16) & 255) / 255f * shade, ((rgb >> 8) & 255) / 255f * shade,
            (rgb & 255) / 255f * shade, 1);
    }

    private static void quad(MeshPartBuilder mesh, float x, float z, float w, float d, float y) {
        mesh.rect(x, y, z, x, y, z + d, x + w, y, z + d, x + w, y, z, 0, 1, 0);
    }

    private static void quadUV(MeshPartBuilder mesh, float x, float z, float w, float d, float y,
                               float u0, float v0, float u1, float v1) {
        MeshPartBuilder.VertexInfo c00 = new MeshPartBuilder.VertexInfo().setPos(x, y, z).setNor(0, 1, 0).setUV(u0, v0);
        MeshPartBuilder.VertexInfo c10 = new MeshPartBuilder.VertexInfo().setPos(x, y, z + d).setNor(0, 1, 0).setUV(u0, v1);
        MeshPartBuilder.VertexInfo c11 = new MeshPartBuilder.VertexInfo().setPos(x + w, y, z + d).setNor(0, 1, 0).setUV(u1, v1);
        MeshPartBuilder.VertexInfo c01 = new MeshPartBuilder.VertexInfo().setPos(x + w, y, z).setNor(0, 1, 0).setUV(u1, v0);
        mesh.rect(c00, c10, c11, c01);
    }

    /** 草叶 part 的开关：拉远或密度 0 时整块不提交，比做 alpha 剔除便宜得多。 */
    private void applyGrassVisibility(ModelInstance inst) {
        for (int n = 0; n < inst.nodes.size; n++) {
            com.badlogic.gdx.graphics.g3d.model.Node node = inst.nodes.get(n);
            for (int p = 0; p < node.parts.size; p++) {
                com.badlogic.gdx.graphics.g3d.model.NodePart part = node.parts.get(p);
                if (part.material != null && part.material.id != null && part.material.id.startsWith("grass")) {
                    int g2 = part.material.id.length() > 5 ? (part.material.id.charAt(5) - 48) : 0;
                    part.enabled = grassVisible && g2 < grassLevel;
                }
            }
        }
    }

    public static int grassRebuilds;

    /** 草几何只建一次；这里按相机圈开关草 part：远处块不画草，省 draw 与顶点变换，不重建模型、不产生分配。 */
    private void maintainGrassChunks(float gx, float gz, float vw) {
        if (keepTerrain == null || keepCols <= 0 || rbCursor >= 0) return;
        float cs = CHUNK * keepTile;
        if (cs <= 0f) return;
        int col = Math.max(0, Math.min(keepCols - 1, (int) Math.floor(gx / cs)));
        int row = Math.max(0, Math.min(keepCols - 1, (int) Math.floor(gz / cs)));
        int wantR = (int) Math.ceil(.5f * vw / cs) + 1;
        wantR = Math.max(1, Math.min(3, wantR));
        if (col == gcc && row == gcr && wantR == grassRadius) return;
        gcc = col; gcr = row; grassRadius = wantR;
        boolean on = grassVisible && !appliedFar && grassLevel > 0;
        for (int r = 0; r < keepCols; r++) for (int c = 0; c < keepCols; c++) {
            int idx = r * keepCols + c;
            if (idx >= chunks.size()) continue;
            boolean want = Math.abs(c - col) <= wantR && Math.abs(r - row) <= wantR;
            if (idx < chunkHasGrass.length) chunkHasGrass[idx] = want;
            setPartStates(chunks.get(idx), on && want);
        }
    }

    private ModelInstance waterFxInst;
    private boolean waterFxOff;
    private int waterFxCells;

    /** 水面特效层：铺在所有水域格上的一层薄片，交给 WaterShader 做菲涅尔/波纹/粼光与浅水提亮。 */
    /** 水域掩码向外扩一格：烘焙时水面权重是模糊过的，边缘会画到相邻格，薄片跟着盖过去才没有接缝。 */
    private static boolean waterNear(int[] terrain, int n, int x, int y) {
        if (terrain[y * n + x] == 5) return true;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
            int xx = clamp(x + dx, n), yy = clamp(y + dy, n);
            if (terrain[yy * n + xx] == 5) return true;
        }
        return false;
    }
    /** Wet mask on the grid VERTEX lattice: mean of the up-to-4 cells sharing it, blurred twice.
     *  This is what waters the coastline: alpha follows this field, so the surface fades to zero
     *  inside the geometry instead of being cut off along a straight cell edge. */
    private static float[] wetField(int[] terrain, int n) {
        int vn = n + 1;
        float[] a = new float[vn * vn];
        for (int y = 0; y <= n; y++) for (int x = 0; x <= n; x++) {
            float s = 0f; int c = 0;
            for (int dy = -1; dy <= 0; dy++) for (int dx = -1; dx <= 0; dx++) {
                int cx = x + dx, cy = y + dy;
                if (cx < 0 || cy < 0 || cx >= n || cy >= n) continue;
                s += terrain[cy * n + cx] == 5 ? 1f : 0f; c++;
            }
            a[y * vn + x] = c == 0 ? 0f : s / c;
        }
        float[] b = new float[vn * vn];
        for (int it = 0; it < 2; it++) {
            for (int y = 0; y <= n; y++) for (int x = 0; x <= n; x++) {
                float s = 0f; int c = 0;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int xx = x + dx, yy = y + dy;
                    if (xx < 0 || yy < 0 || xx >= vn || yy >= vn) continue;
                    s += a[yy * vn + xx]; c++;
                }
                b[y * vn + x] = s / c;
            }
            float[] tmp = a; a = b; b = tmp;
        }
        return a;
    }
    private void buildWaterFx() {
        if (keepTerrain == null || keepTile <= 0f || keepSize <= 0) return;
        waterFxCells = 0;
        int n = keepSize;
        int vn = n + 1;
        float tile = keepTile;
        float[] wet = wetField(keepTerrain, n);
        long usage = VertexAttributes.Usage.Position | VertexAttributes.Usage.ColorPacked;
        Material mat = new Material(new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA),
            ColorAttribute.createDiffuse(Color.WHITE));
        mat.id = "waterfx";
        ModelBuilder mb = new ModelBuilder();
        mb.begin();
        MeshPartBuilder p = mb.part("waterfx", GL20.GL_TRIANGLES, usage, mat);
        MeshPartBuilder.VertexInfo wvi = new MeshPartBuilder.VertexInfo();
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                // Wet cells plus one ring of dry cells: the feathered alpha needs room to reach
                // zero, otherwise the sheet still ends on a straight cell edge.
                boolean near = keepTerrain[y * n + x] == 5;
                if (!near) {
                    for (int dy = -1; dy <= 1 && !near; dy++) for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= n || yy >= n) continue;
                        if (keepTerrain[yy * n + xx] == 5) { near = true; break; }
                    }
                }
                if (!near) continue;
                float w00 = wet[y * vn + x], w10 = wet[y * vn + x + 1];
                float w11 = wet[(y + 1) * vn + x + 1], w01 = wet[(y + 1) * vn + x];
                if (w00 + w10 + w11 + w01 <= .02f) continue;
                if (keepTerrain[y * n + x] == 5) waterFxCells++;
                float yy0 = field.at(x, y) + .02f;
                float yy1 = field.at(clamp(x + 1, n), y) + .02f;
                float yy2 = field.at(clamp(x + 1, n), clamp(y + 1, n)) + .02f;
                float yy3 = field.at(x, clamp(y + 1, n)) + .02f;
                MeshPartBuilder.VertexInfo vi = wvi;
                float ax = x * tile, az = y * tile, bx = (x + 1) * tile, bz = (y + 1) * tile;
                short i0 = p.vertex(vi.setPos(ax, yy0, az).setNor(0f, 1f, 0f).setCol(1f, 1f, 1f, w00).setUV(0f, 0f));
                short i1 = p.vertex(vi.setPos(bx, yy1, az).setNor(0f, 1f, 0f).setCol(1f, 1f, 1f, w10).setUV(1f, 0f));
                short i2 = p.vertex(vi.setPos(bx, yy2, bz).setNor(0f, 1f, 0f).setCol(1f, 1f, 1f, w11).setUV(1f, 1f));
                short i3 = p.vertex(vi.setPos(ax, yy3, bz).setNor(0f, 1f, 0f).setCol(1f, 1f, 1f, w01).setUV(0f, 1f));
                p.triangle(i0, i1, i2);
                p.triangle(i0, i2, i3);
            }
        }        waterFxInst = new ModelInstance(mb.end());
        if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.log("WaterFx", "cells=" + waterFxCells + " meshes=" + waterFxInst.model.meshes.size);
    }
    void render(ModelBatch batch, Camera camera, float tile, com.badlogic.gdx.graphics.g3d.Environment environment) {
        renderFrames++;
        applyDebugHooks();
        float half = CHUNK * tile / 2;
        int vis = 0, dvis = 0, parts = 0;
        boolean far = System.getenv("FH_FAROFF") == null && camera.viewportWidth >= tile * 40f * farZoom;   // 视口宽/(40*tile)=camZoom
        if (far != appliedFar || grassVisible != lastGrassVisible) { appliedFar = far; lastGrassVisible = grassVisible; applyPartStates(); }
        Vector3 cp = camera.position;
        // 相机是斜俯视，本体在物平面外 120 单位：直接用 3D 距离会把整屏都判成"远"，细节层会被整片关掉。
        // 取视轴与地面(y=0)的交点当视点中心，只比水平距离。
        float gx = cp.x, gz = cp.z;
        if (camera.direction.y < -1e-4f) {
            float tg = -cp.y / camera.direction.y;
            gx += camera.direction.x * tg;
            gz += camera.direction.z * tg;
        }
        // 半径跟视口走：拉近自然收紧，拉远也不会把整屏判掉；detailFar 只作上限微调
        float vw = camera.viewportWidth, vh = camera.viewportHeight;
        maintainGrassChunks(gx, gz, vw);
        float radius = detRadius * (float) Math.sqrt(vw * vw + vh * vh);
        if (radius > detailFar) radius = detailFar;
        float far2 = radius * radius;
        if (waterFxInst == null && !waterFxOff && keepTerrain != null && rbCursor < 0) buildWaterFx();
        if (appliedFar && mapFarInst != null && System.getenv("FH_NOFAR_MAP") == null && !off("mapfar")) { batch.render(mapFarInst, environment); if (PARTS_STATS) parts += countParts(mapFarInst, null); vis = 64; }
        for (int i = 0; i < ((appliedFar && mapFarInst != null) || off("chunks") ? 0 : chunks.size()); i++) {
            ModelInstance chunk = chunks.get(i);
            chunk.transform.getTranslation(tmpPos).add(half, .5f, half);
            if (!camera.frustum.boundsInFrustum(tmpPos.x, tmpPos.y, tmpPos.z, half, 6f, half)) continue;
            // part 开关统一交给 applyPartStates（只在状态变化时跑一遍），这里不再逐帧遍历
                batch.render(chunk, environment); vis++; if (PARTS_STATS) parts += countParts(chunk, null);
            if (i >= detailChunks.size()) continue;
            ModelInstance det = detailChunks.get(i);
            if (det == null) continue;
            // 细节层是 5 层 alpha 叠绘、纯填充率开销：超出 detailFar 的块退回烘焙地面，
            // 远处那点草叶噪声本来也看不清 —— 这一刀专治草坪放大掉帧。
            // Distance to the chunk BOX, not its centre: with 20-cell chunks the centre test flips a
            // whole 640-unit square off while its near half is still on screen, and that hard
            // flip is exactly what reads as a square patch appearing on the ground.
            float ddx = Math.max(0f, Math.abs(tmpPos.x - gx) - half);
            float ddz = Math.max(0f, Math.abs(tmpPos.z - gz) - half);
            if (ddx * ddx + ddz * ddz > far2) continue;
            if (!appliedFar && !off("detail")) { batch.render(det, environment); dvis++; parts += countParts(det, null); }
        }
        if (appliedFar && farInst != null && System.getenv("FH_NOFAR") == null && !off("far")) { batch.render(farInst, environment); if (PARTS_STATS) parts += countParts(farInst, null); }
        if (waterFxInst != null && !waterFxOff) {
            try { if (!off("waterfx")) batch.render(waterFxInst, environment); if (PARTS_STATS) parts += countParts(waterFxInst, null); }
            catch (Throwable wt) {
                waterFxOff = true;
                if (com.badlogic.gdx.Gdx.app != null) com.badlogic.gdx.Gdx.app.error("WaterFx", "disabled after error", wt);
                waterFxInst.model.dispose(); waterFxInst = null;
            }
        }
        if (System.getenv("FH_PARTS") != null && !partsDumped && !chunks.isEmpty() && com.badlogic.gdx.Gdx.app != null) {
            partsDumped = true;
            for (int ci = 0; ci < Math.min(2, chunks.size()); ci++) {
                ModelInstance mi = chunks.get(ci);
                if (mi == null || mi.model == null) continue;
                for (int n2 = 0; n2 < mi.model.nodes.size; n2++) {
                    com.badlogic.gdx.graphics.g3d.model.Node nd = mi.model.nodes.get(n2);
                    for (int q = 0; q < nd.parts.size; q++) {
                        com.badlogic.gdx.graphics.g3d.model.NodePart pt = nd.parts.get(q);
                        com.badlogic.gdx.Gdx.app.log("Parts", "c" + ci + " node=" + nd.id
                            + " mat=" + (pt.material == null ? "null" : String.valueOf(pt.material.id))
                            + " verts=" + (pt.meshPart == null ? -1 : pt.meshPart.size)
                            + " en=" + pt.enabled);
                    }
                }
            }
        }
        lastParts = parts;
        visibleChunks = vis;
        visibleDetail = dvis;
    }

    private void applyDebugHooks() {
        String fht = System.getenv("FH_TEST");
        if (fht != null && !testApplied) {
            System.out.println("[TEST] run fht=" + fht + " chunks=" + chunks.size());
            testApplied = true;
            boolean cutGround = fht.contains("gcut");
            boolean cutGrass = fht.contains("gg");
            boolean cutShadow = fht.contains("gs");
            boolean cutProps = fht.contains("gp");
            boolean cutLeaf = fht.contains("gl");
            boolean cutCard = fht.contains("gcard");
            if (cutGround || cutGrass || cutShadow || cutProps || cutLeaf || cutCard) {
                int cutN = 0;
                for (int gi3 = 0; gi3 < chunks.size(); gi3++) {
                    ModelInstance gm3 = chunks.get(gi3);
                    if (gm3 == null) continue;
                    for (int gn3 = 0; gn3 < gm3.nodes.size; gn3++) {
                        com.badlogic.gdx.graphics.g3d.model.Node gnd3 = gm3.nodes.get(gn3);
                        for (int gp3 = 0; gp3 < gnd3.parts.size; gp3++) {
                            com.badlogic.gdx.graphics.g3d.model.NodePart gpt3 = gnd3.parts.get(gp3);
                            if (gpt3.material == null || gpt3.material.id == null || gpt3.meshPart == null || gpt3.meshPart.size == 0) continue;
                            String mid = gpt3.material.id;
                            boolean hit = (cutGround && mid.startsWith("mtl"))
                                || (cutGrass && mid.startsWith("grass"))
                                || (cutShadow && mid.startsWith("shadow"))
                                || (cutProps && mid.startsWith("props"))
                                || (cutLeaf && mid.startsWith("leaf"))
                                || (cutCard && gpt3.meshPart.id != null && gpt3.meshPart.id.startsWith("card"));
                            if (hit) { gpt3.meshPart.size = 0; cutN++; }
                        }
                    }
                }
                System.out.println("[TEST] cut parts=" + cutN + " mode=" + fht);
            }            if (fht.contains("gtex") && groundMat != null) {
                groundMat.clear();
                groundMat.set(new com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute(
                    com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute.Diffuse,
                    new com.badlogic.gdx.graphics.Color(0.46f, 0.48f, 0.31f, 1f)));
            }

        }
        if (System.getenv("FH_TINT") != null && !tinted && !chunks.isEmpty()) {
            tinted = true;
            for (int tc = 0; tc < chunks.size(); tc++) {
                ModelInstance tm = chunks.get(tc);
                if (tm == null || tm.model == null) continue;
                for (int tn = 0; tn < tm.model.nodes.size; tn++) {
                    com.badlogic.gdx.graphics.g3d.model.Node tnd = tm.model.nodes.get(tn);
                    for (int tq = 0; tq < tnd.parts.size; tq++) {
                        com.badlogic.gdx.graphics.g3d.model.NodePart tpt = tnd.parts.get(tq);
                        com.badlogic.gdx.graphics.g3d.Material tmat = tpt.material;
                        if (tmat == null || tmat.id == null) continue;
                        com.badlogic.gdx.graphics.Color tcol;
                        if (tmat.id.startsWith("props")) tcol = new com.badlogic.gdx.graphics.Color(0f, 0.85f, 0f, 1f);
                        else if (tmat.id.startsWith("leaf")) tcol = new com.badlogic.gdx.graphics.Color(0f, 0.25f, 1f, 1f);
                        else if (tmat.id.startsWith("shadow")) tcol = new com.badlogic.gdx.graphics.Color(1f, 0.95f, 0f, 1f);
                        else if (tmat.id.startsWith("grass")) tcol = new com.badlogic.gdx.graphics.Color(1f, 0f, 1f, 1f);
                        else tcol = new com.badlogic.gdx.graphics.Color(1f, 0f, 0f, 1f);
                        tmat.clear();
                        tmat.set(new com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute(com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute.Diffuse, tcol));
                    }
                }
            }
        }
    }

    private static boolean off(String key) {
        String v = System.getenv("FH_OFF");
        return v != null && v.contains(key);
    }

    private static int countParts(ModelInstance inst, String onlyMat) {
        int n = 0;
        if (inst == null || inst.model == null) return 0;
        for (int i = 0; i < inst.model.nodes.size; i++) {
            Node node = inst.model.nodes.get(i);
            for (int p = 0; p < node.parts.size; p++) {
                NodePart part = node.parts.get(p);
                if (part.enabled && part.meshPart.size > 0) n++;
            }
        }
        return n;
    }

    void dispose() {
        // 换图/重建时旧的动态水面网格必须一起销毁，否则新地图会残留旧尺寸的水面特效
        if (waterFxInst != null) { waterFxInst.model.dispose(); waterFxInst = null; }
        for (ModelInstance dc : detailChunks) if (dc != null) dc.model.dispose();
        detailChunks.clear();
        for (ModelInstance chunk : chunks) chunk.model.dispose();
        chunks.clear();
        if (farModel != null) { farModel.dispose(); farModel = null; }
        farInst = null; farBuilder = null; farPart = null;
        if (mapFarModel != null) { mapFarModel.dispose(); mapFarModel = null; }
        mapFarInst = null;
        if (ground != null) {
            ground.dispose();
            ground = null;
        }
        if (layerTex != null) {
            for (Texture t : layerTex) if (t != null) t.dispose();
            layerTex = null;
            layerMat = null;
        }
        if (leafTex != null) {
            leafTex.dispose();
            leafTex = null;
        }
    }
}