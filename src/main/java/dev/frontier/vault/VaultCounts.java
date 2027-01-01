package dev.frontier.vault;

/** Vault UI numbers. An individual material fits an int, the sum of all materials is a long. */
public final class VaultCounts {
    private VaultCounts(){}

    public static String exact(long count){
        String digits=Long.toString(count);
        if(count<1000)return digits;
        StringBuilder out=new StringBuilder(digits.length()+digits.length()/3);
        for(int i=0;i<digits.length();i++){
            if(i>0&&(digits.length()-i)%3==0)out.append(',');
            out.append(digits.charAt(i));
        }
        return out.toString();
    }
    /** Use short labels on the shelf without claiming more than the player can withdraw. */
    public static String compact(long count){return count<10_000?Long.toString(count):abbreviate(count,false);}
    static String inline(long count){return count<1_000_000?exact(count):abbreviate(count,true);}
    private static String abbreviate(long count,boolean wide){
        String units="kMBTPE";
        int unit=0;
        long divisor=1000;
        while(count/divisor>=1000&&unit<units.length()-1){divisor*=1000;unit++;}
        long whole=count/divisor,tenth=count/(divisor/10)%10,hundredth=count/(divisor/100)%10;
        String fraction="";
        if(wide&&whole<10&&hundredth>0)fraction="."+tenth+hundredth;
        else if(whole<(wide?100:10)&&tenth>0)fraction="."+tenth;
        return Long.toString(whole)+fraction+units.charAt(unit);
    }
    /** Keep the entire input visible if invalid. A transfer must never silently use a truncated prefix. */
    static int input(String text,int empty){
        if(text.isEmpty())return empty;
        if(text.length()>10)return -1;
        long n=0;
        for(int i=0;i<text.length();i++){
            int digit=text.charAt(i)-'0';
            if(digit<0||digit>9)return -1;
            n=n*10+digit;
        }
        return n>Integer.MAX_VALUE?-1:(int)n;
    }
}
