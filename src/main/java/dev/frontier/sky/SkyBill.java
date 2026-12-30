package dev.frontier.sky;

import java.util.*;
import org.jetbrains.annotations.Nullable;

/** One snapshot, in the same order as the controller. A zero tier covers the whole project. */
public record SkyBill(String title, Map<String, Long> targets, long fee, int windows, boolean net) {
    public static final String KEY="frontier:sky_console";
    public SkyBill {
        targets=Collections.unmodifiableMap(new LinkedHashMap<>(targets));
        if (fee<0 || windows<0 || targets.values().stream().anyMatch(k -> k<=0)) throw new IllegalArgumentException(title);
    }
    public static SkyBill complete() { return of(-1,0,null); }

    public static SkyBill of(int sector,int tier,@Nullable SkyMenu menu) {
        if (sector< -1 || sector>7 || tier<0 || tier>4) throw new IllegalArgumentException();
        var targets=new LinkedHashMap<String,Long>();
        long fee=0;
        boolean net=menu!=null && menu.read(SkyMenu.TIER)>0 && menu.read(SkyMenu.TIER)<5 &&
            tier==menu.read(SkyMenu.TIER) && menu.read(SkyMenu.CODE)!=SkySite.UNLOADED;
        int windows=tier==4 ? SkyOrders.ROUNDS : 0;
        if (net && tier==4) windows=Math.max(0,windows-menu.read(SkyMenu.ROUNDS)-(menu.read(SkyMenu.WINDOW)>0?1:0));
        for (int t=1;t<=4;t++) {
            if (tier>0 && tier!=t) continue;
            int times=t==4 ? (tier==0 ? SkyOrders.ROUNDS : windows) : 1;
            for (int i=0;i<8;i++) {
                if (sector>=0 && sector!=i) continue;
                var order=SkyOrders.order(i,t);
                for (int k=0;k<5;k++) {
                    long n=(long)order.need(k)*times-(net?menu.paid(i,k):0);
                    if (n<=0) continue;
                    if (k==4) fee+=n;
                    else targets.merge(order.key(k),n,Long::sum);
                }
            }
        }
        String title=(sector<0?"八港":SkyOrders.name(sector))+" · "+(tier==0?"全程":SkyOrders.PHASE.get(tier));
        return new SkyBill(title,targets,fee,windows,net);
    }
}
