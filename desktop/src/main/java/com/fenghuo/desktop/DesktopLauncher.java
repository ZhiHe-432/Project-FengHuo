package com.fenghuo.desktop;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3WindowAdapter;
import com.fenghuo.core.MainApp;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;

/**
 * Desktop entry: run this class in IDEA to start the prototype.
 *
 * 崩溃日志固定写到工程根目录，不再跟随启动时的工作目录：
 * IDEA 的 Gradle 运行配置、命令行、双击 jar 三者的工作目录各不相同，
 * 旧版用相对路径写 crash.log，日志会散落到各处甚至丢失。
 */
public class DesktopLauncher {

    /** 工程根目录下的 crash.log，启动时解析一次。 */
    private static final Path LOG_FILE = resolveLogFile();
    private static final long LOG_MAX_BYTES = 512L * 1024L;

    public static void main(String[] args) {
        teeRunLog();   // IDEA / 命令行 / 双击 jar 一律把标准输出镜像到工程根 run.log，闪退才有据可查
        System.out.println("[Boot] cwd=" + System.getProperty("user.dir")
            + " log=" + LOG_FILE
             + " java=" + System.getProperty("java.version"));
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> dumpCrash("uncaught:" + t.getName(), e));
        // 正常关窗、Ctrl+C、System.exit 都会触发；进程被强杀时不会触发。
        // 日志里若缺少这一行，即可确认是外部强杀，而不是程序异常退出。
        Runtime.getRuntime().addShutdownHook(new Thread(() -> append("stage=shutdown jvm-exit")));
        try {
            Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
            // 全屏时输入事件按物理像素上报，UI 却按逻辑像素换算，会整体错位；统一到物理像素口径。
            cfg.setHdpiMode(com.badlogic.gdx.graphics.glutils.HdpiMode.Pixels);
            // 画面全部先渲进离屏 FBO，再整屏 blit 一次；默认帧缓冲的 MSAA 只抗那一个全屏四边形的边，
            // 等于白付 4 倍带宽。这里关掉采样，抗锯齿交给 FBO 分辨率本身。
            cfg.setBackBufferConfig(8, 8, 8, 8, 16, 0, 0);
            cfg.setTitle("Fenghuo Shanhe RTS Prototype");
            String snapEnv = System.getenv("FH_SNAP");
            boolean snapBoot = snapEnv != null && "boot".equals(System.getenv("FH_SNAP_SCREEN"));
            if (snapBoot) {
                // 启动小窗出图：480×300 不可见无边框窗口
                cfg.setWindowedMode(480, 300);
                cfg.setInitialVisible(false);
                cfg.setResizable(false);
                cfg.setDecorated(false);
                cfg.setBackBufferConfig(8, 8, 8, 8, 16, 0, 0);
            } else if (snapEnv != null) {
                // 出图模式：开一个不可见的离屏窗口，不抢焦点、不切分辨率，出完图即退出
                int ww = 1700, wh = 1070;
                String e1 = System.getenv("FH_SNAP_W"), e2 = System.getenv("FH_SNAP_H");
                if (e1 != null && !e1.isEmpty()) { try { ww = Integer.parseInt(e1); } catch (Throwable ignored) {} }
                if (e2 != null && !e2.isEmpty()) { try { wh = Integer.parseInt(e2); } catch (Throwable ignored) {} }
                cfg.setWindowedMode(ww, wh);
                cfg.setInitialVisible(false);
                cfg.setResizable(false);
                // 出图不要 MSAA：4x 多重采样缓冲直接 readPixels 会读出未解析样本，整屏烧出横向亮带
                cfg.setBackBufferConfig(8, 8, 8, 8, 16, 0, 0);
            } else if (System.getenv("FH_WINDOWED") != null) {
                int ww = 1280, wh = 720;
                String e1 = System.getenv("FH_WIN_W"), e2 = System.getenv("FH_WIN_H");
                if (e1 != null && !e1.isEmpty()) { try { ww = Integer.parseInt(e1); } catch (Throwable ignored) {} }
                if (e2 != null && !e2.isEmpty()) { try { wh = Integer.parseInt(e2); } catch (Throwable ignored) {} }
                cfg.setWindowedMode(ww, wh);
                cfg.setResizable(true);
            } else {
                // 正式启动：先出 480×300 无边框置顶可拖的启动小窗；就绪后由 MainApp 切全屏进主界面
                cfg.setWindowedMode(480, 300);
                cfg.setDecorated(false);
                cfg.setResizable(false);
                cfg.setWindowListener(new Lwjgl3WindowAdapter() {
                    @Override public void created(Lwjgl3Window window) {
                        long h = window.getWindowHandle();
                        GLFW.glfwSetWindowAttrib(h, GLFW.GLFW_FLOATING, GLFW.GLFW_TRUE);
                        long mon = GLFW.glfwGetPrimaryMonitor();
                        if (mon != 0L) {
                            try (MemoryStack stack = MemoryStack.stackPush()) {
                                var px = stack.mallocInt(1); var py = stack.mallocInt(1);
                                var pw = stack.mallocInt(1); var ph = stack.mallocInt(1);
                                GLFW.glfwGetMonitorWorkarea(mon, px, py, pw, ph);
                                if (pw.get(0) > 0 && ph.get(0) > 0) {
                                    GLFW.glfwSetWindowPos(h, px.get(0) + (pw.get(0) - 480) / 2, py.get(0) + (ph.get(0) - 300) / 2);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                    @Override public boolean closeRequested() {
                        // 加载阶段拦关闭：只能点小窗里的「退出」或等它自己切全屏
                        return !"1".equals(System.getProperty("fh.boot.locked"));
                    }
                });
            }
            // 独显下不锁帧会跑到 140+，笔记本上白耗电发热，还放大每帧分配的 GC 压力；锁 60 稳帧
            if (System.getenv("FH_SNAP") == null) { cfg.useVsync(true); cfg.setForegroundFPS(90); }
            new Lwjgl3Application(new MainApp(), cfg);
            // libGDX 的 exit() 只把 running 置 false：主循环结束、dispose 跑完后，
            // JVM 仍要等所有非守护线程自然结束，任何后台线程卡住都会留下「窗口没了、进程还在」。
            // 这里显式收尾，保证退出一定落地。
            System.exit(0);
        } catch (Throwable t) {
            dumpCrash("startup", t);
            if (t instanceof RuntimeException) throw (RuntimeException) t;
            throw new RuntimeException(t);
        }
    }

    /** 从 class 所在位置向上找 settings.gradle / gradlew，命中的第一个目录即工程根。 */
    private static Path resolveLogFile() {
        try {
            Path p = Paths.get(DesktopLauncher.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
            Path cur = Files.isDirectory(p) ? p : p.getParent();
            for (int i = 0; i < 10 && cur != null; i++) {
                if (Files.exists(cur.resolve("settings.gradle"))
                    || Files.exists(cur.resolve("gradlew.bat"))
                    || Files.exists(cur.resolve("gradlew"))) {
                    return cur.resolve("crash.log");
                }
                cur = cur.getParent();
            }
        } catch (Throwable ignored) {
        }
        return Paths.get(System.getProperty("user.dir", "."), "crash.log").toAbsolutePath();
    }

    /** 运行日志：和 crash.log 同目录的 run.log，超 8MB 轮换一份 run.old.log。 */
    private static final Path RUN_LOG = LOG_FILE.resolveSibling("run.log");
    private static final long RUN_LOG_MAX = 8L * 1024L * 1024L;

    /** 把 System.out/err 同时写进 run.log。崩溃、卡顿时的 STAT 都在里面，IDEA 控制台关了也不丢。 */
    private static void teeRunLog() {
        if (System.getenv("FH_NORUNLOG") != null) return;
        try {
            if (Files.exists(RUN_LOG) && Files.size(RUN_LOG) > RUN_LOG_MAX) {
                Files.move(RUN_LOG, RUN_LOG.resolveSibling("run.old.log"),
                    StandardCopyOption.REPLACE_EXISTING);
            }
            java.io.OutputStream fo = new java.io.FileOutputStream(RUN_LOG.toFile(), true);
            System.setOut(new java.io.PrintStream(new Tee(System.out, fo), true, "UTF-8"));
            System.setErr(new java.io.PrintStream(new Tee(System.err, fo), true, "UTF-8"));
        } catch (Throwable ignored) {
        }
    }

    /** 双写流：控制台照旧，同时落盘。 */
    private static final class Tee extends java.io.OutputStream {
        private final java.io.OutputStream a, b;
        Tee(java.io.OutputStream a, java.io.OutputStream b) { this.a = a; this.b = b; }
        @Override public void write(int c) throws java.io.IOException { a.write(c); b.write(c); }
        @Override public void write(byte[] buf, int off, int len) throws java.io.IOException {
            a.write(buf, off, len); b.write(buf, off, len);
        }
        @Override public void flush() throws java.io.IOException { a.flush(); b.flush(); }
    }

    private static void dumpCrash(String stage, Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            append("stage=" + stage + System.lineSeparator() + sw);
            System.err.println(sw);
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void append(String body) {
        try {
            boolean fresh = !Files.exists(LOG_FILE) || Files.size(LOG_FILE) > LOG_MAX_BYTES;
            String entry = "[" + LocalDateTime.now() + "] " + body + System.lineSeparator();
            Files.write(LOG_FILE, entry.getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE,
                fresh ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND);
        } catch (Throwable ignored) {
        }
    }
}
