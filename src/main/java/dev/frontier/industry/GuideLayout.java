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
    record Node(BlockPos pos, String key, Direction side, int step, String stock, int rise) {}
    enum Cue {
        NONE, LOW, HIGH, START, AIM, OPTIONS, FINISH;
        boolean hands(){return this==START||this==AIM||this==OPTIONS;}
    }
    record Step(String name, String body, Cue cue) {}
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
    // Only offered for diagrams with mills. Reflect the whole local layout before
    // baking joints, so lines, tanks and cables stay attached to the same ports.
    GuideLayout reflected(){
        var result=new GuideLayout(name,icon);
        for(var s:steps)result.step(s.cue,reflectCompass(s.name),reflectCompass(s.body));
        for(var n:parts){
            var p=n.pos;
            Direction side=n.side.getAxis()==Axis.X?n.side.getOpposite():n.side;
            var part=new Node(new BlockPos(-p.getX(),p.getY(),p.getZ()),n.key,side,n.step,n.stock,n.rise);
            result.parts.add(part);
            result.cells.put(part.pos,part);
        }
        // Node coordinates are cell indices. Cable ends are continuous block
        // coordinates, reflected about the same cell centre at x = 0.5.
        for(var c:cables)result.cables.add(new Cable(1-c.x,c.y,c.z,1-c.x2,c.y2,c.z2,c.step,c.removal));
        return result;
    }
    private static String reflectCompass(String text){
        char[] chars=text.toCharArray();
        for(int i=0;i<chars.length;i++)chars[i]=switch(chars[i]){case '东'->'西';case '西'->'东';default->chars[i];};
        return new String(chars);
    }
    private GuideLayout step(String name, String text) {
        return step(Cue.NONE,name,text);
    }
    private GuideLayout step(Cue cue,String name,String text) {
        steps.add(new Step(name,text,cue));
        return this;
    }
    private GuideLayout add(int x,int y,int z,String key,Direction side,String stock) {
        return add(x,y,z,key,side,stock,0);
    }
    private GuideLayout add(int x,int y,int z,String key,Direction side,String stock,int rise) {
        var pos=new BlockPos(x,y,z);
        var n=new Node(pos,key,side,steps.size()-1,stock,rise);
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
            launch(),rail(),plateLine(),oilPower(),assembly(),weaving(),lattice(),dock(),coldStart(),highBus(),
            research(),station(),greenhouse());
    }

    /** No belt ever pulls from the main-line reserve. The splitter skips a full outlet. */
    private static GuideLayout research(){
        return new GuideLayout("富余材料做研究","trial_bench")
            .step("主线材料单独存","这只桶不接传送带，专存主线要用的材料。先让一人带着 16 粗铁完成检测，第一次交 12 粗铁和 8 粗铜。用不完的才放进下一只桶。")
            .store(-4,0,"")
            .step("做出定位挡尺","试验台正面朝南。先用 6 根导线完成检测，留 4 根做铜线圈。带上余下的 2 根导线和 1 圆石，在「工艺」里选定位挡尺（M0），点「提交研究材料」。这一步不用电。")
            .unit(0,2,"trial_bench",SOUTH)
            .step("分出多余粗铁","左下角木桶放余下的铁。分流器朝东，右边放一只回收桶。分流器轮流往出口送料，堵住的会跳过，所以不能代替存主线材料的箱子。")
            .feed(-4,2,"minecraft:raw_iron").unit(-2,2,"splitter",EAST).store(-2,3,"")
            .step("用传送带交货","完成 M0 和第一次交货后，在「主线」选电热窑（D01），点「提交研究材料」。没有粗铁时按钮叫「接入研究」。传送带向东接试验台西口，交满 50 个粗铁就能在材料仓合成。")
            .unit(-1,2,"belt",EAST)
            .step("自动检测，开第二个口","精车转子（D02）共需 12 粗铁和 106 粗铜。先交 12 铁和 6 铜，背面接电 4 FE/t。自动测完 6 份样品就能用双口（M1）。余下 100 粗铜可用朝西的传送带从东口送入。")
            .unit(0,1,"hearth_generator",SOUTH).unit(1,2,"belt",WEST).store(2,2,"minecraft:raw_copper");
    }

    /** One terminal for a one-car train. Station reference at 0, car centre at -6. */
    private static GuideLayout station(){
        var l=new GuideLayout("一节车厢的车站","haul_head")
            .step("先铺母站直轨","母站是发车的车站。先解锁托管（M4）和列车（M5），认领线路经过的区块。站在站尾面朝出发方向，铺 12 格水平直梁，中线左右各空一格、上方空三格。");
        for(int x=-9;x<=2;x++)l.unit(x,0,"haul_beam",EAST);
        return l.step("放站首标记","从站尾数到第 10 格，在轨道右侧隔一格放站首，箭头朝出发方向。站首背对轨道的那一面接牵引电。")
            .unit(0,2,"haul_head",EAST)
            .step("退 6 格放月台","从站首往回量 6 格放月台，让装卸臂朝向轨道。月台背面接进料传送带。每多挂一节车厢，每个车站都要再加 6 格直梁和一个月台。")
            .unit(-6,2,"haul_bay",NORTH)
            .step("另一端接托管工厂","沿出发方向再铺 48 格，梁轨一共 60 格，照图建第二个车站。两端各放一只单个工业储物箱（不要拼大箱），母站箱里放 16 圆石，终点箱空着，传送带方向反过来。")
            .add(-6,0,4,"industrial_crate",NORTH,"minecraft:cobblestone").unit(-6,3,"belt",NORTH)
            .step("托管货物，接通电源","两端的箱子和传送带都登记托管（M4）。母站站首外侧贴配电端子，用架线盘接到电网。有队友在线时，托管线路可在远处运转。")
            .unit(0,3,"line_tap",SOUTH)
            .step("放车并验证线路","先后拿双向牵引机和格栏货厢右击母站，把车放上轨道。空手打开车站界面，确认是从 A 运 16 圆石到 B，再到线路页验线、登记。")
            .step("试跑一圈","等母站存够 2,944 FE，在运行页点单圈试车。终点月台的传送带从月台指向工业箱，最后在托管工厂的箱里收到 16 圆石。");
    }

    private static GuideLayout mine(){
        return new GuideLayout("第一座矿站","drill")
            .step("选一处资源点","先选铁、铜这类普通矿。钻机已经建好的话，按它的机身对齐投影。解锁涡轮钻机（D04）后才能采钻石，解锁星辉开采（D11）后能采星辉，需要 160 FE/t。")
            .block(0,0,"iron_deposit")
            .step("钻机一次放成型","矿点上方空出 3×3、高 4 格。面朝矿点，把底面中央的白点对准矿点中心。手持钻机时，按 {rotate} 旋转，{mirror} 左右翻转，{sneak} + {rotate} 一起复位。")
            .add(0,1,0,"drill",NORTH)
            .step("电接在正面底层","潜行右击，把炭火发电机贴在钻机正面最下层中间的电力接口上，放入煤或木炭。钻机每刻耗 24 FE，发电机能供 48。")
            .add(0,1,-2,"hearth_generator",NORTH)
            .step("接传送带运出矿物","从出料口接两段直的传送带，箭头指向木桶或工业储物箱。潜行可贴着机器放，按 {rotate} 改方向，按 V 看俯视图。")
            .add(2,1,0,"belt",EAST).add(3,1,0,"belt",EAST).add(4,1,0,"barrel",UP);
    }
    private static GuideLayout plates(){
        return new GuideLayout("连续制铁板","roller")
            .step("木桶和电热窑","解锁电热窑（D01）后就能建窑。木桶里装粗铁，接一段传送带到窑西侧中间。以窑北面最下层中间为放置点，空出 3×3、高 4 格。")
            .feed(0,1,"minecraft:raw_iron").block(3,0,"kiln")
            .step("每台机器配一台发电机","两台机器的正面排成一排，各接一台炭火发电机。电热窑加整形机共耗 52 FE/t，一台发电机只供 48 FE/t，不够。")
            .block(7,0,"roller").block(3,-1,"hearth_generator").block(7,-1,"hearth_generator")
            .step("先选铁板，再接带","点整形机左上角选铁板，再接两机之间的传送带。开工只扣一批料，余料随时可取。断电会暂停，换配方从下一批生效。")
            .unit(5,1,"belt",EAST)
            .step("东侧收铁板","整形机东侧再接传送带和木桶收铁板。整形机每 2 秒能处理两个铁锭，一台窑只喂得饱它三分之一，想跑满请看第 11 节。")
            .out(9,1);
    }
    private static GuideLayout sorting(){
        return new GuideLayout("分流与定量","meter")
            .step("设定每批数量","拿着 8 个铁锭右击定量供料器，就设成每批供 8 个铁锭。凑不够一批的留在机器里。潜行空手右击可取回并清除设置。")
            .store(-2,0,"minecraft:iron_ingot").unit(-1,0,"meter",EAST)
            .step("轮流送入三个出口","分流器按前、右、左的顺序轮流送货。某个出口满了就跳过，三个都收不下时就等着。")
            .unit(0,0,"splitter",EAST).store(0,1,"").store(0,-1,"").store(1,0,"")
            .step("另搭一条筛选线","第二条线单独工作。拿着要挑出的物品右击筛选器，相同的货从右侧出，其他直走。要设的物品是传送带、管道这类时，放在副手，主手空着右击。")
            .feed(-2,3,"minecraft:iron_ingot").unit(0,3,"sorter",EAST).store(0,4,"").store(1,3,"");
    }
    private static GuideLayout hill(){
        return new GuideLayout("用布线仪铺上坡","belt")
            .step(Cue.LOW,"先放出料桶","在平地上放一只木桶，装几块圆石。要跟着投影搭，就瞄准这只桶，面朝送货方向按 P。")
            .store(-2,0,"minecraft:cobblestone")
            .step(Cue.HIGH,"向前 4 格，垫高 3 格","从出料桶向前数 4 格，垒 3 块临时方块，再把收料桶放在顶上。两桶之间空出 3 格，站到侧面操作。")
            .add(2,3,0,"barrel",UP)
            .step(Cue.START,"右击低桶的内侧面","主手拿双点布线仪，副手拿 3 段基础传送带。右击低桶朝向高桶的侧面，记下起点。用材料仓施工时，从所选仓库扣料。")
            .step(Cue.AIM,"瞄准高桶，先别点","准星移到高桶朝向低桶的侧面。看到 3 段斜坡预览，确认方向从低桶到高桶。")
            .step(Cue.OPTIONS,"可选 · 换路线或取消","潜行右击高桶可换路线。竖带要 6 段，继续切换可回到斜坡。对空气潜行右击会取消起点，需重新点低桶。")
            .step(Cue.FINISH,"右击高桶，一次铺完","看到 3 段斜坡时，松开潜行，右击高桶内侧面。等圆石送进高桶就接好了。接机器时，先点橙色出料口，再点绿色进料口。")
            .add(-1,0,0,"belt",EAST,"",1).add(0,1,0,"belt",EAST,"",1).add(1,2,0,"belt",EAST,"",1);
    }
    // The two optional shaft previews are not placements and must never enter P's bill.
    List<Node> hillRoute(int frame){
        if(frame==0)return parts.stream().filter(n->n.rise()!=0).toList();
        if(frame!=1&&frame!=2)throw new IllegalArgumentException("Unknown route "+frame);
        var first=parts.getFirst().pos().east();
        var path=new ArrayList<Node>(6);
        for(int i=0;i<6;i++){
            int y=Math.clamp(i-frame,0,3);
            path.add(new Node(first.east(i-y).above(y),"belt",i>=frame&&i<frame+3?UP:EAST,-1,"",0));
        }
        return path;
    }
    private static GuideLayout power(){
        return new GuideLayout("架空送电","pylon")
            .step("端子贴在接电面上","炭火发电机和电热窑隔开几格。两个配电端子分别贴住发电机、窑正面最下层的电力接口。贴在窑的侧面接不上电。")
            .block(-4,0,"hearth_generator").block(4,0,"kiln").tap(-4,-1).tap(4,-1)
            .step("塔位上方留 4 格","距离远时中间加输电塔。从底部起空出 4 格高，放一次就是整座塔。普通端子接线最远 24 格，塔和塔之间最远 64 格。")
            .tower(0,-2)
            .step("用架线盘接两段","先点电源端子和塔，再点塔和用电端子，每段用 1 根导线。放入燃料就能送电，同队可从领地内接到领地外。")
            .join(0,2,1);
    }

    private static GuideLayout greenhouse(){
        return new GuideLayout("温室种橡树","greenhouse")
            .step("给温室留出空地","完成 D03 后放工业温室，宽 5 格、深 4 格、高 3 格。电口朝北，背面留给水管。")
            .block(0,0,"greenhouse")
            .step("放一株橡树苗","把一株橡树苗放进西侧靠后的木桶。传送带送进去后，树苗会留在温室里，换种时可以取回。")
            .feed(-4,1,"minecraft:oak_sapling")
            .step("补肥，接收原木","用 2 份硫磺和 1 份骨粉合成 2 份矿物肥料，放进西侧靠前的木桶。东侧接一只空桶收原木。")
            .feed(-4,0,"fertilizer").out(3,1)
            .step("给温室供水","取水泵下面放静止水源，出水朝东。管子向北拐入温室背面的蓝色进液口。给泵旁边的发电机加燃料。")
            .add(-4,-1,5,"water",NORTH).unit(-4,5,"pump",EAST).pipe(-3,5,-1,5,-1,3)
            .block(-5,5,"hearth_generator")
            .step("给温室供电","两台炭火发电机顶部各放一个配电端子，温室正面电口也贴一个。接好两段线，加燃料。每 20 秒消耗 1 份肥料和 1 桶水，产出 6 块橡木原木。")
            .block(-2,-3,"hearth_generator").top(-2,-3,false).block(2,-3,"hearth_generator").top(2,-3,false)
            .tap(0,-1).join(0,2,1);
    }

    // Shared dimensions allow a first oil station to be upgraded in place.
    private GuideLayout oilHead(){
        return step("油砂进西侧，水进背面","进料木桶里放油砂，热解反应釜选重质原油。取水泵下面留一格静止水源，泵朝东。输液管往北接到釜的背面。")
            .feed(0,2,"crude_oil").block(4,1,"retort")
            .add(0,-1,6,"water",NORTH).unit(0,6,"pump",EAST).pipe(1,6,3,6,3,4)
            .step("先接两只收料桶","2 份油砂加半桶水，做出 1 桶原油和 1 份沙。沙从釜东侧的主出口出来。精炼塔选无煤蒸馏，沥青用东侧木桶接。")
            .out(7,2).block(12,0,"refinery").out(15,1)
            .step("原油绕到塔背面","原油管从釜背面出口接出，先向东，再向北接进塔的背面。水管和油管要分开。出沙但不出油时，检查管道端头的方向。")
            .pipe(5,5,5,6,11,6,11,4);
    }
    private static GuideLayout petroleum(){
        var l=new GuideLayout("原油与馏分","refinery").oilHead()
            .step("单独存放轻质馏分","每桶原油蒸出 1 桶轻质馏分和 1 份沥青。给轻质馏分接一只缓冲储罐，出口朝外，装满能存 64 桶。")
            .pipe(13,5,13,6).unit(13,6,"tank",SOUTH)
            .step("用八台炭火发电机","在北边排八台炭火发电机，每台顶上装一只配电端子。一共供 384 FE/t，够反应釜、精炼塔和水泵一直运转。");
        for(int x=1;x<=8;x++)l.block(x,-3,"hearth_generator").top(x,-3,false);
        return l.step("给机器和水泵接电","反应釜和精炼塔的端子装在北面最下层的电力接口上，水泵的装在顶面。端子底座要贴住机器，装错了拆下重装。")
            .tap(4,0).tap(12,-1).top(0,6,false)
            .step("连成一个电网","先把八个发电端子依次连起来，再把水泵、反应釜和精炼塔接到图中的电源上。每台发电机都要放燃料。右击端子可看供电。想做燃料棒，可照第 12 节扩建。")
            .join(0,1,2,3,4,5,6,7).join(0,10).join(3,8).join(7,9);
    }
    private static GuideLayout sand(){
        return new GuideLayout("造石与制砂","quench")
            .step("挖熔岩井","在地面挖两个互不相连的单格坑。一个放熔岩源，瞄准它投影；另一个放静止水，坑上面留给水泵。")
            .add(0,-1,0,"lava",NORTH).add(-3,-1,4,"water",NORTH)
            .step("淬石床对准熔岩","熔岩源要在淬石床前排中间那格的正下方。泵朝东，水管接到床背面的进液口。每 4 秒用掉一桶水，熔岩不会消耗。")
            .block(0,0,"quench").unit(-3,4,"pump",EAST).pipe(-2,4,-1,4,-1,2)
            .step("两台整形机串联","第一台整形机选圆石做砂砾，第二台选砂砾做沙。机器间各留一格放朝东的传送带，末端接收料桶。")
            .block(4,0,"roller").block(8,0,"roller").unit(2,1,"belt",EAST)
            .unit(6,1,"belt",EAST).out(10,1)
            .step("各接一台发电机","淬石床和两台整形机正面的电力接口各贴一台炭火发电机，水泵旁再贴一台。淬石床每批出 8 块圆石，整形机忙不过来时它会暂停。")
            .block(0,-1,"hearth_generator").block(4,-1,"hearth_generator").block(8,-1,"hearth_generator")
            .block(-4,4,"hearth_generator");
    }
    private static GuideLayout freight(){
        return new GuideLayout("跨区货运","depot")
            .step("先记录收货站","图中右边是收货站。拿航线芯片右击它记下位置，再把收货站的出口转向收货木桶。")
            .unit(2,0,"depot",EAST).store(3,0,"")
            .step("再绑定发货站","拿芯片右击发货站完成绑定。给它供电，要发的货箱放在背面。两站可以离很远，但要在同一维度，且都在本队领地或无人地区。")
            .store(-3,0,"minecraft:raw_gold").unit(-2,0,"depot",EAST).block(-2,-1,"hearth_generator")
            .step("给两站标记位置","用警戒地砖标出进货和出货位置。两站要同时处于加载状态才运货。收货站拆掉重建后要重新绑定。")
            .unit(-2,1,"stripe_tile",EAST).unit(2,1,"stripe_tile",EAST);
    }
    private static GuideLayout launch(){
        var l=new GuideLayout("点火与首航","launch_pad")
            .step("先放充好电的储能阵列","瞄准矩阵储能阵列定位。先给阵列充至少 8,192,000 FE，用镐挖下来再放到这里。发射控制座只能从底面充电。")
            .add(0,-1,0,"matrix_bank",NORTH)
            .step("控制座和 5×5 平台","控制座放在阵列正上方。在主世界露天处，同层铺满周围 24 格，加固甲板和复合地基可混用。")
            .block(0,0,"launch_pad");
        for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)if(x!=0||z!=0)l.block(x,z,"steel_deck");
        l.step("四角立工字钢梁","本队要先完成解锁聚变发电（D15）才能点火。四角各向上叠 2 根工字钢梁，共 8 根，要点顶面竖着放，横放不算。");
        for(int y=1;y<=2;y++)for(int x:new int[]{-2,2})for(int z:new int[]{-2,2})l.add(x,y,z,"girder",UP);
        l.step("先空手检查","四根钢梁顶上放车间灯，中间 3×3 要直通天空。两手空着右击控制座检查，再拿方舟右击点火，在 32 格内等 10 秒。");
        for(int x:new int[]{-2,2})for(int z:new int[]{-2,2})l.add(x,3,z,"factory_lamp",NORTH);
        return l;
    }
    private static GuideLayout rail(){
        return new GuideLayout("铁路货运","rail_dock")
            .step("装卸台放在轨道下","用扳手分别点两个装卸台朝向对方站的那一面。右站潜行空手右击，切成青绿色卸车模式。铺好直轨后再点侧面可反向。")
            .unit(-3,0,"rail_dock",EAST).unit(3,0,"rail_dock_out",WEST)
            .step("铺路基供电","中间放红石块给动力铁轨供电。两个站台上面只铺普通直铁轨。")
            .block(-2,0,"steel_deck").block(-1,0,"steel_deck").block(0,0,"redstone_block")
            .block(1,0,"steel_deck").block(2,0,"steel_deck")
            .step("沿途保持加载","铺普通铁轨和动力铁轨。线路长要分段加速，沿途区块都要保持加载，矿车才会走。")
            .add(-3,1,0,"rail",EAST).add(-2,1,0,"rail",EAST).add(-1,1,0,"powered_rail",EAST)
            .add(0,1,0,"powered_rail",EAST).add(1,1,0,"powered_rail",EAST)
            .add(2,1,0,"rail",EAST).add(3,1,0,"rail",EAST)
            .step("登记空的运输矿车","左边传送带朝向车站，右边的朝向箱子。在装车台上面的铁轨放空运输矿车，空手右击台身侧面登记。先试运一趟。")
            .store(-3,2,"minecraft:cobblestone").unit(-3,1,"belt",NORTH)
            .unit(3,1,"belt",SOUTH).store(3,2,"");
    }

    private static GuideLayout plateLine(){
        var l=new GuideLayout("每分钟 60 块铁板","iron_plate")
            .step("四路粗铁","空出 16×14 平地，图中起点木桶北边还要多 2 格。四个桶各需每分钟供 15 个粗铁，也可以用收货站供。");
        for(int z:new int[]{2,5,9,12})l.store(0,z,"minecraft:raw_iron");
        l.step("先两两合流","第一段传送带从料桶背面直出。两组带各拐一次弯，左右汇进合流器。合流器箭头都朝东。");
        for(int z:new int[]{4,11})l.belt(1,z-2,2,z-2,2,z).belt(1,z+1,2,z+1,2,z).unit(2,z,"merger",EAST);
        l.step("合成一路，再分三路","第三个合流器后接分流器，箭头方向一致。中间一路直走，另外两路向两边走 5 格，再拐向电热窑的进料口。")
            .belt(3,4,3,7).belt(3,11,3,7).unit(3,7,"merger",EAST).unit(4,7,"splitter",EAST)
            .belt(4,6,4,2,6,2).belt(4,8,4,12,6,12).unit(5,7,"belt",EAST);
        l.step("三台电热窑同时炼","三台窑西侧的主进料口分别对准三路粗铁，窑之间留 2 格通道。都选粗铁炼铁锭，每台每 3 秒出 1 个。");
        for(int z:new int[]{1,6,11})l.block(7,z,"kiln");
        l.step("合并铁锭","各窑出料先直走 1 格，两边的再拐向中间。中间那台窑正对合流器背面。")
            .belt(9,2,10,2,10,7).belt(9,12,10,12,10,7).unit(9,7,"belt",EAST).unit(10,7,"merger",EAST)
            .step("压成铁板入库","整形机紧贴合流器，用西侧中间的口接料，选 2 锭压 2 板。成品用木桶收。拿遥测仪潜行右击末段传送带可测产量。")
            .block(12,6,"roller").out(14,7);
        l.step("三台发电机供电","三台炭火发电机供 144 FE/t，三窑加整形机耗 116 FE/t。发电机顶上各装端子，机器端子贴在正面电力接口。远处矿机另外供电。");
        for(int z:new int[]{0,5,10})l.block(9,z,"hearth_generator").top(9,z,false);
        for(int z:new int[]{0,5,10})l.tap(7,z);
        return l.tap(12,5)
            .step("接六段电线","把三台发电机顶上的端子串起来，各自接最近的窑，中间那个同时接整形机。三窑都跑满后连续测 1 分钟，末段应达到 60 块铁板。")
            .join(0,1,2).join(0,3).join(1,4).join(2,5).join(1,6);
    }

    private static GuideLayout oilPower(){
        return new GuideLayout("用原油自己发电","fuel_turbine").oilHead()
            .step("馏分送第二座塔","空出 32×14 整片平地。轻质馏分从第一座精炼塔背面接到第二座塔。第二座塔选燃料棒，西侧靠前的两个进料口先空着。")
            .block(21,0,"refinery").pipe(13,5,13,6,20,6,20,4)
            .step("铁和煤分两口","两座电热窑朝向一致。第一座烧粗铁，铁锭向东送。第二座选煤炭炼钢，煤桶单独接到西侧靠前的进料口。")
            .feed(7,-5,"minecraft:raw_iron").block(10,-6,"kiln").belt(12,-5,14,-5)
            .feed(12,-6,"minecraft:coal").block(15,-6,"kiln")
            .step("硫磺与钢进燃料塔","钢锭传送带先直走，再沿塔西边拐到前排进料口，硫磺接旁边的口。2 桶轻质馏分加 1 钢锭、1 硫磺，做 4 根燃料棒。")
            .belt(17,-5,18,-5,18,0,19,0).feed(17,1,"sulfur")
            .step("燃料棒送回透平","塔和分流器之间用基础传送带。透平燃料口紧贴分流器前方出口，南侧放木桶，北侧空着。启动时放 2 根燃料棒，另留 1 根备用。")
            .unit(24,1,"belt",EAST).unit(25,1,"splitter",EAST).store(25,2,"")
            .block(28,0,"fuel_turbine").block(31,-1,"accumulator")
            .step("装普通端子","水泵顶上、反应釜、两座精炼塔和两座窑的正面各装一只普通配电端子。西北角放一座高架输电塔。")
            .top(0,6,false).tap(4,0).tap(12,-1).tap(21,-1).tap(10,-7).tap(15,-7).tower(0,-7)
            .step("接上透平和储能柜","燃料透平正面和储能柜顶面用升压端子。先把透平接到储能柜，再从透平经两座塔、反应釜接到高架塔。")
            .tap(28,-1,true).top(31,-1,true).join(8,7,3,2,1,6)
            .step("从高架塔分两路","一路接水泵，另一路串起两座窑。启动前确认沙、沥青和成品的木桶还有空位。燃料回送稳定后再接别的用电设备。")
            .join(6,0).join(6,4,5);
    }

    private static GuideLayout assembly(){
        return new GuideLayout("伺服装配","servo")
            .step("西侧三路供料","三路各接一段朝东的传送带，依次放铜线圈、工业电机、红石。不同材料要分箱，潜行右击地面一只只单独放工业储物箱。")
            .feed(0,0,"copper_coil").feed(0,1,"motor").feed(0,2,"minecraft:redstone")
            .step("在正面安放装配台","让装配台正面最下层中间对准标记，选伺服机构工艺。侧面几个进料口共用 6 个原料槽，第 4 个口可以空着。")
            .block(4,0,"loom").out(7,1)
            .step("电口接一只端子","装配台每刻耗 80 FE。并排放两台炭火发电机，顶上各装端子，装配台的端子装在正面电力接口。")
            .block(2,-2,"hearth_generator").block(6,-2,"hearth_generator").top(2,-2,false).top(6,-2,false).tap(4,-1)
            .step("先做两套伺服机构","两台发电机接到同一只用电端子。每批用工业电机、铜线圈各 1 个和 2 个红石，做出 2 个伺服机构。")
            .join(0,2,1);
    }
    private static GuideLayout weaving(){
        return new GuideLayout("复合制造","composite")
            .step("给透平备燃料","还没有燃料透平的话先看第 17 节。透平正面朝北，西侧接燃料棒木桶，额定发电 1,280 FE/t。先接好线，再放燃料。")
            .feed(0,1,"fuel_cell").block(4,0,"fuel_turbine")
            .step("三路进料","往东隔 2 格，轻合金板、碳纤维、工程聚合物各接一段传送带。不同材料要分箱，潜行右击地面单独放箱子。")
            .feed(9,0,"alu_sheet").feed(9,1,"fiber").feed(9,2,"polymer")
            .step("不要选错蒙皮工艺","复材织造机选碳纤维、轻合金板、工程聚合物那一项。每批用 4 纤维、2 板、2 聚合物，做出 2 片复合蒙皮。")
            .block(13,0,"weaver").out(16,1)
            .step("两端用升压端子","透平和织造机正面的电力接口各贴一只升压端子，用架线盘和 1 根导线接起来。织造机耗 400 FE/t。这个工艺不用水，背面不用接。")
            .tap(4,-1,true).tap(13,-1,true).join(0,1);
    }
    private static GuideLayout lattice(){
        return new GuideLayout("星辉矩阵","prism_matrix")
            .step("向外留足空地","对准星辉矿点，面朝打算搭产线的方向。涡轮钻机放在矿点正上方，周围空出 3×3、高 6 格，电力接口朝北。")
            .add(1,-1,1,"prism_deposit",NORTH).block(1,1,"turbo_drill")
            .step("晶簇和四种辅料","星辉晶簇从钻机直接送来。依次接钻石、晶簇、运算晶片、金锭、冷却介质。不同材料要分箱，潜行右击地面单独放。")
            .belt(3,1,7,1).feed(5,0,"minecraft:diamond").feed(5,2,"chip")
            .feed(5,3,"minecraft:gold_ingot").feed(5,4,"coolant")
            .step("接水管","晶格束流室选星辉矩阵。水泵从静止水源抽水，水管先向东，再从南向北接进束流室。成品在东侧用桶接。")
            .block(10,0,"collider").add(6,-1,6,"water",NORTH).unit(6,6,"pump",EAST)
            .pipe(7,6,9,6,9,4).out(14,1)
            .step("聚变前的电源","束流室耗 1,500 FE/t，一台透平带不动。备两台燃料透平，各放燃料棒。原来的发电线路不要拆。")
            .block(18,0,"fuel_turbine").block(24,0,"fuel_turbine")
            .step("按功率选端子","两台透平和束流室用升压端子，涡轮钻机和水泵用普通配电端子就行。在西侧进料带前面立一座输电塔。")
            .tap(1,-1).tower(6,-1).tap(10,-1,true).tap(18,-1,true).tap(24,-1,true).top(6,6,false)
            .step("做四个星辉矩阵","同一排的端子和塔依次连起来，再从塔接到水泵。第一座聚变发电舱加量子总线共要 4 个星辉矩阵。两台透平先都留着。")
            .join(0,1,2,3,4).join(1,5);
    }
    private static GuideLayout coldStart(){
        return new GuideLayout("做第一台透平","turbine")
            .step("先备料，再蓄电","炭火发电机和储能柜顶上各装一只普通端子，保持自动分配。装配台选用金锭的工艺，一批出 3 块覆铜基板，运算晶片要用 2 块。")
            .unit(0,0,"hearth_generator",EAST).unit(0,3,"accumulator",EAST)
            .top(0,0,false).top(0,3,false)
            .step("先给储能柜充电","拿 1 根导线，用架线盘依次右击两只端子接线。发电机里放 6 块煤。等柜里充到 45 万 FE，约 7 分 49 秒。")
            .join(0,1)
            .step("断开充电线","架线盘右击发电机顶端子，再潜行右击柜顶端子，剪掉图中红线，别拆储能柜。导线会退给付线的人或原仓库，取回后接织造机。")
            .cutLast()
            .step("给织造机供电","织造机正面黄色电力接口贴一只端子，和柜顶端子接起来。先做 2 个透平组件，再做一批遥测仪，成品取出放背包里。")
            .block(5,4,"weaver").tap(5,3).join(1,2)
            .step("用水桶加水再开机","先选运算晶片，拿水桶右击背面蓝色进液口。做一批用半桶水。确认任务书已记下透平组件和遥测仪后，在工作台合成燃料透平机。")
            .block(0,7,"crafting_table");
    }
    private static GuideLayout highBus(){
        return new GuideLayout("聚变双路输电","matrix_bank")
            .step("先留出电力接口","聚变发电舱正面最下排只有一个黄色电力接口。机器已放好时，瞄准外壳按 P，投影会沿用机身朝向。先别放聚变芯。")
            .block(0,0,"fusion_core")
            .step("先储电，再分两路","矩阵储能阵列紧贴黄色接口放。顶面和图中侧面各装一只升压端子，空手潜行右击各一次，确认模式是「设备 → 电网」。")
            .block(0,-1,"matrix_bank").top(0,-1,true).terminal(-1,0,-1,WEST,true)
            .step("架一座共用塔","往图中西边留出通道，立一座高架输电塔，四根线都接到它上面。每段线最长 48 格（升压端子的距离上限）。")
            .tower(-15,-1)
            .step("远端接两路","远处再放一个矩阵储能阵列，顶面和侧面各装一只升压端子，空手潜行右击各两次，确认模式是「电网 → 设备」。")
            .block(-28,-1,"matrix_bank").top(-28,-1,true).terminal(-27,0,-1,EAST,true)
            .step("查看满载功率","四只端子分别接到塔上，给聚变舱放 1 个聚变芯。没有别的用电设备、远端阵列又没满时，稳定后每秒应送到 327,680 FE。")
            .join(0,2,1).join(3,2,4);
    }
    private static GuideLayout dock(){
        return new GuideLayout("方舟总装","ark")
            .step("单独留聚变芯","聚变芯从发电舱西侧送入。做远航引擎还要 48 个聚变芯。给发电单独留一箱，别全拿去造船。")
            .feed(0,1,"fusion_cell").block(5,0,"fusion_core")
            .step("装入三大组件","六种材料要分箱，潜行右击地面单独放箱。前三只依次放 8 个远航引擎、12 个栖居舱段、4 个深空观测阵列。")
            .feed(10,0,"drive").feed(10,1,"habitat").feed(10,2,"observatory")
            .step("另外三种配件","后三只木桶依次放 8 个航电中枢、64 片复合蒙皮、16 个量子总线。先留出做发射控制座的材料，主部件晚点再送。")
            .feed(10,3,"avionics").feed(10,4,"composite").feed(10,5,"quantum_bus")
            .step("一台总装台，六个入口","北面正中放远航总装台，选拓境号方舟工艺。6 个进料口共用原料栏，每种材料各占一格。东侧木桶收方舟。")
            .block(15,0,"uplink").out(19,1)
            .step("独立供水","水泵下放静止水源，出水口朝东，水管接总装台背面进液口。开始总装前先灌满 8,000 mB 水。")
            .add(9,-1,7,"water",NORTH).unit(9,7,"pump",EAST).pipe(10,7,14,7,14,5)
            .step("接上升压端子","发电舱和总装台正面各贴一只升压端子。总装台耗 4,096 FE/t，一路 8,192 FE/t 就够。水泵顶上的端子接到中间的塔。")
            .tap(5,-1,true).tower(9,-1).tap(15,-1,true).top(9,7,false)
            .step("保持运转三分钟","照图接三段线。基础工艺要 180 秒。离开前确认两端设备支持远程运行，拿到方舟后回第 9 节检查发射坪。")
            .join(0,1,2).join(1,3);
    }
}
