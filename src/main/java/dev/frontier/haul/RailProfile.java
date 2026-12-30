package dev.frontier.haul;

import dev.frontier.haul.engine.Track;

import java.util.Arrays;
import java.util.List;

/** Sixteenths of a block, relative to the centre of this paid cell. */
final class RailProfile {
    private RailProfile() {}
    record Patch(int left, int start, int right, int end) {}

    private static final List<Track.Pos> TURN = Track.Part.right().cells(new Track.Pos(0,0,0),Track.Heading.NORTH);
    private static final double[] ANGLES = new double[13];
    static {
        // Circle of radius 6, cut at half-integer block boundaries and
        // continued tangentially through the last half block.
        for (int i=0;i<6;i++) {
            ANGLES[i] = Math.asin((i+.5)/6);
            ANGLES[i+6] = Math.acos(1-(i+.5)/6);
        }
        ANGLES[12] = Math.PI/2+.5/6;
        Arrays.sort(ANGLES);
    }

    static Patch turn(int part, int slice, boolean right) {
        Track.Pos center = TURN.get(part);
        double a = ANGLES[part], b = ANGLES[part+1];
        int left = 32, front = -32, outer = -32, back = 32;
        for (int i=slice;i<=slice+1;i++) {
            double angle = a+(b-a)*i/4;
            double t = Math.min(angle,Math.PI/2);
            for (int edge=-5;edge<=5;edge+=10) {
                double side = 96-(96-edge)*Math.cos(t)+96*(angle-t);
                double forward = (96-edge)*Math.sin(t);
                if (part==0 && i==0) { side = edge; forward = 8; }
                int x = (int)Math.round(side-16*center.x())*(right?1:-1);
                int z = (int)Math.round(forward+16*center.z());
                left = Math.min(left,x);
                outer = Math.max(outer,x);
                back = Math.min(back,z);
                front = Math.max(front,z);
            }
        }
        return new Patch(left,back,outer,front);
    }

    static int grade(int part, int slice, boolean up) {
        int high = (up ? part>=3 : part<4) ? 1 : 0;
        double d = part+.5+(slice+.5)/4;
        double t = Math.clamp((up?d:8-d)/8,0,1);
        double h = 1-Math.pow(1-t*t*(3-2*t),4);
        return Math.max(1,(int)Math.round(6+16*(h-high)));
    }
}
