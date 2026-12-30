package dev.frontier.industry;

/** Inventory arithmetic shared by the live client readout and the headless checks.
 * Values are counts at one instant. Nothing in this model reserves a stack. */
final class BatchStock {
    static final int SLOTS=6;

    static int count(Object part,Object[] items,int[] counts) {
        int matched=0;
        for(int i=0;i<SLOTS;i++)if(items[i]==part)matched+=counts[i];
        return matched;
    }

    record Need(int have,int required) {
        int batches(){return have/required;}
        int missing(){return missingAt(required);}
        int missingAt(int target){return Math.max(0,target-have);}
    }

    record Outlet(int occupied,int capacity,int produced,boolean mismatch) {
        int free(){return Math.max(0,capacity-occupied);}
        int missing(){return mismatch?produced:Math.max(0,produced-free());}
        boolean blocked(){return mismatch||missing()>0;}
    }

    static int batches(Need[] inputs) {
        if(inputs.length==0)return 0;
        int n=Integer.MAX_VALUE;
        for(Need a:inputs)n=Math.min(n,a.batches());
        return n;
    }

    /** Only the solid rows belong to a construction lot. The medium, if any,
     * is stored after those rows and only affects full recipe eligibility. */
    static int lots(Need[] inputs,int[] perLot,int limit){
        if(perLot.length==0)return 0;
        int done=limit;
        for(int i=0;i<perLot.length;i++)done=Math.min(done,inputs[i].have/perLot[i]);
        return done;
    }

    static long energy(int watts,int duration,int module){
        return (long)watts*Math.ceilDiv(Math.max(0,duration),module==1?2:1);
    }

    // Seven input rows (six solids and a fluid) and up to three output rows.
    // Current recipes use <=8 total rows. Leave room for the full ten.
    record Layout(int height,int rowStart,int outputsAt,int previewAt) {
        static Layout of(int inputRows,int outputRows){
            final int top=54,end=176;
            int n=inputRows+outputRows;
            int height=Math.min(23,(end-top)/Math.max(1,n));
            int outputsAt=end-height*outputRows;
            int gap=outputsAt-(top+height*inputRows);
            int previewAt=gap>=24?outputsAt-(gap+18)/2:-1;
            return new Layout(height,top,outputsAt,previewAt);
        }
    }

    private BatchStock(){}
}
