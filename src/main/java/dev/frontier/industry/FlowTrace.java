package dev.frontier.industry;

import java.util.Arrays;

/**
 * A lazy one-minute strip chart. Only instrumented endpoints allocate a trace.
 * A bucket holds one complete game second. The extra bucket is the second in
 * progress. There is no tick, save tag, subscriber list or chunk ticket.
 */
final class FlowTrace {
    static final int WIDTH=60;
    private final int[] buckets=new int[WIDTH+1];
    private final long origin;
    private long current;
    FlowTrace(long tick){origin=tick;}
    long advance(long tick){
        long next=(tick-origin)/20;
        if(next<=current)return current;
        if(next-current>=buckets.length)Arrays.fill(buckets,0);
        else for(long n=current+1;n<=next;n++)buckets[(int)(n%buckets.length)]=0;
        return current=next;
    }
    void add(long tick,int count){
        if(count<=0)return;
        int pos=(int)(advance(tick)%buckets.length);
        buckets[pos]=(int)Math.min((long)buckets[pos]+count,Integer.MAX_VALUE);
    }
    int value(long second){
        return second<Math.max(0,current-WIDTH)||second>=current?0:buckets[(int)(second%buckets.length)];
    }
}
