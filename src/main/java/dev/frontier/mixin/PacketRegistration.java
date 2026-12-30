package dev.frontier.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Several FTB modules can install their play payloads from concurrent NeoForge
 * loading workers. Architectury 13.0.12 writes eight ordinary maps here.
 * Serialize mutations of each table, including the first resize. Keep the
 * original table identity, return values, null handling and network protocol.
 * Login, encode/decode, play packets and per-tick work take no extra lock.
 */
@Pseudo
@Mixin(targets="dev.architectury.impl.NetworkAggregator",remap=false)
abstract class PacketRegistration {
    @WrapOperation(
        // Both S2C overloads write to the tables. Name-only selectors only
        // matched the first one in a transformed 13.0.12 dedicated server.
        method={
            "registerReceiver(Ldev/architectury/networking/NetworkManager$Side;Lnet/minecraft/resources/ResourceLocation;"
              + "Ljava/util/List;Ldev/architectury/networking/NetworkManager$NetworkReceiver;)V",
            "registerC2SReceiver(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;"
              + "Lnet/minecraft/network/codec/StreamCodec;Ljava/util/List;Ldev/architectury/networking/NetworkManager$NetworkReceiver;)V",
            "registerS2CReceiver(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;"
              + "Lnet/minecraft/network/codec/StreamCodec;Ljava/util/List;Ldev/architectury/networking/NetworkManager$NetworkReceiver;)V",
            "registerS2CType(Lnet/minecraft/resources/ResourceLocation;Ljava/util/List;)V",
            "registerS2CType(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;"
              + "Lnet/minecraft/network/codec/StreamCodec;Ljava/util/List;)V"
        },
        at=@At(value="INVOKE",target="Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",remap=false),
        require=11,expect=11,remap=false)
    private static Object frontier$installCodec(Map<?,?> table,Object key,Object value,Operation<Object> put) {
        synchronized(table) {
            return put.call(table,key,value);
        }
    }
}

