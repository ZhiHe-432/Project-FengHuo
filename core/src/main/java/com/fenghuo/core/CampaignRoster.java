package com.fenghuo.core;

import java.util.Map;

final class CampaignRoster {
    static final int JAPAN=2, USA=3, SOVIET=4, AUXILIARY=5, EUROPE=6;
    static final String[] NAMES={"codex.side.kmt","codex.side.pla","faction.japan","faction.usa",
        "faction.soviet","faction.auxiliary","faction.europe"};
    private CampaignRoster() {}

    static void addTo(Map<String,Model.UnitDef> units) {
        ground(units,"jp_infantry",JAPAN,1,"inf",100,1,55,1,"rifle",1.5,9,.8,"");
        ground(units,"jp_type92",JAPAN,1,"arty",90,1,95,2,"mortar",4.8,55,2.5,"jp_type92");
        ground(units,"jp_hago",JAPAN,2,"tank",250,2,150,3,"cannon",5.0,26,1.6,"jp_hago");
        ground(units,"jp_type94",JAPAN,2,"afv",150,1,100,1,"mg_light",0.9,7,1.3,"jp_type94");
        ground(units,"jp_type95",JAPAN,2,"afv",190,2,130,2,"mg_light",0.9,7,1.4,"jp_type95");
        ground(units,"jp_chiha",JAPAN,3,"tank",360,2,200,4,"cannon",5.4,30,1.7,"jp_chiha");
        ground(units,"jp_gunboat",JAPAN,1,"ship",220,3,180,3,"cannon",6.6,22,1.8,"jp_gunboat");
        ship(units,"jp_hayabusa",JAPAN,1,150,2,160,2,1.60,"torpedo",5.0,55,3.0,"");
        ship(units,"jp_kagero",JAPAN,2,520,3,430,5,1.48,"naval_destroyer",10.5,36,1.35,"");
        ship(units,"jp_takao",JAPAN,2,780,4,620,7,1.30,"naval_cruiser",13.5,45,1.75,"");
        ship(units,"jp_nagato",JAPAN,2,1150,4,780,9,0.98,"naval_heavy",16.0,78,2.8,"");
        ship(units,"jp_yamato",JAPAN,3,2000,4,1250,12,0.82,"naval_heavy",18.0,130,3.2,"");
        ship(units,"jp_akagi",JAPAN,3,1300,3,1150,11,1.15,"carrier_air",13.5,72,3.8,"");
        flight(units,"jp_ki15",JAPAN,2,"recon","mg","jp_ki15",5,6,8,2,2,7);
        flight(units,"jp_ki76",JAPAN,2,"recon","mg","jp_ki76",6,7,9,1,1,8);
        flight(units,"jp_a6m2",JAPAN,3,"fighter","mg","jp_a6m2",7,7,9,5,6,9);
        flight(units,"jp_ki43",JAPAN,3,"fighter","mg","jp_ki43",6,6,9,5,5,8);
        flight(units,"jp_b5n",JAPAN,4,"bomber","bomb","jp_b5n",6,4,3,6,8,7);
        flight(units,"jp_d3a",JAPAN,4,"bomber","bomb","jp_d3a",5,5,4,5,8,6);
        flight(units,"jp_ki30",JAPAN,4,"bomber","bomb","jp_ki30",6,5,5,3,7,6);

        ground(units,"us_infantry",USA,1,"inf",110,1,70,1,"rifle",1.5,9,.8,"");
        ground(units,"us_m2",USA,1,"arty",95,1,105,2,"mortar",5,62,2.4,"us_m2");
        ground(units,"us_m3a3",USA,2,"tank",260,2,160,3,"cannon",5.2,28,1.6,"us_m3a3");
        ground(units,"us_m8",USA,2,"afv",210,2,145,2,"cannon",3.4,20,1.4,"us_m8");
        ground(units,"us_m4a3",USA,3,"tank",420,3,280,5,"cannon",6.0,40,2,"kmt_sherman");
        ground(units,"us_pt",USA,1,"ship",180,3,170,3,"torpedo",4.8,70,3.5,"us_pt");
        ship(units,"us_sc497",USA,1,260,2,170,3,1.38,"cannon",7.2,18,1.2,"");
        ship(units,"us_fletcher",USA,2,560,3,440,5,1.45,"naval_destroyer",10.5,36,1.3,"");
        ship(units,"us_cleveland",USA,2,800,4,620,7,1.30,"naval_cruiser",13.0,43,1.35,"");
        ship(units,"us_northcarolina",USA,2,1180,4,780,9,1.00,"naval_heavy",16.5,76,2.75,"");
        ship(units,"us_essex",USA,3,1350,3,1150,11,1.18,"carrier_air",13.5,70,3.7,"");
        ship(units,"us_iowa",USA,3,1900,4,1250,12,1.12,"naval_heavy",17.5,122,3.0,"");
        flight(units,"us_o2mc",USA,2,"recon","mg","us_o2mc",4,3,6,3,3,8);
        flight(units,"us_o46",USA,2,"recon","mg","us_o46",5,4,7,2,2,9);
        flight(units,"us_p51",USA,3,"fighter","mg","us_p51",10,9,4,7,9,10).airSuperiority();
        flight(units,"us_p47",USA,3,"fighter","rocket","us_p47",8,8,3,9,8,7);
        flight(units,"us_b25",USA,4,"bomber","bomb","us_b25",7,5,3,5,9,8);
        flight(units,"us_b24",USA,4,"bomber","bomb","us_b24",8,5,2,6,9,10);

        ground(units,"su_infantry",SOVIET,1,"inf",100,1,60,1,"rifle",1.5,9,.9,"");
        ground(units,"su_t26",SOVIET,2,"tank",260,2,160,3,"cannon",5.0,28,1.6,"su_t26");
        ground(units,"su_ba20",SOVIET,2,"afv",200,2,140,2,"mg_light",0.9,7,1.4,"su_ba20");
        ground(units,"su_t34",SOVIET,3,"tank",400,3,260,4,"cannon",5.8,35,1.8,"su_t34");
        ground(units,"su_gunboat",SOVIET,3,"ship",260,3,200,3,"cannon",6.8,24,2,"su_gunboat");
        flight(units,"su_po2",SOVIET,1,"recon","mg","su_po2",3,4,6,2,1,8);
        flight(units,"su_i16",SOVIET,3,"fighter","mg","su_i16",7,9,9,5,6,7);
        flight(units,"su_la5",SOVIET,3,"fighter","mg","su_la5",8,7,7,6,7,7);
        flight(units,"su_sb2",SOVIET,4,"bomber","bomb","su_sb2",6,5,4,5,7,7);
        flight(units,"su_il2",SOVIET,4,"bomber","bomb","su_il2",5,3,4,8,8,6);

        ground(units,"aux_infantry",AUXILIARY,1,"inf",90,1,44,1,"rifle",1.5,9,.8,"");
        ground(units,"aux_type94",AUXILIARY,2,"afv",135,1,80,1,"mg_light",0.9,7,1.3,"aux_type94");
    }

    private static void ground(Map<String,Model.UnitDef> units,String id,int faction,int tier,String role,
            int hp,int armor,int cost,int pop,String weapon,double range,double dmg,double interval,String asset) {
        String factory=role.equals("inf") || role.equals("arty") ? "barracks" : role.equals("ship") ? "shipyard" : "warfactory";
        double speed=role.equals("ship") ? 1.25 : role.equals("tank") ? 1.17 : role.equals("arty") ? 1.12 : 1.55;
        Model.UnitDef unit=new Model.UnitDef("unit."+id,weapon,factory,role,faction,tier,hp,armor,cost,pop,11,
            speed,range,dmg,interval,8+tier*2,role.equals("arty") ? 6 : Double.POSITIVE_INFINITY,0,Double.POSITIVE_INFINITY);
        // 多武器挂载：坦克/突击炮加同轴机枪，炮艇加副炮+防空炮
        if ("tank".equals(role)) unit.aux("mg", 3.1, 8, 0.62);
        else if ("afv".equals(role) && "cannon".equals(weapon)) unit.aux("mg", 2.8, 6, 0.70);
        else if ("ship".equals(role) && "cannon".equals(weapon)) unit.aux("naval_secondary", 4.4, 10, 0.45).aux2("aa", 3.6, 8, 0.50);
        register(units,id,unit,asset);
    }

    private static void ship(Map<String,Model.UnitDef> units,String id,int faction,int tier,
            int hp,int armor,int cost,int pop,double speed,String weapon,double range,double dmg,double interval,String asset) {
        double prod=8+tier*3+(tier>=3?2:0);
        Model.UnitDef unit=new Model.UnitDef("unit."+id,weapon,"shipyard","ship",faction,tier,
            hp,armor,cost,pop,12+tier,speed,range,dmg,interval,prod,Double.POSITIVE_INFINITY,0,Double.POSITIVE_INFINITY);
        // 多武器挂载：主炮之外，舰艇按吨位配副炮/防空副炮（双联装高平两用 + 专用近防）
        if (tier <= 1) unit.aux("naval_secondary", 4.6, 9, 0.45).aux2("aa", 3.8, 8, 0.50);
        else if (tier == 2) unit.aux("naval_secondary", 6.6, 14, 0.55).aux2("aa", 5.0, 11, 0.42);
        else unit.aux("naval_secondary", 7.8, 18, 0.65).aux2("aa", 5.8, 13, 0.38);
        // 12-19 蓝水舰船：缺省模型资源名即单位 id；显式写入 visualAsset，图鉴沙盘才会绘制 3D 模型
        register(units,id,unit,asset==null || asset.isEmpty() ? id : asset);
    }

    private static Model.UnitDef flight(Map<String,Model.UnitDef> units,String id,int faction,int tier,String role,
            String weapon,String asset,int speed,int climb,int turn,int durability,int fire,int endurance) {
        double dmg = 6 + fire * (tier == 4 ? 8 : 4);
        double ammo = tier == 4 ? 6 : Double.POSITIVE_INFINITY;
        // B-25「米切尔」：改为两发重弹，单发伤害同步增强（战役侧与 kmt_b25 同一设定）
        if ("us_b25".equals(id)) { dmg = 115; ammo = 2; }
        Model.UnitDef unit=new Model.UnitDef("unit."+id,weapon,"airfield",role,faction,tier,55+23*durability,
            durability>=7 ? 3 : durability>=4 ? 2 : 1,60+tier*34+4*fire,2+(tier>=3?1:0),12,
            1.25+.24*speed,1.7+fire*.21,dmg,tier==4 ? 2.8 : 1.6,8+tier*2,
            ammo,role.equals("recon") ? 1 : 2,25+endurance*7);
        unit.airProfile=new int[]{speed,climb,turn,durability,fire,endurance};
        register(units,id,unit,asset);
        return unit;
    }

    private static void register(Map<String,Model.UnitDef> units,String id,Model.UnitDef unit,String asset) {
        unit.visualAsset=asset;
        unit.factoryLevel(Math.max(1,unit.tier-1));
        units.put(id,unit);
    }
}
