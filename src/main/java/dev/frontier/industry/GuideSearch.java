package dev.frontier.industry;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Search metadata only. Matching a name never grants an item, a recipe or a licence. */
public final class GuideSearch {
    // J has one shortcut slot. Keep its curated targets and priority separate
    // from the much larger vocabulary of storage materials.
    private static final Map<String,List<String>> LINKS=read("aliases",Map.of());
    // JEI and the material terminal share the same names even outside zh_cn.
    public static final Map<String,List<String>> ALIASES=read("vault_aliases",LINKS);
    private static final Map<String,String> INDEX=new HashMap<>();
    static {
        index(ALIASES);
        index(read("study_aliases",Map.of()));
    }
    private static void index(Map<String,List<String>> names){
        names.forEach((id,terms)->INDEX.put(id,"\n"+fold(id.substring(id.indexOf(':')+1))+"\n"
            +String.join("\n",terms.stream().map(GuideSearch::fold).toList())+"\n"));
    }
    private static Map<String,List<String>> read(String table,Map<String,List<String>> base){
        var entries=new LinkedHashMap<>(base);
        try(var in=GuideSearch.class.getResourceAsStream("/frontier/"+table+".json")){
            if(in==null)return base;
            for(String[] row:new Gson().fromJson(new InputStreamReader(in,StandardCharsets.UTF_8),String[][].class)){
                if(row.length<2)continue;
                String id=row[0].contains(":")?row[0]:"frontier:"+row[0];
                var terms=new LinkedHashSet<>(entries.getOrDefault(id,List.of()));
                terms.addAll(Arrays.asList(row).subList(1,row.length));
                terms.add(id);
                entries.put(id,List.copyOf(terms));
            }
        }catch(IOException ex){throw new UncheckedIOException(ex);}
        return Collections.unmodifiableMap(entries);
    }

    static String fold(String text){
        return text.toLowerCase(Locale.ROOT).replace(" ","").replace("　","").replace("_","")
            .replace("-","").replace("·","").replace("'","").replace("’","");
    }
    public static boolean matches(String id,String displayName,String query){
        return matchesTerm(id,displayName,fold(query));
    }
    private static boolean matchesTerm(String id,String displayName,String term){
        if(term.isEmpty())return true;
        String indexed=INDEX.get(id);
        return (indexed==null?fold(id):indexed).contains(term)
            ||!displayName.isEmpty()&&fold(displayName).contains(term);
    }
    /** Fold a filter once before scanning a large material list. */
    public static final class Query {
        private final String term,whole,suffix;
        public Query(String query){
            term=fold(query);
            suffix=term+"\n";
            whole="\n"+suffix;
        }
        public boolean isEmpty(){return term.isEmpty();}
        public boolean matches(String id,String displayName){return matchesTerm(id,displayName,term);}
        /** Exact initials (ct = 粗铁, 粗铜), then suffixes (ym = 原木), then other substrings. */
        public int rank(String id){
            String words=INDEX.getOrDefault(id,"");
            return isEmpty()||words.contains(whole)?0:words.contains(suffix)?1:2;
        }
    }
    /** J has room for one non-product link. Prefer 放样 over 放样图纸 for the query 放样. */
    static String itemLink(String query,java.util.function.Predicate<String> available){
        String term=fold(query);
        if(term.isEmpty())return null;
        String partial=null;
        for(var entry:LINKS.entrySet()){
            String id=entry.getKey();
            if(!matchesTerm(id,"",term)||!available.test(id))continue;
            for(String alias:entry.getValue())if(fold(alias).equals(term))return id;
            if(partial==null)partial=id;
        }
        return partial;
    }
    private GuideSearch(){}
}
