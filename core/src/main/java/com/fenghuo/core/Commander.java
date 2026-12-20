package com.fenghuo.core;

/**
 * 指挥官系统（三层继承）。
 *
 * 第一层：Commander —— 只放"数据 + 加成计算"，不碰音频、不碰渲染。
 * 第二层：FactionCommander —— 阵营子类，负责本阵营的语言、头像、解锁口径。
 * 第三层：具体指挥官子类 —— 每个人自己的姓名/职位/军衔/加成。
 *
 * 约定：
 * 1) 语音资源命名固定 <事件>_<语言>（online_zh / online_en），加一条播报只补文件，不改 if 分支。
 * 2) 语言跟着指挥官走，不跟界面语言走；缺该语言音频时退回中文，绝不拿错误语音顶替。
 * 3) 默认指挥官零加成：没选人时用 zero()，不改任何单位数值。
 * 4) 每个备战编队（plan slot）各挂一名指挥官，见 SQUAD[side][slot]。
 */
public class Commander {

    /** 加成骰子：负值就是削弱，用来做平衡，不做"只加不减"。 */
    public static final int HP = 0, DMG = 1, ARMOR = 2, SPEED = 3, RATE = 4, COST = 5, MODS = 6;

    /** 第三指挥官阵营槽：日军（0 华夏 / 1 美军 / 2 日军）。 */
    public static final int JAPAN = 2;

    public final int side;
    public final String key;
    public final String nameKey;
    public final String rankKey;
    public final String traitKey;
    /** 阵营文案 key：UI 抬头/图鉴用（华夏战区 / U.S. FORCE） */
    public final String factionKey;
    public final String lang;
    public final String portrait;
    public final int unlockRank;
    public final String unlockCampaign;
    public final String unlockEvent;
    public final float[] mods = new float[MODS];

    Commander(int side, String key, String nameKey, String rankKey, String traitKey,
              String lang, String portrait, int unlockRank, String unlockCampaign, String unlockEvent,
              float hp, float dmg, float armor, float speed, float rate, float cost) {
        this.side = side;
        this.key = key;
        this.nameKey = nameKey;
        this.rankKey = rankKey;
        this.traitKey = traitKey;
        this.factionKey = side == Sim.E ? "cmd.faction.en" : (side == JAPAN ? "cmd.faction.jp" : "cmd.faction.zh");
        this.lang = lang;
        this.portrait = portrait;
        this.unlockRank = unlockRank;
        this.unlockCampaign = unlockCampaign == null ? "" : unlockCampaign;
        this.unlockEvent = unlockEvent == null ? "" : unlockEvent;
        mods[HP] = hp; mods[DMG] = dmg; mods[ARMOR] = armor;
        mods[SPEED] = speed; mods[RATE] = rate; mods[COST] = cost;
    }

    /** 事件 → 语音 key。ev 形如 online / unitready / upgdone。 */
    public String voiceKey(String ev) { return ev + "_" + lang; }

    public boolean isZero() { return "cmd.none".equals(key); }

    // ---------------------------------------------------------------- 第二层：阵营子类
    public static abstract class FactionCommander extends Commander {
        FactionCommander(int side, String key, String nameKey, String rankKey, String traitKey,
                         String lang, String portrait, int unlockRank, String unlockCampaign, String unlockEvent,
                         float hp, float dmg, float armor, float speed, float rate, float cost) {
            super(side, key, nameKey, rankKey, traitKey, lang, portrait, unlockRank, unlockCampaign, unlockEvent,
                  hp, dmg, armor, speed, rate, cost);
        }
    }

    // ---------------------------------------------------------------- 第三层：具体指挥官
    /** 默认指挥官：零加成，没解锁任何人也能开打。 */
    public static class NoneCmd extends FactionCommander {
        NoneCmd(int side, String lang, String portrait) {
            super(side, "cmd.none", "cmd.name.none", "cmd.rank.none", "cmd.trait.none",
                  lang, portrait, 0, "", "", 0, 0, 0, 0, 0, 0);
        }
    }

    // 华夏战区（本轮仅保留 1 名中国指挥官）
    public static class CmdrIronRain extends FactionCommander {
        public CmdrIronRain() {
            super(Sim.P, "zh_ironrain", "cmd.name.zh_ironrain", "cmd.rank.zh_ironrain", "cmd.trait.zh_ironrain",
                  "zh", "images/ui/arccmd0.png", 0, "", "",
                  0f, .08f, 0f, -.04f, .06f, .04f);
        }
    }

    // 美军（本轮仅保留 1 名女指挥官，英文语音 / 独立加成）
    public static class CmdrValkyrie extends FactionCommander {
        public CmdrValkyrie() {
            super(Sim.E, "us_valkyrie", "cmd.name.us_valkyrie", "cmd.rank.us_valkyrie", "cmd.trait.us_valkyrie",
                  "en", "images/ui/arccmd5.png", 0, "", "",
                  -.04f, .07f, 0f, .09f, .06f, .05f);
        }
    }

    // 日军（本轮开放：1 名大佐指挥官，日语语音 / 独立加成）
    public static class CmdrTodo extends FactionCommander {
        public CmdrTodo() {
            super(JAPAN, "jp_todo", "cmd.name.jp_todo", "cmd.rank.jp_todo", "cmd.trait.jp_todo",
                  "jp", "images/ui/arccmd6.png", 0, "", "",
                  -.03f, .09f, 0f, .05f, .04f, .04f);
        }
    }

    // ---------------------------------------------------------------- 名录
    public static final java.util.List<Commander> ALL = new java.util.ArrayList<>();
    public static final NoneCmd NONE_ZH = new NoneCmd(Sim.P, "zh", "images/hud/cmd_zh.png");
    public static final NoneCmd NONE_EN = new NoneCmd(Sim.E, "en", "images/hud/cmd_en.png");
    public static final NoneCmd NONE_JP = new NoneCmd(JAPAN, "jp", "images/ui/arccmd6.png");

    static {
        ALL.add(NONE_ZH);
        ALL.add(new CmdrIronRain());
        ALL.add(NONE_EN);
        ALL.add(new CmdrValkyrie());
        ALL.add(NONE_JP);
        ALL.add(new CmdrTodo());
    }

    public static Commander byKey(String key) {
        if (key == null || key.isEmpty()) return null;
        for (Commander c : ALL) if (c.key.equals(key)) return c;
        return null;
    }

    /** 某阵营可选名录（含默认）。 */
    public static java.util.List<Commander> roster(int side) {
        int cs = campOfFaction(side);
        java.util.ArrayList<Commander> out = new java.util.ArrayList<>();
        for (Commander c : ALL) if (c.side == cs) out.add(c);
        return out;
    }

    // ---------------------------------------------------------------- 编队挂载
    /** 每个阵营 9 个编队槽位各挂一名；默认全挂"零加成"指挥官。0 华夏 / 1 美军 / 2 日军。 */
    public static final Commander[][] SQUAD = new Commander[3][9];

    static { for (int s = 0; s < 3; s++) for (int i = 0; i < 9; i++) SQUAD[s][i] = fallbackFor(s); }

    private static Commander fallbackFor(int camp) {
        return camp == Sim.E ? NONE_EN : (camp == JAPAN ? NONE_JP : NONE_ZH);
    }

    /** 顶层阵营号（0 中国 / 2 日本 / 3 美国 / 4 苏联）→ 指挥官阵营槽（0 华夏 / 1 美军 / 2 日军）。 */
    public static int campOfFaction(int faction) {
        if (faction == CampaignRoster.USA || faction == Sim.E) return Sim.E;
        if (faction == CampaignRoster.JAPAN || faction == JAPAN) return JAPAN;
        return Sim.P;
    }

    public static void setSquad(int side, int slot, Commander c) {
        int camp = campOfFaction(side);
        if (slot < 0 || slot > 8) return;
        Commander fallback = fallbackFor(camp);
        Commander pick = c;
        if (pick != null && pick.isZero()) pick = null;
        if (pick != null && campOf(pick) != camp) pick = null;
        SQUAD[camp][slot] = pick == null ? fallback : pick;
    }

    private static int campOf(Commander c) {
        if (c == null) return Sim.P;
        return c.side == Sim.E ? Sim.E : (c.side == JAPAN ? JAPAN : Sim.P);
    }

    /** 说话的人 = 该阵营第 1 编队的指挥官；第 1 编队没人就退默认。 */
    public static Commander of(int side) {
        int camp = campOfFaction(side);
        Commander c = SQUAD[camp][0];
        return c == null ? fallbackFor(camp) : c;
    }

    /** 玩家当前所选阵营（用于把 P 侧单位映射到玩家真正携带的指挥官）。 */
    public static int playerCamp = Sim.P;
    public static void setPlayerFaction(int faction) {
        playerCamp = campOfFaction(faction);
    }
    /** 出战开局时绑定玩家实际携带的随行副官：允许跨阵营携带，全军 9 个槽位统一生效。 */
    public static void setActiveCommander(Commander c) {
        int camp = playerCamp;
        Commander pick = c;
        if (pick == null || pick.isZero()) pick = fallbackFor(camp);
        for (int i = 0; i < 9; i++) SQUAD[camp][i] = pick;
    }
    private static Commander squadAt(int entitySide, int slot) {
        if (entitySide != Sim.P) return null;
        // 本轮每阵营只保留 1 名指挥官：随行指挥官（槽位 0）作为全军默认指挥官，
        // 某槽位仍为空缺时回退到随行，避免只有步兵吃到加成、装甲/空军没加成。
        Commander c = SQUAD[playerCamp][slot];
        if (c == null || c.isZero()) c = SQUAD[playerCamp][0];
        return c;
    }

    // ---------------------------------------------------------------- 单位加成
    /** role → 编队槽位，编号与 MainApp.SLOT_ORDER 一致：0步兵 1炮兵 2特种 3装甲车 4坦克 5直升机 6战斗机 7轰炸机 8舰船。 */
    public static int slotOfRole(String role) {
        if (role == null) return 0;
        switch (role) {
            case "inf": case "infantry": case "rifle": return 0;
            case "arty": case "artillery": return 1;
            case "spec": case "special": return 2;
            case "afv": case "recon": return 3;
            case "tank": return 4;
            case "heli": case "rotor": return 5;
            case "fighter": case "air": return 6;
            case "bomber": return 7;
            case "ship": case "naval": return 8;
            default: return 0;
        }
    }

    /** 按型号取单价（UI 只持有型号字符串时用）。 */
    public static int priceOfType(int side, String type) {
        return priceOf(side, Model.UNITS.get(type));
    }
    /** 单位单价（含本编队指挥官的 COST 加成）：四舍五入、最低 1。 */
    public static int priceOf(int side, Model.UnitDef d) {
        if (d == null) return 0;
        float mul = 1f;
        Commander c = squadAt(side, slotOfRole(d.role));
        if (c != null && !c.isZero()) mul = 1f + c.mods[COST];
        return Math.max(1, Math.round(d.cost * mul));
    }
    /** 军衔对全军的微幅加成：每级 +1%，1 级为 0、10 级 +9%（与指挥官自身加成叠乘，不做加减）。 */
    public static int rankPct() { return Math.max(0, Math.min(9, rank - 1)); }
    public static float rankMul() { return 1f + rankPct() * 0.01f; }

    /** 出生即结算：军衔加成与编队指挥官加成叠乘，只改数值，不新增每帧开销。 */
    public static void applyToUnit(Model.Unit u) {
        if (u == null) return;
        Model.UnitDef d = Model.UNITS.get(u.type);
        if (d == null) return;
        Commander c = squadAt(u.side, slotOfRole(d.role));
        float hpMul = rankMul();
        float dmgMul = rankMul();
        if (c != null && !c.isZero()) {
            hpMul *= 1f + c.mods[HP];
            dmgMul *= 1f + c.mods[DMG];
            if (c.mods[ARMOR] != 0f) u.armor *= 1f + c.mods[ARMOR];
            if (c.mods[SPEED] != 0f) u.speed *= 1f + c.mods[SPEED];
            if (c.mods[RATE] != 0f) u.interval = Math.max(.05, u.interval / (1f + c.mods[RATE]));
        }
        if (hpMul != 1f) { u.maxHp *= hpMul; u.hp = u.maxHp; }
        if (dmgMul != 1f) u.dmg *= dmgMul;
    }

    // ---------------------------------------------------------------- 解锁与存档
    public static int rank = 1;
    public static int merit = 0;
    private static final java.util.HashSet<String> CAMPAIGNS = new java.util.HashSet<>();
    private static final java.util.HashSet<String> EVENTS = new java.util.HashSet<>();
    private static final java.util.HashSet<String> GRANTS = new java.util.HashSet<>();

    public static boolean unlocked(Commander c) {
        if (c == null) return false;
        if ("cmd.none".equals(c.key)) return true;
        if (GRANTS.contains(c.key)) return true;
        if (c.unlockRank > 0 && rank < c.unlockRank) return false;
        if (!c.unlockCampaign.isEmpty() && !CAMPAIGNS.contains(c.unlockCampaign)) return false;
        if (!c.unlockEvent.isEmpty() && !EVENTS.contains(c.unlockEvent)) return false;
        return true;
    }

    public static void noteRank(int r) { rank = Math.max(rank, r); }
    public static void noteCampaignClear(String id) { if (id != null && !id.isEmpty()) CAMPAIGNS.add(id); }
    public static void noteEvent(String id) { if (id != null && !id.isEmpty()) EVENTS.add(id); }
    public static void grant(String key) { if (key != null && !key.isEmpty()) GRANTS.add(key); }

    public static void loadFrom(java.util.Properties p, int side) {
        try {
            rank = Math.max(1, Math.min(10, Integer.parseInt(p.getProperty("cmdr.rank", "1"))));
            merit = Math.max(0, Integer.parseInt(p.getProperty("cmdr.merit", "0")));
            CAMPAIGNS.clear(); EVENTS.clear(); GRANTS.clear();
            String camp = p.getProperty("cmdr.campaigns", "");
            if (!camp.isEmpty()) for (String s : camp.split(",")) if (!s.isEmpty()) CAMPAIGNS.add(s);
            String ev = p.getProperty("cmdr.events", "");
            if (!ev.isEmpty()) for (String s : ev.split(",")) if (!s.isEmpty()) EVENTS.add(s);
            String gr = p.getProperty("cmdr.grants", "");
            if (!gr.isEmpty()) for (String s : gr.split(",")) if (!s.isEmpty()) GRANTS.add(s);
            for (int c = 0; c < 3; c++) {
                String k = p.getProperty("cmdr.camp" + c, "");
                Commander cc = byKey(k);
                if (k.isEmpty()) SQUAD[c][0] = fallbackFor(c);
                else setSquad(c, 0, cc != null && unlocked(cc) ? cc : null);
            }
            int cs = campOfFaction(side);
            for (int i = 0; i < 9; i++) {
                String key = "plan.f" + side + "." + i + ".cmdr";
                if (!p.containsKey(key) && i == 0) continue;
                String k = p.getProperty(key, "");
                Commander c = byKey(k);
                setSquad(cs, i, c != null && unlocked(c) ? c : null);
            }
        } catch (NumberFormatException ignored) { }
    }

    public static void storeTo(java.util.Properties p, int side) {
        p.setProperty("cmdr.rank", String.valueOf(rank));
        p.setProperty("cmdr.merit", String.valueOf(merit));
        StringBuilder cb = new StringBuilder(), eb = new StringBuilder(), gb = new StringBuilder();
        for (String s : CAMPAIGNS) cb.append(cb.length() == 0 ? "" : ",").append(s);
        for (String s : EVENTS) eb.append(eb.length() == 0 ? "" : ",").append(s);
        for (String s : GRANTS) gb.append(gb.length() == 0 ? "" : ",").append(s);
        p.setProperty("cmdr.campaigns", cb.toString());
        p.setProperty("cmdr.events", eb.toString());
        p.setProperty("cmdr.grants", gb.toString());
        for (int c = 0; c < 3; c++) {
            Commander cc = SQUAD[c][0];
            p.setProperty("cmdr.camp" + c, cc == null || cc.isZero() || campOf(cc) != c ? "" : cc.key);
        }
        int cs = campOfFaction(side);
        for (int i = 0; i < 9; i++) {
            Commander c = SQUAD[cs][i];
            p.setProperty("plan.f" + side + "." + i + ".cmdr", c == null || campOf(c) != cs ? "" : c.key);
        }
    }

    /** 切换编队指挥官：在可选名录里跳到下一名（UI 单击轮换用）。 */
    public static Commander cycle(int side, int slot, boolean back) {
        int cs = campOfFaction(side);
        java.util.ArrayList<Commander> ok = new java.util.ArrayList<>();
        for (Commander c : roster(cs)) if (unlocked(c)) ok.add(c);
        if (ok.isEmpty()) return null;
        Commander cur = SQUAD[cs][slot];
        int idx = 0;
        for (int i = 0; i < ok.size(); i++) if (ok.get(i) == cur) idx = i;
        idx = (idx + (back ? ok.size() - 1 : 1)) % ok.size();
        Commander nx = ok.get(idx);
        setSquad(cs, slot, nx);
        return nx;
    }

    /** 图鉴名录：{side, key, nameKey}；默认“无加成”不入图鉴，未开放的阵营也列出来说明锁态。 */
    public static String[][] codexTable() {
        int n = 0;
        for (Commander c : ALL) if (!c.isZero()) n++;
        String[][] rows = new String[n][];
        int i = 0;
        for (Commander c : ALL) {
            if (c.isZero()) continue;
            rows[i++] = new String[]{String.valueOf(c.side), c.key, c.nameKey};
        }
        return rows;
    }

    /** 军功入账：每 3 点军功升 1 级，10 级封顶；胜 2 点、负 1 点由主程序结算。 */
    public static void addMerit(int m) {
        if (m <= 0) return;
        merit += m;
        rank = Math.max(1, Math.min(10, 1 + merit / 3));
    }
    /** 加成摘要给 UI/图鉴用，例如 "伤害+8% 射速+6% 成本+4%"。 */
    public String modText() {
        if (isZero()) return "";
        StringBuilder b = new StringBuilder();
        String[] names = {"血量", "伤害", "装甲", "机动", "射速", "成本"};
        for (int i = 0; i < MODS; i++) {
            if (mods[i] == 0f) continue;
            if (b.length() > 0) b.append("  ");
            b.append(names[i]).append(mods[i] > 0 ? "+" : "").append(Math.round(mods[i] * 100f)).append('%');
        }
        return b.toString();
    }
}
