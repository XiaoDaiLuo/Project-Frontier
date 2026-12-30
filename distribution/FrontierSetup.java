import java.io.*;
import java.net.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.*;

/**
 * Project Frontier private server toolkit. Standard Java only. Does not touch
 * other instances, user profiles, the firewall, global Java or system settings.
 */
public final class FrontierSetup {
    private static final String NF="21.1.268";
    private static final Path ROOT=Path.of("").toAbsolutePath().normalize();
    private static final Path LIB=Path.of("libraries/net/neoforged/neoforge",NF);
    private static final Path MINECRAFT=Path.of("libraries/net/minecraft/server/1.21.1/server-1.21.1.jar");
    private static final String NEOFORM="1.21.1-20240808.144430";
    private static final Path MCLIB=MINECRAFT.getParent().getParent().resolve(NEOFORM);
    private static final Path JVM_ARGS=Path.of("user_jvm_args.txt");
    private static final boolean WINDOWS=File.separatorChar=='\\';
    private static final String JAVA=Path.of(System.getProperty("java.home"),"bin",WINDOWS?"java.exe":"java").toString();
    private static final String VERSION=packVersion();
    private static final String AGENT="ProjectFrontier-Setup/"+VERSION+" (NeoForge server)";
    private static final String INSTALLER="neoforge-"+NF+"-installer.jar";
    private static final Path ARGS=LIB.resolve(WINDOWS?"win_args.txt":"unix_args.txt");
    private static final Proxy PROXY=detectProxy();
    private static final int PARALLEL=6;
    private static String packVersion(){
        try(var in=FrontierSetup.class.getResourceAsStream("/META-INF/MANIFEST.MF")){
            if(in==null)throw new IOException("Missing installer manifest");
            String version=new java.util.jar.Manifest(in).getMainAttributes().getValue("Implementation-Version");
            if(version==null||version.isBlank())throw new IOException("Missing Frontier version");
            return version;
        }catch(IOException error){throw new UncheckedIOException(error);}
    }
    private static Proxy detectProxy(){
        for(String name:List.of("HTTPS_PROXY","https_proxy")){
            String str=System.getenv(name);
            if(str==null||str.isBlank())continue;
            try{
                var uri=URI.create(str);
                if("http".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null)
                    return new Proxy(Proxy.Type.HTTP,new InetSocketAddress(uri.getHost(),uri.getPort()<1?80:uri.getPort()));
            }catch(RuntimeException ignored){}
        }
        return null;
    }
    private static void log(String message){System.out.println("[Frontier] "+message);}
    private static String sha256(Path f)throws Exception{
        var md=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(f)){
            byte[] buf=new byte[131072];int n;
            while((n=in.read(buf))!=-1)md.update(buf,0,n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
    private static Path inside(Path p)throws IOException{
        Path abs=p.toAbsolutePath().normalize();
        if(abs.equals(ROOT)||!abs.startsWith(ROOT))throw new IOException("目录越界 "+p);
        for(Path q=abs;!q.equals(ROOT);q=q.getParent())
            if(Files.isSymbolicLink(q))throw new IOException("跳过符号链接 "+q);
        return abs;
    }
    private record FileSpec(Path path,String hash,long size,List<String> urls){
        boolean matches(Path p)throws Exception{return Files.isRegularFile(p)&&Files.size(p)==size&&hash.equals(sha256(p));}
        void obtain(boolean offline,AtomicInteger count)throws Exception{
            Path output=inside(path);
            if(matches(output))return;
            if(Files.exists(output))throw new IOException(path+" 与发行版校验值不符。请将该文件移出目录后重试，原文件已保留。");
            if(offline||urls.isEmpty())throw new IOException("缺少文件 "+path+"。请重新解压或执行 --install");
            Files.createDirectories(output.getParent());
            Path scratch=Files.createTempFile(output.getParent(),".frontier-download-",".part");
            try{
                String reason="下载失败";
                for(int i=0;i<Math.max(3,urls.size());i++){
                    String url=urls.get(i%urls.size());
                    try{
                        transfer(URI.create(url),scratch,size,0);
                        if(!matches(scratch))throw new IOException("SHA-256 / size mismatch");
                        Files.move(scratch,output);
                        int n=count.incrementAndGet();
                        log("已校验下载 "+n+"  "+path.getFileName());
                        return;
                    }catch(IOException err){
                        reason=err.getMessage();
                        if(i==0)log("将重试 "+path.getFileName()+"  "+reason);
                        Thread.sleep(500L*(1+i));
                    }
                }
                throw new IOException(path+"  "+reason+"。可按 DEPENDENCIES.tsv 的地址手动下载，重启会复核校验值。");
            }finally{Files.deleteIfExists(scratch);}
        }
    }
    private static void transfer(URI uri,Path dest,long max,int depth)throws IOException{
        if(depth>5||!"https".equalsIgnoreCase(uri.getScheme())||uri.getUserInfo()!=null)throw new IOException("不接受此重定向");
        URL url=uri.toURL();
        var con=(HttpURLConnection)(PROXY==null?url.openConnection():url.openConnection(PROXY));
        con.setRequestProperty("User-Agent",AGENT);
        con.setRequestProperty("Accept-Encoding","identity");
        con.setInstanceFollowRedirects(false);con.setConnectTimeout(15000);con.setReadTimeout(60000);
        try{
            int status=con.getResponseCode();
            if(status>=300&&status<400){
                String where=con.getHeaderField("Location");
                if(where==null)throw new IOException("重定向缺少目标");
                transfer(uri.resolve(where),dest,max,depth+1);
                return;
            }
            if(status!=200)throw new IOException("HTTP "+status+" @ "+uri.getHost());
            try(var in=con.getInputStream();var out=Files.newOutputStream(dest)){
                byte[] buf=new byte[131072];long total=0;int n;
                while((n=in.read(buf))!=-1){
                    total+=n;
                    if(total>max)throw new IOException("服务器返回文件大小异常");
                    out.write(buf,0,n);
                }
            }
        }finally{con.disconnect();}
    }
    private static List<FileSpec> catalog()throws IOException{
        // Read the embedded list, never executable arguments from the external report.
        var all=new ArrayList<FileSpec>();
        try(var in=new BufferedReader(new InputStreamReader(Objects.requireNonNull(FrontierSetup.class.getResourceAsStream("/dependencies.tsv")),StandardCharsets.UTF_8))){
            String line;
            while((line=in.readLine())!=null){
                if(line.isBlank()||line.startsWith("#"))continue;
                var cols=List.of(line.split("\t"));
                all.add(new FileSpec(Path.of(cols.get(0)),cols.get(1),Long.parseLong(cols.get(2)),cols.subList(3,cols.size())));
            }
        }
        return all;
    }
    private static void ensure(boolean offline)throws Exception{
        var all=catalog();
        String core="frontier-"+VERSION+".jar";
        if(all.stream().noneMatch(spec->spec.path().equals(Path.of("mods",core))&&spec.urls().isEmpty()))
            throw new IOException("安装器与核心版本不一致。请从同一份专服包恢复。");
        if(Files.isDirectory(inside(Path.of("mods")))){
            try(var jars=Files.list(Path.of("mods"))){
                for(Path path:jars.toList()){
                    String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if(name.endsWith(".jar")&&!name.equals(core.toLowerCase(Locale.ROOT))&&
                            (name.startsWith("frontier-")||name.startsWith("frontierqa")||name.startsWith("qa12")))
                        throw new IOException("发现其他版本或测试模组 "+path+"。请移到实例外再试。");
                }
            }
        }
        var count=new AtomicInteger();
        var jobs=new ArrayList<Callable<String>>();
        for(var spec:all)jobs.add(()->{
            try{spec.obtain(offline,count);return "";}
            catch(Exception ex){return ex.getMessage()==null?ex.toString():ex.getMessage();}
        });
        log("核对 "+all.size()+" 个文件，已验证的本地文件会复用。");
        var pool=Executors.newFixedThreadPool(PARALLEL);
        try{
            int bad=0;
            for(var result:pool.invokeAll(jobs)){
                var error=result.get();
                if(!error.isEmpty()){bad++;System.err.println(error);}
            }
            if(bad>0)throw new IOException(bad+" 个依赖未就绪，未启动。");
        }finally{pool.shutdownNow();}
        log("SHA-256 OK · "+all.size()+"  新下载 "+count.get());
    }
    private static int child(List<String> args)throws Exception{
        var process=new ProcessBuilder(args).inheritIO().start();
        return process.waitFor();
    }
    // These jars are generated by NeoForge, not individual downloads in the catalog.
    // Read every entry: a partial installation may have a readable directory but damaged data.
    private static boolean completeJar(Path path,String marker)throws IOException{
        if(!Files.isRegularFile(inside(path)))return false;
        try(var zip=new ZipFile(path.toFile())){
            if(zip.getEntry(marker)==null)return false;
            byte[] buffer=new byte[65536];
            var crc=new CRC32();
            for(var entries=zip.entries();entries.hasMoreElements();){
                var entry=entries.nextElement();
                if(entry.isDirectory())continue;
                crc.reset();
                try(var data=zip.getInputStream(entry)){
                    int n;
                    while((n=data.read(buffer))!=-1)crc.update(buffer,0,n);
                }
                if(crc.getValue()!=entry.getCrc())return false;
            }
            return true;
        }catch(ZipException|EOFException broken){return false;}
    }
    private static Path incomplete()throws Exception{
        // The official installer would silently substitute its own generic JVM defaults.
        if(!Files.isRegularFile(inside(JVM_ARGS))||Files.size(JVM_ARGS)==0)
            throw new IOException("请从备份或原专服 ZIP 恢复 "+JVM_ARGS+"，再重试。");
        try(var installer=new ZipFile(INSTALLER)){
            var entry=installer.getEntry("data/"+ARGS.getFileName());
            if(!Files.isRegularFile(inside(ARGS))||Files.size(ARGS)!=entry.getSize())return ARGS;
            try(var data=installer.getInputStream(entry)){
                if(!Arrays.equals(Files.readAllBytes(ARGS),data.readAllBytes()))return ARGS;
            }
        }
        // The Mojang bundler supplies 19 more runtime jars beyond the locked downloads.
        try(var mc=new ZipFile(MINECRAFT.toFile());
            var in=new BufferedReader(new InputStreamReader(mc.getInputStream(mc.getEntry("META-INF/libraries.list")),StandardCharsets.UTF_8))){
            String row;
            while((row=in.readLine())!=null){
                var fields=row.split("\t");
                var path=Path.of("libraries",fields[2]);
                if(!Files.isRegularFile(inside(path))||!fields[0].equals(sha256(path)))return path;
            }
        }
        var extra=MCLIB.resolve("server-"+NEOFORM+"-extra.jar");
        if(!completeJar(extra,"version.json"))return extra;
        var srg=MCLIB.resolve("server-"+NEOFORM+"-srg.jar");
        if(!completeJar(srg,"net/minecraft/server/Main.class"))return srg;
        var patched=LIB.resolve("neoforge-"+NF+"-server.jar");
        return completeJar(patched,"net/minecraft/server/MinecraftServer.class")?null:patched;
    }
    private static void install()throws Exception{
        log("调用官方 NeoForge "+NF+" 安装器，正在准备 Minecraft 1.21.1。");
        var args=new ArrayList<String>(List.of(JAVA,"-Djava.net.useSystemProxies=true","-Dfile.encoding=UTF-8","-Dstdout.encoding=UTF-8","-Dstderr.encoding=UTF-8"));
        if(PROXY!=null&&PROXY.address() instanceof InetSocketAddress addr){
            args.add("-Dhttps.proxyHost="+addr.getHostString());args.add("-Dhttps.proxyPort="+addr.getPort());
        }
        args.addAll(List.of("-jar",INSTALLER,"--installServer"));
        if(child(args)!=0)throw new IOException("NeoForge 安装未完成，检查 installer.log 后可重复执行 --install");
        // The official processors can refresh Mojang mappings. Recheck the locked inputs too.
        ensure(true);
        var missing=incomplete();
        if(missing!=null)throw new IOException("安装后仍缺失或损坏 "+missing+"。检查 installer.log 后重试 --repair");
    }
    private static Properties settings(String name)throws IOException{
        var props=new Properties();
        if(Files.isRegularFile(Path.of(name)))try(var in=Files.newInputStream(Path.of(name))){props.load(in);}
        return props;
    }
    private static void backup()throws Exception{
        var level=settings("server.properties").getProperty("level-name","world");
        Path world=inside(Path.of(level));
        if(!Files.isRegularFile(inside(world.resolve("level.dat"))))throw new IOException("找不到存档 level.dat，请先正常开服并保存。");
        if(!world.getParent().equals(ROOT)||level.equals("backups"))throw new IOException("请用单独的世界文件夹。");
        Path folder=inside(Path.of("backups"));Files.createDirectories(folder);
        String name="Frontier-"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))+".zip";
        Path out=folder.resolve(name);
        Path tmp=Files.createTempFile(folder,".backup-",".tmp");
        try{
            try(var guard=FileChannel.open(inside(world.resolve("session.lock")),StandardOpenOption.WRITE,StandardOpenOption.CREATE);
                var lock=guard.tryLock()){
                if(lock==null)throw new IOException("服务器仍在运行。请使用 stop 停服后备份。");
                try(var zip=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)),StandardCharsets.UTF_8)){
                    for(var base:List.of(world,Path.of("config"),Path.of("defaultconfigs"),Path.of("server.properties"),Path.of("ops.json"),Path.of("whitelist.json"),Path.of("banned-ips.json"),Path.of("banned-players.json"),Path.of("user_jvm_args.txt"),Path.of("DEPENDENCIES.tsv"))){
                        if(!Files.exists(base))continue;
                        try(var items=Files.walk(inside(base))){
                            var iter=items.iterator();
                            while(iter.hasNext()){
                                var p=inside(iter.next());
                                if(!Files.isRegularFile(p)||p.getFileName().toString().equals("session.lock"))continue;
                                var entry=new ZipEntry(ROOT.relativize(p).toString().replace(File.separatorChar,'/'));
                                entry.setTime(Files.getLastModifiedTime(p).toMillis());
                                zip.putNextEntry(entry);Files.copy(p,zip);zip.closeEntry();
                            }
                        }
                    }
                }
            }
            try(var check=new ZipInputStream(new BufferedInputStream(Files.newInputStream(tmp)))){
                while(check.getNextEntry()!=null){check.transferTo(OutputStream.nullOutputStream());check.closeEntry();}
            }
            Files.move(tmp,out);log("备份完成 "+out);
        }finally{Files.deleteIfExists(tmp);}
    }
    private static int run(String mode)throws Exception{
        log("拓境工业 "+VERSION+"  /  Minecraft 1.21.1  /  NeoForge "+NF+"  /  Java "+Runtime.version().feature());
        if(mode.equals("--version"))return 0;
        if(!List.of("--backup","--verify","--install","--start","--repair").contains(mode)){
            log("参数可选 --version, --install, --repair, --verify, --backup 或 --start");return 2;
        }
        if(Runtime.version().feature()!=21){
            log("Java 21 required. Set FRONTIER_JAVA to the full path of your Java 21 executable.");return 2;
        }
        if(mode.equals("--backup")){backup();return 0;}
        boolean check=mode.equals("--verify");
        try(var channel=FileChannel.open(inside(Path.of(".frontier.lock")),StandardOpenOption.WRITE,StandardOpenOption.CREATE);
            var lock=channel.tryLock()){
            if(lock==null)throw new IOException("此实例已由其他进程启动。");
            ensure(check);
            var missing=incomplete();
            if(check){
                if(missing!=null)throw new IOException("缺失或损坏 "+missing+"，请执行 --install");
                log("OK · NeoForge server files ready");return 0;
            }
            if(missing!=null)log("需要安装或修复 "+missing);
            if(missing!=null||mode.equals("--repair"))install();
            if(!mode.equals("--start")){log("安装完成。");return 0;}
            if(!Boolean.parseBoolean(settings("eula.txt").getProperty("eula","false"))){
                log("开服者须阅读 https://aka.ms/MinecraftEULA 。同意后将 eula.txt 中 eula=false 改为 eula=true，再启动。");
                return 2;
            }
            return child(List.of(JAVA,"@user_jvm_args.txt","@"+ARGS,"nogui"));
        }
    }
    public static void main(String[] args){
        try{System.exit(run(args.length==0?"--start":args[0]));}
        catch(Exception e){System.err.println("[Frontier] "+e);System.exit(1);}
    }
}
