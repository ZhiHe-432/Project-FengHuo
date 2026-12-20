package com.fenghuo.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 JSON 解析（纯 JDK，零依赖），供 core 读取 core/maps/*.fhmap 使用。
 * 对象 → LinkedHashMap，数组 → ArrayList，数字 → Long/Double，另有 String/Boolean/null。
 */
public final class JsonLite {

    private final String s;
    private int i;

    private JsonLite(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        JsonLite p = new JsonLite(text);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i != p.s.length()) {
            throw new IllegalArgumentException("JSON 末尾有多余字符 @" + p.i);
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    public static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    public static int integer(Object o, int def) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o instanceof String) {
            try { return (int) Math.round(Double.parseDouble(((String) o).trim())); }
            catch (Exception e) { return def; }
        }
        return def;
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\uFEFF') i++;
            else break;
        }
    }

    private Object value() {
        ws();
        if (i >= s.length()) throw new IllegalArgumentException("JSON 意外结束");
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (c == 't') { expect("true"); return Boolean.TRUE; }
        if (c == 'f') { expect("false"); return Boolean.FALSE; }
        if (c == 'n') { expect("null"); return null; }
        return number();
    }

    private void expect(String lit) {
        if (!s.startsWith(lit, i)) throw new IllegalArgumentException("JSON 期望 " + lit + " @" + i);
        i += lit.length();
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("JSON 缺少键 @" + i);
            String k = string();
            ws();
            if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException("JSON 缺少 : @" + i);
            i++;
            Object v = value();
            m.put(k, v);
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("JSON 对象未闭合");
            char c = s.charAt(i++);
            if (c == ',') continue;
            if (c == '}') return m;
            throw new IllegalArgumentException("JSON 期望 , 或 } @" + (i - 1));
        }
    }

    private List<Object> array() {
        List<Object> a = new ArrayList<>();
        i++;
        ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return a; }
        while (true) {
            a.add(value());
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("JSON 数组未闭合");
            char c = s.charAt(i++);
            if (c == ',') continue;
            if (c == ']') return a;
            throw new IllegalArgumentException("JSON 期望 , 或 ] @" + (i - 1));
        }
    }

    private String string() {
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return sb.toString();
            if (c == '\\') {
                if (i >= s.length()) throw new IllegalArgumentException("JSON 转义不完整");
                char n = s.charAt(i++);
                switch (n) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new IllegalArgumentException("JSON Unicode 转义不完整");
                        try { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); }
                        catch (Exception e) { throw new IllegalArgumentException("JSON Unicode 转义非法"); }
                        i += 4;
                        break;
                    default: throw new IllegalArgumentException("JSON 未知转义 \\" + n);
                }
            } else {
                sb.append(c);
            }
        }
        throw new IllegalArgumentException("JSON 字符串未闭合");
    }

    private Number number() {
        int start = i;
        if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        boolean dot = false;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') i++;
            else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') { dot = true; i++; }
            else break;
        }
        if (start == i) throw new IllegalArgumentException("JSON 非法字符 '" + s.charAt(start) + "' @" + start);
        String tok = s.substring(start, i);
        try {
            if (!dot) return Long.parseLong(tok);
            return Double.parseDouble(tok);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("JSON 非法数字 " + tok + " @" + start);
        }
    }
}