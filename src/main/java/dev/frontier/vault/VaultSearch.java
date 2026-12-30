package dev.frontier.vault;

import dev.frontier.industry.GuideSearch;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Compiled once per filter change. No item lookup, client mod or game state required. */
final class VaultSearch {
    private static final Pattern MARKS=Pattern.compile("\\p{M}+");
    private final String namespace;
    private final GuideSearch.Query term;

    private VaultSearch(String namespace,String text){
        this.namespace=namespace;
        // Pinyin ü (including ǚ) is conventionally typed as v. Strip tone marks last.
        text=Normalizer.normalize(text,Normalizer.Form.NFD).replace("u\u0308","v");
        term=new GuideSearch.Query(MARKS.matcher(text).replaceAll(""));
    }
    static VaultSearch query(String input){
        String text=Normalizer.normalize(input,Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
        if(!text.startsWith("@"))return new VaultSearch("",text);
        int end=1;
        while(end<text.length()&&!Character.isWhitespace(text.charAt(end))&&text.charAt(end)!=':')end++;
        return new VaultSearch(text.substring(1,end),end==text.length()?"":text.substring(end+1).strip());
    }
    boolean isEmpty(){return namespace.isEmpty()&&term.isEmpty();}
    boolean matches(String id){return matches(id,"");}
    boolean matches(String id,String displayName){
        return (namespace.isEmpty()||id.startsWith(namespace)&&id.indexOf(':')>=namespace.length())
            &&term.matches(id,displayName);
    }
    int rank(String id){return term.rank(id);}
}
