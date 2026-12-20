package com.fenghuo.core;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 界面文案加载：统一从 UTF-8 的 strings.properties 读取。
 * 源码本身不写中文，避免不同系统默认编码（GBK/UTF-8）导致乱码。
 */
public final class Lang {

    private static final Properties P = new Properties();

    private Lang() {
    }

    public static void load() {
        try (InputStream in = Lang.class.getResourceAsStream("/strings.properties")) {
            if (in != null) {
                P.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    public static String get(String key) {
        String v = P.getProperty(key);
        return v == null ? key : v;
    }

    public static String fmt(String key, Object... args) {
        String s = get(key);
        for (int i = 0; i < args.length; i++) {
            s = s.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return s;
    }

    /** 所有文案拼接，供字体烘焙子集使用。 */
    public static String allText() {
        StringBuilder sb = new StringBuilder();
        for (Object o : P.values()) sb.append(String.valueOf(o));
        return sb.toString();
    }
}
