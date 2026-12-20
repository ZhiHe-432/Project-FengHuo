package com.fenghuo.core;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.Shader;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.utils.DefaultShaderProvider;
import com.badlogic.gdx.graphics.g3d.utils.RenderContext;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * 植被静态着色 + 水面特效层。
 * 树/草已彻底移除风摆顶点位移（不再保留 u_sway / u_time 相位与位移代码），
 * 只保留贴图、顶点色、受光与雾化的固定着色，外观稳定且少一组 uniform 计算。
 */
public class FoliageShaderProvider extends DefaultShaderProvider {

    private Shader waterShader;
    private Shader foliageNoTex, foliageTex;

    @Override
    public Shader getShader(Renderable renderable) {
        com.badlogic.gdx.graphics.g3d.Material mat = renderable.material;
        String id = mat == null ? null : mat.id;
        if (id != null && (id.startsWith("grass") || id.equals("leaf"))) {
            boolean tex = mat.has(TextureAttribute.Diffuse);
            if (tex) {
                if (foliageTex == null) foliageTex = new FoliageShader(true);
                return foliageTex;
            }
            if (foliageNoTex == null) foliageNoTex = new FoliageShader(false);
            return foliageNoTex;
        }
        if ("waterfx".equals(id)) {
            if (waterShader == null) waterShader = new WaterShader();
            return waterShader;
        }
        return super.getShader(renderable);
    }

    /** 开机预热：提前编译植被两套变体和水面着色器。 */
    public void prewarm() {
        long t0 = System.nanoTime();
        if (foliageNoTex == null) foliageNoTex = new FoliageShader(false);
        if (foliageTex == null) foliageTex = new FoliageShader(true);
        if (waterShader == null) waterShader = new WaterShader();
        Gdx.app.log("[Warmup]", "foliage+water shaders " + ((System.nanoTime() - t0) / 1000000L) + "ms");
    }

    /** 分步预热（启动小窗用）：0 植被无贴图 / 1 植被有贴图 / 2-3 预留 / 4 水面。 */
    public void prewarmStep(int i) {
        switch (i) {
            case 0: if (foliageNoTex == null) foliageNoTex = new FoliageShader(false); break;
            case 1: if (foliageTex == null) foliageTex = new FoliageShader(true); break;
            case 4: if (waterShader == null) waterShader = new WaterShader(); break;
            default: break;
        }
    }

    /** 水面特效层：菲涅尔 + 双波法线扰动 + 高光 + 浅水提亮（shore 存在顶点色 alpha 里）。 */
    static final class WaterShader implements Shader {
        private static float t = 0f;
        private ShaderProgram program;
        private int uProjView, uWorld, uTime, uCamPos;
        private RenderContext context;

        WaterShader() {
            String vert =
                "attribute vec3 a_position;\n" +
                "attribute vec4 a_color;\n" +
                "uniform mat4 u_projViewTrans;\n" +
                "uniform mat4 u_worldTrans;\n" +
                "varying vec3 v_world;\n" +
                "varying float v_shore;\n" +
                "void main(){\n" +
                "  vec4 w = u_worldTrans * vec4(a_position, 1.0);\n" +
                "  v_world = w.xyz;\n" +
                "  v_shore = a_color.a;\n" +
                "  gl_Position = u_projViewTrans * w;\n" +
                "}\n";
            String frag =
                "uniform float u_time;\n" +
                "uniform vec3 u_camPos;\n" +
                "uniform vec2 u_fogRange;\n" +
                "varying vec3 v_world;\n" +
                "varying float v_shore;\n" +
                "void main(){\n" +
                "  vec2 q = v_world.xz * 0.03125;\n" +
                "  float t = u_time;\n" +
                "  float a1 = q.x * 2.60 - t * 1.10;\n" +
                "  float a2 = q.y * 3.10 + t * 1.45;\n" +
                "  float a3 = (q.x + q.y) * 4.30 + t * 2.05;\n" +
                "  float a4 = q.x * 7.10 - q.y * 2.30 - t * 2.80;\n" +
                "  float lit = 0.34 * cos(a1) + 0.28 * cos(a2) + 0.22 * cos(a3) + 0.16 * cos(a4);\n" +
                "  vec2 d = vec2(2.60 * 0.078 * sin(a1) + 4.30 * 0.034 * sin(a3) + 7.10 * 0.020 * sin(a4),\n" +
                "                3.10 * 0.062 * sin(a2) + 4.30 * 0.034 * sin(a3) - 2.30 * 0.020 * sin(a4));\n" +
                "  vec3 n = normalize(vec3(-d.x, 1.0, -d.y));\n" +
                "  vec3 V = normalize(u_camPos - v_world);\n" +
                "  float fres = pow(1.0 - clamp(dot(n, V), 0.0, 1.0), 2.6);\n" +
                "  vec3 L = normalize(vec3(0.42, 0.78, 0.28));\n" +
                "  vec3 H = normalize(L + V);\n" +
                "  float spec = pow(max(dot(n, H), 0.0), 90.0);\n" +
                "  float glint = pow(max(dot(n, H), 0.0), 320.0);\n" +
                "  vec3 deep = vec3(0.075, 0.185, 0.235);\n" +
                "  vec3 sky = vec3(0.60, 0.71, 0.79);\n" +
                "  vec3 col = mix(deep, sky, clamp(fres * 0.82, 0.0, 1.0));\n" +
                "  col += vec3(0.070, 0.095, 0.105) * (lit * 2.4);\n" +
                "  col += vec3(0.80) * spec + vec3(0.55) * glint;\n" +
                "  float wet = clamp(v_shore, 0.0, 1.0);\n" +
                "  float edge = clamp((wet - 0.28) / 0.24, 0.0, 1.0) * clamp((0.74 - wet) / 0.26, 0.0, 1.0);\n" +
                "  col = mix(col, vec3(0.80, 0.87, 0.89), 0.34 * edge);\n" +
                "  float alpha = clamp(0.20 + 0.50 * fres + 0.85 * spec + 0.60 * glint, 0.06, 0.85);\n" +
                "  alpha *= smoothstep(0.04, 0.42, wet);\n" +
                "  gl_FragColor = vec4(col, alpha);\n" +
                "}\n";
            ShaderProgram.pedantic = false;
            program = new ShaderProgram(vert, frag);
            if (!program.isCompiled()) throw new GdxRuntimeException("WaterFx shader: " + program.getLog());
            uProjView = program.getUniformLocation("u_projViewTrans");
            uWorld = program.getUniformLocation("u_worldTrans");
            uTime = program.getUniformLocation("u_time");
            uCamPos = program.getUniformLocation("u_camPos");
        }

        @Override public void init() { }
        @Override public int compareTo(Shader other) { return 0; }
        @Override public boolean canRender(Renderable instance) { return true; }

        @Override public void begin(Camera camera, RenderContext context) {
            this.context = context;
            this.context.setDepthTest(GL20.GL_LEQUAL, 0f, 1f);
            this.context.setCullFace(GL20.GL_NONE);
            Gdx.gl.glEnable(GL20.GL_BLEND);
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
            program.begin();
            program.setUniformMatrix(uProjView, camera.combined);
            program.setUniformf(uCamPos, camera.position);
            t += Gdx.graphics.getDeltaTime();
            program.setUniformf(uTime, t);
        }

        @Override public void render(Renderable r) {
            program.setUniformMatrix(uWorld, r.worldTransform);
            r.meshPart.render(program);
        }

        @Override public void end() { program.end(); }
        @Override public void dispose() { program.dispose(); }
    }

    /** 树/草固定着色：无风摆位移、无时间 uniform，保留贴图 + 顶点色 + 受光 + 距离雾。 */
    static final class FoliageShader implements Shader {
        private final boolean useTex;
        private ShaderProgram program;
        private RenderContext context;
        private int uProjView, uWorld, uAlphaTest, uDiffuse, uCamPos, uFog;
        private float alphaTest = 0f;

        FoliageShader(boolean useTex) {
            this.useTex = useTex;
            String defines = useTex ? "#define USE_TEX\n#define FOG\n" : "";
            String vert = defines +
                "attribute vec3 a_position;\n" +
                "attribute vec3 a_normal;\n" +
                "attribute vec4 a_color;\n" +
                "attribute vec2 a_texCoord0;\n" +
                "uniform mat4 u_projViewTrans;\n" +
                "uniform mat4 u_worldTrans;\n" +
                "#ifdef FOG\n" +
                "uniform vec3 u_camPos;\n" +
                "uniform vec2 u_fogRange;\n" +
                "#endif\n" +
                "varying vec4 v_color;\n" +
                "varying vec2 v_uv;\n" +
                "varying vec3 v_nrm;\n" +
                "#ifdef FOG\n" +
                "varying float v_dist;\n" +
                "#endif\n" +
                "void main(){\n" +
                "  vec4 world = u_worldTrans * vec4(a_position, 1.0);\n" +
                "  v_color = a_color; v_uv = a_texCoord0; v_nrm = a_normal;\n" +
                "#ifdef FOG\n" +
                "  v_dist = length(world.xz - u_camPos.xz);\n" +
                "#endif\n" +
                "  gl_Position = u_projViewTrans * world;\n" +
                "}\n";
            String frag = defines +
                "varying vec4 v_color;\n" +
                "varying vec2 v_uv;\n" +
                "varying vec3 v_nrm;\n" +
                "#ifdef FOG\n" +
                "varying float v_dist;\n" +
                "#endif\n" +
                "#ifdef USE_TEX\n" +
                "uniform sampler2D u_diffuse;\n" +
                "#endif\n" +
                "#ifdef FOG\n" +
                "uniform vec2 u_fogRange;\n" +
                "#endif\n" +
                "uniform float u_alphaTest;\n" +
                "void main(){\n" +
                "  vec4 base = v_color;\n" +
                "#ifdef USE_TEX\n" +
                "  base *= texture2D(u_diffuse, v_uv);\n" +
                "#endif\n" +
                "  if (base.a < u_alphaTest) discard;\n" +
                "  vec3 n = normalize(v_nrm);\n" +
                "  float d = max(dot(n, normalize(vec3(0.42, 0.86, 0.30))), 0.0);\n" +
                "  vec3 col = base.rgb * (0.98 + 0.20 * d);\n" +
                "#ifdef FOG\n" +
                "  float f = smoothstep(u_fogRange.x, u_fogRange.y, v_dist);\n" +
                "  col = mix(col, vec3(0.54, 0.60, 0.64), f * 0.38);\n" +
                "#endif\n" +
                "  gl_FragColor = vec4(col, base.a);\n" +
                "}\n";
            ShaderProgram.pedantic = false;
            program = new ShaderProgram(vert, frag);
            if (!program.isCompiled()) throw new GdxRuntimeException("Foliage shader: " + program.getLog());
            uProjView = program.getUniformLocation("u_projViewTrans");
            uWorld = program.getUniformLocation("u_worldTrans");
            uAlphaTest = program.getUniformLocation("u_alphaTest");
            uDiffuse = useTex ? program.getUniformLocation("u_diffuse") : -1;
            uCamPos = useTex ? program.getUniformLocation("u_camPos") : -1;
            uFog = useTex ? program.getUniformLocation("u_fogRange") : -1;
            Gdx.app.log("[Foliage]", "compiled tex=" + useTex);
        }

        @Override public void init() { }
        @Override public int compareTo(Shader other) { return 0; }
        @Override public boolean canRender(Renderable instance) { return true; }

        @Override public void begin(Camera camera, RenderContext context) {
            this.context = context;
            this.context.setDepthTest(GL20.GL_LEQUAL, 0f, 1f);
            this.context.setCullFace(GL20.GL_BACK);
            Gdx.gl.glEnable(GL20.GL_BLEND);
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
            program.begin();
            program.setUniformMatrix(uProjView, camera.combined);
            if (uDiffuse >= 0) program.setUniformi(uDiffuse, 0);
            if (uCamPos >= 0) program.setUniformf(uCamPos, camera.position);
            if (uFog >= 0) program.setUniformf(uFog, camera.viewportWidth * .62f, camera.viewportWidth * 1.10f);
        }

        @Override public void render(Renderable r) {
            Attribute at = r.material.get(FloatAttribute.AlphaTest);
            alphaTest = at instanceof FloatAttribute ? ((FloatAttribute) at).value : 0f;
            if (uDiffuse >= 0) {
                Attribute ta = r.material.get(TextureAttribute.Diffuse);
                if (ta instanceof TextureAttribute) {
                    ((TextureAttribute) ta).textureDescription.texture.bind(0);
                }
            }
            program.setUniformMatrix(uWorld, r.worldTransform);
            program.setUniformf(uAlphaTest, alphaTest);
            r.meshPart.render(program);
        }

        @Override public void end() { program.end(); }
        @Override public void dispose() { program.dispose(); }
    }
}