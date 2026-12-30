package dev.frontier.industry;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import static net.minecraft.core.Direction.*;

/**
 * Logical placements, independent of block registries. The first placement is the
 * target of P. One machine consumes one item even when it spans several chunks.
 * X increases along the production line. All machine fronts face local north.
 */
final class GuideLayout {
    record Node(BlockPos pos, String key, Direction side, int step, String stock) {}
    record Step(String name, String body) {}
    record Cable(double x, double y, double z, double x2, double y2, double z2, int step, int removal) {
        boolean visible(int at){return step<=at&&(removal<0||at<=removal);}
        boolean action(int at){return step==at||removal==at;}
    }
    final String name, icon;
    final List<Node> parts = new ArrayList<>();
    final List<Step> steps = new ArrayList<>();
    final List<Cable> cables = new ArrayList<>();
    final Map<BlockPos,Node> cells = new LinkedHashMap<>();
    private final List<double[]> terminals = new ArrayList<>();

    private GuideLayout(String name, String icon) { this.name=name; this.icon=icon; }
    private GuideLayout step(String name, String text) {
        steps.add(new Step(name,text));
        return this;
    }
    private GuideLayout add(int x,int y,int z,String key,Direction side,String stock) {
        var pos=new BlockPos(x,y,z);
        var n=new Node(pos,key,side,steps.size()-1,stock);
        if(cells.putIfAbsent(pos,n)!=null)throw new IllegalStateException(name+" duplicate "+pos+" "+key);
        parts.add(n);
        return this;
    }
    private GuideLayout add(int x,int y,int z,String key,Direction d){return add(x,y,z,key,d,"");}
    private GuideLayout block(int x,int z,String key){return add(x,0,z,key,NORTH);}
    private GuideLayout unit(int x,int z,String key,Direction d){return add(x,0,z,key,d);}
    private GuideLayout store(int x,int z,String stock){return add(x,0,z,"barrel",UP,stock);}
    private GuideLayout feed(int x,int z,String stock){return store(x,z,stock).unit(x+1,z,"belt",EAST);}
    private GuideLayout out(int x,int z){return unit(x,z,"belt",EAST).store(x+1,z,"");}

    // Include each corner exactly once. The final pair is the receiving device,
    // not a segment. The first segment leaving a machine stays straight.
    private GuideLayout path(String type,int... points) {
        if(points.length<4||(points.length&1)!=0)throw new IllegalArgumentException(name);
        for(int i=0;i<points.length-2;i+=2){
            int x=points[i],z=points[i+1],dx=points[i+2]-x,dz=points[i+3]-z;
            if((dx==0)==(dz==0))throw new IllegalArgumentException(name+" non axial path");
            var d=Direction.fromDelta(Integer.signum(dx),0,Integer.signum(dz));
            for(int j=0;j<Math.abs(dx)+Math.abs(dz);j++)
                unit(x+j*d.getStepX(),z+j*d.getStepZ(),type,d);
        }
        return this;
    }
    private GuideLayout belt(int... points){return path("belt",points);}
    private GuideLayout pipe(int... points){return path("pipe",points);}
    // A tap facing north contacts the north face of the device immediately south.
    private GuideLayout tap(int x,int z) {return tap(x,z,false);}
    private GuideLayout tap(int x,int z,boolean hv){
        return terminal(x,0,z,NORTH,hv);
    }
    private GuideLayout top(int x,int z,boolean hv){
        return terminal(x,1,z,UP,hv);
    }
    private GuideLayout terminal(int x,int y,int z,Direction d,boolean hv){
        add(x,y,z,hv?"resonant_tap":"line_tap",d);
        terminals.add(new double[]{x+.5+d.getStepX()*.25,y+.5+d.getStepY()*.25,z+.5+d.getStepZ()*.25});
        return this;
    }
    private GuideLayout tower(int x,int z){
        block(x,z,"pylon");
        for(int i=1;i<4;i++)add(x,i,z,"pylon_column",NORTH);
        terminals.add(new double[]{x+.5,3.94,z+.5});
        return this;
    }
    private GuideLayout join(int... indices){
        for(int i=1;i<indices.length;i++){
            double[] a=terminals.get(indices[i-1]),b=terminals.get(indices[i]);
            cables.add(new Cable(a[0],a[1],a[2],b[0],b[1],b[2],steps.size()-1,-1));
        }
        return this;
    }

    /** End the temporary charging circuit, retaining it on the cut step in red. */
    private GuideLayout cutLast(){
        int i=cables.size()-1;
        Cable c=cables.get(i);
        if(c.removal()>=0||c.step()>=steps.size()-1)throw new IllegalStateException(name+" invalid removal");
        cables.set(i,new Cable(c.x(),c.y(),c.z(),c.x2(),c.y2(),c.z2(),c.step(),steps.size()-1));
        return this;
    }

    static List<GuideLayout> catalog(){
        return List.of(mine(),plates(),sorting(),hill(),power(),petroleum(),sand(),freight(),
            launch(),rail(),plateLine(),oilPower(),assembly(),weaving(),lattice(),dock(),coldStart(),highBus());
    }

    private static GuideLayout mine(){
        return new GuideLayout("第一座矿站","drill")
            .step("先找铁矿点","勘探仪选铁，石镐右击采样。瞄准铁矿点投影。沿视线是出料方向，左手边是电口。")
            .block(0,0,"iron_deposit")
            .step("一件钻机，整机落地","矿点上方留出 3×3、高 4 格。脚下锚点在底面中央，向电口所在侧站开，面向矿点放一台钻机。")
            .add(0,1,0,"drill",NORTH)
            .step("贴住正面的电口","炭火发电机贴在钻机前脸底层中央的供电口，放煤或木炭。钻机每刻取 24 FE，电源可供 48。")
            .add(0,1,-2,"hearth_generator",NORTH)
            .step("从出料面引出粗铁","从底层东侧正中直出两段带，箭头指向木桶。按 V 查看俯视图。朝向与图不同，用扳手点出料面。")
            .add(2,1,0,"belt",EAST).add(3,1,0,"belt",EAST).add(4,1,0,"barrel",UP);
    }
    private static GuideLayout plates(){
        return new GuideLayout("连续制铁板","roller")
            .step("木桶和电热窑","木桶装粗铁，接一段带到窑的西侧中间。以窑北面底层中央为放置点，预留 3×3、高 4 格。")
            .feed(0,1,"minecraft:raw_iron").block(3,0,"kiln")
            .step("一台机器一台炉","两台设备的正面在同一排，各接一台炭火发电机。窑与压机合计 52 FE/t，一台 48 FE/t 的炉不够。")
            .block(7,0,"roller").block(3,-1,"hearth_generator").block(7,-1,"hearth_generator")
            .step("先锁铁板，再接带","单窑每 3 秒出一锭。整形机固定铁板工艺后再接通两机之间的一段带，否则第一枚铁锭可能被做成铆钉。")
            .unit(5,1,"belt",EAST)
            .step("在东侧收板","输出再接带和木桶。压机每 2 秒处理两锭。单窑只够跑三分之一产能，想跑满看第 11 节。")
            .out(9,1);
    }
    private static GuideLayout sorting(){
        return new GuideLayout("分流与定量","meter")
            .step("规定每批数量","手持 8 枚铁锭右击定量供料器，写入样品和批量。不足一批会留在机内。潜行空手右击取回余料并清除规则。")
            .store(-2,0,"minecraft:iron_ingot").unit(-1,0,"meter",EAST)
            .step("轮流送入三个出口","分流器顺着料流依次尝试前、右、左。一个出口满了就跳过，三个都不收货时原地等待。")
            .unit(0,0,"splitter",EAST).store(0,1,"").store(0,-1,"").store(1,0,"")
            .step("另搭一条筛选线","第二条线独立工作。手持样品右击筛选器。匹配的货从右侧出，其余直行。管线件样品放副手，主手空着操作。")
            .feed(-2,3,"minecraft:iron_ingot").unit(0,3,"sorter",EAST).store(0,4,"").store(1,3,"");
    }
    private static GuideLayout hill(){
        return new GuideLayout("双点铺带过高差","belt")
            .step("先摆低处木桶","桶里放几块圆石。准备双点布线仪和 6 段基础传送带。按 P 投影时，用这只木桶定位。")
            .store(-2,0,"minecraft:cobblestone")
            .step("再摆高处木桶","第二只桶水平相隔 4 格，高 3 格。主手拿布线仪，副手拿带。右击低桶朝高桶的侧面，记下起点。")
            .add(2,3,0,"barrel",UP)
            .step("看预览，点终点","瞄准高桶朝低桶的侧面，预览 6 段再右击。潜行右击方块换走向，对空取消。接机器时点橙口再点绿口。")
            .unit(-1,0,"belt",EAST).unit(0,0,"belt",UP).add(0,1,0,"belt",UP)
            .add(0,2,0,"belt",UP).add(0,3,0,"belt",EAST).add(1,3,0,"belt",EAST);
    }
    private static GuideLayout power(){
        return new GuideLayout("架空送电","pylon")
            .step("端子装在供电面","炭火机和电热窑间隔几格。端子底座分别贴住炭火机和窑正面底层的电口。点击侧壁不能给窑供电。")
            .block(-4,0,"hearth_generator").block(4,0,"kiln").tap(-4,-1).tap(4,-1)
            .step("塔顶留足四格","线路较长时可加塔中继。从底座算起留出四格高度，放一次即成塔。普通端子最远 24 格，塔间 64 格。")
            .tower(0,-2)
            .step("用架线钳接两段","依次点电源端子、塔。再点塔、负载端子。端子和背后的设备及塔座要同队认领或都在野外。")
            .join(0,2,1);
    }

    // Shared dimensions allow a first oil station to be upgraded in place.
    private GuideLayout oilHead(){
        return step("油砂进西侧，水进背面","进料桶放油砂。热解反应釜选重质原油。泵下留一格静止水源，泵朝东。输液管从背面朝北进釜。")
            .feed(0,2,"crude_oil").block(4,1,"retort")
            .add(0,-1,6,"water",NORTH).unit(0,6,"pump",EAST).pipe(1,6,3,6,3,4)
            .step("先接两只收料桶","两份油砂和半桶水制一桶原油、一份沙。沙从釜东侧的主出口走。精炼塔选无煤蒸馏，东侧木桶收沥青。")
            .out(7,2).block(12,0,"refinery").out(15,1)
            .step("原油绕到塔背面","原油从釜背面的出口直出，转向东，再向北进入塔背。水路和油路分开。有沙却不出油时检查管头朝向。")
            .pipe(5,5,5,6,11,6,11,4);
    }
    private static GuideLayout petroleum(){
        var l=new GuideLayout("原油与馏分","refinery").oilHead()
            .step("单独存放轻质馏分","一桶原油蒸出一桶轻质馏分和一份沥青。给轻质馏分接一只缓冲储罐，罐口朝外。满罐能存 64 桶。")
            .pipe(13,5,13,6).unit(13,6,"tank",SOUTH)
            .step("先用八台炭火机","在北边排八台炭火机。每台顶面安一只配电端子。八台共供 384 FE/t，足够釜、塔和水泵连续运行。");
        for(int x=1;x<=8;x++)l.block(x,-3,"hearth_generator").top(x,-3,false);
        return l.step("供电面与泵","从釜、塔北面底层电口引出端子。泵的端子放顶面。端子底座要贴住设备，装错面需拆下重装。")
            .tap(4,0).tap(12,-1).top(0,6,false)
            .step("连成一个电网","先依次连接八只电源端子，再把泵、釜和塔接到图中电源。点端子看供电。若要做燃料棒，可按第 12 节扩建。")
            .join(0,1,2,3,4,5,6,7).join(0,10).join(3,8).join(7,9);
    }
    private static GuideLayout sand(){
        return new GuideLayout("造石与制砂","quench")
            .step("留出熔岩井","在地面开两个独立的单格井。先放熔岩源，瞄准它投影。另一个井盛静止水，井口上方要留给泵。")
            .add(0,-1,0,"lava",NORTH).add(-3,-1,4,"water",NORTH)
            .step("锚点对准熔岩","淬石床前排中央正下方是熔岩源。泵朝东，管道转向床背面的进液口。每 4 秒消耗一桶水，熔岩保留。")
            .block(0,0,"quench").unit(-3,4,"pump",EAST).pipe(-2,4,-1,4,-1,2)
            .step("一条产线，两次辊压","第一台整形机固定圆石制砂砾，第二台固定砂砾制沙。各机器留一格放向东的带，末端接收料桶。")
            .block(4,0,"roller").block(8,0,"roller").unit(2,1,"belt",EAST)
            .unit(6,1,"belt",EAST).out(10,1)
            .step("分别贴电源","床与两台整形机正面的电口各贴一台炭火机，泵侧再贴一台。床每批产出八块圆石，压机处理不过来会暂时停床。")
            .block(0,-1,"hearth_generator").block(4,-1,"hearth_generator").block(8,-1,"hearth_generator")
            .block(-4,4,"hearth_generator");
    }
    private static GuideLayout freight(){
        return new GuideLayout("跨区货运","depot")
            .step("先指定接收端","图中右边是收货站。拿航线芯片右击收货站，记录位置。把站的出口转向收货木桶。")
            .unit(2,0,"depot",EAST).store(3,0,"")
            .step("再绑定发货端","带着芯片右击发货站。给它供电，货箱放在背面。两站可相距很远，要在同一维度且同队认领或都在野外。")
            .store(-3,0,"minecraft:raw_gold").unit(-2,0,"depot",EAST).block(-2,-1,"hearth_generator")
            .step("给两站标记位置","条纹地板用于标明入库和出库位置。两端必须同时加载。收货站重建后需要重新绑定。")
            .unit(-2,1,"stripe_tile",EAST).unit(2,1,"stripe_tile",EAST);
    }
    private static GuideLayout launch(){
        var l=new GuideLayout("点火与首航","launch_pad")
            .step("先放充好的储能阵列","瞄准矩阵储能阵列定位。阵列先充至少 8,192,000 FE，用镐收取后放回。发射控制座只从底面充电。")
            .add(0,-1,0,"matrix_bank",NORTH)
            .step("控制座和五乘五平台","控制座放在阵列正上方。主世界室外同层平铺另外 24 格，加固甲板和复合地基可混用。")
            .block(0,0,"launch_pad");
        for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)if(x!=0||z!=0)l.block(x,z,"steel_deck");
        l.step("四角竖直工字钢梁","四角各向上叠两根工字钢梁，共八根。点击顶面竖放，横着不算。");
        for(int y=1;y<=2;y++)for(int x:new int[]{-2,2})for(int z:new int[]{-2,2})l.add(x,y,z,"girder",UP);
        l.step("双手清空，先检查","四角顶部放车间灯。中间 3×3 直通天空。两手空着右击检查，之后持方舟点火，留在 32 格内等十秒。");
        for(int x:new int[]{-2,2})for(int z:new int[]{-2,2})l.add(x,3,z,"factory_lamp",NORTH);
        return l;
    }
    private static GuideLayout rail(){
        return new GuideLayout("铁路货运","rail_dock")
            .step("装卸台放在轨道下","扳手分别点向对站的一面。右站潜行空手右击切为青绿卸车模式。铺好直轨后再点侧面可反转。")
            .unit(-3,0,"rail_dock",EAST).unit(3,0,"rail_dock_out",WEST)
            .step("接通路基","中间红石块给动力铁轨供电。两个站顶都要留给普通直铁轨。")
            .block(-2,0,"steel_deck").block(-1,0,"steel_deck").block(0,0,"redstone_block")
            .block(1,0,"steel_deck").block(2,0,"steel_deck")
            .step("沿途保持加载","铺设普通铁轨和动力铁轨。长线要分段加速，沿途每个区块都要保持实体模拟。")
            .add(-3,1,0,"rail",EAST).add(-2,1,0,"rail",EAST).add(-1,1,0,"powered_rail",EAST)
            .add(0,1,0,"powered_rail",EAST).add(1,1,0,"powered_rail",EAST)
            .add(2,1,0,"rail",EAST).add(3,1,0,"rail",EAST)
            .step("登记空的运输矿车","左侧带朝站，右侧带朝箱。在装车台顶端站轨放空车，空手右击台身侧面登记。先试运一车。")
            .store(-3,2,"minecraft:cobblestone").unit(-3,1,"belt",NORTH)
            .unit(3,1,"belt",SOUTH).store(3,2,"");
    }

    private static GuideLayout plateLine(){
        var l=new GuideLayout("每分钟六十张铁板","iron_plate")
            .step("四路粗铁","留出 16×14 平地。面对出料方向，起点木桶左侧还要两格。四桶各供每分钟 15 份粗铁，也可用收货站。");
        for(int z:new int[]{2,5,9,12})l.store(0,z,"minecraft:raw_iron");
        l.step("先两两合流","第一段带正背对料桶。两对带各转一次，左右汇到一台合流器。合流器的箭头都朝东。");
        for(int z:new int[]{4,11})l.belt(1,z-2,2,z-2,2,z).belt(1,z+1,2,z+1,2,z).unit(2,z,"merger",EAST);
        l.step("合成一路，再分三路","第三台合流器接分流器，两者箭头相同。中路先直出，另外两条带分别向外走五格，再拐向窑的进料口。")
            .belt(3,4,3,7).belt(3,11,3,7).unit(3,7,"merger",EAST).unit(4,7,"splitter",EAST)
            .belt(4,6,4,2,6,2).belt(4,8,4,12,6,12).unit(5,7,"belt",EAST);
        l.step("三窑并炼","三台窑的西侧主入口分别对准三路粗铁。相邻窑之间留两格通道。固定粗铁炼锭，每台每 3 秒出一锭。");
        for(int z:new int[]{1,6,11})l.block(7,z,"kiln");
        l.step("合并铁锭","各窑出料先直走一格，两翼再拐向中间。中窑正对合流器的背面。")
            .belt(9,2,10,2,10,7).belt(9,12,10,12,10,7).unit(9,7,"belt",EAST).unit(10,7,"merger",EAST)
            .step("压板入库","整形机紧贴合流器，西侧中间对准来料。固定两锭压两板。木桶收成品，遥测仪潜行点末段带测产量。")
            .block(12,6,"roller").out(14,7);
        l.step("三台炭火机供电","三台炭火机供 144 FE/t，三窑和整形机合用 116 FE/t。炉顶各一只端子，机器的端子贴正面电口。远矿另供电。");
        for(int z:new int[]{0,5,10})l.block(9,z,"hearth_generator").top(9,z,false);
        for(int z:new int[]{0,5,10})l.tap(7,z);
        return l.tap(12,5)
            .step("六段线，四台负载","三只炉顶端子串起来，各接最近的窑，中间一只再接压机。三台窑都满载后连续测一分钟，末段目标 60 张。")
            .join(0,1,2).join(0,3).join(1,4).join(2,5).join(1,6);
    }

    private static GuideLayout oilPower(){
        return new GuideLayout("油砂自供电","fuel_turbine").oilHead()
            .step("馏分送第二座塔","留整片 32×14 平地。轻质馏分从第一座塔背面送至第二座塔。第二座塔先固定燃料棒，西侧靠前的两个口留空。")
            .block(21,0,"refinery").pipe(13,5,13,6,20,6,20,4)
            .step("铁和煤分两口","两座窑同向。第一座窑烧粗铁，向东送铁锭。第二座窑选煤炭炼钢，煤桶单独接西侧靠前的入口。")
            .feed(7,-5,"minecraft:raw_iron").block(10,-6,"kiln").belt(12,-5,14,-5)
            .feed(12,-6,"minecraft:coal").block(15,-6,"kiln")
            .step("硫磺与钢进燃料塔","钢锭先直走，再沿塔西边转到前排入口。硫磺接旁边的入口。每两桶轻质馏分加一钢一硫，做四根燃料棒。")
            .belt(17,-5,18,-5,18,0,19,0).feed(17,1,"sulfur")
            .step("回送燃料棒","塔与分流器间用基础带。透平的燃料口紧贴前方出口，右侧放桶，左侧留空。点火放两根，另留一根备用。")
            .unit(24,1,"belt",EAST).unit(25,1,"splitter",EAST).store(25,2,"")
            .block(28,0,"fuel_turbine").block(31,-1,"accumulator")
            .step("低压支路","在泵顶、釜和两座塔正面、两台窑正面各装一只普通端子。左上角放一座高架输电塔。")
            .top(0,6,false).tap(4,0).tap(12,-1).tap(21,-1).tap(10,-7).tap(15,-7).tower(0,-7)
            .step("接上透平和储能柜","透平正面、储能柜顶面用升压端子。先接透平到储能柜，再从透平沿两座塔、反应釜接至高架塔。")
            .tap(28,-1,true).top(31,-1,true).join(8,7,3,2,1,6)
            .step("从高架塔分两路","一路接泵，另一路串起两座窑。启动前查沙、沥青和成品桶是否有空位。回送稳定后再接其他负载。")
            .join(6,0).join(6,4,5);
    }

    private static GuideLayout assembly(){
        return new GuideLayout("伺服装配","servo")
            .step("西侧三路供料","从上到下三只桶分别装铜线圈、工业电机、红石。每只桶向东接一段带。按 V 悬停木桶看原料。")
            .feed(0,0,"copper_coil").feed(0,1,"motor").feed(0,2,"minecraft:redstone")
            .step("在正面安放装配台","装配台正面底层中央对准标记。选伺服机构。侧面各入口共用六个输入槽，第四个入口可以留空。")
            .block(4,0,"loom").out(7,1)
            .step("电口接一只端子","装配台每刻用 80 FE。并两台炭火机，各自在顶面装一只端子，装配台用正面的电口。")
            .block(2,-2,"hearth_generator").block(6,-2,"hearth_generator").top(2,-2,false).top(6,-2,false).tap(4,-1)
            .step("第一批取两套","两台炉接到同一只负载端子。每批用电机、线圈各一件和两份红石，产出两套伺服机构。")
            .join(0,2,1);
    }
    private static GuideLayout weaving(){
        return new GuideLayout("复合制造","composite")
            .step("给透平留油","还没造出透平，先看第 17 节。透平前脸朝北，西侧接燃料棒桶，额定 1,280 FE/t。先接好电源再放燃料。")
            .feed(0,1,"fuel_cell").block(4,0,"fuel_turbine")
            .step("三路进料","向东隔两格放三只料桶，每个出口接一段带。按俯视图从上到下装轻合金板、碳纤维、工程聚合物。")
            .feed(9,0,"alu_sheet").feed(9,1,"fiber").feed(9,2,"polymer")
            .step("不要选错蒙皮工艺","织造机选碳纤维、轻合金板、聚合物那一项。每批分别消耗四份、两张、两份，产出两片复合蒙皮。")
            .block(13,0,"weaver").out(16,1)
            .step("两端用升压端子","各在前脸电口贴一只升压端子，再用架线钳连接。织造机耗 400 FE/t。这个工艺不接水，留出背面给日后换线。")
            .tap(4,-1,true).tap(13,-1,true).join(0,1);
    }
    private static GuideLayout lattice(){
        return new GuideLayout("星辉矩阵","prism_matrix")
            .step("向外留足平地","对准星辉矿点，面向预定产线。涡轮钻机居中架在矿点上方，周围留 3×3、高 6 格，电口在北侧。")
            .add(1,-1,1,"prism_deposit",NORTH).block(1,1,"turbo_drill")
            .step("晶簇和四种辅料","钻机东侧直送晶簇。西侧其余四口接桶。从前到后依次是钻石、晶簇、运算晶片、金锭、冷却介质。")
            .belt(3,1,7,1).feed(5,0,"minecraft:diamond").feed(5,2,"chip")
            .feed(5,3,"minecraft:gold_ingot").feed(5,4,"coolant")
            .step("加一桶水","晶格束流室选星辉矩阵。泵从静止水源抽水，先向东走，再由南往北送入束流室。成品在东侧接桶。")
            .block(10,0,"collider").add(6,-1,6,"water",NORTH).unit(6,6,"pump",EAST)
            .pipe(7,6,9,6,9,4).out(14,1)
            .step("聚变前的电源","一座束流室要 1,500 FE/t，单台透平带不动。备两台燃料透平，分别放燃料棒。不要拆掉其他动力线。")
            .block(18,0,"fuel_turbine").block(24,0,"fuel_turbine")
            .step("端子按功率分级","两台透平和束流室用升压端子，涡轮钻机和水泵可用普通端子。在西侧进料带前方立一座塔。")
            .tap(1,-1).tower(6,-1).tap(10,-1,true).tap(18,-1,true).tap(24,-1,true).top(6,6,false)
            .step("两枚矩阵，再开一批","同一排端子和塔依次相连，再从塔到泵。首座聚变舱连同总线需要四枚矩阵。两个透平都先保留。")
            .join(0,1,2,3,4).join(1,5);
    }
    private static GuideLayout coldStart(){
        return new GuideLayout("首台透平","turbine")
            .step("先备料，再蓄电","炭火机和储能柜顶部各装一只普通端子，保持自动。装配台选金锭工艺，一批出 3 片覆铜基板，晶片用 2 片。")
            .unit(0,0,"hearth_generator",EAST).unit(0,3,"accumulator",EAST)
            .top(0,0,false).top(0,3,false)
            .step("只接储能柜","用架线钳依次右击两只端子。炭火机放 6 块煤。等柜内有 45 万 FE，约 7 分 49 秒。期间制齐其余原料。")
            .join(0,1)
            .step("断开充电线","只拆红色这根线。用架线钳右击炭火机顶的端子，再潜行右击柜顶端子。保留两只端子，别拆柜。")
            .cutLast()
            .step("给织造机供电","把端子贴在织造机前脸的黄口，与柜顶端子相连。先做两件透平组件，再做一批遥测仪。取出成品放在背包里。")
            .block(5,4,"weaver").tap(5,3).join(1,2)
            .step("用桶供水，再装机","固定运算晶片，水桶右击背面蓝口。做一批用半桶水。确认任务已登记组件和遥测仪，在工作台合成燃料透平机。")
            .block(0,7,"crafting_table");
    }
    private static GuideLayout highBus(){
        return new GuideLayout("聚变双路输电","matrix_bank")
            .step("先给电口腾地方","聚变舱正面底排只有一个黄色电口。已有设备可瞄准外壳按 P，自动沿用机身方向。先别装聚变芯。")
            .block(0,0,"fusion_core")
            .step("先储电，再分两路","矩阵储能阵列紧贴黄口。顶面和图中侧面各装一只升压端子，空手潜行右击各一次，核对「设备 → 电网」。")
            .block(0,-1,"matrix_bank").top(0,-1,true).terminal(-1,0,-1,WEST,true)
            .step("架一座共用塔","向图中左侧留出通道，立一座高架输电塔。四根线共用一座塔。每段以升压端子的 48 格为上限。")
            .tower(-15,-1)
            .step("两路同时接收","远端再放一台矩阵储能阵列。顶面和侧面各装一只升压端子，空手潜行右击各两次，核对「电网 → 设备」。")
            .block(-28,-1,"matrix_bank").top(-28,-1,true).terminal(-27,0,-1,EAST,true)
            .step("满载核对功率","四只端子分别连塔。给聚变舱放入一枚聚变芯。无其他负载且远端有容量时，稳定后每秒应送到 327,680 FE。")
            .join(0,2,1).join(3,2,4);
    }
    private static GuideLayout dock(){
        return new GuideLayout("方舟总装","ark")
            .step("单独留聚变芯","聚变发电舱西侧接聚变芯。引擎工段还需 48 枚聚变芯。给发电留一箱，别把全部燃料送去造船。")
            .feed(0,1,"fusion_cell").block(5,0,"fusion_core")
            .step("装入三大组件","总装台左列的前三只木桶从北到南依次放 8 台远航引擎、12 节栖居舱段、4 组深空观测阵列。")
            .feed(10,0,"drive").feed(10,1,"habitat").feed(10,2,"observatory")
            .step("再备三路配件","后面三桶依次放 8 台航电中枢、64 片复合蒙皮、16 条量子总线。留好发射控制座的材料，晚些再送主件。")
            .feed(10,3,"avionics").feed(10,4,"composite").feed(10,5,"quantum_bus")
            .step("一台总装台，六个入口","在北面正中放总装台，固定拓境号方舟工艺。六个入口共用输入栏。每种材料各占一格，东侧木桶收船。")
            .block(15,0,"uplink").out(19,1)
            .step("独立供水","泵下放静止水源。泵口向东，水管接总装台背面的进液口。总装前先补齐 8,000 mB 水。")
            .add(9,-1,7,"water",NORTH).unit(9,7,"pump",EAST).pipe(10,7,14,7,14,5)
            .step("接入高压支路","发电舱和总装台正面各贴一只升压端子。总装台需 4,096 FE/t，一路 8,192 足够。泵顶端子接到中间的塔。")
            .tap(5,-1,true).tower(9,-1).tap(15,-1,true).top(9,7,false)
            .step("保持运转三分钟","按图连三段线。确保全线处于模拟范围内。基础工艺耗时 180 秒，取船后回到第 9 节检查发射坪。")
            .join(0,1,2).join(1,3);
    }
}
