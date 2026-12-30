package dev.frontier.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * DH 3.5.0 can still be executing getChildPositionsToRegen when its parent
 * provider disposes the SQL repository. shutdownNow requests interruption
 * but does not wait for a running query. Let the reader finish before
 * returning to the parent close call. No changes to world saves or SQL.
 */
@Pseudo
@Mixin(targets="com.seibel.distanthorizons.core.file.fullDatafile.V2.FullDataUpdatePropagatorV2",remap=false)
abstract class LodReaderShutdown {
    @WrapOperation(method="close()V",at=@At(value="INVOKE",target="Ljava/util/concurrent/ExecutorService;shutdownNow()Ljava/util/List;"),require=0,remap=false)
    private List<Runnable> frontier$finishLodRead(ExecutorService reader,Operation<List<Runnable>> shutdown){
        long begin=System.nanoTime();
        List<Runnable> pending=shutdown.call(reader);
        if(!reader.isShutdown())return pending;
        boolean finished=reader.isTerminated();
        try{
            if(!finished)finished=reader.awaitTermination(800,TimeUnit.MILLISECONDS);
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
        }
        if(!finished)com.mojang.logging.LogUtils.getLogger().warn("LOD reader still closing at world unload");
        else if(Boolean.getBoolean("frontier.traceLodClose"))
            com.mojang.logging.LogUtils.getLogger().info("Frontier LOD reader exited before repository close in {} us",(System.nanoTime()-begin)/1000);
        return pending;
    }
}

