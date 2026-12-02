package es.spectral.menu.mixin;

import java.util.UUID;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundChatPacket;

import es.spectral.menu.ChatHeads;
import es.spectral.menu.cosmetics.Cosmetics;

@Mixin(ClientPacketListener.class)
public abstract class ChatPacketMixin {

    private UUID espectral$pendingSender;

    @Inject(method = "handleChat", at = @At("HEAD"))
    private void espectral$captureSender(ClientboundChatPacket packet, CallbackInfo ci) {
        UUID sender = packet != null ? packet.getSender() : null;
        if (sender != null && sender.getMostSignificantBits() == 0L && sender.getLeastSignificantBits() == 0L) {
            sender = null;
        }
        espectral$pendingSender = sender;
        ChatHeads.setPendingSender(sender);
    }

    @ModifyArg(method = "handleChat",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Gui;handleChat(Lnet/minecraft/network/chat/ChatType;Lnet/minecraft/network/chat/Component;Ljava/util/UUID;)V"),
            index = 1)
    private Component espectral$decorateBadge(Component message) {
        UUID sender = espectral$pendingSender;
        if (sender == null && message != null) {
            sender = ChatHeads.senderForText(message.getString());
        }
        return Cosmetics.decorateNameTag(message, sender);
    }

    @Inject(method = "handleChat", at = @At("RETURN"))
    private void espectral$clearPending(ClientboundChatPacket packet, CallbackInfo ci) {
        espectral$pendingSender = null;
        ChatHeads.takePendingSender();
    }
}
