package dev.frontier.industry;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Search metadata only. Matching a name never grants an item, a recipe or a licence. */
public final class GuideSearch {
    public static final Map<String,List<String>> ALIASES=read("aliases");
    private static final Map<String,String> INDEX=new HashMap<>();
    static {
        index(ALIASES);
        index(read("study_aliases"));
    }
    private static void index(Map<String,List<String>> names){
        names.forEach((id,terms)->INDEX.put(id,String.join("\n",terms.stream().map(GuideSearch::fold).toList())));
    }
    private static Map<String,List<String>> read(String table){
        var entries=new LinkedHashMap<String,List<String>>();
        try(var in=GuideSearch.class.getResourceAsStream("/frontier/"+table+".json")){
            if(in==null)return Map.of();
            for(String[] row:new Gson().fromJson(new InputStreamReader(in,StandardCharsets.UTF_8),String[][].class)){
                if(row.length<2)continue;
                String id=row[0].contains(":")?row[0]:"frontier:"+row[0];
                entries.put(id,List.copyOf(Arrays.asList(row).subList(1,row.length)));
            }
        }catch(IOException ex){throw new UncheckedIOException(ex);}
        return Collections.unmodifiableMap(entries);
    }

    static String fold(String text){
        return text.toLowerCase(Locale.ROOT).replace(" ","").replace("　","").replace("_","").replace("-","").replace("·","");
    }
    public static boolean matches(String id,String displayName,String query){
        String term=fold(query);
        return term.isEmpty()||fold(id).contains(term)||fold(displayName).contains(term)
            ||INDEX.getOrDefault(id,"").contains(term);
    }
    /** J has room for one non-product link. Prefer 放样 over 放样图纸 for the query 放样. */
    static String itemLink(String query,java.util.function.Predicate<String> available){
        String term=fold(query);
        if(term.isEmpty())return null;
        String partial=null;
        for(var entry:ALIASES.entrySet()){
            String id=entry.getKey();
            if(!matches(id,"",term)||!available.test(id))continue;
            for(String alias:entry.getValue())if(fold(alias).equals(term))return id;
            if(partial==null)partial=id;
        }
        return partial;
    }
    private GuideSearch(){}
}
