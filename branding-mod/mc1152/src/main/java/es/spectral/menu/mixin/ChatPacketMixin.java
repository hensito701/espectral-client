package es.spectral.menu.mixin;

import java.util.UUID;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

import es.spectral.menu.ChatHeads;
import es.spectral.menu.cosmetics.Cosmetics;

@Mixin(ClientPacketListener.class)
public abstract class ChatPacketMixin {

    @ModifyArg(method = "handleChat",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Gui;handleChat(Lnet/minecraft/network/chat/ChatType;Lnet/minecraft/network/chat/Component;)V"),
            index = 1)
    private Component espectral$decorateBadge(Component message) {
        if (message == null) return null;
        UUID sender = ChatHeads.senderForText(message.getString());
        ChatHeads.setPendingSender(sender);
        return Cosmetics.decorateNameTag(message, sender);
    }
}
