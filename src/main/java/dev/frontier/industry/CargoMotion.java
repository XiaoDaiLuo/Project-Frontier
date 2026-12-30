package dev.frontier.industry;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;

/** Two client snapshots, not entities. The visual path lags by one packet.
 * The next segment starts at the exact previous belt centre, including turns.
 * Stops stay on that centre. No sine wave, spin, or gravity is applied. */
final class CargoMotion {
    private static final double DECK=5.012/16.0;
    private static final int LIMIT=8192;
    private static Page prior=new Page(),current=new Page();
    private static final double[] scratch=new double[4];

    static final class Entry {
        LineEntity owner;
        Item item;
        int units;
        long end;
        int light=-1;
        long lit;
        // All coordinates are double until the camera position is subtracted.
        double x,y,z,tilt;
        double ax,ay,az,aa, bx,by,bz,ba, ox,oy,oz,oa, split;
        double startX,startY,startZ,startTilt;

        void sample(double t,double[] out){
            // Only the few intervals crossing a bend use the centre waypoint.
            double a=1-t,b=t,c=0;
            if(split>0&&split<1){
                double span=Math.min(.25,Math.min(split,1-split));
                if(t<=split-span){a=1-t/split;b=0;}
                else if(t>=split+span){a=0;b=(t-split)/(1-split);}
                else{
                    double q=(t-split+span)/(2*span);
                    a=(1-q)*(1-q)*span/split;
                    b=q*q*span/(1-split);
                }
                c=1-a-b;
            }
            out[0]=ax*a+ox*c+bx*b;
            out[1]=ay*a+oy*c+by*b;
            out[2]=az*a+oz*c+bz*b;
            out[3]=aa*a+oa*c+ba*b;
        }

        void read(LineEntity line,int left,Entry old,Entry incoming,Page past,Page now){
            owner=line;item=line.display().getItem();units=line.display().getCount();
            BlockPos pos=line.getBlockPos();
            Direction face=line.face(),from=line.arrival();
            int speed=line.period();
            left=Math.min(left,speed);
            long born=now.server+left-speed;
            end=now.server+left;
            x=pos.getX()+.5;
            y=pos.getY()+(face.getAxis().isVertical()?.5:DECK);
            z=pos.getZ()+.5-face.getStepY()*(.5-DECK);
            tilt=face.getStepY()*Math.PI*.5;
            light=-1;
            if(old!=null&&old.owner==line&&now.local-old.lit<16){
                light=old.light;lit=old.lit;
            }
            boolean same=old!=null&&old.owner==line&&old.item==item;
            boolean moving=left>0;
            boolean continuing=same&&(!moving||old.end==end||line.kind.meter);
            boolean handed=!continuing&&incoming!=null&&incoming.item==item&&moving&&born>past.server
                &&now.server-past.server<=4;
            if(handed){
                startX=incoming.x;startY=incoming.y;startZ=incoming.z;startTilt=incoming.tilt;
            }else if(continuing){
                startX=old.startX;startY=old.startY;startZ=old.startZ;startTilt=old.startTilt;
            }else{
                // The first belt of a run starts at the machine's output face.
                startX=x+.5*from.getStepX();startY=y+.5*from.getStepY();startZ=z+.5*from.getStepZ();startTilt=tilt;
            }
            double remain=line.kind.meter?0:(double)left/speed;
            bx=x+(startX-x)*remain;by=y+(startY-y)*remain;bz=z+(startZ-z)*remain;
            ba=tilt+(startTilt-tilt)*remain;
            ox=startX;oy=startY;oz=startZ;oa=startTilt;
            split=0;
            Entry previous=handed?incoming:continuing?old:null;
            if(previous!=null){
                double elapsed=past.fraction(now.local,0);
                if(elapsed<1){
                    previous.sample(elapsed,scratch);
                    ax=scratch[0];ay=scratch[1];az=scratch[2];aa=scratch[3];
                }else{
                    ax=previous.bx;ay=previous.by;az=previous.bz;aa=previous.ba;
                }
                if(handed&&born<now.server)split=(double)(born-past.server)/(now.server-past.server);
            }else if(moving){
                ax=startX;ay=startY;az=startZ;aa=startTilt;
            }else{
                ax=bx;ay=by;az=bz;aa=ba;
            }
        }
    }

    static final class Page {
        final Entry[] slots=new Entry[LIMIT];
        final Long2ObjectOpenHashMap<Entry> positions=new Long2ObjectOpenHashMap<>();
        long server,local;
        int size;
        double fraction(long time,float partial){return Math.clamp(((time-local)+partial)*.5,0,1);}
        void reset(){
            for(int i=0;i<size;i++){
                slots[i].owner=null;
                slots[i].item=null;
            }
            size=0;positions.clear();
        }
    }

    static Page page(){return current;}
    static void clear(){prior.reset();current.reset();}
    static void begin(long tick,long now){
        if(tick<=current.server||now-current.local>=45)clear();
        var spare=prior;prior=current;current=spare;
        current.reset();current.server=tick;current.local=now;
    }
    static void add(LineEntity line,int left){
        int at=current.size++;
        Entry e=current.slots[at];
        if(e==null)e=current.slots[at]=new Entry();
        long key=line.getBlockPos().asLong();
        Entry old=prior.positions.get(key);
        Entry from=left>0?prior.positions.get(BlockPos.offset(key,line.arrival())):null;
        e.read(line,left,old,from,prior,current);
        current.positions.put(key,e);
    }
}
